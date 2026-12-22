package app.navigator.ui.live

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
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
import app.navigator.core.HapticFeedback
import app.navigator.core.LiveChannel
import app.navigator.core.LiveGuideBlock
import app.navigator.core.LiveGuideStore
import app.navigator.core.LiveGuideTimeline
import app.navigator.core.LiveProgram
import app.navigator.core.Lucide
import app.navigator.ui.components.CardMenuDefaults
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.cardButton
import app.navigator.ui.components.cardMenuButton
import app.navigator.ui.navigation.AppTab
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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
    /** Between rows and between programs. */
    val gap: Dp = Spacing.xs
    val columnGap: Dp = Spacing.s
    val headerHeight: Dp = 32.dp

    /** The line that marks the time now. */
    val nowWidth: Dp = 2.dp

    fun of(metrics: LayoutMetrics, gutter: Dp, textLines: Dp): LiveGuideLayout = LiveGuideLayout(
      gutter = gutter,
      tileWidth = if (metrics.isRoomy) 104.dp else 72.dp,
      // two lines of text with 12 above and below, and never under 60.
      rowHeight = max(60f, (textLines + Spacing.xxl).value.roundToInt().toFloat()).dp,
      // about an hour across a phone, and three or more across a tablet.
      perMinute = if (metrics.isRoomy) 6.dp else 5.dp,
    )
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

  val state = ScrollableState { delta ->
    val next = (x + delta).coerceIn(0f, max)
    val used = next - x
    x = next
    used
  }

  suspend fun toStart(animate: Boolean) {
    if (animate) state.animateScrollBy(-x, Motion.easeOut(350)) else state.scrollBy(-x)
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
    combine(snapshotFlow { rows }, store.revision) { rows, _ -> (rows.first / LOGO_STEP) to (store.channel(at = rows.last) != null) }
      .distinctUntilChanged()
      .collect { (step, _) ->
        val up = step < last
        last = step
        val below = rows.last + 1 until rows.last + 1 + if (up) LOGOS_BEHIND else LOGOS_AHEAD
        val above = (max(0, rows.first - if (up) LOGOS_AHEAD else LOGOS_BEHIND) until rows.first).reversed()
        val near = if (up) above + below else below + above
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

  val direction = LocalLayoutDirection.current
  Column(
    modifier
      .fillMaxSize()
      .scrollable(
        state = scroll.state,
        orientation = Orientation.Horizontal,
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
            stripWidth = it.width - with(density) { (layout.gutter + layout.tileWidth + LiveGuideLayout.columnGap).toPx() }
            scroll.max = max(0f, with(density) { (layout.x(LiveGuideTimeline.length) + layout.gutter).toPx() } - stripWidth)
          }
          .testTag("live-guide"),
        contentPadding = PaddingValues(bottom = bottomPadding),
      ) {
        items(total ?: 0, contentType = { "channel" }) { index ->
          LiveGuideRow(store, index, revision, slots, start, now, layout, scroll, time, actions, onShowInfo)
        }
      }
    }
  }
}

private const val SPARE_ROWS = 3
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
  Column(Modifier.background(palette.background)) {
    Row(
      Modifier.fillMaxWidth().height(LiveGuideLayout.headerHeight).padding(start = layout.gutter),
      horizontalArrangement = Arrangement.spacedBy(LiveGuideLayout.columnGap),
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
 * Puts each child at its place on the time axis, and moves them all by the
 * guide's sideways offset in one layer, so a drag draws and does no layout.
 * The parent clips it.
 */
@Composable
private fun TimeStrip(
  scroll: LiveGuideScroll,
  offsets: List<Dp>,
  modifier: Modifier = Modifier,
  /** Drawn on the same axis, under the children. */
  behind: DrawScope.() -> Unit = {},
  content: @Composable () -> Unit,
) {
  val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
  Layout(
    content,
    modifier.fillMaxWidth().graphicsLayer { translationX = if (mirrored) scroll.x else -scroll.x }.drawBehind(behind),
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
private data class GuideCell(val block: LiveGuideBlock, val x: Dp, val width: Dp, val airing: Boolean)

@Immutable
private data class GuideChannel(val channel: LiveChannel)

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
  val palette = NavigatorTheme.palette
  val channel = remember(store, index, revision) { store.channel(at = index) }
  val nowX = layout.x(secondsBetween(start, now))
  Row(
    Modifier.fillMaxWidth().height(layout.pitch).padding(start = layout.gutter),
    horizontalArrangement = Arrangement.spacedBy(LiveGuideLayout.columnGap),
  ) {
    if (channel == null) {
      Skeleton(Modifier.size(layout.tileWidth, layout.rowHeight))
    } else {
      ChannelTile(GuideChannel(channel), store, index, layout, actions)
    }
    Box(Modifier.weight(1f).height(layout.pitch).clipToBounds()) {
      val cells = remember(store, channel, revision, slots, start, now, layout) {
        if (channel == null) emptyList() else guideCells(store, channel, slots, start, now, layout)
      }
      if (channel == null) Skeleton(Modifier.fillMaxWidth().height(layout.rowHeight))
      TimeStrip(
        scroll,
        offsets = cells.map { it.x },
        Modifier.height(layout.pitch),
        // each row draws its own part of the line under its words, loaded or not, so the line has no
        // breaks and never crosses a title.
        behind = {
          val width = LiveGuideLayout.nowWidth.toPx()
          val x = nowX.toPx()
          drawRect(palette.primary, Offset((if (layoutDirection == LayoutDirection.Rtl) size.width - x else x) - width / 2, 0f), Size(width, size.height))
        },
      ) {
        if (channel != null) {
          val shown = GuideChannel(channel)
          // by place in the row, so the next channel to take the row reuses the cells.
          cells.forEachIndexed { place, cell ->
            key(place) { ProgramCell(cell, shown, store, index, now, layout, scroll, time, actions, onShowInfo) }
          }
        }
      }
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
    if (channel.isFavorite) stringResource(R.string.live_favorite) else null,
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
    LiveChannelLogo(channel, DpSize(layout.tileWidth, layout.rowHeight))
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
  val shape = RoundedCornerShape(minOf(Radius.large, cell.width / 2))
  // a row that waits for its schedule already names its channel, on the same cell, so the program lands in place.
  if (block.content == LiveGuideBlock.Content.Loading && !cell.airing) {
    Box(Modifier.size(cell.width, layout.rowHeight).background(palette.muted, shape).clearAndSetSemantics { })
    return
  }
  val channel = shown.channel
  val program = block.program
  val aired = layout.x(secondsBetween(block.start, now)).coerceIn(0.dp, cell.width)
  val showInfo: (LiveProgram) -> Unit = { onShowInfo(LiveProgramInfo(channel, it, store.lineup(around = index))) }
  val opensInfo = program != null && !cell.airing
  val onNow = stringResource(R.string.live_on_now)
  val noSchedule = stringResource(R.string.live_no_schedule_named, channel.name)
  val spoken = when {
    program != null -> listOfNotNull(program.name, channel.name, onNow.takeIf { cell.airing }, "${time.day(program.start)} ${time.range(program)}").joinToString()
    block.content == LiveGuideBlock.Content.Loading -> channel.name
    else -> noSchedule
  }
  val fill = palette.muted
  val run = palette.foreground.copy(alpha = 0.07f)
  val line = palette.primary
  Box(
    Modifier
      .size(cell.width, layout.rowHeight)
      .cardMenuButton(
        onClick = { if (program != null && opensInfo) showInfo(program) else actions.watch(channel, store.lineup(around = index)) },
        label = program?.name ?: channel.name,
        onClickLabel = stringResource(if (opensInfo) R.string.live_program_info else R.string.live_watch),
        onLongClickLabel = stringResource(R.string.live_channel_options),
        holdScale = CardMenuDefaults.wideHoldScale,
        pressScale = Motion.episodePressScale,
        menu = { LiveChannelMenu(channel, actions, { store.lineup(around = index) }, showInfo = program?.let { { showInfo(it) } }) },
      )
      .semantics { contentDescription = spoken }
      .testTag(program?.let { "live-program-${it.id}" } ?: "live-row-${channel.id}")
      .clip(shape)
      .drawBehind {
        drawRect(fill)
        if (cell.airing) {
          val rtl = layoutDirection == LayoutDirection.Rtl
          val done = aired.toPx()
          val width = LiveGuideLayout.nowWidth.toPx()
          if (program != null) drawRect(run, Offset(if (rtl) size.width - done else 0f, 0f), Size(done, size.height))
          drawRect(line, Offset((if (rtl) size.width - done else done) - width / 2, 0f), Size(width, size.height))
        }
      },
    contentAlignment = Alignment.CenterStart,
  ) {
    // under 10 minutes there is no room for a word; the cell still opens the program.
    if (cell.width > 48.dp) {
      val inset = minOf(Spacing.m, cell.width / 6)
      val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
      val current by rememberUpdatedState(cell)
      Column(
        Modifier
          .padding(horizontal = inset)
          .width(cell.width - inset * 2)
          // a long program's name stays in view while its cell scrolls past the edge.
          .graphicsLayer {
            val hidden = (scroll.x - current.x.toPx()).coerceIn(0f, max(0f, (current.width - 120.dp).toPx()))
            translationX = if (mirrored) -hidden else hidden
          }
          .clearAndSetSemantics { },
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
      ) {
        Text(
          // with no schedule the row still says which channel it is.
          program?.name ?: if (block.start <= now) channel.name else stringResource(R.string.live_no_information),
          style = TypeRole.cardTitle.style,
          color = if (cell.airing) palette.foreground else palette.mutedForeground,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        // what is on now names its channel, since logos are often unclear; what comes later gives its time.
        val detail = when {
          program != null -> if (cell.airing) channel.name else time.clock(program.start)
          // a space keeps the name on its line until the schedule arrives.
          block.content == LiveGuideBlock.Content.Loading -> " "
          block.start <= now -> stringResource(R.string.live_no_schedule)
          else -> channel.name
        }
        Text(
          detail,
          style = TypeRole.cardSubtitle.style.copy(fontFeatureSettings = "tnum"),
          color = palette.mutedForeground,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun Skeleton(modifier: Modifier) {
  Box(modifier.background(NavigatorTheme.palette.skeleton, RoundedCornerShape(Radius.large)).clearAndSetSemantics { })
}

/** The guide's own rows while the first channels load, so they land in place. */
@Composable
fun LiveGuideSkeletons(layout: LiveGuideLayout, height: Dp, modifier: Modifier = Modifier) {
  val label = stringResource(R.string.live_loading)
  Column(
    modifier
      .fillMaxSize()
      .clipToBounds()
      .clearAndSetSemantics { contentDescription = label }
      .testTag("live-loading")
      .padding(start = layout.gutter, top = LiveGuideLayout.headerHeight + LiveGuideLayout.gap + 1.dp),
    verticalArrangement = Arrangement.spacedBy(LiveGuideLayout.gap),
  ) {
    repeat(max(1, (height / layout.pitch).toInt())) {
      Row(horizontalArrangement = Arrangement.spacedBy(LiveGuideLayout.columnGap)) {
        Skeleton(Modifier.size(layout.tileWidth, layout.rowHeight))
        Skeleton(Modifier.weight(1f).height(layout.rowHeight))
      }
    }
  }
}
