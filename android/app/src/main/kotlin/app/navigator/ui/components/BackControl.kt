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
import androidx.compose.runtime.key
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
 * Over artwork ([collapsed] false) the circle is a translucent dark tint
 * with a white chevron. Once the header collapses, the circle turns to the
 * theme's muted fill and the chevron to the foreground color. With a [blur]
 * target on Android 12 and later, the circle is frosted: the page under it
 * blurs beneath a lighter tint. With liquid glass on, it is [controlGlass]:
 * liquid glass over a recorded page ([LocalControlGlass]), else its fill
 * with the glass rim.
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
  blur: BlurTarget? = null,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val fill by animateColorAsState(controlFill(collapsed, glass = blur != null && blurAvailable), Motion.select(), label = "back fill")
  val tint by animateColorAsState(if (collapsed) palette.foreground else Color.White, Motion.select(), label = "back tint")
  // over artwork the glass takes the full dark veil, so the white chevron keeps its contrast on bright art.
  val veil by animateColorAsState(if (collapsed) controlFill(collapsed = true, glass = true) else FixedPalette.detailControlTint, Motion.select(), label = "back veil")
  // a new control when liquid glass turns on or off: haze swapped into a live chain hangs.
  key(rememberUsesLiquidGlass()) {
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
        .controlGlass(CircleShape, blur, fill, veil = veil)
        .indicationFrom(interaction, tint),
      contentAlignment = Alignment.Center,
    ) {
      LucideIcon(Lucide.chevronLeft, size = 21.dp, tint = tint)
    }
  }
  }
}

/**
 * The fill of a page control (Back, the stream controls). Glass fills are
 * lighter, since the blur under them already softens the artwork; they stay
 * dark enough for the white glyph over bright art.
 */
@Composable
internal fun controlFill(collapsed: Boolean, glass: Boolean): Color {
  val palette = NavigatorTheme.palette
  return if (collapsed) {
    val solid = if (palette.isDark) FixedPalette.detailControlCollapsedDark else palette.muted
    if (glass) solid.copy(alpha = 0.72f) else solid
  } else {
    if (glass) FixedPalette.detailControlTint.copy(alpha = 0.5f) else FixedPalette.detailControlTint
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
