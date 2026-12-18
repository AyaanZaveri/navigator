package app.navigator.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing

/**
 * A toggle chip (`stream-filter-chip.tsx`): a 48dp capsule whose check
 * slot opens to 22dp as it turns on (when [checks] is on), so the row
 * reflows like the web filter. Selected chips invert to the action fill.
 * The streams filters and the library filters share it.
 *
 * Each part keeps the mobile timing: the slot opens over 240ms on the
 * filter ease-out curve, the check fades and moves 4dp over 180ms and the
 * fill cross-fades in 250ms. Reduce motion snaps all three. Chips keep
 * their own selection feedback and the card press scale, with no ripple.
 * [content] draws the label in the ink color it is given.
 *
 *     FilterChip(selected = on, onToggle = ::toggle) { ink -> Text("Drama", color = ink) }
 */
@Composable
internal fun FilterChip(
  selected: Boolean,
  onToggle: () -> Unit,
  modifier: Modifier = Modifier,
  checks: Boolean = true,
  content: @Composable (ink: Color) -> Unit,
) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val fill by animateColorAsState(
    if (selected) palette.action.fill else palette.muted,
    if (reduceMotion) snap() else tween(250, easing = Motion.standardCurve),
    label = "chip fill",
  )
  val ink by animateColorAsState(
    if (selected) palette.action.label else palette.foreground,
    if (reduceMotion) snap() else tween(250, easing = Motion.standardCurve),
    label = "chip ink",
  )
  val open = checks && selected
  val slot by animateDpAsState(if (open) 22.dp else 0.dp, if (reduceMotion) snap() else Motion.easeOut(240), label = "chip slot")
  val check by animateFloatAsState(if (open) 1f else 0f, if (reduceMotion) snap() else Motion.easeOut(180), label = "chip check")
  val shift = with(LocalDensity.current) { 4.dp.toPx() }
  Row(
    Modifier
      .defaultMinSize(minWidth = ControlMetrics.minHeight, minHeight = ControlMetrics.minHeight)
      .cardButton(onClick = onToggle, haptic = HapticFeedback.selection)
      .background(fill, CircleShape)
      .glassRim(CircleShape)
      .padding(horizontal = Spacing.l, vertical = Spacing.s)
      .semantics { this.selected = selected }
      .then(modifier),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
  ) {
    Box(
      Modifier
        .width(slot)
        .clipToBounds(),
      contentAlignment = Alignment.CenterStart,
    ) {
      LucideIcon(
        Lucide.check,
        size = 16.dp,
        strokeWidth = 2.5f,
        tint = ink,
        modifier = Modifier.graphicsLayer {
          alpha = check
          translationX = if (reduceMotion) 0f else -shift * (1f - check)
        },
      )
    }
    content(ink)
  }
}
