package app.navigator.ui.ask

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.ask.AskContext
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.navigation.AppRouter

/**
 * Whether Ask Navigator is up, and the title it talks about, ported from
 * the `askNavigatorCover` presentation in `AskNavigatorTab.swift`. The
 * shell owns one; read it with [LocalAskNavigator].
 */
@Stable
class AskNavigatorState(val tracker: AskContextTracker = AskContextTracker()) {
  /** The context the open overlay talks about, or null while it is closed. */
  var presentedContext by mutableStateOf<AskContext?>(null)
    private set

  val isPresented: Boolean get() = presentedContext != null

  /** Opens Ask Navigator over the shell with the newest page's title. */
  fun open() {
    if (presentedContext == null) presentedContext = tracker.current
  }

  /** The overlay finished fading out. */
  internal fun closed() {
    presentedContext = null
  }
}

/** The shell's Ask Navigator, or null in previews and outside the shell. */
val LocalAskNavigator = staticCompositionLocalOf<AskNavigatorState?> { null }

/**
 * Draws the overlay while [state] is presented, as a full-window layer
 * above the tabs and pushed pages and below the player. When a request
 * plays or opens something, the overlay fades out first, then the router
 * goes there; a `Route.Player` starts playback.
 */
@Composable
fun AskNavigatorHost(state: AskNavigatorState, blurTarget: BlurTarget?, router: AppRouter) {
  val context = state.presentedContext ?: return
  AskNavigatorOverlay(context = context, blurTarget = blurTarget) { destination ->
    state.closed()
    // the player covers the shell; it opens once the overlay is gone, as swift waits for the cover to close
    destination?.let { router.open(it.route, artwork = it.artwork) }
  }
}

/**
 * Whether the shell offers Ask Navigator: the setting is on and the device
 * can run a model (Gemini Nano, or the open model it can download).
 */
@Composable
fun showsAskLauncher(): Boolean {
  val container = LocalAppContainer.current
  val enabled by container.appSettings.askNavigatorEnabled.collectAsStateWithLifecycle()
  val availability by container.askEngines.availability.collectAsStateWithLifecycle()
  return LocalAskNavigator.current != null && enabled && availability.showsLauncher
}

