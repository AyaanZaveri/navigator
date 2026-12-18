package app.navigator.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.navigator.core.HapticFeedback
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.math.roundToInt

/** One choice in a [SegmentedControl]. [spoken] is what TalkBack reads for the segment. */
internal data class Segment<T>(val id: T, val label: String, val spoken: String, val tag: String)

/** The track is the touch target: 48dp. */
internal object SegmentedControlMetrics {
  val height = ControlMetrics.minHeight

  /** Room between the track and the indicator. */
  val inset = 4.dp
}

/**
 * The sliding choice control: Search's result type filter and the library
 * chips, the Android form of the Swift segmented picker (mobile
 * DESIGN.md: "retain the sliding three-segment filter on Android").
 *
 * - One indicator glides to the selected segment on `Motion.segment()`
 *   (240ms, critically damped), the spring the tab bar shares. Under reduce
 *   motion it moves without the glide.
 * - No ripple: the indicator is the selection feedback. A pressed segment
 *   dims to 70%, as a pressed tab does. Choosing a new segment ticks.
 * - TalkBack reads each segment as a tab with its [Segment.spoken] text.
 * - Segments share the width. With [minSegment] set, a segment never gets
 *   narrower than it, and the track scrolls sideways when they do not fit.
 */
@Composable
internal fun <T> SegmentedControl(
  segments: List<Segment<T>>,
  selected: T,
  onSelect: (T) -> Unit,
  accessibilityLabel: String,
  modifier: Modifier = Modifier,
  tag: String? = null,
  minSegment: Dp = 0.dp,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val reduceMotion = NavigatorTheme.reduceMotion
  val index = segments.indexOfFirst { it.id == selected }.coerceAtLeast(0)
  // placed at the selection without motion when the control first appears.
  val position = remember { Animatable(index.toFloat()) }
  LaunchedEffect(index, reduceMotion) {
    if (reduceMotion) position.snapTo(index.toFloat()) else position.animateTo(index.toFloat(), Motion.segment())
  }

  BoxWithConstraints(
    modifier
      .height(SegmentedControlMetrics.height)
      .background(palette.muted, CircleShape)
      .padding(SegmentedControlMetrics.inset)
      .semantics { contentDescription = accessibilityLabel }
      .then(if (tag != null) Modifier.testTag(tag) else Modifier),
  ) {
    val segment = maxOf(maxWidth / segments.size.coerceAtLeast(1), minSegment)
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize().horizontalScroll(scroll)) {
      // its own layer apart from the labels, so a quick second tap retargets the spring without relayout.
      Box(
        Modifier
          .offset {
            val x = with(density) { (segment * position.value).toPx() }.roundToInt()
            IntOffset(if (rtl) -x else x, 0)
          }
          .width(segment)
          .fillMaxHeight()
          .then(
            // light mode lifts a white segment off the gray track, as the ios control does.
            if (palette.isDark) {
              Modifier.background(palette.tabBarIndicator, CircleShape)
            } else {
              Modifier
                .background(palette.background, CircleShape)
                .border(0.5.dp, palette.border, CircleShape)
            },
          ),
      )
      Row(Modifier.fillMaxHeight().selectableGroup()) {
        segments.forEach { item ->
          SegmentView(
            segment = item,
            selected = item.id == selected,
            modifier = Modifier.width(segment),
            onClick = {
              if (item.id != selected) {
                haptics.play(HapticFeedback.selection)
                onSelect(item.id)
              }
            },
          )
        }
      }
    }
  }
}

@Composable
private fun <T> SegmentView(segment: Segment<T>, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val palette = NavigatorTheme.palette
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  Box(
    modifier
      .fillMaxHeight()
      .alpha(if (pressed && !selected) Motion.pressedOpacity else 1f)
      .focusRing(interaction, CircleShape)
      .selectable(selected = selected, interactionSource = interaction, indication = null, role = Role.Tab, onClick = onClick)
      .semantics { contentDescription = segment.spoken }
      .testTag(segment.tag),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      segment.label,
      modifier = Modifier
        .padding(horizontal = Spacing.s)
        .clearAndSetSemantics { },
      style = TypeRole.control.style,
      color = if (selected) palette.foreground else palette.mutedForeground,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}
