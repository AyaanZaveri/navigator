package app.navigator.core.player

import app.navigator.core.Point
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Safe-area insets in points (dp on Android), independent of the platform so the rules test on the JVM. */
public data class PlayerInsets(
  val top: Double = 0.0,
  val leading: Double = 0.0,
  val bottom: Double = 0.0,
  val trailing: Double = 0.0,
)

/** Which side of a landscape phone holds the Dynamic Island or notch. */
public enum class SensorHousingSide {
  leading,
  trailing,
}

/** Every size inside a player drawer, so all its panels grow together. */
public data class PlayerDrawerSizes(
  /** True on a full-size tablet window. */
  val roomy: Boolean,
  val widthLimit: Double,
  val titleFont: Double,
  val sectionFont: Double,
  val rowFont: Double,
  val detailFont: Double,
  val emptyFont: Double,
  val titleHeight: Double,
  val rowHeight: Double,
  val rowPaddingVertical: Double,
  /** Before a row's flag or icon, and after its checkmark. Headers align to it. */
  val rowPadding: Double,
  /** A picture sits closer to the row's edge than an icon does. */
  val rowPicturePadding: Double,
  val rowSpacing: Double,
  val rowPictureSpacing: Double,
  /** The box that holds a row's flag or icon, and its checkmark. */
  val leadingWidth: Double,
  val iconSize: Double,
  val flagSize: Double,
  val checkSize: Double,
  val channelLogoWidth: Double,
  val channelLogoHeight: Double,
  val chapterMinWidth: Double,
  val chapterMaxWidth: Double,
  val chapterIconSize: Double,
  val progressWidth: Double,
  val progressHeight: Double,
  val stepCircleSize: Double,
  val stepTargetSize: Double,
  val stepIconSize: Double,
  val stepValueWidth: Double,
) {
  /** The chapter frame: a quarter of the drawer, within its limits. */
  public fun chapterWidth(drawerWidth: Double): Double =
    swiftRound(min(chapterMaxWidth, max(chapterMinWidth, drawerWidth * 0.25)))

  /**
   * From the drawer's trailing edge to the round button on the title's
   * line. A small corner puts it over the checkmarks' edge. A phone's large
   * one curves into that spot, so half its radius keeps the circle clear.
   */
  public fun titleButtonInset(cornerRadius: Double): Double =
    max(8 + rowPadding, swiftRound(cornerRadius / 2))

  public companion object {
    /** Phones and narrow tablet windows. */
    public val compact: PlayerDrawerSizes = PlayerDrawerSizes(
      roomy = false,
      widthLimit = 400.0,
      titleFont = 17.0,
      sectionFont = 12.0,
      rowFont = 15.0,
      detailFont = 13.0,
      emptyFont = 14.0,
      titleHeight = 44.0,
      rowHeight = 48.0,
      rowPaddingVertical = 6.0,
      rowPadding = 10.0,
      rowPicturePadding = 6.0,
      rowSpacing = 10.0,
      rowPictureSpacing = 12.0,
      leadingWidth = 20.0,
      iconSize = 18.0,
      flagSize = 20.0,
      checkSize = 17.0,
      channelLogoWidth = 60.0,
      channelLogoHeight = 40.0,
      chapterMinWidth = 56.0,
      chapterMaxWidth = 96.0,
      chapterIconSize = 16.0,
      progressWidth = 36.0,
      progressHeight = 4.0,
      stepCircleSize = 36.0,
      stepTargetSize = 44.0,
      stepIconSize = 16.0,
      stepValueWidth = 52.0,
    )

    /**
     * A tablet is held a little farther away than a phone. Rows use Apple's
     * 17-point body size, two points over the phone's, and pictures are a
     * fifth larger. The width fits a release name and its format on one line
     * and leaves about two thirds of a landscape screen to the video.
     */
    public val roomy: PlayerDrawerSizes = PlayerDrawerSizes(
      roomy = true,
      widthLimit = 480.0,
      titleFont = 20.0,
      sectionFont = 13.0,
      rowFont = 17.0,
      detailFont = 14.0,
      emptyFont = 15.0,
      titleHeight = 48.0,
      rowHeight = 54.0,
      rowPaddingVertical = 8.0,
      rowPadding = 12.0,
      rowPicturePadding = 8.0,
      rowSpacing = 12.0,
      rowPictureSpacing = 14.0,
      leadingWidth = 22.0,
      iconSize = 20.0,
      flagSize = 22.0,
      checkSize = 19.0,
      channelLogoWidth = 72.0,
      channelLogoHeight = 48.0,
      chapterMinWidth = 96.0,
      chapterMaxWidth = 120.0,
      chapterIconSize = 18.0,
      progressWidth = 40.0,
      progressHeight = 4.0,
      stepCircleSize = 40.0,
      stepTargetSize = 48.0,
      stepIconSize = 18.0,
      stepValueWidth = 60.0,
    )

    /**
     * The short side a window needs for the roomy sizes. A full-size tablet
     * window has it; half of a split screen does not.
     */
    public const val roomyShortSide: Double = 700.0
  }
}

/**
 * Every size the player chrome uses, from the window size, insets and text
 * scale. Ported from `playerLayoutMetrics` in `mobile/lib/player-presentation.ts`.
 *
 * Build one with `PlayerLayoutMetrics(width, height, insets, ...)`, the
 * Swift initializer; the primary constructor holds the computed values.
 */
public data class PlayerLayoutMetrics(
  val gutter: Double,
  /** From the top edge to the top bar's 48-point touch targets. */
  val topPadding: Double,
  /** From the bottom edge to the lowest visible chrome. */
  val bottomPadding: Double,
  /**
   * The bottom padding of the chrome stack: `bottomPadding`, as the Expo
   * Android player pads its bottom container, so the timeline's 44-point
   * touch row sits on it.
   */
  val chromeBottomPadding: Double,
  /** One horizontal margin for both edges. */
  val horizontalInset: Double,
  val landscape: Boolean,
  val tablet: Boolean,
  val inlineSideTimes: Boolean,
  val stackTitleAndTools: Boolean,
  val titleFontSize: Double,
  val titleLineHeight: Double,
  val titleMaxLines: Int,
  val drawerWidth: Double,
  val drawerSizes: PlayerDrawerSizes,
  val drawerTopInset: Double,
  val drawerBottomInset: Double,
  val drawerTrailingInset: Double,
  /** Radius of the trailing corners: concentric with the display corner when the drawer sits in it. */
  val drawerTrailingRadius: Double,
  val subtitleBaseBottom: Double,
  val subtitleRaisedBottom: Double,
  val subtitleFontSize: Double,
  val chromeButtonSize: Double,
  val chromeIconSize: Double,
  val seekButtonSize: Double,
  val playButtonSize: Double,
  val transportGap: Double,
  /** Where the skip pill and the Up Next play button sit, and their size. */
  val skipAnchor: PlayerSkipAnchor,
) {
  public companion object {
    public const val drawerMargin: Double = 8.0
    public const val drawerRadius: Double = 24.0

    /**
     * The Swift initializer.
     *
     * @param iPhone true on an iOS phone, where landscape reports the sensor
     *   housing inset on both sides and the display has rounded corners.
     *   Android passes false.
     * @param sensorHousing the measured side, when known.
     */
    public operator fun invoke(
      width: Double,
      height: Double,
      insets: PlayerInsets,
      fontScale: Double = 1.0,
      iPhone: Boolean = false,
      sensorHousing: SensorHousingSide? = null,
    ): PlayerLayoutMetrics {
      val landscape = width > height
      val tablet = min(width, height) >= 600
      // the expo android gutters: 40 on tablets, 32 in phone landscape, 16 in portrait.
      val gutter = if (tablet) 40.0 else if (landscape) 32.0 else 16.0
      // one horizontal margin on both edges, so a cutout on one side does not
      // push the title and timeline off center under the transport.
      val horizontalInset = maxOf(insets.leading, insets.trailing, gutter)
      val safeWidth = max(1.0, width - insets.leading - insets.trailing)
      val contentWidth = max(1.0, width - horizontalInset * 2)
      val inlineSideTimes = contentWidth >= 520 && fontScale <= 1.3
      val stackTitleAndTools = !landscape && (contentWidth < 340 || fontScale > 1.3)
      val titleFontSize = if (tablet) 26.0 else 22.0
      val titleLineHeight = if (tablet) 32.0 else 28.0
      val titleMaxLines = if (landscape && !tablet) 1 else 2
      val chromeButtonSize = if (tablet) 40.0 else 36.0
      // the system bars stay hidden, so landscape often reports no top inset:
      // keep a 20-point floor there and 14 in portrait, tablets included (expo).
      val topPadding = if (landscape) max(insets.top + 2, 20.0) else max(insets.top + 6, 14.0)
      val bottomPadding = if (tablet) {
        max(insets.bottom + 12, 32.0)
      } else if (landscape) {
        max(insets.bottom + 8, 24.0)
      } else {
        max(insets.bottom + 12, 24.0)
      }
      val chromeBottomPadding = bottomPadding

      val margin = drawerMargin
      val drawerTopInset = max(insets.top, margin)
      // a landscape iphone reports the housing inset on both sides. clear it
      // only on its actual side. without a reading, assume the forced
      // landscape orientation, which puts the housing on the leading side.
      val symmetricPhoneInsets = iPhone && landscape && !tablet && insets.leading == insets.trailing
      val drawerBottomInset = if (symmetricPhoneInsets) margin else max(insets.bottom, margin)
      val drawerTrailingInset = if (symmetricPhoneInsets) {
        if (sensorHousing == SensorHousingSide.trailing) max(insets.trailing, margin) else margin
      } else {
        max(insets.trailing, margin)
      }
      val drawerAvailable = max(1.0, width - max(insets.leading, margin) - drawerTrailingInset)
      val inCorner = drawerTopInset == margin && drawerTrailingInset == margin
      val displayRadius = if (iPhone && inCorner) displayCornerRadius(width, height, insets) else 0.0
      val drawerTrailingRadius = max(drawerRadius, swiftRound(displayRadius - margin))
      // Match native iOS. Give chapter titles and track names more room
      // while keeping most of the video visible.
      val drawerSizes = if (min(width, height) >= PlayerDrawerSizes.roomyShortSide) PlayerDrawerSizes.roomy else PlayerDrawerSizes.compact
      val drawerWidth = minOf(
        drawerAvailable,
        // a narrow tablet window keeps the drawer width it had.
        if (drawerSizes.roomy) drawerSizes.widthLimit else if (tablet) 460.0 else 400.0,
        max(260.0, swiftRound(safeWidth * (if (landscape) 0.46 else 0.86))),
      )

      val subtitleBaseBottom = PlayerSubtitleStyle.baseBottom(height, insets.bottom)
      val subtitleRaisedBottom = chromeBottomPadding + (if (inlineSideTimes) 104 else 124) + (if (stackTitleAndTools) 48 else 0)
      val subtitleFontSize = PlayerSubtitleStyle.fontSize(width)
      val chromeIconSize = if (tablet) 20.0 else 18.0
      val seekButtonSize = if (tablet) 72.0 else if (landscape) 64.0 else 56.0
      val playButtonSize = if (tablet) 96.0 else if (landscape) 88.0 else 76.0
      val transportGap = max(
        0.0,
        min(if (tablet) 80.0 else if (landscape) 60.0 else 32.0, (contentWidth - seekButtonSize * 2 - playButtonSize) / 2),
      )
      val skipAnchor = PlayerSkipAnchor(
        height = height,
        tablet = tablet,
        trailing = horizontalInset,
        chromeTop = subtitleRaisedBottom,
      )
      return PlayerLayoutMetrics(
        gutter = gutter,
        topPadding = topPadding,
        bottomPadding = bottomPadding,
        chromeBottomPadding = chromeBottomPadding,
        horizontalInset = horizontalInset,
        landscape = landscape,
        tablet = tablet,
        inlineSideTimes = inlineSideTimes,
        stackTitleAndTools = stackTitleAndTools,
        titleFontSize = titleFontSize,
        titleLineHeight = titleLineHeight,
        titleMaxLines = titleMaxLines,
        drawerWidth = drawerWidth,
        drawerSizes = drawerSizes,
        drawerTopInset = drawerTopInset,
        drawerBottomInset = drawerBottomInset,
        drawerTrailingInset = drawerTrailingInset,
        drawerTrailingRadius = drawerTrailingRadius,
        subtitleBaseBottom = subtitleBaseBottom,
        subtitleRaisedBottom = subtitleRaisedBottom,
        subtitleFontSize = subtitleFontSize,
        chromeButtonSize = chromeButtonSize,
        chromeIconSize = chromeIconSize,
        seekButtonSize = seekButtonSize,
        playButtonSize = playButtonSize,
        transportGap = transportGap,
        skipAnchor = skipAnchor,
      )
    }

    /**
     * Display corner radii in points, keyed by the portrait screen size. UIKit
     * has no public API for this value. Sizes shared by models use the smaller radius.
     */
    internal val iPhoneDisplayRadii: Map<String, Double> = mapOf(
      "375x812" to 39.0, "414x896" to 39.0, "360x780" to 44.0, "390x844" to 47.33, "428x926" to 53.33,
      "393x852" to 55.0, "430x932" to 55.0, "402x874" to 62.0, "420x912" to 62.0, "440x956" to 62.0,
    )

    public fun displayCornerRadius(width: Double, height: Double, insets: PlayerInsets): Double {
      val key = "${swiftRound(min(width, height)).toInt()}x${swiftRound(max(width, height)).toInt()}"
      // a new iphone with a sensor housing still has rounded corners.
      return iPhoneDisplayRadii[key]
        ?: if (maxOf(insets.top, insets.bottom, insets.leading, insets.trailing) >= 44) 55.0 else 0.0
    }

    /** The loading wordmark box: the larger of 80% of the short side and 55% of the width (up to 560 points), and up to 26% of the height (up to 140). */
    public fun loadingWordmarkSlot(width: Double, height: Double): app.navigator.core.Size {
      val shortSide = min(width, height)
      return app.navigator.core.Size(min(max(shortSide * 0.8, width * 0.55), 560.0), min(height * 0.26, 140.0))
    }
  }
}

/**
 * The web default subtitle look: white Sunghyun Sans Medium, sized by the
 * viewport width, with a black outline and no box.
 */
public object PlayerSubtitleStyle {
  public const val fontName: String = "SunghyunSans-Medium"
  public const val lineHeight: Double = 1.4
  public const val outlineWidth: Double = 1.5
  public const val maxWidthFraction: Double = 0.9

  /** The optional box behind the text: its padding and corner radius, as shares of the text size. */
  public const val boxPaddingX: Double = 0.4
  public const val boxPaddingY: Double = 0.15
  public const val boxRadius: Double = 0.25

  public fun fontSize(width: Double): Double = max(18.0, min(30.0, width * 0.021))

  /**
   * How far above the window bottom cues rest while the chrome is hidden:
   * 6% of the height, and at least 12 points above the home indicator.
   * The web's 10% sat too high on tall windows, most of all on tablets.
   */
  public fun baseBottom(height: Double, bottomInset: Double = 0.0): Double =
    max(bottomInset + 12, swiftRound(height * 0.06))

  /** Space between a lifted cue and the top of the visible bottom chrome. */
  public const val chromeGap: Double = 12.0

  /**
   * How far above the window bottom cues sit while the chrome shows.
   * [visibleChromeTops] are the distances from the window bottom to the top
   * of what the viewer sees: the title text and the utility circles. Their
   * layout boxes carry touch target slack, so the chrome's own box would
   * push cues up to the transport buttons. The fixed [estimate] is used
   * only until the chrome is measured.
   */
  public fun raisedBottom(visibleChromeTops: List<Double>, estimate: Double): Double {
    val top = visibleChromeTops.filter { it > 0 }.maxOrNull() ?: return estimate
    return top + chromeGap
  }

  /** Eight evenly spaced offsets for the exterior half of the web's stroke. */
  public val outlineOffsets: List<Point> = outlineOffsets(outlineWidth)

  /**
   * Eight copies around the glyphs draw a stroke of [width] points, the
   * web's `-webkit-text-stroke`. A zero width draws none.
   */
  public fun outlineOffsets(width: Double): List<Point> {
    if (width <= 0) return emptyList()
    return (0 until 8).map { index ->
      val radians = index * PI / 4
      val radius = width / 2
      Point(cos(radians) * radius, sin(radians) * radius)
    }
  }
}

/**
 * Where a resting thumb lands: the skip pill and the Up Next play button
 * sit here, and stay put when the chrome shows or hides.
 *
 * A phone held in landscape pivots at its bottom corners, so the thumb
 * rests on the trailing side about a third of the height up. A tablet is
 * much taller, so the same share put the pill near the middle of the
 * picture. On a tablet it sits low instead, about 20 % up, just above the
 * chrome, where streaming apps put it. The share follows the window height
 * between the two, so split screen and small windows land in between. The anchor always clears the chrome (the title
 * and utility row above the timeline) and never passes the vertical center.
 */
public data class PlayerSkipAnchor(
  /** From the window bottom to the control's vertical center. */
  val centerFromBottom: Double,
  /** From the window's trailing edge to the control's trailing edge. */
  val trailing: Double,
  /** The visible capsule's height. */
  val pillHeight: Double,
  /** The touch target's height around the capsule. */
  val touchHeight: Double,
  val fontSize: Double,
  /** The chevrons glyph's box; the glyph is 10/24 of it tall. */
  val iconSize: Double,
  /** Stroke width on Lucide's 24-point grid, heavier than the default 2 to match the semibold label. */
  val iconStroke: Double,
) {
  public companion object {
    /** The share of the height on a short (phone) window, up to 430 points. */
    public const val shortShare: Double = 0.32

    /** The share on a tall (tablet) window, from 744 points. */
    public const val tallShare: Double = 0.20
    public const val shortHeight: Double = 430.0
    public const val tallHeight: Double = 744.0

    /**
     * The Swift initializer.
     *
     * @param chromeTop from the window bottom to just above the chrome's
     *   title and utility row while it shows.
     */
    public operator fun invoke(height: Double, tablet: Boolean, trailing: Double, chromeTop: Double): PlayerSkipAnchor {
      // a tablet is seen from farther away: scale by about the title's
      // ratio (28 / 22 points), so the pill reads as a main control.
      val scale = if (tablet) 1.2 else 1.0
      val pillHeight = swiftRound(40 * scale)
      val progress = min(1.0, max(0.0, (height - shortHeight) / (tallHeight - shortHeight)))
      val share = shortShare + (tallShare - shortShare) * progress
      val lowest = chromeTop + pillHeight / 2
      val highest = height / 2 - pillHeight / 2
      return PlayerSkipAnchor(
        centerFromBottom = swiftRound(min(max(height * share, lowest), highest)),
        trailing = trailing,
        pillHeight = pillHeight,
        touchHeight = max(48.0, pillHeight + 8),
        fontSize = swiftRound(15 * scale),
        iconSize = swiftRound(22 * scale),
        iconStroke = 2.25,
      )
    }
  }
}

/** Swift's `rounded()`: half away from zero, unlike Kotlin's half-even `Math.rint`. */
private fun swiftRound(value: Double): Double =
  if (value >= 0) kotlin.math.floor(value + 0.5) else -kotlin.math.floor(-value + 0.5)
