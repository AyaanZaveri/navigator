package app.navigator.ui.live

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticDetent
import app.navigator.core.HapticFeedback
import app.navigator.core.HapticThrottle
import app.navigator.core.LiveChannel
import app.navigator.core.LiveGuideBlock
import app.navigator.core.LiveGuideStore
import app.navigator.core.LiveGuideTimeline
import app.navigator.core.LiveProgram
import app.navigator.core.Lucide
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.CardMenuDefaults
import app.navigator.ui.components.CardMenuGeometry
import app.navigator.ui.components.CardMenuLift
import app.navigator.ui.components.HeaderEdge
import app.navigator.ui.components.HeaderSurface
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.cardButton
import app.navigator.ui.components.cardMenuButton
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.navigation.AppTab
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Palette
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Every size in the guide, from the window width and the text size. */
@Immutable
data class LiveGuideLayout(
  val gutter: Dp,
  /** The channel column. */
  val tileWidth: Dp,
  val rowHeight: Dp,
  /** The times over the rows. */
  val headerHeight: Dp,
  val perMinute: Dp,
  /** The room for a channel's name beside its logo. */
  val nameRoom: Dp,
) {
  val pitch: Dp get() = rowHeight + gap

  /** The times row with the room under it. */
  val timesHeight: Dp get() = headerHeight + gap

  fun x(seconds: Double): Dp = perMinute * (seconds / 60).toFloat()

  companion object {
    /** Between rows and between programs. A logo has none before its programs, so a channel and what is on it read as one strip. */
    val gap: Dp = Spacing.xs

    /** How far the programs reach under the logo, so they show behind its round corners. */
    val tuck: Dp = 20.dp

    /** The mark of the time now, in the header. Its round corners take about 2dp off the width. */
    val nowMark: DpSize = DpSize(12.dp, 7.dp)

    fun of(metrics: LayoutMetrics, gutter: Dp, textLines: Dp): LiveGuideLayout {
      // two lines of text with 12 above and below, and never under 60.
      val rowHeight = max(60f, (textLines + Spacing.xxl).value.roundToInt().toFloat())
      // the player's 3:2 tile, since most logos are wide. at the largest text sizes the programs need the width more.
      val tileWidth = min((rowHeight * 1.5f).roundToInt().toFloat(), if (metrics.isRoomy) 132f else 104f).dp
      return LiveGuideLayout(
        gutter = gutter,
        tileWidth = tileWidth,
        rowHeight = rowHeight.dp,
        // one line, with room under it for the mark of the time now.
        headerHeight = max(32f, (textLines / 2 + Spacing.m).value.roundToInt().toFloat()).dp,
        // about an hour across a phone, and three or more across a tablet.
        perMinute = if (metrics.isRoomy) 6.dp else 5.dp,
        nameRoom = maxOf(0.dp, metrics.width - gutter - tileWidth - Spacing.m * 2),
      )
    }
  }
}

/** The number of half hours in the guide. */
private val slotCount = (LiveGuideTimeline.length / LiveGuideTimeline.slot).toInt()

// made once, since a fling composes thousands of rows. the name has the weight of a label and stays quieter
// than what is on, and the time beside it has its size.
private val nameStyle by lazy { TypeRole.cardSubtitle.face(NavigatorFace.semibold).style }
private val clockStyle by lazy { TypeRole.cardSubtitle.style.copy(fontFeatureSettings = "tnum") }
private val onTitleStyle by lazy { TypeRole.cardTitle.style }
private val laterTitleStyle by lazy { TypeRole.cardTitle.face(NavigatorFace.regular).style }

/** The ink of a channel's name, and of the time beside it on what is on now. */
private val Palette.guideInk: Color get() = foreground.copy(alpha = 0.72f)

private fun secondsBetween(from: Instant, to: Instant): Double = Duration.between(from, to).toMillis() / 1000.0

private fun Instant.plusSeconds(seconds: Double): Instant = plusMillis((seconds * 1000).toLong())

/**
 * How far the guide is scrolled sideways, in pixels. Every row and the time
 * header read it while they draw, so a drag moves them without composing or
 * measuring anything.
 */
@Stable
class LiveGuideScroll {
  var x by mutableFloatStateOf(0f)
    private set

  /** The farthest it goes, once the guide knows its width. */
  var max by mutableFloatStateOf(0f)
    internal set

  /** Gets each new offset, and whether a swipe caused it: a finger or its fling, not [toStart]. */
  internal var onMove: ((x: Float, swiped: Boolean) -> Unit)? = null

  // a count, since a second tap on Now starts before the first one has ended.
  private var jumps = 0

  val state = ScrollableState { delta ->
    val next = (x + delta).coerceIn(0f, max)
    val used = next - x
    x = next
    onMove?.invoke(next, jumps == 0)
    used
  }

  /** Puts the guide at [to] with no motion and no tick. */
  internal suspend fun jump(to: Float) {
    jumps++
    try {
      state.scrollBy(to - x)
    } finally {
      jumps--
    }
  }

  suspend fun toStart(animate: Boolean) {
    jumps++
    try {
      if (animate) state.animateScrollBy(-x, Motion.easeOut(350)) else state.scrollBy(-x)
    } finally {
      jumps--
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
private val GuideCacheWindow = LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 0.25f)

// parity: browse.live-tv
/**
 * The guide: channels down the side, programs across. Port of
 * `LiveGuide.swift`. The rows are one lazy list, and each draws its programs
 * at the shared sideways offset ([LiveGuideScroll]), so the channel column
 * stays put while the programs of every row move together.
 *
 * The times stay at [topPadding], under the page's title and groups. The rows
 * scroll behind the same frosted header as Library and Search.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LiveGuide(
  store: LiveGuideStore,
  layout: LiveGuideLayout,
  actions: LiveChannelActions,
  topPadding: Dp,
  bottomPadding: Dp,
  /** Another group is on its way, so these rows step back until it is here. */
  isLeaving: Boolean,
  onRefresh: suspend () -> Unit,
  onShowInfo: (LiveProgramInfo) -> Unit,
  /** Opens what a search found for later. */
  onShowLater: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val container = LocalAppContainer.current
  val router = LocalAppRouter.current
  val density = LocalDensity.current
  val scope = rememberCoroutineScope()
  val reduceMotion = NavigatorTheme.reduceMotion
  val time = rememberLiveTime()
  val source by container.appSettings.channelLogoSource.collectAsStateWithLifecycle()
  val total by store.total.collectAsStateWithLifecycle()
  val phase by store.phase.collectAsStateWithLifecycle()
  // the guide draws its own loading rows, so the times are there at once and the channels land in place.
  val loading = phase == LiveGuideStore.Phase.loading && (total ?: 0) == 0
  val loadingLabel = stringResource(R.string.live_loading)
  val revision by store.revision.collectAsStateWithLifecycle()
  val hasLater by store.hasLater.collectAsStateWithLifecycle()
  val listState = rememberLazyListState()
  val scroll = remember { LiveGuideScroll() }
  var now by remember { mutableStateOf(Instant.now()) }
  var start by remember { mutableStateOf(LiveGuideTimeline.start(now)) }
  var stripWidth by remember { mutableFloatStateOf(0f) }
  val slotPx = with(density) { layout.x(LiveGuideTimeline.slot).toPx() }
  // the visible half hours and one on each side.
  val slots by remember(slotPx) {
    derivedStateOf {
      val count = ceil(stripWidth / slotPx).toInt() + 1
      val first = (scroll.x / slotPx).toInt()
      max(0, first - 1) until max(1, min(slotCount, first + count + 1))
    }
  }
  val rows by remember(listState) {
    derivedStateOf {
      // the button after the last channel is not a row.
      val visible = listState.layoutInfo.visibleItemsInfo.filter { it.contentType == CHANNEL_ROW }
      if (visible.isEmpty()) 0 until 16 else visible.first().index until visible.last().index + 1
    }
  }

  // a search that fits only tonight's program opens the guide there. "Now" is the way back.
  var opened by remember(store) { mutableStateOf(false) }
  LaunchedEffect(store, total) {
    val time = store.opensAt ?: return@LaunchedEffect
    if (opened || time <= start) return@LaunchedEffect
    // the guide learns how far it goes when it is first measured.
    snapshotFlow { scroll.max }.first { it > 0f }
    scroll.jump(with(density) { layout.x(secondsBetween(start, time)).toPx() })
    opened = true
  }

  LaunchedEffect(store, start, total, isLeaving) {
    val count = total ?: return@LaunchedEffect
    // rows on their way out need no more.
    if (isLeaving) return@LaunchedEffect
    // the store loads the guide's whole length, so a sideways scroll asks for nothing.
    snapshotFlow { rows }.collect { rows ->
      if (count == 0) return@collect
      // a few rows past each edge, which the list composes before they show.
      store.show(rows = max(0, rows.first - SPARE_ROWS) until min(count, rows.last + 1 + SPARE_ROWS), from = start)
    }
  }
  LaunchedEffect(store, source) {
    // makes the logos of the rows a scroll reaches next: five screens the way it moves, and one the other way.
    // in steps, since a list of the next rows is not worth making for each one. the first channels after a
    // jump arrive when no row has moved, so their arrival counts too.
    var last = 0
    var arrived = false
    combine(snapshotFlow { rows }, store.revision) { rows, _ -> (rows.first / LOGO_STEP) to (store.channel(at = rows.last) != null) }
      .distinctUntilChanged()
      .collect { (step, here) ->
        val up = step < last
        last = step
        val below = rows.last + 1 until rows.last + 1 + if (up) LOGOS_BEHIND else LOGOS_AHEAD
        val above = (max(0, rows.first - if (up) LOGOS_AHEAD else LOGOS_BEHIND) until rows.first).reversed()
        // channels that just arrived need the rows on screen first, so they do not wait out the pause a passing row takes.
        val near = (if (here && !arrived) rows.toList() else emptyList()) + if (up) above + below else below + above
        arrived = here
        LiveLogoTiles.shared?.prepare(near.mapNotNull { store.channel(at = it) }, source, container.appModel.service.value)
      }
  }

  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val watching by router.playback.live.collectAsStateWithLifecycle()
  val tab by router.tab.collectAsStateWithLifecycle()
  // a channel that opens and the other tabs, which keep this one, need the network more.
  val mayStock = !isLeaving && watching == null && tab == AppTab.liveTV
  LaunchedEffect(store, source, mayStock, lifecycle) {
    if (!mayStock) return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      // Later pages must not restart the wait once the next screenfuls are here.
      combine(snapshotFlow { rows }, store.revision) { rows, _ ->
        val count = store.total.value ?: 0
        if (count == 0) null else (rows.first / LOGO_STEP) to (store.channel(at = min(count, rows.last + 1 + LOGO_STOCK) - 1) != null)
      }
        .distinctUntilChanged()
        .collectLatest { window ->
          if (window == null) return@collectLatest
          delay(REST_MILLIS)
          val count = store.total.value ?: return@collectLatest
          val rest = (rows.last + 1 until count).asSequence() + (rows.first - 1 downTo 0).asSequence()
          LiveLogoTiles.shared?.stock(rest.take(LOGO_STOCK).mapNotNull { store.channel(at = it) }.toList(), source, container.appModel.service.value)
        }
    }
  }
  LaunchedEffect(lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        now = Instant.now()
        val next = LiveGuideTimeline.start(now)
        // the guide moves on by a half hour only at rest at its start: a
        // viewer reading tonight's programs must not have them slide away.
        if (next != start && (scroll.x < 1f || secondsBetween(start, now) > LiveGuideTimeline.chunk)) start = next
        delay(60_000 - System.currentTimeMillis() % 60_000)
      }
    }
  }
  LaunchedEffect(router) {
    router.reselections.collect { tab ->
      if (tab != AppTab.liveTV) return@collect
      launch { scroll.toStart(animate = !reduceMotion) }
      if (reduceMotion) listState.scrollToItem(0) else listState.animateScrollToItem(0)
    }
  }

  val haptics = LocalHaptics.current
  DisposableEffect(scroll, slotPx, haptics) {
    // a tick for each half hour that passes the logos, and on through a fling until it stops, as a picker wheel does.
    val detent = HapticDetent()
    val throttle = HapticThrottle()
    scroll.onMove = { x, swiped ->
      // the detent sees every move, so the first swipe after Now does not tick for the way back.
      val passed = detent.passed((x / slotPx).toDouble())
      if (passed && swiped && throttle.allows(TimeSource.Monotonic.markNow())) haptics.play(HapticFeedback.guideTime)
    }
    onDispose { scroll.onMove = null }
  }

  val headerBlur = rememberBlurTarget()
  // Show the glass as soon as the first row crosses the gap under the times.
  val under = remember(listState, density) {
    {
      if (listState.firstVisibleItemIndex > 0) {
        1f
      } else {
        (listState.firstVisibleItemScrollOffset / with(density) { LiveGuideLayout.gap.toPx() }).coerceIn(0f, 1f)
      }
    }
  }
  val presence by animateFloatAsState(if (isLeaving) 0.4f else 1f, if (reduceMotion) snap() else Motion.easeOut(300), label = "leaving rows")
  val head = topPadding + layout.timesHeight
  val direction = LocalLayoutDirection.current
  Box(
    modifier
      .fillMaxSize()
      .scrollable(
        state = scroll.state,
        orientation = Orientation.Horizontal,
        enabled = !loading,
        reverseDirection = ScrollableDefaults.reverseDirection(direction, Orientation.Horizontal, reverseScrolling = false),
      )
      .semantics {
        horizontalScrollAxisRange = ScrollAxisRange(value = { scroll.x }, maxValue = { scroll.max })
        scrollBy { x, _ ->
          scope.launch { scroll.state.scrollBy(x) }
          true
        }
      },
  ) {
    var refreshing by remember { mutableStateOf(false) }
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(
      isRefreshing = refreshing,
      onRefresh = {
        scope.launch {
          refreshing = true
          try {
            onRefresh()
          } finally {
            refreshing = false
          }
        }
      },
      state = pull,
      // the header lies over the top of the list, so the spinner starts under it.
      indicator = {
        PullToRefreshDefaults.Indicator(pull, refreshing, Modifier.align(Alignment.TopCenter).padding(top = head))
      },
      modifier = Modifier.fillMaxSize(),
    ) {
      LazyColumn(
        state = listState,
        cacheWindow = GuideCacheWindow,
        modifier = Modifier
          .fillMaxSize()
          .blurTarget(headerBlur)
          .graphicsLayer { alpha = presence }
          .onSizeChanged {
            stripWidth = it.width - with(density) { (layout.gutter + layout.tileWidth).toPx() }
            scroll.max = max(0f, with(density) { (layout.x(LiveGuideTimeline.length) + layout.gutter).toPx() } - stripWidth)
          }
          .then(
            if (loading) {
              Modifier.clearAndSetSemantics {
                contentDescription = loadingLabel
                testTag = "live-loading"
              }
            } else {
              Modifier.testTag("live-guide")
            },
          ),
        contentPadding = PaddingValues(top = head, bottom = bottomPadding),
        userScrollEnabled = !loading,
      ) {
        items(if (loading) LOADING_ROWS else total ?: 0, contentType = { CHANNEL_ROW }) { index ->
          LiveGuideRow(store, index, revision, slots, start, now, layout, scroll, time, actions, onShowInfo)
        }
        if (hasLater && !loading) {
          item(contentType = "later") {
            PillButton(
              onClick = onShowLater,
              kind = PillKind.secondary,
              modifier = Modifier.padding(start = layout.gutter, top = Spacing.l - LiveGuideLayout.gap).testTag("live-show-later"),
            ) { Text(stringResource(R.string.live_search_later), maxLines = 1) }
          }
        }
      }
    }
    // The time strip already includes its bottom gap. Keep the first visible row clear.
    HeaderSurface(
      modifier = Modifier.fillMaxWidth().height(head),
      progress = under,
      fade = LiveGuideLayout.gap,
      target = headerBlur,
      edge = HeaderEdge.pinned,
    )
    LiveGuideHeader(
      layout,
      start,
      now,
      scroll,
      time,
      Modifier
        .padding(top = topPadding)
        // the header draws over the rows, so talkback is told to read it first.
        .semantics {
          isTraversalGroup = true
          traversalIndex = -1f
        },
    ) { scope.launch { scroll.toStart(animate = !reduceMotion) } }
  }
}

private const val SPARE_ROWS = 3
private const val CHANNEL_ROW = "channel"

// more than the tallest tablet shows.
private const val LOADING_ROWS = 30
private const val LOGO_STEP = 6
private const val LOGOS_AHEAD = 60
private const val LOGOS_BEHIND = 12

/** How many rows get their logos while the guide rests, and how long it rests before that. */
private const val LOGO_STOCK = 800
private const val REST_MILLIS = 1_500L

/** The half hours over the programs, and the day at the leading edge. Away from now, the day becomes the way back. */
@Composable
private fun LiveGuideHeader(
  layout: LiveGuideLayout,
  start: Instant,
  now: Instant,
  scroll: LiveGuideScroll,
  time: LiveTime,
  modifier: Modifier,
  onReturnToNow: () -> Unit,
) {
  val palette = NavigatorTheme.palette
  val slotPx = with(LocalDensity.current) { layout.x(LiveGuideTimeline.slot).toPx() }
  val away by remember(slotPx) { derivedStateOf { scroll.x > slotPx } }
  val first by remember(slotPx) { derivedStateOf { (scroll.x / slotPx).toInt().coerceIn(0, slotCount - 1) } }
  val role = TypeRole.fact.face(NavigatorFace.semibold).style
  val nowX = layout.x(secondsBetween(start, now))
  val mark = palette.primary
  Box(modifier.fillMaxWidth().height(layout.timesHeight)) {
    Row(
      Modifier.fillMaxWidth().height(layout.headerHeight).drawWithContent {
        drawContent()
        drawNowMark((layout.gutter + layout.tileWidth).toPx(), nowX.toPx() - scroll.x, mark)
      }.padding(start = layout.gutter),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (away) {
        val label = stringResource(R.string.live_back_to_now)
        Row(
          Modifier
            .width(layout.tileWidth)
            // the row is about 32dp tall; the platform grows the touch area to 48dp around it.
            .height(layout.headerHeight)
            .cardButton(onClick = onReturnToNow, haptic = HapticFeedback.selection)
            .semantics { contentDescription = label }
            .testTag("live-guide-now"),
          horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          LucideIcon(Lucide.chevronLeft, size = 14.dp, strokeWidth = 2.5f, tint = palette.primary)
          Text(
            stringResource(R.string.live_now),
            Modifier.clearAndSetSemantics { },
            style = role,
            color = palette.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      } else {
        Text(
          stringResource(R.string.live_today),
          Modifier.width(layout.tileWidth).semantics { heading() },
          style = role,
          color = palette.foreground,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Box(Modifier.weight(1f).height(layout.headerHeight).clipToBounds(), contentAlignment = Alignment.CenterStart) {
        // enough labels for the widest tablet.
        val shown = first until min(slotCount, first + 12)
        TimeStrip(
          scroll,
          offsets = shown.map { layout.x(it * LiveGuideTimeline.slot) },
          Modifier.height(layout.headerHeight),
        ) {
          for (index in shown) {
            key(index) {
              val at = start.plusSeconds(index * LiveGuideTimeline.slot)
              // the first label of a new day names it, so 12:30 AM is not read as today's.
              val label = if (time.isSameDay(at, now)) time.clock(at) else "${time.day(at)} ${time.clock(at)}"
              val offset = layout.x(index * LiveGuideTimeline.slot)
              Box(
                Modifier
                  .height(layout.headerHeight)
                  // gone before the day beside it cuts it in half.
                  .graphicsLayer {
                    alpha = (1f + min(0f, offset.toPx() - scroll.x) / 24.dp.toPx()).coerceIn(0f, 1f)
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                  },
                contentAlignment = Alignment.CenterStart,
              ) {
                Text(
                  label,
                  style = TypeRole.fact.style.copy(fontFeatureSettings = "tnum"),
                  color = palette.mutedForeground,
                  maxLines = 1,
                  softWrap = false,
                )
              }
            }
          }
        }
      }
    }
  }
}

/**
 * A triangle that points down on the header's edge, where the aired part of
 * every row ends. The rows have no line of their own, since it would run
 * behind the names. [edge] is the end of the logos and [x] the time now after it.
 */
private fun DrawScope.drawNowMark(edge: Float, x: Float, color: Color) {
  val mark = LiveGuideLayout.nowMark.toSize()
  val half = mark.width / 2
  // half its width before the first time, so the mark is whole on the hour.
  if (x < -half * 2) return
  val center = if (layoutDirection == LayoutDirection.Rtl) size.width - edge - x else edge + x
  // a stroke with round joins makes the corners soft.
  val soft = 1.25.dp.toPx()
  val path = Path().apply {
    moveTo(center - half + soft * 2, size.height - mark.height + soft)
    lineTo(center + half - soft * 2, size.height - mark.height + soft)
    lineTo(center, size.height - soft * 1.5f)
    close()
  }
  val clip = if (layoutDirection == LayoutDirection.Rtl) 0f to size.width - edge + half else edge - half to size.width
  clipRect(left = clip.first, right = clip.second) {
    drawPath(path, color)
    drawPath(path, color, style = Stroke(soft * 2, join = StrokeJoin.Round))
  }
}

/**
 * Puts each child at its place on the time axis, and moves them all by the
 * guide's sideways offset in one layer, so a drag draws and does no layout.
 * The parent clips it.
 */
@Composable
private fun TimeStrip(
  scroll: LiveGuideScroll,
  offsets: List<Dp>,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit,
) {
  val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
  Layout(
    content,
    modifier.fillMaxWidth().graphicsLayer { translationX = if (mirrored) scroll.x else -scroll.x },
  ) { measurables, constraints ->
    val loose = Constraints(maxHeight = constraints.maxHeight)
    val children = measurables.map { it.measure(loose) }
    layout(constraints.maxWidth, constraints.maxHeight) {
      children.forEachIndexed { index, child -> child.placeRelative(offsets[index].roundToPx(), 0) }
    }
  }
}

/** A cell as its row draws it. Equal cells skip composition when the store changes elsewhere. */
@Immutable
private data class GuideCell(
  val block: LiveGuideBlock,
  val x: Dp,
  /** The program's time. */
  val width: Dp,
  /** The part under the logo before it, for the first program. */
  val lead: Dp,
  val airing: Boolean,
) {
  val full: Dp get() = lead + width

  /** Its place in the strip of programs, which begins under the logo. */
  val left: Dp get() = x - lead + LiveGuideLayout.tuck

  /** It has all of the channel's color. Without a program nothing says that the channel is on. */
  val lit: Boolean get() = airing && block.program != null
}

@Stable
private data class GuideChannel(val channel: LiveChannel, val display: LiveChannelLogoState)

/** The part of the day a row waits for. A row shows the one it had until what arrives has faded in over it. */
@Immutable
private class Wait(
  val block: LiveGuideBlock,
  /** It had its channel, so it has the channel's color. */
  val tinted: Boolean,
) {
  // the block's id names the channel, which arrives without moving the wait.
  override fun equals(other: Any?): Boolean =
    other is Wait && tinted == other.tinted && block.start == other.block.start && block.end == other.block.end

  override fun hashCode(): Int = block.end.hashCode()
}

private fun guideCell(block: LiveGuideBlock, start: Instant, now: Instant, layout: LiveGuideLayout) = GuideCell(
  block = block,
  x = layout.x(secondsBetween(start, block.start)),
  width = maxOf(2.dp, layout.x(secondsBetween(block.start, block.end)) - LiveGuideLayout.gap),
  lead = if (block.start <= start) LiveGuideLayout.tuck else 0.dp,
  airing = block.start <= now && now < block.end,
)

private suspend fun Animatable<Float, *>.reveal(reduceMotion: Boolean) {
  if (reduceMotion) snapTo(1f) else animateTo(1f, Motion.revealTile())
}

// parity: browse.live-tv
/**
 * One channel: its logo at the leading edge, its programs beside it, and its
 * name over them. What arrives while the row is on screen fades in over what
 * stood for it. A row that a scroll brings with its data shows at once, since
 * the list forgets all of this when it gives a row to another place.
 */
@Composable
private fun LiveGuideRow(
  store: LiveGuideStore,
  index: Int,
  revision: Int,
  slots: IntRange,
  start: Instant,
  now: Instant,
  layout: LiveGuideLayout,
  scroll: LiveGuideScroll,
  time: LiveTime,
  actions: LiveChannelActions,
  onShowInfo: (LiveProgramInfo) -> Unit,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val channel = remember(store, index, revision) { store.channel(at = index) }
  val shown = if (channel != null) GuideChannel(channel, rememberLiveChannelLogo(channel)) else null
  // the channel's tile and name.
  val arrival = remember { Animatable(if (channel == null) 0f else 1f) }
  val arriving by remember { derivedStateOf { arrival.value < 1f } }
  // effects only for a change, so the rows a fling passes start none.
  if (channel != null && arriving) LaunchedEffect(Unit) { arrival.reveal(reduceMotion) }
  if (channel == null && !arriving) LaunchedEffect(Unit) { arrival.snapTo(0f) }

  // a row without its channel waits for the whole day.
  val blocks = remember(store, channel, revision, start) {
    val end = start.plusSeconds(LiveGuideTimeline.length)
    if (channel == null) {
      LiveGuideTimeline.blocks(channelID = "", programs = emptyList(), loaded = emptySet(), from = start, to = end)
    } else {
      store.blocks(channel, from = start, to = end)
    }
  }
  val waits = remember(blocks, channel == null) {
    blocks.firstOrNull { it.content == LiveGuideBlock.Content.Loading }?.let { Wait(it, tinted = channel != null) }
  }
  // the wait on screen. a new start of the guide moves every cell, which is not a new arrival.
  var held by remember(start) { mutableStateOf(waits) }
  val fade = remember(start) { Animatable(0f) }
  if (held != waits) {
    LaunchedEffect(start, waits) {
      if (held != null) fade.reveal(reduceMotion)
      held = waits
      fade.snapTo(0f)
    }
  }
  val leaving = held?.takeIf { it != waits }
  val cells = remember(blocks, slots, start, now, layout) {
    val from = start.plusSeconds(slots.first * LiveGuideTimeline.slot)
    val to = start.plusSeconds((slots.last + 1) * LiveGuideTimeline.slot)
    blocks.filter { it.end > from && it.start < to }.map { guideCell(it, start, now, layout) }
  }
  val old = leaving?.let { guideCell(it.block, start, now, layout) }
  // where the name ends. the times keep clear of it, and read it while they draw.
  val nameWidth = remember { mutableFloatStateOf(0f) }
  // The name stays pinned. Only the part over the pressed program moves with that program.
  var press by remember(index, channel?.id, cells) { mutableStateOf<GuidePress?>(null) }

  // what stands where the old wait was fades in as that fades out.
  val arrives = { cell: GuideCell ->
    leaving != null && cell.block.start >= leaving.block.start && cell.block.start < leaving.block.end
  }

  Box(Modifier.fillMaxWidth().height(layout.pitch).padding(start = layout.gutter)) {
    // the logo lies over the programs, which slide under it.
    Box(Modifier.fillMaxWidth().padding(start = layout.tileWidth - LiveGuideLayout.tuck).height(layout.pitch).clipToBounds()) {
      TimeStrip(
        scroll,
        // the name begins beside the logo, and the gaps draw at their own places.
        offsets = (listOfNotNull(old) + cells).map { it.left } + listOf(LiveGuideLayout.tuck + Spacing.m, 0.dp),
        Modifier.height(layout.pitch),
      ) {
        if (old != null) {
          key("leaving") {
            WaitingCell(old, shown.takeIf { leaving.tinted }, index, now, layout) { 1f - fade.value }
          }
        }
        // by place in the row, so the next channel to take the row reuses the cells.
        cells.forEachIndexed { place, cell ->
          key(place) {
            val alpha: (() -> Float)? = if (arrives(cell)) ({ fade.value }) else null
            // a row that waits for its schedule already names its channel, on the same cell, so the program lands in place.
            if (shown == null || (cell.block.content == LiveGuideBlock.Content.Loading && !cell.airing)) {
              WaitingCell(cell, shown, index, now, layout, alpha)
            } else {
              ProgramCell(cell, shown, store, index, now, layout, scroll, time, actions, onShowInfo, { nameWidth.floatValue }, alpha) {
                press = GuidePress(cell, it)
              }
            }
          }
        }
        key("name") {
          ChannelName(channel?.let { store.title(it) }, index, layout, scroll, arrival, arriving, { press }) { nameWidth.floatValue = it }
        }
        key("gaps") { ProgramGaps(cells, layout) { if (arrives(it)) fade.value else 1f } }
      }
    }
    if (shown == null || arriving) LoadingTile(layout)
    if (shown != null) {
      Box(Modifier.graphicsLayer { this.alpha = arrival.value }) { ChannelTile(shown, store, index, layout, actions) }
    }
  }
}

private class GuidePress(val cell: GuideCell, val scale: State<Float>)

/** The pressed cell in the pinned name's coordinates. Keep the full width for the scale pivot. */
internal fun guidePressBounds(cellStart: Float, cellWidth: Float, nameStart: Float, name: Size, rtl: Boolean): Rect? {
  val start = cellStart - nameStart
  if (start >= name.width || start + cellWidth <= 0f) return null
  val left = if (rtl) name.width - start - cellWidth else start
  return Rect(left, 0f, left + cellWidth, name.height)
}

/**
 * A channel's name, on the first line of its programs. It stays at the logo
 * while they load, scroll and change under it. The tile and the programs say
 * it to talkback.
 */
@Composable
private fun ChannelName(
  name: String?,
  index: Int,
  layout: LiveGuideLayout,
  scroll: LiveGuideScroll,
  arrival: Animatable<Float, *>,
  arriving: Boolean,
  press: () -> GuidePress?,
  onWidth: (Float) -> Unit,
) {
  val palette = NavigatorTheme.palette
  val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
  Column(
    Modifier
      .height(layout.rowHeight)
      .widthIn(max = layout.nameRoom)
      .graphicsLayer { translationX = if (mirrored) -scroll.x else scroll.x }
      .drawWithContent {
        val held = press()
        val factor = held?.scale?.value ?: 1f
        if (held == null || factor == 1f) {
          drawContent()
          return@drawWithContent
        }
        // Match TimeStrip's rounded placement, including the part hidden under the logo.
        val width = held.cell.full.roundToPx().toFloat()
        val start = (LiveGuideLayout.tuck + Spacing.m).roundToPx() + scroll.x
        val bounds = guidePressBounds(held.cell.left.roundToPx().toFloat(), width, start, size, mirrored)
        if (bounds == null) {
          drawContent()
          return@drawWithContent
        }
        if (bounds.left > 0f || bounds.right < size.width) {
          clipRect(left = bounds.left, right = bounds.right, clipOp = ClipOp.Difference) { this@drawWithContent.drawContent() }
        }
        scale(factor, pivot = bounds.center) {
          clipRect(left = bounds.left, right = bounds.right) { this@drawWithContent.drawContent() }
        }
      }
      .clearAndSetSemantics { },
    verticalArrangement = Arrangement.spacedBy(Spacing.xxs, Alignment.CenterVertically),
  ) {
    Box(contentAlignment = Alignment.CenterStart) {
      Text(
        name ?: " ",
        Modifier.graphicsLayer {
          alpha = arrival.value
          compositingStrategy = CompositingStrategy.ModulateAlpha
        },
        style = nameStyle,
        color = palette.guideInk,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { onWidth(if (name == null) 0f else it.size.width.toFloat()) },
      )
      if (name == null || arriving) {
        LoadingBar(
          loadingWidths[index % loadingWidths.size] * 0.6f,
          10.dp,
          Modifier.graphicsLayer { alpha = 1f - arrival.value },
        )
      }
    }
    // the line of the title, so the name is on the first of the two.
    Text(" ", style = onTitleStyle)
  }
}

/**
 * The gaps between programs, drawn once more over the channel's name. The name
 * reads as part of the programs, so a gap cuts it. The page's color costs less
 * than a clip, and the name's line is clear of the round corners.
 */
@Composable
private fun ProgramGaps(cells: List<GuideCell>, layout: LiveGuideLayout, alpha: (GuideCell) -> Float) {
  val page = NavigatorTheme.palette.background
  Spacer(
    Modifier.height(layout.rowHeight).drawBehind {
      cells.zipWithNext { cell, next ->
        val from = cell.left.roundToPx() + cell.full.roundToPx()
        val to = next.left.roundToPx()
        val x = if (layoutDirection == LayoutDirection.Rtl) -to else from
        if (to > from) drawRect(page, Offset(x.toFloat(), 0f), Size((to - from).toFloat(), size.height), alpha(cell))
      }
    },
  )
}

/** A channel at the leading edge of its row. A tap watches it. */
@Composable
private fun ChannelTile(shown: GuideChannel, store: LiveGuideStore, index: Int, layout: LiveGuideLayout, actions: LiveChannelActions) {
  val channel = shown.channel
  val name = store.title(channel)
  val spoken = listOfNotNull(
    name,
    channel.number?.let { stringResource(R.string.live_channel_number, it) },
    if (channel.hasFavorite) stringResource(R.string.live_favorite) else null,
  ).joinToString()
  Box(
    Modifier
      .size(layout.tileWidth, layout.rowHeight)
      .cardMenuButton(
        onClick = { actions.watch(channel, store.lineup(around = index)) },
        label = name,
        onClickLabel = stringResource(R.string.live_watch),
        onLongClickLabel = stringResource(R.string.live_channel_options),
        menu = { LiveChannelMenu(channel, actions, { store.lineup(around = index) }) },
      )
      .semantics { contentDescription = spoken }
      .testTag("live-channel-${channel.id}"),
  ) {
    LiveChannelLogo(channel, DpSize(layout.tileWidth, layout.rowHeight), state = shown.display)
  }
}

/** Fades a cell in or out. Its layer draws each part at [alpha], since a cell of a whole day is too wide for a buffer. */
private fun Modifier.fading(alpha: (() -> Float)?): Modifier =
  if (alpha == null) {
    this
  } else {
    graphicsLayer {
      this.alpha = alpha()
      compositingStrategy = CompositingStrategy.ModulateAlpha
    }
  }

/** A cell that only shows: one on its way, with a bar for the words of what is on. */
@Composable
private fun WaitingCell(cell: GuideCell, shown: GuideChannel?, index: Int, now: Instant, layout: LiveGuideLayout, alpha: (() -> Float)?) {
  val palette = NavigatorTheme.palette
  val aired = airedWidth(cell, layout.x(secondsBetween(cell.block.start, now)))
  Box(
    Modifier
      .size(cell.full, layout.rowHeight)
      .fading(alpha)
      .clip(RoundedCornerShape(minOf(Radius.large, cell.full / 2)))
      .programFill(palette, shown?.display, lit = false, aired)
      .clearAndSetSemantics { },
    contentAlignment = Alignment.CenterStart,
  ) {
    // what is on comes first, so only that part has a bar.
    if (cell.width > LEAST_WORDS && cell.airing) {
      val words = cell.width - Spacing.m * 2
      Box(Modifier.padding(start = cell.lead + Spacing.m).width(words)) {
        CellWords(time = null, title = null, lit = false, bar = minOf(loadingWidths[index % loadingWidths.size], words))
      }
    }
  }
}

/**
 * The two lines of a cell: the start time, on the line of the channel's name,
 * and the title under it. A space holds a line that has nothing to say.
 */
@Composable
private fun CellWords(
  time: String?,
  title: String?,
  lit: Boolean,
  bar: Dp? = null,
  timeModifier: Modifier = Modifier,
  titleModifier: Modifier = Modifier,
) {
  val palette = NavigatorTheme.palette
  Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
    Text(
      time ?: " ",
      // its own width, however short its cell is, so it can fade and not be cut.
      modifier = Modifier.wrapContentWidth(Alignment.Start, unbounded = true).then(timeModifier),
      style = clockStyle,
      color = if (lit) palette.guideInk else palette.mutedForeground,
      maxLines = 1,
      softWrap = false,
    )
    Box(titleModifier, contentAlignment = Alignment.CenterStart) {
      Text(
        title ?: " ",
        style = if (lit) onTitleStyle else laterTitleStyle,
        color = if (lit) palette.foreground else palette.mutedForeground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (bar != null) LoadingBar(bar, 12.dp)
    }
  }
}

/** One program, or the time a channel has no program for. */
@Composable
private fun ProgramCell(
  cell: GuideCell,
  shown: GuideChannel,
  store: LiveGuideStore,
  index: Int,
  now: Instant,
  layout: LiveGuideLayout,
  scroll: LiveGuideScroll,
  time: LiveTime,
  actions: LiveChannelActions,
  onShowInfo: (LiveProgramInfo) -> Unit,
  /** The width of the channel's name, which lies over the cells at the logo. */
  nameWidth: () -> Float,
  alpha: (() -> Float)?,
  onPress: (State<Float>) -> Unit,
) {
  val palette = NavigatorTheme.palette
  val block = cell.block
  val density = LocalDensity.current
  val full = cell.full
  val shape = RoundedCornerShape(minOf(Radius.large, full / 2))
  val aired = airedWidth(cell, layout.x(secondsBetween(block.start, now)))
  val channel = shown.channel
  val program = block.program
  val loading = block.content == LiveGuideBlock.Content.Loading
  // a program that the viewer looks for is as strong as what is on.
  val lit = cell.lit || (program != null && store.isMatch(program))
  val name = store.title(channel)
  val showInfo: (LiveProgram) -> Unit = { onShowInfo(LiveProgramInfo(channel, it, store.lineup(around = index))) }
  // the words wait at the logo, so the part that shows begins there.
  val from = { cell.lead + maxOf(0.dp, with(density) { scroll.x.toDp() } - cell.x) }
  val opensInfo = program != null && !cell.airing
  // a cell can be hours long. it shrinks by as much as a short one, or the part on screen would slide toward
  // a center that is far away.
  val shrink = minOf(1f, 300.dp / full)
  val onNow = stringResource(R.string.live_on_now)
  val noScheduleNamed = stringResource(R.string.live_no_schedule_named, name)
  val noSchedule = stringResource(R.string.live_no_schedule)
  val spoken = when {
    program != null -> listOfNotNull(program.name, name, onNow.takeIf { cell.airing }, "${time.day(program.start)} ${time.range(program)}").joinToString()
    loading -> name
    else -> noScheduleNamed
  }
  val title = if (loading) null else program?.name ?: noSchedule
  val clock = program?.let { time.clock(it.start) }
  val words = cell.width - Spacing.m * 2
  val current by rememberUpdatedState(cell)
  Box(
    Modifier
      .size(full, layout.rowHeight)
      .fading(alpha)
      .cardMenuButton(
        onClick = { if (program != null && opensInfo) showInfo(program) else actions.watch(channel, store.lineup(around = index)) },
        label = program?.name ?: name,
        onClickLabel = stringResource(if (opensInfo) R.string.live_program_info else R.string.live_watch),
        onLongClickLabel = stringResource(R.string.live_channel_options),
        holdScale = 1f - (1f - CardMenuDefaults.wideHoldScale) * shrink,
        pressScale = 1f - (1f - Motion.episodePressScale) * shrink,
        lift = CardMenuLift(
          width = layout.tileWidth + LIFT_WORDS,
          lead = layout.tileWidth,
          from = from,
          onPress = onPress,
          content = { open ->
            LiftedProgram(
              channel, name, shown.display, title ?: " ", clock, lit, layout,
              cellWords = words,
              open = open,
              // beside its logo on the page, the copy's logo already lies over the real one.
              logoOpen = { if (from() > 0.dp) 1f else open() },
              cellX = { with(density) { current.x.toPx() } - scroll.x },
              nameWidth = nameWidth,
              // the card is the page's own cell when it lands, and all in one color over the menu.
              modifier = Modifier.drawBehind {
                val start = layout.tileWidth - from()
                val rest = programColor(palette, shown.display, lit, aired = false)
                drawRect(rest)
                drawAired(programColor(palette, shown.display, lit, aired = true), aired, start)
                drawRect(rest, alpha = open())
              },
            )
          },
        ),
        menu = { LiveChannelMenu(channel, actions, { store.lineup(around = index) }, showInfo = program?.let { { showInfo(it) } }) },
      )
      .semantics { contentDescription = spoken }
      .testTag(program?.let { "live-program-${it.id}" } ?: "live-row-${channel.id}")
      .clip(shape)
      .programFill(palette, shown.display, lit, aired),
    contentAlignment = Alignment.CenterStart,
  ) {
    // under 10 minutes there is no room for a word; the cell still opens the program.
    if (cell.width > LEAST_WORDS) {
      val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
      Box(
        Modifier
          .padding(start = cell.lead + Spacing.m)
          .width(words)
          .clearAndSetSemantics { },
      ) {
        CellWords(
          time = clock,
          title = title,
          lit = lit,
          bar = if (loading) minOf(loadingWidths[index % loadingWidths.size], words) else null,
          // the name lies over every program that slides under it, so the time keeps clear of it, and goes
          // when there is no room left in its own cell.
          timeModifier = if (clock == null) {
            Modifier
          } else {
            Modifier.graphicsLayer {
              val x = current.x.toPx()
              val pushed = max(0f, nameWidth() + Spacing.s.toPx() + scroll.x - x)
              translationX = if (mirrored) -pushed else pushed
              this.alpha = clockAlpha(pushed, current.width.toPx(), size.width, scroll.x - x)
              compositingStrategy = CompositingStrategy.ModulateAlpha
            }
          },
          // the title waits at the logo while its program slides under it, and fades before there is too
          // little left to read.
          titleModifier = Modifier.fillMaxWidth().graphicsLayer {
            val hidden = max(0f, scroll.x - current.x.toPx())
            translationX = if (mirrored) -hidden else hidden
            val least = LEAST_WORDS.toPx()
            this.alpha = if (hidden > 0f) {
              ((current.width.toPx() - hidden - least) / (min(72.dp.toPx(), current.width.toPx()) - least)).coerceIn(0f, 1f)
            } else {
              1f
            }
            compositingStrategy = CompositingStrategy.ModulateAlpha
          },
        )
      }
      // the end of a title that waits fades out. it sits past the cell's end until then, and costs less than
      // a mask on every cell.
      if (title != null) {
        Box(
          Modifier
            .align(Alignment.CenterEnd)
            .size(FADE + Spacing.m, layout.rowHeight)
            .graphicsLayer {
              val away = max(0f, size.width - max(0f, scroll.x - current.x.toPx()))
              translationX = if (mirrored) -away else away
            }
            .drawBehind {
              // what the end of a title fades into: the color really behind it.
              val color = programColor(palette, shown.display, lit, aired = aired >= full)
              val clear = color.copy(alpha = 0f)
              val fade = FADE.toPx()
              if (layoutDirection == LayoutDirection.Rtl) {
                drawRect(Brush.horizontalGradient(listOf(color, clear), startX = size.width - fade, endX = size.width))
              } else {
                drawRect(Brush.horizontalGradient(listOf(clear, color), startX = 0f, endX = fade))
              }
            },
        )
      }
    }
  }
}

/**
 * How much of a start time shows. It goes, quickly so that it does not rest
 * half seen, when its cell has no room left for it, also counting the fade at
 * the end of the title, which comes in as the cell goes under the logo.
 * [pushed] is how far the name has pushed it, and [under] how much of the cell
 * is under the logo, both in pixels.
 */
private fun GraphicsLayerScope.clockAlpha(pushed: Float, width: Float, clock: Float, under: Float): Float {
  val m = Spacing.m.toPx()
  val end = under.coerceIn(m, FADE.toPx() + m)
  val room = width - m - pushed - clock - end
  return (1f + room / Spacing.xs.toPx()).coerceIn(0f, 1f)
}

/**
 * A program over its hold menu: the channel's logo, then the name and start
 * time over the title, with room for all of them.
 */
@Composable
private fun LiftedProgram(
  channel: LiveChannel,
  name: String,
  logo: LiveChannelLogoState,
  title: String,
  clock: String?,
  lit: Boolean,
  layout: LiveGuideLayout,
  /** The room for words in the cell. */
  cellWords: Dp,
  open: () -> Float,
  /** How far the space for the logo has opened. */
  logoOpen: () -> Float,
  /** Where the cell starts on the page, from the end of the logo, in pixels. */
  cellX: () -> Float,
  nameWidth: () -> Float,
  modifier: Modifier,
) {
  val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
  Row(modifier.fillMaxSize().clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
    LiveChannelLogo(
      channel,
      DpSize(layout.tileWidth, layout.rowHeight),
      Modifier.graphicsLayer { alpha = CardMenuGeometry.leadAlpha(logoOpen()) },
      state = logo,
      // the logo comes in whole, in the middle of the space there is.
      ink = Modifier.graphicsLayer {
        val space = logoOpen()
        val hidden = size.width * (1 - space) / 2
        translationX = if (mirrored) -hidden else hidden
        alpha = CardMenuGeometry.leadInkAlpha(space)
        scaleX = CardMenuGeometry.leadInkScale(space)
        scaleY = scaleX
      },
    )
    Box(Modifier.padding(horizontal = Spacing.m)) {
      val room = LIFT_WORDS - Spacing.m * 2
      val cellWidth = cellWords + Spacing.m * 2
      LiftedWords(
        name, title, clock, lit, open, cellX, cellWidth, nameWidth, nameRoom = null,
        Modifier.width(room).graphicsLayer { alpha = if (cellWords >= room || open() >= WORDS_OPEN) 1f else 0f },
      )
      // words the cell cuts short are cut the same way as the card lands, while it still moves, so nothing jumps after.
      if (cellWords > 0.dp && cellWords < room) {
        LiftedWords(
          name, title, clock, lit, open, cellX, cellWidth, nameWidth, nameRoom = layout.nameRoom,
          Modifier.width(cellWords).graphicsLayer { alpha = if (open() < WORDS_OPEN) 1f else 0f },
        )
      }
    }
  }
}

/**
 * The words of the lifted card. Closed, the time is where the page has it,
 * after the channel's name or at the start of its cell, so nothing jumps as
 * the card lands.
 */
@Composable
private fun LiftedWords(
  name: String,
  title: String,
  clock: String?,
  lit: Boolean,
  open: () -> Float,
  cellX: () -> Float,
  cellWidth: Dp,
  nameWidth: () -> Float,
  /** The name's room on the page. Null takes what the time leaves of the card's. */
  nameRoom: Dp?,
  modifier: Modifier,
) {
  val palette = NavigatorTheme.palette
  val ink = palette.guideInk
  Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
    Layout(
      content = {
        // where the page shows the name over this cell, it is there from the start.
        Text(
          name,
          Modifier.graphicsLayer { alpha = if (cellX() <= 0f) 1f else open() },
          style = nameStyle,
          color = ink,
          maxLines = 1,
          softWrap = false,
          overflow = TextOverflow.Ellipsis,
        )
        BasicText(
          clock ?: " ",
          style = clockStyle,
          color = { if (lit) ink else lerp(palette.mutedForeground, ink, open()) },
          maxLines = 1,
          softWrap = false,
        )
      },
    ) { (nameLine, clockLine), constraints ->
      val gap = Spacing.s.roundToPx()
      val at = clockLine.measure(Constraints())
      val room = nameRoom?.roundToPx() ?: max(0, constraints.maxWidth - at.width - gap)
      val label = nameLine.measure(Constraints(maxWidth = room))
      val mirrored = layoutDirection == LayoutDirection.Rtl
      layout(constraints.maxWidth, max(label.height, at.height)) {
        label.placeRelative(0, 0)
        at.placeRelativeWithLayer(0, 0) {
          val x = cellX()
          val closed = max(0f, nameWidth() + gap - max(0f, x))
          val shift = closed + (label.width + gap - closed) * open()
          translationX = if (mirrored) -shift else shift
          val onPage = clockAlpha(closed + max(0f, -x), cellWidth.toPx(), at.width.toFloat(), -x)
          alpha = onPage + (1f - onPage) * open().coerceIn(0f, 1f)
        }
      }
    }
    BasicText(
      title,
      style = if (lit) onTitleStyle else laterTitleStyle,
      color = ColorProducer { if (lit) palette.foreground else lerp(palette.mutedForeground, palette.foreground, open()) },
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/** How far the card opens before its words get their own room. */
private const val WORDS_OPEN = 0.4f

/** The room for words beside the logo over a hold menu, as on ios. */
private val LIFT_WORDS = 208.dp

/** The narrowest cell with words. */
private val LEAST_WORDS = 48.dp

/** The fade at the end of a title that waits at the logo. */
private val FADE = 16.dp

/** The tile a channel has before its logo. */
@Composable
private fun LoadingTile(layout: LiveGuideLayout) {
  val shape = RoundedCornerShape(Radius.large)
  Box(
    Modifier
      .size(layout.tileWidth, layout.rowHeight)
      .background(LiveChannelLogoEmpty, shape)
      .border(1.dp, liveChannelLogoEdge, shape),
  )
}

/** The lengths of the bars for words, which differ from row to row. */
private val loadingWidths = listOf(132.dp, 96.dp, 116.dp, 84.dp, 144.dp)

/** A bar where words will be. */
@Composable
private fun LoadingBar(width: Dp, height: Dp, modifier: Modifier = Modifier) {
  // the skeleton gray is the cell's own gray in dark mode, so this is a step up from it.
  val ink = NavigatorTheme.palette.foreground.copy(alpha = 0.1f)
  Box(modifier.size(width, height).background(ink, RoundedCornerShape(height / 2)))
}

/** The part of a cell before the time now, with what lies under the logo. [done] is the time it has run, as a width. */
private fun airedWidth(cell: GuideCell, done: Dp): Dp = if (done > 0.dp) cell.lead + minOf(cell.width, done) else 0.dp

/** Mixes by channel values, as `Color.mix(in: .device)` on ios. Compose's lerp mixes in Oklab. */
private fun mixed(from: Color, to: Color, by: Float): Color = Color(
  from.red + (to.red - from.red) * by,
  from.green + (to.green - from.green) * by,
  from.blue + (to.blue - from.blue) * by,
)

/**
 * The color of a cell, or of the part of it before the time now. The whole row
 * has the channel's [tint] and a richer shade of it up to now. A [lit] cell,
 * the program that is on, has all of it, and the rest about half, so now is
 * still the first thing to see. [reveal] brings the tint in with the logo.
 */
internal fun guideColor(palette: Palette, tint: LiveLogoTile.Tint?, lit: Boolean, aired: Boolean, reveal: Float = 1f): Color {
  var color = if (aired) mixed(palette.muted, palette.foreground, if (palette.isDark) 0.08f else 0.05f) else palette.muted
  if (tint != null) color = mixed(color, if (aired) tint.aired else tint.color, reveal)
  if (lit) return color
  return mixed(color, palette.background, if (tint == null) QUIET_GRAY else QUIET_GRAY + (QUIET_TINT - QUIET_GRAY) * reveal)
}

/** How much of the page's color a cell takes when it is not on. */
private const val QUIET_GRAY = 0.35f
private const val QUIET_TINT = 0.45f

/** [guideColor] with the row's logo, read while drawing. */
private fun programColor(palette: Palette, logo: LiveChannelLogoState?, lit: Boolean, aired: Boolean): Color {
  val tile = logo?.logo
  val tint = if (palette.isDark) tile?.dark else tile?.light
  return guideColor(palette, tint, lit, aired, logo?.reveal?.value ?: 1f)
}

/** The program fill, with the richer part up to the time now. Both lie under the words. */
private fun Modifier.programFill(palette: Palette, logo: LiveChannelLogoState?, lit: Boolean, aired: Dp): Modifier = drawBehind {
  drawRect(programColor(palette, logo, lit, aired = false))
  if (aired > 0.dp) drawAired(programColor(palette, logo, lit, aired = true), aired)
}

/** The part of a cell before the time now. */
private fun DrawScope.drawAired(color: Color, aired: Dp, start: Dp = 0.dp) {
  val done = (start + aired).toPx()
  if (aired > 0.dp && done > 0f) drawRect(color, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - done else 0f, 0f), Size(done, size.height))
}
