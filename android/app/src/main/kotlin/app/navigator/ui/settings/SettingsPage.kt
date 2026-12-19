package app.navigator.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.TitleLayout
import app.navigator.ui.components.BackControl
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.GroupedList
import app.navigator.ui.components.HeaderEdge
import app.navigator.ui.components.HeaderSurface
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics

/**
 * A page pushed from Settings: the Back control and an inline title (the
 * Swift pages use `.inline` navigation titles), an optional [actions] slot
 * at the trailing edge (Save), then a grouped list that clears the system
 * navigation bar. The bar stays pinned and the list scrolls under it, where
 * it blurs behind a hard edge, as the ios bar's scroll edge effect does.
 */
@Composable
internal fun SettingsPage(
  title: String,
  modifier: Modifier = Modifier,
  actions: @Composable RowScope.() -> Unit = {},
  content: LazyListScope.() -> Unit,
) {
  val router = LocalAppRouter.current
  val metrics = rememberLayoutMetrics()
  val density = LocalDensity.current
  val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  val blur = rememberBlurTarget()
  val listState = rememberLazyListState()
  var barHeight by remember { mutableStateOf(SettingsBarMetrics.initialHeight(statusBarTop, metrics)) }
  val scrolled = remember(listState) {
    { if (listState.firstVisibleItemIndex > 0) 1f else (listState.firstVisibleItemScrollOffset / with(density) { Spacing.l.toPx() }).coerceIn(0f, 1f) }
  }
  Box(
    modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.groupedBackground),
  ) {
    GroupedList(
      modifier = Modifier.blurTarget(blur),
      state = listState,
      contentPadding = PaddingValues(top = barHeight, bottom = metrics.endClearance(bottomInset)),
      content = content,
    )
    SettingsBar(
      title = title,
      progress = scrolled,
      gutter = SettingsBarMetrics.gutter(metrics),
      topGap = SettingsBarMetrics.topGap(metrics),
      barHeight = barHeight,
      onBarHeight = { barHeight = it },
      onBack = { router.pop() },
      blur = blur,
      actions = actions,
    )
  }
}

/**
 * Where the Settings bar puts Back: the title page's place, so the control
 * does not move between pages. Its circle sits on the page gutter, and the
 * row starts 6dp under the status bar (8dp on tablets).
 */
internal object SettingsBarMetrics {
  fun gutter(metrics: LayoutMetrics): Dp = TitleLayout.gutter(width = metrics.width.value.toDouble()).dp

  fun topGap(metrics: LayoutMetrics): Dp = if (metrics.isTablet) 8.dp else 6.dp

  /** The row's height before the first layout: the status bar, the gap, the 48dp control and 4dp below. */
  fun initialHeight(statusBarTop: Dp, metrics: LayoutMetrics): Dp = statusBarTop + topGap(metrics) + ControlMetrics.minHeight + Spacing.xs
}

/**
 * The pinned bar over a Settings list: Back, the title and [actions], over
 * the hard scroll edge ([HeaderSurface]) that fades in once [progress] (0
 * to 1, about 16dp of scroll) is full, so content never slides under Back
 * unblurred.
 *
 * - Without [largeTitle] the title sits after Back at all times, as on
 *   pushed pages.
 * - With it the page has its own large title in the list, as Settings
 *   does. The bar shows the title at its middle as the edge comes in: the
 *   edge covers most of the large title from that moment, so waiting for
 *   the large title to pass fully under left the bar empty for a moment.
 *
 * [barHeight] is the row's height from the last layout, reported through
 * [onBarHeight], so the list can start under it.
 */
@Composable
internal fun SettingsBar(
  title: String,
  progress: () -> Float,
  gutter: Dp,
  topGap: Dp,
  barHeight: Dp,
  onBarHeight: (Dp) -> Unit,
  onBack: () -> Unit,
  blur: BlurTarget,
  modifier: Modifier = Modifier,
  largeTitle: Boolean = false,
  actions: @Composable RowScope.() -> Unit = {},
) {
  val inline = !largeTitle
  val density = LocalDensity.current
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val titleShown by remember(largeTitle) { derivedStateOf { !largeTitle || progress() >= 0.999f } }
  // the same 200ms ease out as the hard edge, so the title and the blur arrive together.
  val shown by animateFloatAsState(if (titleShown) 1f else 0f, Motion.easeOut(200), label = "settings bar title")
  val lift = with(density) { 4.dp.toPx() }
  Box(
    modifier
      .fillMaxWidth()
      // the bar draws over the list, so talkback is told to read it first.
      .semantics {
        isTraversalGroup = true
        traversalIndex = -1f
      },
  ) {
    HeaderSurface(
      modifier = Modifier.fillMaxWidth().height(barHeight + Spacing.l),
      progress = progress,
      color = palette.groupedBackground,
      fade = Spacing.l,
      target = blur,
      edge = HeaderEdge.hard,
    )
    Row(
      Modifier
        .onSizeChanged { size ->
          val height = with(density) { size.height.toDp() }
          if (height > 0.dp && height != barHeight) onBarHeight(height)
        }
        .fillMaxWidth()
        .statusBarsPadding()
        .heightIn(min = ControlMetrics.minHeight)
        .padding(start = gutter - Spacing.xs, end = gutter - Spacing.xs, top = topGap, bottom = Spacing.xs),
      horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      BackControl(onBack = onBack, collapsed = true, blur = blur)
      if (inline) {
        Text(
          title,
          modifier = Modifier
            .weight(1f)
            .semantics { heading() },
          style = TypeRole.navigationTitle.style,
          color = palette.foreground,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      } else {
        Spacer(Modifier.weight(1f))
      }
      actions()
    }
    if (!inline) {
      Text(
        title,
        modifier = Modifier
          .align(Alignment.TopCenter)
          .statusBarsPadding()
          // clear of Back on both sides, so a long title stays centered.
          .padding(start = gutter + ControlMetrics.minHeight, end = gutter + ControlMetrics.minHeight, top = topGap)
          .heightIn(min = ControlMetrics.minHeight)
          .wrapContentHeight(Alignment.CenterVertically)
          .graphicsLayer {
            alpha = shown
            translationY = if (reduceMotion) 0f else lift * (1f - shown)
          }
          .then(if (titleShown) Modifier else Modifier.clearAndSetSemantics {}),
        style = TypeRole.navigationTitle.style,
        color = palette.foreground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}
