package app.navigator.ui.library

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.LibraryView
import app.navigator.ui.components.Segment
import app.navigator.ui.components.SegmentedControl

/**
 * The libraries as Search's sliding choice control ([SegmentedControl]):
 * one indicator glides to the chosen library. Segments are at least 96dp,
 * so with many libraries the track scrolls sideways. One library needs no
 * control.
 */
@Composable
internal fun LibraryChips(
  views: List<LibraryView>,
  selectedID: String?,
  onSelect: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  SegmentedControl(
    segments = views.map { Segment(id = it.id, label = it.name, spoken = it.name, tag = "library-view-${it.id}") },
    selected = selectedID.orEmpty(),
    onSelect = onSelect,
    accessibilityLabel = stringResource(R.string.library_chips_label),
    modifier = modifier.fillMaxWidth(),
    tag = "library-views",
    minSegment = 96.dp,
  )
}
