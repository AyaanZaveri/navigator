package app.navigator.ui.library

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import app.navigator.R
import app.navigator.core.LibraryView
import app.navigator.ui.components.FilterChip
import app.navigator.ui.components.filterChipRow
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlinx.coroutines.flow.first

/**
 * The libraries as the shared [FilterChip] in a row that scrolls sideways, as on iOS and as in the
 * Filters sheet: the chosen library shows the check and the inverse fill. Names are shown in full,
 * so a long one makes a wider chip. The row is inset by [gutter] and its content scrolls edge to
 * edge. The chosen chip is centered on first show and on every change, stopping at the row's ends.
 * One library needs no row, so the caller leaves it out. A tap plays the selection haptic.
 *
 * The caller lets this row span the whole width, gutters included.
 */
@Composable
internal fun LibraryChips(
  views: List<LibraryView>,
  selectedID: String?,
  gutter: Dp,
  onSelect: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val state = rememberLazyListState()
  val reduceMotion = NavigatorTheme.reduceMotion
  val label = stringResource(R.string.library_chips_label)
  var shown by remember { mutableStateOf(false) }
  LaunchedEffect(selectedID, views) {
    val index = views.indexOfFirst { it.id == selectedID }
    if (index < 0) return@LaunchedEffect
    // the first frame has no items yet to measure.
    snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
    // the restored library appears centered with no motion; a change glides there.
    state.centerItem(index, animate = shown && !reduceMotion)
    shown = true
  }
  LazyRow(
    state = state,
    modifier = modifier.filterChipRow().semantics { contentDescription = label }.selectableGroup().testTag("library-views"),
    contentPadding = PaddingValues(horizontal = gutter),
    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
  ) {
    itemsIndexed(views, key = { _, view -> view.id }) { _, view ->
      FilterChip(
        selected = view.id == selectedID,
        onToggle = { onSelect(view.id) },
        compact = true,
        modifier = Modifier.testTag("library-view-${view.id}"),
      ) { ink ->
        Text(view.name, style = TypeRole.control.face(NavigatorFace.semibold).style, color = ink, maxLines = 1, softWrap = false)
      }
    }
  }
}

/** Scrolls so item [index] sits in the middle of the row. The list stops at its ends, so edge chips stay put. */
internal suspend fun LazyListState.centerItem(index: Int, animate: Boolean) {
  // an item that is not laid out yet is brought into view first, then centered by its real size.
  if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem(index)
  val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
  val middle = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2f
  val distance = item.offset + item.size / 2f - middle
  if (animate) animateScrollBy(distance, Motion.easeOut(250)) else scrollBy(distance)
}
