package app.navigator.ui.player

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.IntSize
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

// parity: player.orientation
/**
 * The window of the live player: landscape on phones and no system bars, as
 * `PlayerWindowEffects` has it, but each in its own step. The film player
 * does all of it at once. Here the player fades in first and the phone turns
 * under one flat color, so nobody sees a page or a control turn.
 *
 * The player sets [size], and calls [attach] and [restore] around its life.
 */
internal class LiveWindow(private val activity: Activity?, private val view: View) {
  /** The player's size, which says when the window has its new shape. */
  var size by mutableStateOf(IntSize.Zero)

  /** The phone was turned for the player, so it has to turn back before the page shows. */
  var turned = false
    private set

  private val window = activity?.window
  private val controller = window?.let { WindowCompat.getInsetsController(it, view) }
  private var previousOrientation: Int? = null
  private var previousRotationAnimation = WindowManager.LayoutParams.ROTATION_ANIMATION_ROTATE
  private var wasFullscreen = false
  private var barsHidden = false
  private var barsShownAt = 0L

  /**
   * Turns the system's rotation animation into a cut for as long as the
   * player is open. Android 14 and later read it from the window. Android 12
   * and 13 read it only while the window is full screen, which [cover] sees to.
   */
  fun attach() {
    val window = window ?: return
    previousOrientation = activity?.requestedOrientation
    previousRotationAnimation = window.attributes.rotationAnimation
    @Suppress("DEPRECATION")
    wasFullscreen = window.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN != 0
    window.attributes = window.attributes.apply { rotationAnimation = WindowManager.LayoutParams.ROTATION_ANIMATION_JUMPCUT }
  }

  /** Hides the system bars. Only once the player covers the page, or the page would be seen moving. */
  fun cover() {
    // the flag too: the rotation animation asks for a full screen window.
    @Suppress("DEPRECATION")
    window?.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
    controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    controller?.hide(WindowInsetsCompat.Type.systemBars())
    barsHidden = true
  }

  /** Turns a phone to landscape and waits for it. Tablets keep every orientation. */
  suspend fun turn() {
    val activity = activity ?: return
    val configuration = activity.resources.configuration
    if (configuration.smallestScreenWidthDp >= TABLET_SMALLEST_WIDTH_DP) return
    turned = configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    if (turned) awaitShape(landscape = true)
  }

  /** The same back, while the player still covers the page. */
  suspend fun turnBack() {
    // newer android needs no full screen for the cut, so the bars come back during the turn.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) showBars()
    previousOrientation?.let { activity?.requestedOrientation = it }
    awaitShape(landscape = false)
  }

  /**
   * Shows the bars again and waits until they are in. The page under the
   * player makes room for them, and must be done before it shows.
   */
  suspend fun uncover() {
    showBars()
    if (barsShownAt > 0) delay(barsShownAt + BARS_MILLIS - SystemClock.uptimeMillis())
  }

  /** Puts everything back at once, however the player left. */
  fun restore() {
    previousOrientation?.let { activity?.requestedOrientation = it }
    showBars()
    window?.let { window -> window.attributes = window.attributes.apply { rotationAnimation = previousRotationAnimation } }
  }

  private fun showBars() {
    if (!barsHidden) return
    barsHidden = false
    @Suppress("DEPRECATION")
    if (!wasFullscreen) window?.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
    controller?.show(WindowInsetsCompat.Type.systemBars())
    barsShownAt = SystemClock.uptimeMillis()
  }

  private suspend fun awaitShape(landscape: Boolean) {
    // a shared or mirrored screen can stay as it is, so the wait has an end.
    withTimeoutOrNull(TURN_LIMIT_MILLIS) { snapshotFlow { size }.first { (it.width > it.height) == landscape } }
    // one frame in the new shape reaches the screen before anything moves.
    withFrameNanos { }
    withFrameNanos { }
  }

  private companion object {
    const val TABLET_SMALLEST_WIDTH_DP = 600
    const val TURN_LIMIT_MILLIS = 700L
    // the system slides its bars in over about 275 ms, and the page's insets follow.
    const val BARS_MILLIS = 300L
  }
}
