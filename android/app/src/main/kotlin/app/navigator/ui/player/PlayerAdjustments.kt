package app.navigator.ui.player

import android.app.Activity
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.Player
import app.navigator.core.HapticEndStop
import app.navigator.core.SwipeVolume
import app.navigator.ui.player.components.PlayerAdjustKind
import app.navigator.ui.player.components.PlayerAdjustLevel
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The math behind brightness and volume swipes, kept apart so it tests on the JVM. */
object PlayerAdjustMath {
  /**
   * A full sweep takes three quarters of the video's height, so the whole
   * range fits in one swipe that starts near either edge.
   */
  const val travelFraction: Double = 0.75

  /** The level shows this long after the finger lifts. */
  const val lingerMillis: Long = 600

  /** The system brightness setting runs 0 to 255. */
  const val systemBrightnessMax: Int = 255

  /** The level after [travel] (a share of the video's height, up is positive) from [start]. */
  fun level(start: Double, travel: Double): Double {
    if (!start.isFinite() || !travel.isFinite()) return clamp(start)
    return clamp(start + travel / travelFraction)
  }

  /** The stream index for [level] on a stream that runs [min] to [max]. */
  fun volumeIndex(level: Double, min: Int, max: Int): Int {
    if (max <= min) return min
    return min + (clamp(level) * (max - min)).roundToInt()
  }

  /** The level of stream index [index] on a stream that runs [min] to [max]. */
  fun volumeLevel(index: Int, min: Int, max: Int): Double {
    if (max <= min) return 0.0
    return clamp((index - min).toDouble() / (max - min))
  }

  /** The system brightness setting as a level. */
  fun systemBrightnessLevel(value: Int): Double = clamp(value.toDouble() / systemBrightnessMax)

  private fun clamp(value: Double): Double = if (value.isNaN()) 0.0 else value.coerceIn(0.0, 1.0)
}

// parity: player.brightness-volume
/**
 * Screen brightness and media volume from vertical swipes on the video,
 * ported from `PlayerAdjustments.swift`.
 *
 * Brightness is the activity window's own override, so it never needs
 * WRITE_SETTINGS and goes back to the value from before the first swipe
 * when the player leaves (see [rememberPlayerAdjustments]). The level the
 * viewer chose comes back when a player opens again in the same app run,
 * so the next swipe starts where the last one ended. Volume is the
 * system media volume and stays, like the hardware buttons. It is set
 * without the system panel, since the player draws its own level. An output
 * with a volume of its own ignores the system's, as some Bluetooth speakers
 * and car systems do; there the player plays quieter instead ([SwipeVolume]).
 */
@Stable
class PlayerAdjustments(
  private val activity: Activity?,
  private val audio: AudioManager?,
  private val scope: CoroutineScope,
) {
  /** The value being changed, while a swipe runs and a moment after. */
  var kind: PlayerAdjustKind? by mutableStateOf(null)
    private set

  /** 0 to 1. */
  var level: Float by mutableFloatStateOf(0f)
    private set

  /** What the status pill shows, or null. */
  val current: PlayerAdjustLevel?
    get() = kind?.let { PlayerAdjustLevel(it, level) }

  private var startLevel = 0.0
  private var originalBrightness: Float? = null

  companion object {
    /** The brightness the viewer chose in a player, for the rest of the app's run. */
    private var chosenBrightness: Float? = null
  }
  private var hideJob: Job? = null

  /** Sets the volume of the player on screen, for outputs that keep their own. */
  private var setPlayerVolume: ((Float) -> Unit)? = null
  private var volume = SwipeVolume()

  /** The level the running swipe last asked for. */
  private var wantedVolume = 0.0
  private var settleJob: Job? = null

  /** The system's own volume panel shows once per swipe at most. */
  private var warned = false
  private var endStop = HapticEndStop()

  fun begin(kind: PlayerAdjustKind) {
    hideJob?.cancel()
    startLevel = currentLevel(kind)
    level = startLevel.toFloat()
    this.kind = kind
    endStop = HapticEndStop()
    warned = false
  }

  /** The player on screen. The next episode's starts at full volume, so it takes over the level the last one had. */
  fun attach(setPlayerVolume: ((Float) -> Unit)?) {
    this.setPlayerVolume = setPlayerVolume
    if (volume.usesPlayer) setPlayerVolume?.invoke(volume.gain.toFloat())
  }

  /** Another output starts fresh: the last one's volume means nothing there. */
  fun outputChanged() {
    settleJob?.cancel()
    settleJob = null
    if (volume.usesPlayer) setPlayerVolume?.invoke(1f)
    volume = volume.outputChanged()
  }

  /**
   * [travel] is the travel since the swipe began, as a share of the video's
   * height; up is positive. Returns true when the level has just hit 0 or 1,
   * so the player can mark the stop with a haptic.
   */
  fun update(travel: Float): Boolean {
    val kind = kind ?: return false
    val next = PlayerAdjustMath.level(startLevel, travel.toDouble())
    val shown = apply(kind, next)
    if (shown.toFloat() != level) level = shown.toFloat()
    // the shown level, so a volume stream that lands on its lowest step counts as the end.
    return endStop.reached(shown)
  }

  fun end() {
    hideJob?.cancel()
    hideJob = scope.launch {
      delay(PlayerAdjustMath.lingerMillis)
      kind = null
    }
  }

  /** Gives the window back the brightness it had before the first swipe (normally no override). */
  fun restoreBrightness() {
    val original = originalBrightness ?: return
    originalBrightness = null
    val window = activity?.window ?: return
    window.attributes = window.attributes.apply { screenBrightness = original }
  }

  /** Puts back the brightness the viewer chose in an earlier player. */
  fun reapplyChosenBrightness() {
    val chosen = chosenBrightness ?: return
    val window = activity?.window ?: return
    if (originalBrightness == null) originalBrightness = window.attributes.screenBrightness
    window.attributes = window.attributes.apply { screenBrightness = chosen }
  }

  private fun currentLevel(kind: PlayerAdjustKind): Double = when (kind) {
    PlayerAdjustKind.brightness -> {
      val override = activity?.window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
      // a negative value means no override: the screen follows the system setting.
      if (override >= 0f) override.toDouble().coerceIn(0.0, 1.0) else systemBrightness()
    }
    PlayerAdjustKind.volume -> {
      val audio = audio
      if (audio == null) {
        0.0
      } else {
        volume.heard(systemVolume(audio))
      }
    }
  }

  /** Applies [value] and returns the level to show. */
  private fun apply(kind: PlayerAdjustKind, value: Double): Double = when (kind) {
    PlayerAdjustKind.brightness -> {
      activity?.window?.let { window ->
        if (originalBrightness == null) originalBrightness = window.attributes.screenBrightness
        // some panels turn the backlight fully off at 0, so the darkest step stays just above it.
        val brightness = value.toFloat().coerceAtLeast(0.01f)
        window.attributes = window.attributes.apply { screenBrightness = brightness }
        chosenBrightness = brightness
      }
      value
    }
    PlayerAdjustKind.volume -> applyVolume(value)
  }

  private fun applyVolume(value: Double): Double {
    val audio = audio ?: return value
    val system = systemVolume(audio)
    wantedVolume = value
    // fixed-volume outputs (some tvs and car docks) say so themselves.
    if (audio.isVolumeFixed && !volume.usesPlayer) volume = volume.useThePlayer(value, system)
    if (volume.usesPlayer) {
      volume = volume.ask(value, system)
      setPlayerVolume?.invoke(volume.gain.toFloat())
      return volume.heard(system)
    }
    val stream = AudioManager.STREAM_MUSIC
    val min = audio.getStreamMinVolume(stream)
    val max = audio.getStreamMaxVolume(stream)
    val index = PlayerAdjustMath.volumeIndex(value, min, max)
    val current = audio.getStreamVolume(stream)
    if (index != current) {
      // flags 0: no system volume panel, since the player shows its own level.
      runCatching { audio.setStreamVolume(stream, index, 0) }
      // with headphones on, android stops a raise at its safe level and drops the rest without an error.
      // only its own panel can ask the viewer to go on, so let it show, once.
      if (index > current && audio.getStreamVolume(stream) < index) {
        if (!warned) runCatching { audio.setStreamVolume(stream, index, AudioManager.FLAG_SHOW_UI) }
        warned = true
        return PlayerAdjustMath.volumeLevel(audio.getStreamVolume(stream), min, max)
      }
      checkOutputFollows(audio, before = system)
    }
    // show the step the stream is on, so the bar never claims sound that is muted.
    return PlayerAdjustMath.volumeLevel(index, min, max)
  }

  /** The system reports no error when the output ignores it, so read its volume back a moment later. */
  private fun checkOutputFollows(audio: AudioManager, before: Double) {
    if (settleJob?.isActive == true) return
    settleJob = scope.launch {
      delay(SwipeVolume.SETTLE_MILLIS / 2)
      // a level asked for just now has not had its time yet, so judge by this one.
      val asked = wantedVolume
      delay(SwipeVolume.SETTLE_MILLIS / 2)
      val system = systemVolume(audio)
      // the higher of the two: a finger that went down and back up proves nothing.
      volume = volume.settle(wanted = maxOf(asked, wantedVolume), before = before, system = system)
      if (!volume.usesPlayer) return@launch
      volume = volume.ask(wantedVolume, system)
      setPlayerVolume?.invoke(volume.gain.toFloat())
    }
  }

  private fun systemVolume(audio: AudioManager): Double {
    val stream = AudioManager.STREAM_MUSIC
    return PlayerAdjustMath.volumeLevel(audio.getStreamVolume(stream), audio.getStreamMinVolume(stream), audio.getStreamMaxVolume(stream))
  }

  private fun systemBrightness(): Double {
    val resolver = activity?.contentResolver ?: return 0.5
    return runCatching {
      PlayerAdjustMath.systemBrightnessLevel(Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS))
    }.getOrDefault(0.5)
  }
}

/**
 * The player's [PlayerAdjustments]. The window brightness override goes
 * back when the player leaves composition, as the Swift player restores
 * the screen brightness on close. [player] is the one on screen.
 */
@Composable
fun rememberPlayerAdjustments(activity: Activity?, player: Player?): PlayerAdjustments {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val adjustments = remember(activity) {
    PlayerAdjustments(
      activity = activity,
      audio = context.getSystemService(AudioManager::class.java),
      scope = scope,
    )
  }
  DisposableEffect(adjustments) {
    adjustments.reapplyChosenBrightness()
    onDispose { adjustments.restoreBrightness() }
  }
  DisposableEffect(adjustments, player) {
    adjustments.attach(player?.let { { volume -> it.volume = volume } })
    onDispose { adjustments.attach(null) }
  }
  DisposableEffect(adjustments) {
    val audio = context.getSystemService(AudioManager::class.java)
    val callback = object : AudioDeviceCallback() {
      override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = adjustments.outputChanged()

      override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = adjustments.outputChanged()
    }
    audio?.registerAudioDeviceCallback(callback, null)
    onDispose { audio?.unregisterAudioDeviceCallback(callback) }
  }
  return adjustments
}
