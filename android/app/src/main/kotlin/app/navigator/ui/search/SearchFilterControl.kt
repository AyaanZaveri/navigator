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
import app.navigator.ui.components.Segment
import app.navigator.ui.components.SegmentedControl
import app.navigator.ui.components.SegmentedControlMetrics
import app.navigator.ui.components.focusRing
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.math.roundToInt

internal object SearchFilterMetrics {
  /** The track is the touch target: 48dp. */
  val height = SegmentedControlMetrics.height

  /** Room between the track and the indicator. */
  val inset = SegmentedControlMetrics.inset
}

/**
 * The result type filter: All, Movies and TV shows on one capsule track,
 * the Android form of the Swift segmented picker. It is the shared
 * [SegmentedControl], which the library chips use too. TalkBack reads each
 * segment with its count ("Movies, 12 titles").
 */
@Composable
internal fun SearchFilterControl(
  labels: List<FilterLabel>,
  selected: SearchFilter,
  onSelect: (SearchFilter) -> Unit,
  modifier: Modifier = Modifier,
) {
  val segments = labels.map { label ->
    val text = stringResource(label.label)
    Segment(
      id = label.filter,
      label = text,
      spoken = pluralStringResource(R.plurals.search_filter_spoken, label.count, text, label.count),
      tag = "search-filter-${label.filter.rawValue}",
    )
  }
  SegmentedControl(
    segments = segments,
    selected = selected,
    onSelect = onSelect,
    accessibilityLabel = stringResource(R.string.search_filters_label),
    modifier = modifier,
    tag = "search-filters",
  )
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
