package app.navigator.ui.ask

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.ask.AskContext
import app.navigator.core.HapticFeedback
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.NavigatorMark
import app.navigator.ui.components.blurAvailable
import app.navigator.ui.components.controlFill
import app.navigator.ui.components.controlMaterial
import app.navigator.ui.components.focusRing
import app.navigator.ui.components.indicationFrom
import app.navigator.ui.navigation.AppRouter
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme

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

/**
 * Ask Navigator's page control, at the trailing end of a pushed page's
 * toolbar across from Back. iOS keeps the tab bar and its Ask button over
 * pushed pages; Android pushed pages cover the tab bar, so the title page
 * offers Ask here, where "play this" means the page under it. It takes
 * Back's 40dp circle, glass and tint, so the two read as a pair.
 */
@Composable
fun AskPageControl(collapsed: Boolean, blur: BlurTarget?, modifier: Modifier = Modifier) {
  val ask = LocalAskNavigator.current ?: return
  if (!showsAskLauncher()) return
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val label = stringResource(R.string.ask_navigator)
  val fill by animateColorAsState(controlFill(collapsed, glass = blur != null && blurAvailable), Motion.select(), label = "ask fill")
  val tint by animateColorAsState(if (collapsed) palette.foreground else Color.White, Motion.select(), label = "ask tint")
  Box(
    modifier
      .size(ControlMetrics.minHeight)
      .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
        // the swell and tick match the beam lighting up as the panel opens.
        haptics.play(HapticFeedback.summon)
        ask.open()
      }
      .semantics { contentDescription = label }
      .testTag("title-ask-navigator"),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(ControlMetrics.compactHeight)
        // keyboard focus draws the ring on the visible circle, before the glass clips it
        .focusRing(interaction, CircleShape)
        .controlMaterial(CircleShape, blur, fill, palette.background)
        .indicationFrom(interaction, tint),
      contentAlignment = Alignment.Center,
    ) {
      // the mark is wider than the chevron's glyph box, so 20dp matches its optical weight
      NavigatorMark(size = 20.dp, color = tint)
    }
  }
}
