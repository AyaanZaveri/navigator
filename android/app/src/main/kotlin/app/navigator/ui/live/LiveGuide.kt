package app.navigator.ui.live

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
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
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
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
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.cardButton
import app.navigator.ui.components.cardMenuButton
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Every size in the guide, from the window width and the text size. */
@Immutable
data class LiveGuideLayout(
  val gutter: Dp,
  /** The channel column. */
  val tileWidth: Dp,
  val rowHeight: Dp,
  val perMinute: Dp,
) {
  val pitch: Dp get() = rowHeight + gap

  fun x(seconds: Double): Dp = perMinute * (seconds / 60).toFloat()

  companion object {
    /** Between rows and between programs. A logo has none before its programs, so a channel and what is on it read as one strip. */
    val gap: Dp = Spacing.xs
    val headerHeight: Dp = 32.dp

    /** How far the programs reach under the logo, so they show behind its round corners. */
    val tuck: Dp = 20.dp

    /** The mark of the time now, in the header. Its round corners take about 2dp off the width. */
    val nowMark: DpSize = DpSize(12.dp, 7.dp)

    fun of(metrics: LayoutMetrics, gutter: Dp, textLines: Dp): LiveGuideLayout {
      // two lines of text with 12 above and below, and never under 60.
      val rowHeight = max(60f, (textLines + Spacing.xxl).value.roundToInt().toFloat())
      return LiveGuideLayout(
        gutter = gutter,
        // the player's 3:2 tile, since most logos are wide. at the largest text sizes the programs need the width more.
        tileWidth = min((rowHeight * 1.5f).roundToInt().toFloat(), if (metrics.isRoomy) 132f else 104f).dp,
        rowHeight = rowHeight.dp,
        // about an hour across a phone, and three or more across a tablet.
        perMinute = if (metrics.isRoomy) 6.dp else 5.dp,
      )
    }
  }
}

/** The number of half hours in the guide. */
private val slotCount = (LiveGuideTimeline.length / LiveGuideTimeline.slot).toInt()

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
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LiveGuide(
  store: LiveGuideStore,
  layout: LiveGuideLayout,
  actions: LiveChannelActions,
  bottomPadding: Dp,
  onRefresh: suspend () -> Unit,
  onShowInfo: (LiveProgramInfo) -> Unit,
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
      val visible = listState.layoutInfo.visibleItemsInfo
      if (visible.isEmpty()) 0 until 16 else visible.first().index until visible.last().index + 1
    }
  }

  LaunchedEffect(store, start, total) {
    val count = total ?: return@LaunchedEffect
    snapshotFlow { rows to slots }.collect { (rows, slots) ->
      if (count == 0) return@collect
      // a few rows past each edge, which the list composes before they show.
      store.show(
        rows = max(0, rows.first - SPARE_ROWS) until min(count, rows.last + 1 + SPARE_ROWS),
        from = start.plusSeconds(slots.first * LiveGuideTimeline.slot),
        to = start.plusSeconds((slots.last + 1) * LiveGuideTimeline.slot),
      )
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

  val direction = LocalLayoutDirection.current
  Column(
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
    LiveGuideHeader(layout, start, now, scroll, time) { scope.launch { scroll.toStart(animate = !reduceMotion) } }
    var refreshing by remember { mutableStateOf(false) }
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
      modifier = Modifier.fillMaxSize(),
    ) {
      LazyColumn(
        state = listState,
        cacheWindow = GuideCacheWindow,
        modifier = Modifier
          .fillMaxSize()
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
        contentPadding = PaddingValues(bottom = bottomPadding),
        userScrollEnabled = !loading,
      ) {
        items(if (loading) LOADING_ROWS else total ?: 0, contentType = { "channel" }) { index ->
          LiveGuideRow(store, index, revision, slots, start, now, layout, scroll, time, actions, onShowInfo)
        }
      }
    }
  }
}

private const val SPARE_ROWS = 3

// more than the tallest tablet shows.
private const val LOADING_ROWS = 30
private const val LOGO_STEP = 6
private const val LOGOS_AHEAD = 60
private const val LOGOS_BEHIND = 12

/** The half hours over the programs, and the day at the leading edge. Away from now, the day becomes the way back. */
@Composable
private fun LiveGuideHeader(
  layout: LiveGuideLayout,
  start: Instant,
  now: Instant,
  scroll: LiveGuideScroll,
  time: LiveTime,
  onReturnToNow: () -> Unit,
) {
  val palette = NavigatorTheme.palette
  val slotPx = with(LocalDensity.current) { layout.x(LiveGuideTimeline.slot).toPx() }
  val away by remember(slotPx) { derivedStateOf { scroll.x > slotPx } }
  val first by remember(slotPx) { derivedStateOf { (scroll.x / slotPx).toInt().coerceIn(0, slotCount - 1) } }
  val role = TypeRole.fact.face(NavigatorFace.semibold).style
  val nowX = layout.x(secondsBetween(start, now))
  val mark = palette.primary
  Column(Modifier.background(palette.background)) {
    Row(
      Modifier.fillMaxWidth().height(LiveGuideLayout.headerHeight).drawWithContent {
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
            // the row is 32dp tall; the platform grows the touch area to 48dp around it.
            .height(LiveGuideLayout.headerHeight)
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
      Box(Modifier.weight(1f).height(LiveGuideLayout.headerHeight).clipToBounds(), contentAlignment = Alignment.CenterStart) {
        // enough labels for the widest tablet.
        val shown = first until min(slotCount, first + 12)
        TimeStrip(
          scroll,
          offsets = shown.map { layout.x(it * LiveGuideTimeline.slot) },
          Modifier.height(LiveGuideLayout.headerHeight),
        ) {
          for (index in shown) {
            key(index) {
              val at = start.plusSeconds(index * LiveGuideTimeline.slot)
              // the first label of a new day names it, so 12:30 AM is not read as today's.
              val label = if (time.isSameDay(at, now)) time.clock(at) else "${time.day(at)} ${time.clock(at)}"
              Box(Modifier.height(LiveGuideLayout.headerHeight), contentAlignment = Alignment.CenterStart) {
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
    Box(Modifier.fillMaxWidth().height(1.dp).background(palette.border.copy(alpha = palette.border.alpha * 0.6f)))
    Box(Modifier.height(LiveGuideLayout.gap))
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
)

@Stable
private data class GuideChannel(val channel: LiveChannel, val display: LiveChannelLogoState)

// parity: browse.live-tv
/** One channel: its logo at the leading edge and its programs beside it. */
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
  val channel = remember(store, index, revision) { store.channel(at = index) }
  val shown = if (channel != null) GuideChannel(channel, rememberLiveChannelLogo(channel)) else null
  val nowX = layout.x(secondsBetween(start, now))
  Box(Modifier.fillMaxWidth().height(layout.pitch).padding(start = layout.gutter)) {
    // the logo lies over the programs, which slide under it.
    Box(Modifier.fillMaxWidth().padding(start = layout.tileWidth - LiveGuideLayout.tuck).height(layout.pitch).clipToBounds()) {
      val cells = remember(store, channel, revision, slots, start, now, layout) {
        if (channel == null) emptyList() else guideCells(store, channel, slots, start, now, layout)
      }
      val waiting = remember(channel == null, index, slots, layout) { if (channel == null) loadingCells(index, slots, layout) else emptyList() }
      TimeStrip(
        scroll,
        offsets = (if (channel == null) waiting.map { it.x - it.lead } else cells.map { it.x - it.lead }).map { it + LiveGuideLayout.tuck },
        Modifier.height(layout.pitch),
      ) {
        if (shown == null) {
          waiting.forEach { key(it.place) { LoadingProgram(it, index, nowX, layout) } }
        } else {
          // by place in the row, so the next channel to take the row reuses the cells.
          cells.forEachIndexed { place, cell ->
            key(place) { ProgramCell(cell, shown, store, index, now, layout, scroll, time, actions, onShowInfo) }
          }
        }
      }
    }
    if (shown == null) {
      LoadingTile(layout)
    } else {
      ChannelTile(shown, store, index, layout, actions)
    }
  }
}

private fun guideCells(
  store: LiveGuideStore,
  channel: LiveChannel,
  slots: IntRange,
  start: Instant,
  now: Instant,
  layout: LiveGuideLayout,
): List<GuideCell> {
  val from = start.plusSeconds(slots.first * LiveGuideTimeline.slot)
  val to = start.plusSeconds((slots.last + 1) * LiveGuideTimeline.slot)
  return store.blocks(channel, from = start, to = start.plusSeconds(LiveGuideTimeline.length))
    .filter { it.end > from && it.start < to }
    .map { block ->
      GuideCell(
        block = block,
        x = layout.x(secondsBetween(start, block.start)),
        width = maxOf(2.dp, layout.x(secondsBetween(block.start, block.end)) - LiveGuideLayout.gap),
        lead = if (block.start <= start) LiveGuideLayout.tuck else 0.dp,
        airing = block.start <= now && now < block.end,
      )
    }
}

/** A channel at the leading edge of its row. A tap watches it. */
@Composable
private fun ChannelTile(shown: GuideChannel, store: LiveGuideStore, index: Int, layout: LiveGuideLayout, actions: LiveChannelActions) {
  val channel = shown.channel
  val spoken = listOfNotNull(
    channel.name,
    channel.number?.let { stringResource(R.string.live_channel_number, it) },
    if (channel.hasFavorite) stringResource(R.string.live_favorite) else null,
  ).joinToString()
  Box(
    Modifier
      .size(layout.tileWidth, layout.rowHeight)
      .cardMenuButton(
        onClick = { actions.watch(channel, store.lineup(around = index)) },
        label = channel.name,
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
) {
  val palette = NavigatorTheme.palette
  val block = cell.block
  val density = LocalDensity.current
  val full = cell.lead + cell.width
  val shape = RoundedCornerShape(minOf(Radius.large, full / 2))
  val aired = airedWidth(layout.x(secondsBetween(block.start, now)), cell.width, cell.lead)
  val run = palette.foreground.copy(alpha = AIRED_ALPHA)
  // a row that waits for its schedule already names its channel, on the same cell, so the program lands in place.
  if (block.content == LiveGuideBlock.Content.Loading && !cell.airing) {
    Box(Modifier.size(full, layout.rowHeight).clip(shape).programFill(run, aired) { palette.muted }.clearAndSetSemantics { })
    return
  }
  val channel = shown.channel
  val program = block.program
  // Only the cell on now observes the logo, and only while drawing.
  val fill = {
    block.programColor(
      cell.airing, palette,
      tint = { if (palette.isDark) shown.display.logo?.darkTint else shown.display.logo?.lightTint },
      reveal = { shown.display.reveal.value },
    )
  }
  val showInfo: (LiveProgram) -> Unit = { onShowInfo(LiveProgramInfo(channel, it, store.lineup(around = index))) }
  // the name waits at the logo, so the part that shows begins there.
  val from = { cell.lead + maxOf(0.dp, with(density) { scroll.x.toDp() } - cell.x) }
  // color means on now. nothing says how long that lasts without a schedule, so the color ends an hour from
  // now, not at the end of the day.
  val rest = if (cell.airing && block.content == LiveGuideBlock.Content.Unknown) palette.muted else null
  // with no schedule the row still says which channel it is.
  val title = program?.name ?: if (block.start <= now) channel.name else stringResource(R.string.live_no_information)
  // what is on now names its channel, since logos are often unclear; what comes later gives its time.
  val detail = when {
    program != null -> if (cell.airing) channel.name else time.clock(program.start)
    // a space keeps the name on its line until the schedule arrives.
    block.content == LiveGuideBlock.Content.Loading -> " "
    block.start <= now -> stringResource(R.string.live_no_schedule)
    else -> channel.name
  }
  val opensInfo = program != null && !cell.airing
  // a cell can be hours long. it shrinks by as much as a short one, or the part on screen would slide toward
  // a center that is far away.
  val shrink = minOf(1f, 300.dp / full)
  val onNow = stringResource(R.string.live_on_now)
  val noSchedule = stringResource(R.string.live_no_schedule_named, channel.name)
  val spoken = when {
    program != null -> listOfNotNull(program.name, channel.name, onNow.takeIf { cell.airing }, "${time.day(program.start)} ${time.range(program)}").joinToString()
    block.content == LiveGuideBlock.Content.Loading -> channel.name
    else -> noSchedule
  }
  Box(
    Modifier
      .size(full, layout.rowHeight)
      .cardMenuButton(
        onClick = { if (program != null && opensInfo) showInfo(program) else actions.watch(channel, store.lineup(around = index)) },
        label = program?.name ?: channel.name,
        onClickLabel = stringResource(if (opensInfo) R.string.live_program_info else R.string.live_watch),
        onLongClickLabel = stringResource(R.string.live_channel_options),
        holdScale = 1f - (1f - CardMenuDefaults.wideHoldScale) * shrink,
        pressScale = 1f - (1f - Motion.episodePressScale) * shrink,
        lift = CardMenuLift(
          width = layout.tileWidth + LIFT_WORDS,
          lead = layout.tileWidth,
          from = from,
          content = { open ->
            LiftedProgram(
              channel, shown.display, title, detail, layout,
              cellWords = cell.width - minOf(Spacing.m, cell.width / 6) * 2,
              open = open,
              // beside its logo on the page, the copy's logo already lies over the real one.
              logoOpen = { if (from() > 0.dp) 1f else open() },
              titleColor = { if (cell.airing) palette.foreground else lerp(palette.mutedForeground, palette.foreground, open()) },
              // the card is the page's own cell when it lands, and all in one color over the menu.
              modifier = Modifier.drawBehind {
                val start = layout.tileWidth - from()
                drawFill(fill(), rest, aired, layout.x(FADE_SECONDS), start)
                drawAired(run, aired, start)
                drawRect(fill(), alpha = open())
              },
            )
          },
        ),
        menu = { LiveChannelMenu(channel, actions, { store.lineup(around = index) }, showInfo = program?.let { { showInfo(it) } }) },
      )
      .semantics { contentDescription = spoken }
      .testTag(program?.let { "live-program-${it.id}" } ?: "live-row-${channel.id}")
      .clip(shape)
      .programFill(run, aired, rest, layout.x(FADE_SECONDS), fill),
    contentAlignment = Alignment.CenterStart,
  ) {
    // under 10 minutes there is no room for a word; the cell still opens the program.
    if (cell.width > LEAST_WORDS) {
      val inset = minOf(Spacing.m, cell.width / 6)
      val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
      val current by rememberUpdatedState(cell)
      Column(
        Modifier
          .padding(start = cell.lead + inset)
          .width(cell.width - inset * 2)
          // the name waits at the logo while its program slides under it, and fades before there is too
          // little left to read.
          .graphicsLayer {
            val hidden = max(0f, scroll.x - current.x.toPx())
            translationX = if (mirrored) -hidden else hidden
            val least = LEAST_WORDS.toPx()
            alpha = if (hidden > 0f) ((current.width.toPx() - hidden - least) / (min(72.dp.toPx(), current.width.toPx()) - least)).coerceIn(0f, 1f) else 1f
          }
          .clearAndSetSemantics { },
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
      ) {
        Text(
          title,
          style = TypeRole.cardTitle.style,
          color = if (cell.airing) palette.foreground else palette.mutedForeground,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          detail,
          style = TypeRole.cardSubtitle.style.copy(fontFeatureSettings = "tnum"),
          color = palette.mutedForeground,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      // the end of a name that waits fades out. it sits past the cell's end until then, and costs less than
      // a mask on every cell.
      Box(
        Modifier
          .align(Alignment.CenterEnd)
          .size(FADE + Spacing.m, layout.rowHeight)
          .graphicsLayer {
            val away = max(0f, size.width - max(0f, scroll.x - current.x.toPx()))
            translationX = if (mirrored) -away else away
          }
          .drawBehind {
            val fade = FADE.toPx()
            val color = rest ?: fill()
            val clear = color.copy(alpha = 0f)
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

/** A program over its hold menu: the channel's logo, then the name with room for all of it. */
@Composable
private fun LiftedProgram(
  channel: LiveChannel,
  logo: LiveChannelLogoState,
  title: String,
  detail: String,
  layout: LiveGuideLayout,
  /** The room for words in the cell. */
  cellWords: Dp,
  open: () -> Float,
  /** How far the space for the logo has opened. */
  logoOpen: () -> Float,
  titleColor: ColorProducer,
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
      LiftedWords(title, detail, titleColor, Modifier.width(room).graphicsLayer { alpha = if (cellWords >= room || open() >= WORDS_OPEN) 1f else 0f })
      // a name the cell cuts short is cut the same way as the card lands, while it still moves, so nothing jumps after.
      if (cellWords > 0.dp && cellWords < room) {
        LiftedWords(title, detail, titleColor, Modifier.width(cellWords).graphicsLayer { alpha = if (open() < WORDS_OPEN) 1f else 0f })
      }
    }
  }
}

@Composable
private fun LiftedWords(title: String, detail: String, titleColor: ColorProducer, modifier: Modifier) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
    BasicText(title, style = TypeRole.cardTitle.style, color = titleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(
      detail,
      style = TypeRole.cardSubtitle.style.copy(fontFeatureSettings = "tnum"),
      color = NavigatorTheme.palette.mutedForeground,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/** How far the card opens before its words get their own room. */
private const val WORDS_OPEN = 0.4f

/** The room for words beside the logo over a hold menu, as on ios. */
private val LIFT_WORDS = 208.dp

/** How long the color of a channel without a schedule takes to end, from the time now. */
private const val FADE_SECONDS = 60.0 * 60

/** The narrowest cell with words. */
private val LEAST_WORDS = 48.dp

/** The fade at the end of a name that waits at the logo. */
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

/** A program that has not loaded, by its place in the row. */
@Immutable
private data class LoadingCell(val place: Int, val x: Dp, val width: Dp) {
  /** The first program reaches under the logo. */
  val lead: Dp get() = if (x == 0.dp) LiveGuideLayout.tuck else 0.dp
}

/** The lengths of the programs in half hours, for six rows that differ, as a real schedule does. Each repeats through the day. */
private val loadingLengths = listOf(listOf(2, 1, 3), listOf(1, 2, 2), listOf(3, 2), listOf(1, 1, 4), listOf(2, 2, 1), listOf(4, 2))
private val loadingTitles = listOf(132.dp, 96.dp, 116.dp, 84.dp, 144.dp)

private fun loadingCells(index: Int, slots: IntRange, layout: LiveGuideLayout): List<LoadingCell> = buildList {
  val lengths = loadingLengths[index % loadingLengths.size]
  val slot = layout.x(LiveGuideTimeline.slot)
  var start = 0
  var place = 0
  while (start <= slots.last) {
    val length = lengths[place % lengths.size]
    if (start + length > slots.first) add(LoadingCell(place, slot * start, slot * length - LiveGuideLayout.gap))
    start += length
    place += 1
  }
}

/** The guide's own cell, with bars where the words will be. */
@Composable
private fun LoadingProgram(cell: LoadingCell, index: Int, nowX: Dp, layout: LiveGuideLayout) {
  val palette = NavigatorTheme.palette
  val density = LocalDensity.current
  val title = minOf(loadingTitles[(index + cell.place) % loadingTitles.size], cell.width - Spacing.m * 2)
  Column(
    Modifier
      .size(cell.lead + cell.width, layout.rowHeight)
      .clip(RoundedCornerShape(Radius.large))
      .programFill(palette.foreground.copy(alpha = AIRED_ALPHA), airedWidth(nowX - cell.x, cell.width, cell.lead)) { palette.muted }
      .padding(start = cell.lead + Spacing.m),
    verticalArrangement = Arrangement.spacedBy(Spacing.xxs, Alignment.CenterVertically),
  ) {
    // the skeleton gray is the cell's own gray in dark mode, so these are a step up from it.
    val ink = palette.foreground.copy(alpha = 0.1f)
    LoadingBar(title, 12.dp, with(density) { TypeRole.cardTitle.style.lineHeight.toDp() }, ink)
    LoadingBar(title * 0.6f, 10.dp, with(density) { TypeRole.cardSubtitle.style.lineHeight.toDp() }, ink)
  }
}

@Composable
private fun LoadingBar(width: Dp, height: Dp, line: Dp, color: Color) {
  Box(Modifier.height(line), contentAlignment = Alignment.CenterStart) {
    Box(Modifier.size(width, height).background(color, RoundedCornerShape(height / 2)))
  }
}

// at 10% the detail line drops under 4.5:1.
internal const val AIRED_ALPHA = 0.08f

/** The part of a cell before the time now, with what lies under the logo. */
private fun airedWidth(done: Dp, width: Dp, lead: Dp): Dp = if (done > 0.dp) lead + minOf(width, done) else 0.dp

/** The cell and the fade behind its name follow the same reveal as the logo. */
internal inline fun LiveGuideBlock.programColor(airing: Boolean, palette: Palette, tint: () -> Color?, reveal: () -> Float): Color {
  // a channel without a schedule is still on now.
  if (!airing || content == LiveGuideBlock.Content.Loading) return palette.muted
  val color = tint() ?: return palette.muted
  val progress = reveal()
  return if (progress < 1f) lerp(palette.muted, color, progress) else color
}

/** The program fill, a step stronger up to the time now. The step covers both the words and their fade. */
private fun Modifier.programFill(run: Color, aired: Dp, rest: Color? = null, fade: Dp = 0.dp, fill: () -> Color): Modifier = drawWithContent {
  drawFill(fill(), rest, aired, fade)
  drawContent()
  drawAired(run, aired)
}

/** The color of a cell that starts at [start]. With a [rest] it turns into that over [fade], from the time now. */
private fun DrawScope.drawFill(fill: Color, rest: Color?, aired: Dp, fade: Dp, start: Dp = 0.dp) {
  if (rest == null) return drawRect(fill)
  val from = (start + aired).toPx()
  val to = from + fade.toPx()
  drawRect(
    if (layoutDirection == LayoutDirection.Rtl) {
      Brush.horizontalGradient(listOf(rest, fill), startX = size.width - to, endX = size.width - from)
    } else {
      Brush.horizontalGradient(listOf(fill, rest), startX = from, endX = to)
    },
  )
}

/** The part of a cell before the time now. */
private fun DrawScope.drawAired(run: Color, aired: Dp, start: Dp = 0.dp) {
  val done = (start + aired).toPx()
  if (aired > 0.dp && done > 0f) drawRect(run, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - done else 0f, 0f), Size(done, size.height))
}
