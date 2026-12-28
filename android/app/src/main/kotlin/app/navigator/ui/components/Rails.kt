package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing

/** A rail's cache window: one screen of cards ahead and half a screen behind. */
internal val RailCacheWindow = LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 0.5f)

/**
 * A horizontally scrolling row of cards that starts at the gutter, ported
 * from `HorizontalRail` in `Rails.swift`. With [snaps] (the default) a fling
 * keeps all its momentum, then the rail settles with the nearest card at
 * the gutter, as in Apple's apps.
 *
 * [key] must be stable and unique per item (and saveable in a Bundle, so a
 * string or number), so scrolling and updates keep each card's state.
 * Cards may scale past the rail's top and bottom; LazyRow clips only
 * along the scroll axis.
 *
 *     HorizontalRail(items = related, key = { it.id }, metrics = metrics) { item ->
 *       MediaCard(item = item, width = metrics.posterWidth)
 *     }
 */
@Composable
fun <T> HorizontalRail(
  items: List<T>,
  key: (T) -> Any,
  metrics: LayoutMetrics,
  modifier: Modifier = Modifier,
  gutter: Dp? = null,
  snaps: Boolean = true,
  state: LazyListState = rememberLazyListState(),
  contentType: (T) -> Any? = { null },
  card: @Composable LazyItemScope.(T) -> Unit,
) {
  val edge = gutter ?: metrics.gutter
  // snapping to the start lands the card on the content padding, which is the gutter.
  val fling = if (snaps) rememberCardSnapFling(state) else ScrollableDefaults.flingBehavior()
  LazyRow(
    modifier = modifier,
    state = state,
    // a screen of cards ahead composes, and starts its artwork, in idle frames before a swipe shows it.
    cacheWindow = RailCacheWindow,
    contentPadding = PaddingValues(horizontal = edge),
    horizontalArrangement = Arrangement.spacedBy(metrics.railSpacing),
    verticalAlignment = Alignment.Top,
    flingBehavior = fling,
  ) {
    items(items, key = key, contentType = contentType) { item -> card(item) }
  }
}

/**
 * A titled rail (`mobile/components/media/media-section.tsx`), ported from
 * `MediaSection` in `Rails.swift`: the section header at the gutter, 12dp
 * above its cards. Tagged `rail-<id>` for UI tests; TalkBack moves through
 * the header and its cards as one group.
 */
@Composable
fun <T> MediaSection(
  title: String,
  id: String,
  metrics: LayoutMetrics,
  items: List<T>,
  key: (T) -> Any,
  modifier: Modifier = Modifier,
  gutter: Dp? = null,
  snaps: Boolean = true,
  state: LazyListState = rememberLazyListState(),
  contentType: (T) -> Any? = { null },
  card: @Composable LazyItemScope.(T) -> Unit,
) {
  Column(
    modifier
      .testTag("rail-$id")
      .semantics { isTraversalGroup = true },
    verticalArrangement = Arrangement.spacedBy(Spacing.m),
  ) {
    SectionHeader(title = title, metrics = metrics, modifier = Modifier.padding(horizontal = gutter ?: metrics.gutter))
    HorizontalRail(
      items = items,
      key = key,
      metrics = metrics,
      gutter = gutter,
      snaps = snaps,
      state = state,
      contentType = contentType,
      card = card,
    )
  }
}

@Preview(widthDp = 390)
@Composable
private fun MediaSectionPreview() {
  NavigatorTheme(darkTheme = true) {
    val metrics = LayoutMetrics(DpSize(390.dp, 844.dp))
    MediaSection(
      title = "Popular movies",
      id = "popular",
      metrics = metrics,
      items = (1..6).map { "card-$it" },
      key = { it },
      modifier = Modifier
        .background(NavigatorTheme.palette.background)
        .padding(vertical = Spacing.l),
    ) {
      androidx.compose.foundation.layout.Box(
        Modifier
          .width(metrics.posterWidth)
          .height(metrics.posterWidth * 1.5f)
          .background(NavigatorTheme.palette.muted, RoundedCornerShape(Radius.large)),
      )
    }
  }
}
