package app.navigator.ui.search

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.HapticFeedback
import app.navigator.core.SearchFilter
import app.navigator.core.SearchResults
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.focusRing
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.math.roundToInt

internal object SearchFilterMetrics {
  /** The track is the touch target: 48dp. */
  val height = ControlMetrics.minHeight

  /** Room between the track and the indicator. */
  val inset = 4.dp
}

/**
 * The result type filter: All, Movies and TV shows on one capsule track,
 * the Android form of the Swift segmented picker (mobile DESIGN.md: "retain
 * the sliding three-segment filter on Android").
 *
 * - One indicator glides to the selected segment on `Motion.segment()`
 *   (240ms, critically damped), the spring the tab bar shares. Under reduce
 *   motion it moves without the glide.
 * - No ripple: the indicator is the selection feedback. A pressed segment
 *   dims to 70%, as a pressed tab does. Choosing a new type ticks.
 * - TalkBack reads each segment as a tab with its count ("Movies, 12 titles").
 */
@Composable
internal fun SearchFilterControl(
  labels: List<FilterLabel>,
  selected: SearchFilter,
  onSelect: (SearchFilter) -> Unit,
  modifier: Modifier = Modifier,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val reduceMotion = NavigatorTheme.reduceMotion
  val index = labels.indexOfFirst { it.filter == selected }.coerceAtLeast(0)
  // placed at the selection without motion when the filter first appears.
  val position = remember { Animatable(index.toFloat()) }
  LaunchedEffect(index, reduceMotion) {
    if (reduceMotion) position.snapTo(index.toFloat()) else position.animateTo(index.toFloat(), Motion.segment())
  }
  val accessibilityLabel = stringResource(R.string.search_filters_label)

  BoxWithConstraints(
    modifier
      .height(SearchFilterMetrics.height)
      .background(palette.muted, CircleShape)
      .padding(SearchFilterMetrics.inset)
      .semantics { contentDescription = accessibilityLabel }
      .testTag("search-filters"),
  ) {
    val segment = maxWidth / labels.size.coerceAtLeast(1)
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
    Row(Modifier.fillMaxSize().selectableGroup()) {
      labels.forEach { label ->
        FilterSegment(
          label = label,
          selected = label.filter == selected,
          modifier = Modifier.weight(1f),
          onClick = {
            if (label.filter != selected) {
              haptics.play(HapticFeedback.selection)
              onSelect(label.filter)
            }
          },
        )
      }
    }
  }
}

@Composable
private fun FilterSegment(label: FilterLabel, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val palette = NavigatorTheme.palette
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val text = stringResource(label.label)
  val spoken = pluralStringResource(R.plurals.search_filter_spoken, label.count, text, label.count)
  Box(
    modifier
      .fillMaxHeight()
      .alpha(if (pressed && !selected) Motion.pressedOpacity else 1f)
      .focusRing(interaction, CircleShape)
      .selectable(selected = selected, interactionSource = interaction, indication = null, role = Role.Tab, onClick = onClick)
      .semantics { contentDescription = spoken }
      .testTag("search-filter-${label.filter.rawValue}"),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text,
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

@Preview
@Composable
private fun SearchFilterControlPreview() {
  val results = SearchResults(
    term = "dune",
    movies = listOf(CatalogEntry(CatalogTitle(id = "tt1160419", kind = CatalogKind.movie, name = "Dune"))),
    series = listOf(CatalogEntry(CatalogTitle(id = "tt10466872", kind = CatalogKind.series, name = "Dune: Prophecy"))),
  )
  NavigatorTheme(darkTheme = false) {
    var selected by remember { mutableStateOf(SearchFilter.all) }
    Column(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
      verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
      SearchFilterControl(FilterLabel.all(results), selected, { selected = it }, Modifier.width(358.dp))
      NavigatorTheme(darkTheme = true) {
        Box(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.s)) {
          SearchFilterControl(FilterLabel.all(results), SearchFilter.series, {}, Modifier.width(342.dp))
        }
      }
    }
  }
}
