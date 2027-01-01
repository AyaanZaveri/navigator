package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.backdrop.backdrops.layerBackdrop
import app.navigator.ui.components.backdrop.backdrops.rememberCanvasBackdrop
import app.navigator.ui.components.backdrop.backdrops.rememberLayerBackdrop
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.math.abs
import kotlin.math.roundToInt

/** One choice in a [SegmentedControl]. [spoken] is what TalkBack reads for the segment. */
internal data class Segment<T>(
  val id: T,
  val label: String,
  val spoken: String,
  val tag: String,
  /** A selected segment opens its menu on touch. A slide can reach it from any selection. */
  val picker: SegmentMenu? = null,
  val menu: (@Composable () -> Unit)? = null,
)

// parity: search.sports
/** The trigger holds the pointer while its menu is drawn in the overlay. */
internal class SegmentMenu {
  val drag = MenuDrag()
  var expanded by mutableStateOf(false)
  private var pending by mutableStateOf<Offset?>(null)

  fun open() {
    pending = null
    drag.isTracking = true
    expanded = true
  }

  fun dismiss() {
    drag.cancel()
    pending = null
    expanded = false
  }

  fun release(position: Offset) {
    if (!expanded || !drag.isTracking) return
    if (drag.hasTargets) drag.release(position) else pending = position
  }

  /** A quick swipe can end before the overlay has measured its rows. Hit-test after placement. */
  @Composable
  fun FinishPendingSlide() {
    val position = pending ?: return
    LaunchedEffect(position) {
      withFrameNanos { }
      if (expanded && pending == position) {
        pending = null
        drag.release(position)
      }
    }
  }
}

/** The track is the touch target: 48dp. */
internal object SegmentedControlMetrics {
  val height = ControlMetrics.minHeight

  /** Under a search field, with the account pill's shape: 44dp around a 36dp thumb, a filter chip's size. */
  val filterHeight = ControlMetrics.railHeight

  /** Room between the track and the thumb. */
  val inset = 4.dp
  val chevron = 14.dp

  // Leave room for the arrow on narrow phones. At larger text sizes the track still scrolls.
  fun labelInset(hasMenu: Boolean): Dp = if (hasMenu) Spacing.xs else Spacing.s

  /** How long a finger rests on another segment before the thumb comes to it. A tap is over sooner. */
  const val holdMillis = 150L
}

/**
 * One of a few short choices that are always in sight, such as Search's
 * result type or a setting. The Android form of the Swift
 * `SegmentedControl`.
 *
 * - The thumb is the tab bar's pill ([GlassPillMotion]): the same spring,
 *   and with liquid glass on, the same lens. It lifts under a finger that
 *   rests on it, stands past the track, follows the finger and comes down on
 *   the nearest segment. A tap sends it there lifted. Under reduce motion it
 *   moves at once and stays flat.
 * - A label turns only where the thumb covers it, so none goes gray on the
 *   way, and no label ever moves.
 * - No ripple: the thumb is the selection feedback. A pressed segment
 *   dims to 70%, as a pressed tab does. Choosing a new segment ticks.
 * - TalkBack reads each segment as a tab with its [Segment.spoken] text.
 * - Segments share the width. With [minSegment] set, a segment never gets
 *   narrower than it, and the track scrolls sideways when they do not fit,
 *   to the segment that is on.
 * - A [filter] is what sits under a search field. Its thumb has the size and
 *   the colors of a selected [FilterChip], so a choice looks the same on
 *   every tab. Compose takes touches up to 48dp for it. Beside the field it
 *   takes the field's [filterHeight].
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
  filter: Boolean = false,
  filterHeight: Dp = SegmentedControlMetrics.filterHeight,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val reduceMotion = NavigatorTheme.reduceMotion
  val scope = rememberCoroutineScope()
  val index = segments.indexOfFirst { it.id == selected }.coerceAtLeast(0)
  // placed at the selection without motion when the control first appears.
  val pill = remember { GlassPillMotion(scope, index) }
  pill.reduceMotion = reduceMotion
  LaunchedEffect(index) { pill.animateTo(index) }
  val touches = remember(segments.size) { List(segments.size) { MutableInteractionSource() } }
  val line = with(density) { TypeRole.control.style.lineHeight.toDp() }
  val height = if (filter) maxOf(filterHeight, line + Spacing.s * 2) else SegmentedControlMetrics.height
  val fill = when {
    filter -> palette.action.fill
    palette.isDark -> palette.tabBarIndicator
    // light mode lifts a white segment off the gray track, as the ios control does.
    else -> palette.background
  }
  val edge = if (filter || palette.isDark) Color.Transparent else palette.border
  // what the lens bends: the track, and the labels over it. past the track it goes on in the track's color, so
  // the lens needs to know nothing of what the control stands on (posters behind a header, a card, a sheet).
  val muted = palette.muted
  val aroundGlass = rememberCanvasBackdrop { drawRect(muted, Offset(-size.width, -size.height), size * 3f) }
  val trackGlass = rememberLayerBackdrop()
  val labelGlass = rememberLayerBackdrop()
  val liquid = rememberUsesLiquidGlass()

  BoxWithConstraints(
    modifier
      .height(height)
      .semantics { contentDescription = accessibilityLabel }
      .then(if (tag != null) Modifier.testTag(tag) else Modifier),
  ) {
    val room = maxWidth - SegmentedControlMetrics.inset * 2
    val segment = maxOf(room / segments.size.coerceAtLeast(1), minSegment)
    // half a dp of slack, so a rounded width does not count as one that is too long.
    val scrolls = segment * segments.size > room + 0.5.dp
    // a track that scrolls cuts its thumb at both ends, which a lens standing past them would show.
    val glass = liquid && !scrolls
    val scroll = rememberScrollState()
    // another control can turn a segment on that is out of sight, such as show all for live tv.
    LaunchedEffect(index, segment, scroll.maxValue) {
      val target = with(density) { (segment * (index + 0.5f) - room / 2).roundToPx() }.coerceIn(0, scroll.maxValue)
      if (reduceMotion) scroll.scrollTo(target) else scroll.animateScrollTo(target)
    }

    pill.stepDp = segment.value
    val step = with(density) { segment.toPx() }
    val inset = with(density) { SegmentedControlMetrics.inset.toPx() }
    val rest = Size(step, with(density) { height.toPx() } - inset * 2)
    // lifted, it stands past the track by as much as the tab bar's does, and grows as much to the sides:
    // these segments are wide, and in the tab bar's proportions the first one would reach the screen's edge.
    val growth = inset * 2 + with(density) { PILL_GROW_HEIGHT.toPx() }
    val lifted = if (glass) Size(rest.width + growth, rest.height + growth) else rest
    fun center(): Offset {
      val x = step * (pill.position + 0.5f)
      return Offset(if (rtl) step * segments.size - x else x, rest.height / 2)
    }
    // read while drawing, so a quick second tap retargets the spring without relayout.
    fun thumb(): Path {
      val size = pill.liveSize(rest, lifted)
      val moving = Rect(center() - Offset(size.width / 2, size.height / 2), size)
      // only the lens stands past the track.
      val bounds = if (glass) moving else moving.keptIn(step * segments.size)
      return Path().apply { addRoundRect(RoundRect(bounds, CornerRadius(bounds.height / 2))) }
    }

    Box(
      Modifier
        .matchParentSize()
        .then(if (filter) Modifier.glassRim(CircleShape) else Modifier)
        .layerBackdrop(trackGlass)
        .background(palette.muted, CircleShape),
    )
    Box(
      Modifier
        .matchParentSize()
        .padding(SegmentedControlMetrics.inset)
        .horizontalScroll(scroll, enabled = scrolls),
    ) {
      Box(
        Modifier
          .drawBehind {
            // the lens draws the fill itself while it is up.
            if (!glass || pill.isFlat) thumb().let { drawPath(it, fill); edge(it, edge) }
          }
          .layerBackdrop(labelGlass),
      ) {
        SegmentLabels(
          segments,
          segment,
          { if (filter) palette.foreground else palette.mutedForeground },
          filter,
          touches,
          index,
          pill,
          Modifier.drawWithContent { clipPath(thumb(), ClipOp.Difference) { this@drawWithContent.drawContent() } },
        )
        SegmentLabels(
          segments,
          segment,
          // clear glass has the track behind it, not the fill, so the label takes the track's ink.
          { if (filter && glass) lerp(palette.action.label, palette.foreground, clearInk(pill.material)) else if (filter) palette.action.label else palette.foreground },
          filter,
          touches,
          index,
          pill,
          Modifier.drawWithContent { clipPath(thumb()) { this@drawWithContent.drawContent() } },
        )
      }
      val shown by rememberUpdatedState(index)
      val choose by rememberUpdatedState { at: Int ->
        segments.getOrNull(at)?.let { if (it.id != selected) onSelect(it.id) }
        Unit
      }
      val track by rememberUpdatedState(PillTrack(segments.size, step, scrolls))
      val currentSegments by rememberUpdatedState(segments)
      val trackArea = remember { arrayOfNulls<LayoutCoordinates>(1) }
      Row(
        Modifier
          .fillMaxHeight()
          .selectableGroup()
          .onPlaced { trackArea[0] = it }
          .pointerInput(rtl, segments.size) {
            carryPill(
              pill, { track }, rtl, { shown }, { haptics.play(HapticFeedback.selection) }, { choose(it) },
              picker = { currentSegments.getOrNull(it)?.picker }, area = { trackArea[0] },
            )
          },
      ) {
        segments.forEachIndexed { at, item ->
          val isSelected = item.id == selected
          Box(
            Modifier
              .width(segment)
              .fillMaxHeight()
              .focusRing(touches[at], CircleShape)
              .selectable(selected = isSelected, interactionSource = touches[at], indication = null, role = Role.Tab) {
                if (!isSelected) {
                  // travel and tick before the change: new results cost frames.
                  haptics.play(HapticFeedback.selection)
                  pill.animateTo(at)
                  onSelect(item.id)
                } else if (item.menu != null) {
                  onSelect(item.id)
                }
              }
              .semantics { contentDescription = item.spoken }
              .testTag(item.tag),
          ) { item.menu?.invoke() }
        }
      }
    }
    if (glass && !pill.isFlat) {
      GlassSelectionPill(
        motion = pill,
        fillColor = fill,
        barGlass = trackGlass,
        tabRow = labelGlass,
        page = aroundGlass,
        modifier = Modifier
          .matchParentSize()
          .pillPlacement(center = { center() + Offset(inset, inset) }, size = { pill.liveSize(rest, lifted) })
          .drawWithContent {
            drawContent()
            if (edge.alpha > 0f) {
              val outline = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(size.height / 2))) }
              edge(outline, edge.copy(alpha = edge.alpha * (1f - pill.material)))
            }
          },
      )
    }
  }
}

/**
 * How far the thumb's label has turned to the track's ink. The fill passes
 * through mid gray on its way to clear, where a label that fades at the same
 * pace would be gray on gray. So it turns in the middle fifth.
 */
private fun clearInk(material: Float): Float = ((material - 0.4f) / 0.2f).coerceIn(0f, 1f)

/**
 * The thumb between the ends of its track. It stretches as it sets off and swings
 * a little too far as it lands, and at an end the track would cut it off flat.
 */
internal fun Rect.keptIn(width: Float): Rect = Rect(left.coerceIn(0f, width), top, right.coerceIn(0f, width), bottom)

/** The hairline inside a white thumb on the light gray track. */
private fun DrawScope.edge(thumb: Path, color: Color) {
  if (color.alpha > 0f) clipPath(thumb) { drawPath(thumb, color, style = Stroke(1.dp.toPx())) }
}

/** What a finger needs to know of the track: how many segments, how wide in pixels, and whether it scrolls. */
private data class PillTrack(val count: Int, val step: Float, val scrolls: Boolean)

/**
 * The thumb under a finger. On the thumb it lifts at once. On another
 * segment a tap stays a tap, and a finger that rests there or slides brings
 * the thumb to it. From then on it follows the finger, and letting go
 * chooses the nearest segment. A finger that moves up or down first belongs
 * to the page behind.
 */
private suspend fun PointerInputScope.carryPill(
  pill: GlassPillMotion,
  track: () -> PillTrack,
  rtl: Boolean,
  selected: () -> Int,
  onCross: () -> Unit,
  onSettle: (Int) -> Unit,
  picker: (Int) -> SegmentMenu?,
  area: () -> LayoutCoordinates?,
) = awaitEachGesture {
  // before the segments see it, so a carried thumb is not also a tap.
  val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
  val (count, step, scrolls) = track()
  if (count == 0 || step <= 0f) return@awaitEachGesture
  fun along(x: Float) = if (rtl) step * count - x else x
  val from = (along(down.position.x) / step).toInt().coerceIn(0, count - 1)
  val onThumb = from == selected()
  val menu = picker(from)
  if (menu != null && !slidesAlongTrack(down, menu, onThumb, area, slides = onThumb || !scrolls)) return@awaitEachGesture
  var up = onThumb
  // also when the gesture is cut off, or the thumb would stay in the air.
  try {
    if (onThumb) pill.startDrag()
    if (menu == null && !keeps(down, slides = onThumb || !scrolls)) return@awaitEachGesture
    if (!onThumb) {
      up = true
      pill.startDrag()
      pill.dragTo(from.toFloat())
      onCross()
    }
    var over = from
    while (true) {
      val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
      // a lost finger, or one the system took back.
      if (change == null || change.isConsumed) return@awaitEachGesture
      val position = (from + (along(change.position.x) - along(down.position.x)) / step).coerceIn(0f, (count - 1).toFloat())
      change.consume()
      if (!change.pressed) {
        up = false
        val destination = if (menu == null) over else position.roundToInt()
        pill.release(destination)
        onSettle(destination)
        return@awaitEachGesture
      }
      pill.dragTo(position)
      if (position.roundToInt() != over) {
        over = position.roundToInt()
        onCross()
      }
    }
  } finally {
    if (up) pill.release(selected())
  }
}

/** Lock direction once, so a diagonal move between menu rows cannot move the tab. */
internal enum class SegmentSlide { Pending, Horizontal, Vertical }

internal fun segmentSlide(delta: Offset, slop: Float): SegmentSlide = when {
  abs(delta.x) <= slop && abs(delta.y) <= slop -> SegmentSlide.Pending
  abs(delta.x) > abs(delta.y) -> SegmentSlide.Horizontal
  else -> SegmentSlide.Vertical
}

/** Return true only when the ordinary horizontal thumb drag should take over. */
private suspend fun AwaitPointerEventScope.slidesAlongTrack(
  down: PointerInputChange,
  menu: SegmentMenu,
  selected: Boolean,
  area: () -> LayoutCoordinates?,
  slides: Boolean,
): Boolean {
  if (selected) {
    menu.open()
    down.consume()
  }
  var vertical = false
  var finished = false
  try {
    while (true) {
      val event = awaitPointerEvent(PointerEventPass.Initial)
      val change = event.changes.firstOrNull { it.id == down.id } ?: return false
      if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) return false
      if (!vertical) {
        when (segmentSlide(change.position - down.position, viewConfiguration.touchSlop)) {
          SegmentSlide.Pending -> Unit
          SegmentSlide.Horizontal -> {
            if (slides) change.consume()
            return slides && change.pressed
          }
          SegmentSlide.Vertical -> {
            vertical = true
            if (!selected) menu.open()
          }
        }
      }
      if (selected || vertical) change.consume()
      if (vertical) {
        val position = area()?.takeIf { it.isAttached }?.localToScreen(change.position) ?: return false
        if (!position.isValid()) return false
        if (change.pressed) menu.drag.move(position) else menu.release(position)
      }
      if (!change.pressed) {
        // A stationary tap leaves the open menu available for a second tap.
        // On an inactive tab the unconsumed tap still goes to selectable.
        if (!vertical) menu.drag.cancel()
        finished = true
        return false
      }
    }
  } finally {
    if (!finished) menu.dismiss()
  }
}

/** True once the finger rests on the control or slides along it, false when it lets go or moves away first. */
private suspend fun AwaitPointerEventScope.keeps(down: PointerInputChange, slides: Boolean): Boolean =
  withTimeoutOrNull(SegmentedControlMetrics.holdMillis) {
    while (true) {
      val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
      if (change == null || !change.pressed) return@withTimeoutOrNull false
      val moved = change.position - down.position
      if (abs(moved.y) > viewConfiguration.touchSlop && abs(moved.y) >= abs(moved.x)) return@withTimeoutOrNull false
      if (abs(moved.x) > viewConfiguration.touchSlop) {
        if (slides) change.consume()
        return@withTimeoutOrNull slides
      }
    }
    @Suppress("UNREACHABLE_CODE")
    false
  } ?: true

/** The labels in one ink. They are drawn twice, on the track and on the thumb, and TalkBack reads neither. */
@Composable
private fun <T> SegmentLabels(
  segments: List<Segment<T>>,
  width: Dp,
  ink: ColorProducer,
  filter: Boolean,
  touches: List<MutableInteractionSource>,
  selected: Int,
  pill: GlassPillMotion,
  modifier: Modifier,
) {
  val style = if (filter) TypeRole.control.face(NavigatorFace.semibold).style else TypeRole.control.style
  val inset = SegmentedControlMetrics.labelInset(segments.any { it.menu != null })
  Row(modifier.fillMaxHeight().clearAndSetSemantics { }) {
    segments.forEachIndexed { index, segment ->
      val pressed by touches[index].collectIsPressedAsState()
      Box(
        // under a lifted thumb the glass is the press feedback, and a dim label there reads as one that is off.
        Modifier.width(width).fillMaxHeight().alpha(if (pressed && index != selected && pill.isFlat) Motion.pressedOpacity else 1f),
        contentAlignment = Alignment.Center,
      ) {
        if (segment.menu == null) {
          BasicText(segment.label, Modifier.padding(horizontal = inset), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, color = ink)
        } else {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            BasicText(segment.label, style = style, maxLines = 1, color = ink)
            LucideIcon(Lucide.chevronDown, size = SegmentedControlMetrics.chevron, tint = ink())
          }
        }
      }
    }
  }
}
