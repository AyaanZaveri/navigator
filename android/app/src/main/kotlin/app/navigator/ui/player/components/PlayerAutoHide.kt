package app.navigator.ui.player.components

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import app.navigator.core.player.PlayerTimelineMath
import kotlinx.coroutines.delay

/**
 * When the chrome hides by itself: after 5 seconds of uninterrupted
 * playback, and never while loading, paused, buffering, ended, scrubbing,
 * holding 2x or browsing a drawer or menu (mobile DESIGN.md, Video player).
 *
 * With TalkBack on, the chrome never hides by itself (WCAG 2.2.1), the
 * Swift app's VoiceOver rule.
 */
object PlayerChromeAutoHide {
  val delayMillis: Long = PlayerTimelineMath.autoHideDelay.inWholeMilliseconds

  /** How long to wait before hiding, or null when the chrome should stay. */
  fun hideDelay(visible: Boolean, input: PlayerTimelineMath.AutoHideInput, touchExploration: Boolean): Long? {
    if (!visible || touchExploration) return null
    return if (PlayerTimelineMath.shouldAutoHide(input)) delayMillis else null
  }
}

/**
 * Hides the chrome after [PlayerChromeAutoHide.delayMillis] of
 * uninterrupted playback. [inputToken] changes on every touch the model
 * records (`bumpAutoHide`), which restarts the wait.
 *
 *     PlayerAutoHideEffect(visible, input, inputToken = model.inputCount, onHide = model::hideChrome)
 */
@Composable
fun PlayerAutoHideEffect(
  visible: Boolean,
  input: PlayerTimelineMath.AutoHideInput,
  inputToken: Any?,
  onHide: () -> Unit,
) {
  val touchExploration = rememberTouchExplorationEnabled()
  val hide by rememberUpdatedState(onHide)
  val wait = PlayerChromeAutoHide.hideDelay(visible, input, touchExploration)
  LaunchedEffect(wait, inputToken) {
    if (wait == null) return@LaunchedEffect
    delay(wait)
    hide()
  }
}

/** True while TalkBack (or another touch exploration service) runs. Follows changes live. */
@Composable
fun rememberTouchExplorationEnabled(): Boolean {
  if (LocalInspectionMode.current) return false
  val context = LocalContext.current
  val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager }
  var enabled by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
  DisposableEffect(manager) {
    val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
    manager?.addTouchExplorationStateChangeListener(listener)
    onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
  }
  return enabled
}
