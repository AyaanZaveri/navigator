package app.navigator.ui.components

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// placement math for the anchored menu and the held card menu, ported from
// mobile/lib/anchored-menu.ts and mobile/lib/card-menu.ts. every value is in
// dp, so the numbers match the expo tests one for one. pure kotlin, so it
// runs in jvm unit tests.

/** A rectangle in dp. */
data class MenuRect(val x: Float, val y: Float, val width: Float, val height: Float)

/** Safe-area insets in dp. */
data class MenuInsets(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f)

/** Wide pickers align to the trailing edge. Compact menus center on small circular triggers. */
enum class AnchoredMenuVariant { Standard, Compact, Wide }

/** Where an anchored menu sits, from [AnchoredMenuGeometry.layout]. */
data class AnchoredMenuLayout(
  val width: Float,
  val left: Float,
  val top: Float,
  val maxHeight: Float,
  val rowHeight: Float,
  val padding: Float,
  val scrollable: Boolean,
  val opensBelow: Boolean,
  /** The trigger's center, from the menu's left edge: where a compact menu grows from. */
  val anchorCenterX: Float,
)

/**
 * The Android anchored menu (`anchoredMenuLayout` with platform android): a
 * content-sized menu at its trigger, inside the safe window.
 */
object AnchoredMenuGeometry {
  /** 8dp from every safe edge. */
  const val EDGE: Float = 8f

  /** 4dp between the trigger and the menu. */
  const val GAP: Float = 4f

  private fun widths(variant: AnchoredMenuVariant): Pair<Float, Float> = when (variant) {
    AnchoredMenuVariant.Standard -> 240f to 320f
    AnchoredMenuVariant.Compact -> 144f to 240f
    AnchoredMenuVariant.Wide -> 300f to 360f
  }

  /** 48dp rows that grow with system text size. */
  fun rowHeight(fontScale: Float): Float = max(48f, ceil(22f * fontScale + 16f))

  fun padding(variant: AnchoredMenuVariant): Float = if (variant == AnchoredMenuVariant.Compact) 4f else 6f

  /** The content height of [count] equal rows. */
  fun contentHeight(count: Int, fontScale: Float = 1f, variant: AnchoredMenuVariant = AnchoredMenuVariant.Standard): Float =
    count * rowHeight(fontScale) + 2 * padding(variant)

  /** The menu width for the window and text size. */
  fun menuWidth(width: Float, insets: MenuInsets, fontScale: Float, variant: AnchoredMenuVariant): Float {
    val leftEdge = insets.left + EDGE
    val rightEdge = width - insets.right - EDGE
    val (base, largest) = widths(variant)
    return min(max(1f, rightEdge - leftEdge), max(base, min(largest, base * fontScale)))
  }

  /**
   * [contentHeight] is the menu's measured height (rows and padding); use
   * [contentHeight] with a row count when every row is a plain choice.
   */
  fun layout(
    width: Float,
    height: Float,
    insets: MenuInsets,
    anchor: MenuRect,
    contentHeight: Float,
    fontScale: Float = 1f,
    rtl: Boolean = false,
    variant: AnchoredMenuVariant = AnchoredMenuVariant.Standard,
  ): AnchoredMenuLayout {
    val compact = variant == AnchoredMenuVariant.Compact
    val leftEdge = insets.left + EDGE
    val rightEdge = width - insets.right - EDGE
    val topEdge = insets.top + EDGE
    val bottomEdge = height - insets.bottom - EDGE
    val menuWidth = menuWidth(width, insets, fontScale, variant)
    val rowHeight = rowHeight(fontScale)
    val padding = padding(variant)
    val desiredHeight = if (compact) contentHeight else min(340f, contentHeight)
    val belowStart = max(topEdge, min(bottomEdge, anchor.y + anchor.height + GAP))
    val aboveEnd = max(topEdge, min(bottomEdge, anchor.y - GAP))
    val below = bottomEdge - belowStart
    val above = aboveEnd - topEdge
    val opensBelow = below >= desiredHeight || below >= above
    // a short compact menu shows every choice when the window can fit it,
    // shifting toward the edge instead of clipping one (as native compose menus do).
    val sideHeight = if (opensBelow) below else above
    val windowHeight = bottomEdge - topEdge
    val useWindowHeight = compact && desiredHeight > sideHeight &&
      (desiredHeight <= windowHeight || sideHeight < rowHeight + 2 * padding)
    val menuHeight = max(1f, min(desiredHeight, if (useWindowHeight) windowHeight else sideHeight))
    val naturalTop = if (opensBelow) belowStart else aboveEnd - menuHeight
    val leading = when {
      compact -> anchor.x + (anchor.width - menuWidth) / 2
      rtl != (variant == AnchoredMenuVariant.Wide) -> anchor.x + anchor.width - menuWidth
      else -> anchor.x
    }
    val left = max(leftEdge, min(leading, rightEdge - menuWidth))
    return AnchoredMenuLayout(
      width = menuWidth,
      left = left,
      top = if (useWindowHeight) max(topEdge, min(naturalTop, bottomEdge - menuHeight)) else naturalTop,
      maxHeight = menuHeight,
      rowHeight = rowHeight,
      padding = padding,
      scrollable = contentHeight > menuHeight,
      opensBelow = opensBelow,
      anchorCenterX = max(0f, min(menuWidth, anchor.x + anchor.width / 2 - left)),
    )
  }
}

/** Where a held card and its menu rest, from [CardMenuGeometry.layout]. */
data class CardMenuLayout(
  /** The frosted plate at rest, before its scale. */
  val plate: MenuRect,
  /** Below 1 only when the plate is wider or taller than the window allows. */
  val scale: Float,
  /** How far the artwork center sits above the plate center (poster cards have a deeper bottom). */
  val previewOffsetY: Float,
  /** How far the plate travels back to sit exactly over the held card. */
  val fromX: Float,
  val fromY: Float,
  val menuLeft: Float,
  val menuTop: Float,
  val menuWidth: Float,
  val menuHeight: Float,
  val maxHeight: Float,
  val opensBelow: Boolean,
  /** The menu hangs off the plate's right edge (the card is on the right half). */
  val alignEnd: Boolean,
  /** From the plate's center to the held card's, for a view of its own that is wider than the card. */
  val heldX: Float = 0f,
)

/** A plate or menu transform: a translation in dp and a scale about the center. */
data class CardMenuPose(val x: Float, val y: Float, val scale: Float)

/** The part of a lifted view that shows, in dp from its start edge. */
data class CardMenuSpan(val start: Float, val end: Float)

/** The separate opacities of the lifted card's parts. */
data class CardMenuAlphas(val backdrop: Float, val chrome: Float, val preview: Float)

/**
 * The Android held card menu (`mobile/lib/card-menu.ts`): the card lifts
 * onto a plate centered where it was held, and the menu hangs below it,
 * above it, or below after the card moves up to make room.
 */
object CardMenuGeometry {
  /** Vertical padding inside the menu, and the inset of its rows. */
  const val MENU_PADDING: Float = 6f

  /** The clearance between the plate's live edge and the menu. */
  const val GAP: Float = 16f

  /** The band that holds the thin rule before a destructive action. */
  const val SEPARATOR: Float = 17f

  /** The frosted plate's padding around the card. */
  const val LIFT_PADDING: Float = 12f

  /** The clearance between the plate and the window's sides. */
  const val SIDE_MARGIN: Float = 12f

  /** Poster cards get 4dp more below their caption. */
  const val POSTER_BOTTOM_PADDING: Float = 16f

  /** Concentric with the 10dp artwork corners at the plate padding. */
  const val LIFT_RADIUS: Float = 22f

  /** Menu rows keep 48dp and grow with text size; a subtitle row is taller. */
  fun rowHeight(fontScale: Float, subtitle: Boolean): Float {
    val scale = max(1f, fontScale)
    return max(48f, ceil((if (subtitle) 38f else 20f) * scale) + 16f)
  }

  /** The menu's width: 256dp, up to 320dp at large text sizes. */
  fun menuWidth(fontScale: Float): Float = min(320f, 256f * min(max(1f, fontScale), 1.25f)).roundToInt().toFloat()

  /** The estimated height of rows ([subtitles] flags each row) with [separators] rules. */
  fun menuHeight(subtitles: List<Boolean>, separators: Int, fontScale: Float): Float =
    MENU_PADDING * 2 + separators * SEPARATOR + subtitles.sumOf { rowHeight(fontScale, it).toDouble() }.toFloat()

  private fun clamp(value: Float, low: Float, high: Float): Float = min(max(value, low), max(low, high))

  /**
   * Where a card of its own lifts from: over [card], from the part of it
   * that shows, [from] its start edge, with [lead] before that part. It is
   * [width] wide, or as wide as the window allows.
   */
  fun lifted(card: MenuRect, frameWidth: Float, width: Float, lead: Float, from: Float, rtl: Boolean = false): MenuRect {
    val fitted = min(width, max(0f, frameWidth - (SIDE_MARGIN + LIFT_PADDING) * 2))
    val start = from - lead
    return card.copy(x = card.x + if (rtl) card.width - start - fitted else start, width = fitted)
  }

  fun layout(
    frame: MenuRect,
    insets: MenuInsets,
    anchor: MenuRect,
    menuWidth: Float,
    menuHeight: Float,
    plate: Float = LIFT_PADDING,
    bottomPadding: Float = plate,
    gap: Float = GAP,
    margin: Float = SIDE_MARGIN,
    edge: Float = 8f,
    /** The center of the card under the finger, when [anchor] is a view of its own. */
    heldCenterX: Float = anchor.x + anchor.width / 2,
  ): CardMenuLayout {
    val top = insets.top + edge
    val bottom = frame.height - insets.bottom - edge
    val minLeft = insets.left + margin
    val maxRight = frame.width - insets.right - margin
    val plateWidth = anchor.width + plate * 2
    val plateHeight = anchor.height + plate + bottomPadding
    // the artwork center is above the plate center when the bottom inset is larger.
    val previewOffsetY = (plate - bottomPadding) / 2
    // a short landscape window keeps room for one menu row rather than a zero-height menu.
    val availableHeight = max(0f, bottom - top - gap)
    val rowSpace = min(min(48f + MENU_PADDING * 2, menuHeight), availableHeight / 2)
    val scale = min(1f, min(max(0f, maxRight - minLeft) / plateWidth, (availableHeight - rowSpace) / plateHeight))
    val visualWidth = plateWidth * scale
    val visualHeight = plateHeight * scale
    val width = max(0f, min(menuWidth, maxRight - minLeft))
    val maxHeight = max(0f, bottom - top - visualHeight - gap)
    val height = min(menuHeight, maxHeight)
    val centerX = anchor.x + anchor.width / 2
    val centerY = anchor.y + anchor.height / 2 - previewOffsetY
    val left = clamp(centerX - visualWidth / 2, minLeft, maxRight - visualWidth)
    var visualTop = clamp(centerY - visualHeight / 2, top, bottom - visualHeight)
    var opensBelow = true
    if (visualTop + visualHeight + gap + height > bottom) {
      if (visualTop - gap - height >= top) {
        opensBelow = false
      } else {
        visualTop = max(top, bottom - height - gap - visualHeight)
      }
    }
    val alignEnd = left + visualWidth / 2 > frame.width / 2
    val menuLeft = clamp(if (alignEnd) left + visualWidth - width else left, minLeft, maxRight - width)
    val menuTop = if (opensBelow) visualTop + visualHeight + gap else visualTop - gap - height
    val restX = left + visualWidth / 2
    val restY = visualTop + visualHeight / 2
    return CardMenuLayout(
      plate = MenuRect(restX - plateWidth / 2, restY - plateHeight / 2, plateWidth, plateHeight),
      scale = scale,
      previewOffsetY = previewOffsetY,
      fromX = centerX - restX,
      fromY = centerY - restY,
      menuLeft = menuLeft,
      menuTop = menuTop,
      menuWidth = width,
      menuHeight = height,
      maxHeight = maxHeight,
      opensBelow = opensBelow,
      alignEnd = alignEnd,
      heldX = heldCenterX - centerX,
    )
  }

  /**
   * The plate's pose. [start] is the held card's live press scale; the
   * return starts from the current lift pose, so closing before the
   * entrance settles never jumps.
   */
  fun pose(layout: CardMenuLayout, start: Float, progress: Float, dismissal: Float): CardMenuPose {
    val openingScale = start + (layout.scale - start) * progress
    // the card shrinks toward its own center, so a wider view starts a little off its own or its words show double.
    val x = (layout.fromX + (1 - start) * layout.heldX) * (1 - progress)
    val y = (layout.fromY + (1 - start) * layout.previewOffsetY) * (1 - progress)
    return CardMenuPose(
      x = x + (layout.fromX - x) * dismissal,
      y = y + (layout.fromY - y) * dismissal,
      scale = openingScale + (1 - openingScale) * dismissal,
    )
  }

  /**
   * The menu's pose: pinned to the plate's live edge, so the 16dp clearance
   * holds through spring overshoot and the return. It grows from 55%.
   */
  fun surfacePose(layout: CardMenuLayout, pose: CardMenuPose, progress: Float, dismissal: Float): CardMenuPose {
    val p = min(1f, max(0f, progress * (1 - dismissal)))
    return CardMenuPose(
      x = pose.x,
      y = pose.y + (if (layout.opensBelow) 1 else -1) * (pose.scale - layout.scale) * layout.plate.height / 2,
      scale = 0.55f + 0.45f * p,
    )
  }

  /** The menu is solid by the middle of the lift: a slower fade shows the page's words through its rows. */
  fun menuAlpha(progress: Float, dismissal: Float): Float = ramp(progress * (1 - dismissal), 0.1f, 0.6f)

  private fun ramp(value: Float, from: Float, to: Float): Float = min(1f, max(0f, (value - from) / (to - from)))

  /**
   * What shows of a view [width] wide at [open]: from only the card, which
   * begins after [lead] and ends at [shown], to all of it. The plate and
   * the view's clip both follow it, so they stay one object.
   */
  fun span(width: Float, lead: Float, shown: Float, open: Float): CardMenuSpan =
    CardMenuSpan(start = lead * (1 - open), end = width + (min(width, shown) - width) * (1 - open))

  /** What the view adds before the card takes its color as the space opens, and is clear before that space is a sliver. */
  fun leadAlpha(open: Float): Float = ramp(open, 0.15f, 0.55f)

  /**
   * The picture in that space comes in whole, never cut: it waits until the
   * space holds it at [leadInkScale]. A picture takes up to 72% of the space.
   */
  fun leadInkAlpha(open: Float): Float = ramp(open, 0.58f, 0.9f)

  fun leadInkScale(open: Float): Float = 0.8f + 0.2f * leadInkAlpha(open)

  /**
   * The backdrop and plate fade apart from the artwork copy, which stays
   * opaque until it has landed on the real card and [handoff] runs. The
   * copy starts exactly over the card, so it is opaque at once: a fade
   * shows both as they part.
   */
  fun alphas(progress: Float, dismissal: Float, handoff: Float, reduceMotion: Boolean): CardMenuAlphas {
    val open = min(1f, max(0f, progress))
    // the return springs past 1; hold the material at zero through that overshoot.
    val closed = min(1f, max(0f, dismissal))
    val backdrop = open * (1 - closed)
    val preview = if (reduceMotion) backdrop else if (open > 0f) 1f else 0f
    return CardMenuAlphas(
      backdrop = backdrop,
      chrome = if (reduceMotion) backdrop else min(1f, open * 3) * (1 - closed),
      preview = preview * (1 - handoff),
    )
  }

  /**
   * How long a press waits before it opens the menu: 350ms, as expo. A
   * longer system timeout (an accessibility setting; the default is
   * 400ms) wins, so people who asked for more time keep it.
   */
  fun holdMillis(systemLongPressMillis: Long): Long = if (systemLongPressMillis > 400L) systemLongPressMillis else 350L

  /** 120ms into a hold, the copy, its menu and the blur mount, nearly transparent. */
  const val PREPARE_MILLIS: Long = 120L
}
