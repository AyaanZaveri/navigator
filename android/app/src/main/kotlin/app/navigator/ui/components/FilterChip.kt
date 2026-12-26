package app.navigator.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.math.min

/**
 * A toggle chip (`stream-filter-chip.tsx`): a 48dp capsule whose check
 * slot opens to 22dp as it turns on (when [checks] is on), so the row
 * reflows like the web filter. Selected chips invert to the action fill.
 * The streams filters and the library filters share it.
 *
 * A [compact] one is for the row under a tab's title ([filterChipRow]),
 * where the page is the content: 36dp, inside a 48dp touch target.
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
  compact: Boolean = false,
  checks: Boolean = true,
  /** What the label is about, such as a flag, in the place of the check. */
  mark: (@Composable (ink: Color) -> Unit)? = null,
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
  // the touch target around what is drawn, which is less tall in a compact chip.
  Box(
    Modifier
      .defaultMinSize(minWidth = ControlMetrics.minHeight, minHeight = ControlMetrics.minHeight)
      .cardButton(onClick = onToggle, haptic = HapticFeedback.selection)
      .semantics { this.selected = selected }
      .then(modifier),
    contentAlignment = Alignment.Center,
  ) {
    Row(
      Modifier
        .background(fill, CircleShape)
        .glassRim(CircleShape)
        // a round mark is as far from the end as from the top.
        .filterChipRoom(compact, pull = if (mark != null) Spacing.xs else 0.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.Center,
    ) {
      if (mark != null) {
        // quiet, since many share one: the names and the flags are what people look for.
        val markInk by animateColorAsState(
          if (selected) palette.action.label else palette.glassMutedForeground,
          if (reduceMotion) snap() else tween(250, easing = Motion.standardCurve),
          label = "chip mark",
        )
        mark(markInk)
        Spacer(Modifier.width(6.dp))
      } else {
        FilterChipCheck(open = checks && selected, ink)
      }
      content(ink)
    }
  }
}

@Composable
private fun FilterChipCheck(open: Boolean, ink: Color) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val slot by animateDpAsState(if (open) 22.dp else 0.dp, if (reduceMotion) snap() else Motion.easeOut(240), label = "chip slot")
  val check by animateFloatAsState(if (open) 1f else 0f, if (reduceMotion) snap() else Motion.easeOut(180), label = "chip check")
  val shift = with(LocalDensity.current) { 4.dp.toPx() }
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
}

/** The room around a chip's label. */
private fun Modifier.filterChipRoom(compact: Boolean, pull: Dp = 0.dp): Modifier {
  val side = if (compact) 14.dp else Spacing.l
  return defaultMinSize(minWidth = ControlMetrics.minHeight, minHeight = if (compact) ControlMetrics.filterHeight else ControlMetrics.minHeight)
    .padding(start = side - pull, end = side, top = Spacing.s, bottom = Spacing.s)
}

/** Holds the place of a compact chip that is on its way. */
@Composable
internal fun FilterChipPlaceholder(title: String) {
  Box(Modifier.defaultMinSize(minHeight = ControlMetrics.minHeight).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
    Text(
      title,
      Modifier.background(NavigatorTheme.palette.skeleton, CircleShape).filterChipRoom(compact = true).alpha(0f),
      style = TypeRole.control.face(NavigatorFace.semibold).style,
      maxLines = 1,
      softWrap = false,
    )
  }
}

/** How tall a compact chip is drawn. It grows with the text. */
@Composable
internal fun filterChipHeight(): Dp {
  val line = with(LocalDensity.current) { TypeRole.control.style.lineHeight.toDp() }
  return maxOf(ControlMetrics.filterHeight, line + Spacing.s * 2)
}

/**
 * The row of compact chips under a tab's title. It takes the room of what it
 * draws, and the touch targets reach past that.
 */
@Composable
internal fun Modifier.filterChipRow(): Modifier {
  val drawn = filterChipHeight()
  return layout { measurable, constraints ->
    val row = measurable.measure(constraints)
    val height = min(row.height, drawn.roundToPx())
    layout(row.width, height) { row.placeRelative(0, (height - row.height) / 2) }
  }
}
