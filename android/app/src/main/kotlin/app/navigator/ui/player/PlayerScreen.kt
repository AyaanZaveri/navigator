package app.navigator.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.util.TypedValue
import android.view.accessibility.CaptioningManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.SkipSegment
import app.navigator.core.SubtitleColor
import app.navigator.core.SubtitleOutline
import app.navigator.core.SubtitleSize
import app.navigator.core.player.PlayerVideoFit
import app.navigator.platform.LocalHaptics
import app.navigator.player.AppPlayerEnvironment
import app.navigator.player.ExoPlayerEngine
import app.navigator.player.PlayerEnvironment
import app.navigator.player.PlayerEvent
import app.navigator.player.PlayerModel
import app.navigator.player.PlayerRun
import app.navigator.player.PlayerSessionBridge
import app.navigator.player.PreparedEpisode
import app.navigator.player.upNextLine
import app.navigator.ui.navigation.PlaybackRequest
import app.navigator.ui.theme.NavigatorTheme
import kotlinx.coroutines.delay

/**
 * The full-screen player, ported from `PlayerScreen.swift`. `RootView`
 * presents it over the app for any `PlaybackRequest`; it fades in, turns a
 * phone to landscape, hides both system bars, and puts everything back on
 * close.
 *
 * It owns one stay ([PlayerRun]) and the current [PlayerModel]. Moving to
 * the next episode swaps the model in place: the screen, orientation and
 * picture in picture stay.
 *
 * The controls drawn here are a minimal layer (play, pause, seek, close and
 * track menus). The full chrome in `ui/player/components` replaces them and
 * binds to the same `PlayerModel.state` and actions.
 */
@Composable
fun PlayerScreen(request: PlaybackRequest, onDismiss: () -> Unit) {
  val container = LocalAppContainer.current
  val context = LocalContext.current
  val activity = remember(context) { context.findActivity() }
  val environment = remember(container) { AppPlayerEnvironment(context, container) }
  val run = remember(request.id) { PlayerRun(environment.stillWatchingPreset) }
  var owner by remember(request.id) { mutableStateOf(PlayerModelOwner(request, environment, run, prepared = null)) }
  var generation by remember(request.id) { mutableIntStateOf(0) }
  val model = owner.model
  val fade = remember { Animatable(0f) }
  val reduceMotion = NavigatorTheme.reduceMotion

  fun close() {
    model.close()
    onDismiss()
  }

  // wiring is redone for every model, so a late callback from a swapped model is ignored.
  DisposableEffect(owner) {
    val current = owner
    current.model.onStop = { close() }
    current.model.onAdvance = advance@{ old, next ->
      if (old !== owner.model) return@advance
      old.close(advancing = true)
      val nextRequest = PlaybackRequest(item = next.item, mediaSourceID = next.mediaSourceID)
      val replaced = owner
      owner = PlayerModelOwner(nextRequest, environment, run, prepared = next)
      generation += 1
      replaced.clear()
    }
    onDispose { }
  }
  DisposableEffect(request.id) {
    onDispose { owner.clear() }
  }

  LaunchedEffect(owner) {
    if (generation == 0) {
      // start once the fade has finished; the loading view covers the wait.
      fade.animateTo(1f, tween(if (reduceMotion) 0 else 250))
    }
    owner.model.start()
  }

  PlayerWindowEffects(activity)

  val state by model.state.collectAsStateWithLifecycle()
  val engine by model.engine.collectAsStateWithLifecycle()
  val player = (engine as? ExoPlayerEngine)?.player

  // the system media controls follow the player on screen, across episodes.
  DisposableEffect(player) {
    if (player != null) PlayerSessionBridge.attach(context, player)
    onDispose { }
  }
  DisposableEffect(Unit) {
    onDispose { PlayerSessionBridge.player?.let(PlayerSessionBridge::detach) }
  }

  // keep the screen on while the movie plays, and only then.
  val view = LocalView.current
  DisposableEffect(state.keepScreenOn) {
    view.keepScreenOn = state.keepScreenOn
    onDispose { view.keepScreenOn = false }
  }

  // a video in the background pauses; picture in picture keeps the activity started.
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(lifecycle, model) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_STOP) model.pause()
    }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }

  val videoSize = rememberVideoSize(player)
  val pictureInPicture = rememberPlayerPictureInPicture(
    activity = activity as? ComponentActivity,
    isPlaying = state.isPlaying,
    videoWidth = videoSize.width,
    videoHeight = videoSize.height,
    onPlay = model::play,
    onPause = model::pause,
  )

  BackHandler {
    when {
      state.speedMenuOpen -> model.setSpeedMenuOpen(false)
      state.drawer != null -> model.closeDrawer()
      state.upNextVisible -> model.dismissUpNext()
      else -> close()
    }
  }

  val haptics = LocalHaptics.current
  var announcement by remember { mutableStateOf("") }
  val skipped = skippedLabels()
  val skipLabels = skipLabels()
  val upNextFormat = stringResource(R.string.player_up_next_named)
  val availableFormat = stringResource(R.string.player_skip_available)
  val stillWatching = stringResource(R.string.player_still_watching)
  LaunchedEffect(model) {
    model.events.collect { event ->
      when (event) {
        PlayerEvent.SelectionHaptic -> haptics.play(HapticFeedback.selection)
        is PlayerEvent.SegmentSkipped -> announcement = skipped.getValue(event.kind)
        is PlayerEvent.SkipAvailable -> announcement = availableFormat.format(skipLabels.getValue(event.kind))
        is PlayerEvent.UpNext -> announcement = upNextFormat.format(event.item.upNextLine)
        PlayerEvent.StillWatchingPrompt -> announcement = stillWatching
      }
    }
  }
  LaunchedEffect(announcement) {
    // clear it so the same words can be announced again.
    if (announcement.isNotEmpty()) {
      delay(1500)
      announcement = ""
    }
  }

  Box(
    Modifier
      .fillMaxSize()
      .alpha(fade.value)
      .background(Color.Black)
      .testTag("player"),
  ) {
    PlayerVideoSurface(player = player, fit = state.videoFit, raised = state.controlsVisible && !pictureInPicture)
    if (!pictureInPicture) {
      PlayerControls(state = state, model = model, onClose = ::close)
    }
    // one stable polite region for the model's announcements, as `AccessibilityNotification.Announcement`.
    Box(
      Modifier.semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = announcement
      },
    )
  }
}

/** Keeps one model in its own store, so clearing it calls `onCleared` and closes playback. */
private class PlayerModelOwner(
  request: PlaybackRequest,
  environment: PlayerEnvironment,
  run: PlayerRun,
  prepared: PreparedEpisode?,
) {
  private val store = ViewModelStore()
  val model: PlayerModel = ViewModelProvider.create(
    store,
    viewModelFactory { initializer { PlayerModel(request, environment, run, prepared) } },
  )[PlayerModel::class]

  fun clear() = store.clear()
}

/**
 * Landscape on phones, both system bars hidden, and a black window behind
 * the fade. Restores the app's rules on close. Tablets keep every
 * orientation, as the Swift `PlayerOrientation` does.
 */
@Composable
private fun PlayerWindowEffects(activity: Activity?) {
  val view = LocalView.current
  DisposableEffect(activity) {
    val window = activity?.window
    val previousOrientation = activity?.requestedOrientation
    if (activity != null && activity.resources.configuration.smallestScreenWidthDp < TABLET_SMALLEST_WIDTH_DP) {
      activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    val controller = window?.let { WindowCompat.getInsetsController(it, view) }
    controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    controller?.hide(WindowInsetsCompat.Type.systemBars())
    onDispose {
      controller?.show(WindowInsetsCompat.Type.systemBars())
      if (activity != null && previousOrientation != null) activity.requestedOrientation = previousOrientation
    }
  }
}

private const val TABLET_SMALLEST_WIDTH_DP = 600

/** The picture's coded size, for the picture in picture window's shape. */
@Composable
private fun rememberVideoSize(player: Player?): VideoSize {
  var size by remember(player) { mutableStateOf(player?.videoSize ?: VideoSize.UNKNOWN) }
  DisposableEffect(player) {
    val listener = object : Player.Listener {
      override fun onVideoSizeChanged(videoSize: VideoSize) {
        size = videoSize
      }
    }
    player?.addListener(listener)
    onDispose { player?.removeListener(listener) }
  }
  return size
}

/**
 * The video through a `SurfaceView`, as mobile DESIGN.md asks, with the
 * engine's own subtitle renderer styled from the Subtitles settings: white
 * Sunghyun Sans Medium, 2.1% of the width (18 to 30), a black outline and
 * no box. Enabled system caption preferences win, as in the Expo patch.
 */
@OptIn(UnstableApi::class)
@Composable
private fun PlayerVideoSurface(player: Player?, fit: PlayerVideoFit, raised: Boolean) {
  val settings = LocalAppContainer.current.appSettings
  val size by settings.subtitleSize.collectAsStateWithLifecycle()
  val color by settings.subtitleColor.collectAsStateWithLifecycle()
  val outline by settings.subtitleOutline.collectAsStateWithLifecycle()
  AndroidView(
    factory = { context ->
      PlayerView(context).apply {
        useController = false
        setShutterBackgroundColor(AndroidColor.BLACK)
        setKeepContentOnPlayerReset(false)
        // the chrome owns every touch; the view only draws.
        isClickable = false
        isFocusable = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
      }
    },
    update = { view ->
      if (view.player !== player) view.player = player
      view.resizeMode = when (fit) {
        PlayerVideoFit.fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        PlayerVideoFit.fill -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        PlayerVideoFit.stretch -> AspectRatioFrameLayout.RESIZE_MODE_FILL
      }
      view.subtitleView?.let { subtitles -> styleSubtitles(subtitles, view.context, size, color, outline, raised) }
    },
    onRelease = { it.player = null },
    modifier = Modifier.fillMaxSize(),
  )
}

@OptIn(UnstableApi::class)
private fun styleSubtitles(
  view: androidx.media3.ui.SubtitleView,
  context: Context,
  size: SubtitleSize,
  color: SubtitleColor,
  outline: SubtitleOutline,
  raised: Boolean,
) {
  val captioning = context.getSystemService(CaptioningManager::class.java)
  val system = captioning?.takeIf { it.isEnabled }?.userStyle
  val style = if (system != null) {
    CaptionStyleCompat.createFromCaptionStyle(system)
  } else {
    CaptionStyleCompat(
      AndroidColor.rgb((color.rgb shr 16) and 0xFF, (color.rgb shr 8) and 0xFF, color.rgb and 0xFF),
      AndroidColor.TRANSPARENT,
      AndroidColor.TRANSPARENT,
      if (outline == SubtitleOutline.none) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_OUTLINE,
      AndroidColor.BLACK,
      ResourcesCompat.getFont(context, R.font.sunghyun_sans_medium) ?: Typeface.DEFAULT,
    )
  }
  view.setStyle(style)
  val metrics = context.resources.displayMetrics
  val widthDp = (view.width.takeIf { it > 0 } ?: metrics.widthPixels) / metrics.density
  val base = (widthDp * 0.021f).coerceIn(18f, 30f)
  val scale = (captioning?.fontScale ?: 1f) * size.scale.toFloat()
  view.setFixedTextSize(TypedValue.COMPLEX_UNIT_DIP, base * scale)
  // lift cues above the bottom chrome while it shows, as the swift subtitles do.
  view.setBottomPaddingFraction(if (raised) 0.2f else 0.08f)
}

@Composable
private fun skipLabels(): Map<SkipSegment.Kind, String> = mapOf(
  SkipSegment.Kind.intro to stringResource(R.string.player_skip_intro),
  SkipSegment.Kind.recap to stringResource(R.string.player_skip_recap),
  SkipSegment.Kind.credits to stringResource(R.string.player_skip_credits),
  SkipSegment.Kind.preview to stringResource(R.string.player_skip_preview),
  SkipSegment.Kind.commercial to stringResource(R.string.player_skip_ad),
)

@Composable
private fun skippedLabels(): Map<SkipSegment.Kind, String> = mapOf(
  SkipSegment.Kind.intro to stringResource(R.string.player_skipped_intro),
  SkipSegment.Kind.recap to stringResource(R.string.player_skipped_recap),
  SkipSegment.Kind.credits to stringResource(R.string.player_skipped_credits),
  SkipSegment.Kind.preview to stringResource(R.string.player_skipped_preview),
  SkipSegment.Kind.commercial to stringResource(R.string.player_skipped_ad),
)

/** The skip pill's label for a segment kind. */
@Composable
internal fun skipLabel(kind: SkipSegment.Kind): String = skipLabels().getValue(kind)

private tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}
