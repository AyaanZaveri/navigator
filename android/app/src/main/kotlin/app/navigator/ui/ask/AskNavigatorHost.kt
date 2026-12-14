package app.navigator.ui.ask

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.ask.AskContext
import app.navigator.core.HapticFeedback
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.NavigatorMark
import app.navigator.ui.components.focusRing
import app.navigator.ui.components.indicationFrom
import app.navigator.ui.components.tabBarMaterial
import app.navigator.ui.navigation.AppRouter
import app.navigator.ui.navigation.FloatingTabBarMetrics
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing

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
 * The round glass button beside the floating tab bar that opens Ask
 * Navigator, as iOS shows Ask in its own glass circle at the trailing end
 * of the tab bar. It matches the bar's height and material. A tap does not
 * change the selected tab.
 */
@Composable
fun AskLauncherButton(onClick: () -> Unit, blurTarget: BlurTarget?, modifier: Modifier = Modifier) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val label = stringResource(R.string.ask_navigator)
  Box(
    modifier
      .size(FloatingTabBarMetrics.height)
      .tabBarMaterial(CircleShape, blurTarget, tint = palette.tabBarTint, solid = palette.tabBarSolid)
      .border(0.5.dp, palette.tabBarBorder, CircleShape)
      .focusRing(interaction, CircleShape)
      // the bar's tabs press without a ripple; this is a button, so it ripples on its glass
      .indicationFrom(interaction, palette.foreground)
      .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
        haptics.play(HapticFeedback.selection)
        onClick()
      }
      .semantics { contentDescription = label }
      .testTag("ask-navigator"),
    contentAlignment = Alignment.Center,
  ) {
    // ios draws the mark as a template in the bar's label color, so it reads as a tab icon, not a logo
    NavigatorMark(size = 24.dp, color = palette.foreground)
  }
}

@Preview
@Composable
private fun AskLauncherButtonPreview() {
  NavigatorTheme(darkTheme = true) {
    Box(Modifier.background(NavigatorTheme.palette.muted).padding(Spacing.l)) {
      AskLauncherButton(onClick = {}, blurTarget = null)
    }
  }
}

@Preview
@Composable
private fun AskLauncherButtonLightPreview() {
  NavigatorTheme(darkTheme = false) {
    Box(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.l)) {
      AskLauncherButton(onClick = {}, blurTarget = null)
    }
  }
}
