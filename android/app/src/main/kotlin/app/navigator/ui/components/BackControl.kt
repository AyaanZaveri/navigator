package app.navigator.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.FixedPalette
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing

/**
 * The Back control of title and stream pages (mobile `BackControl`): a left
 * chevron on a 40dp circle inside a 48dp touch target, with a bounded
 * ripple and a selection haptic.
 *
 * Over artwork ([collapsed] false) the circle is a static translucent tint
 * with a white chevron, so it never samples or blurs the scroll surface.
 * Once the header collapses to a solid fill, the circle turns to the theme's
 * muted fill and the chevron to the foreground color.
 *
 *     BackControl(onBack = { router.pop() }, collapsed = headerProgress > 0.5f)
 */
@Composable
fun BackControl(
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
  collapsed: Boolean = false,
  contentDescription: String = stringResource(R.string.back_control),
  testTag: String = "back",
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val collapsedFill = if (palette.isDark) FixedPalette.detailControlCollapsedDark else palette.muted
  val fill by animateColorAsState(if (collapsed) collapsedFill else FixedPalette.detailControlTint, Motion.select(), label = "back fill")
  val tint by animateColorAsState(if (collapsed) palette.foreground else Color.White, Motion.select(), label = "back tint")
  Box(
    modifier
      .size(ControlMetrics.minHeight)
      .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
        haptics.play(HapticFeedback.selection)
        onBack()
      }
      .semantics { this.contentDescription = contentDescription }
      .testTag(testTag),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(ControlMetrics.compactHeight)
        .clip(CircleShape)
        .background(fill, CircleShape)
        .indicationFrom(interaction, tint),
      contentAlignment = Alignment.Center,
    ) {
      LucideIcon(Lucide.chevronLeft, size = 21.dp, tint = tint)
    }
  }
}

@Preview
@Composable
private fun BackControlPreview() {
  NavigatorTheme(darkTheme = false) {
    Row(Modifier.background(Color(0xFF6B7A8F)).padding(Spacing.l)) {
      BackControl(onBack = {})
      BackControl(onBack = {}, collapsed = true)
    }
  }
}
