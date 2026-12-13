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
   * The bottom padding of the chrome stack. With inline times, the
   * timeline row's 44-point touch area reaches past the drawn track and
   * times, so the row starts lower and its visible bottom lands on
   * `bottomPadding`. The touch area never enters the bottom safe area.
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
     * Half of the timeline's 44-point touch row, less the half height of
     * what it draws (the 13-point times, about 16 points tall).
     */
    public const val inlineTimelineSlack: Double = 14.0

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
      // a tablet uses one 32-point margin on every edge, the same as its
      // bottom margin above the home indicator, so the corners balance.
      val gutter = if (tablet) 32.0 else if (landscape) 32.0 else 16.0
      // one horizontal margin on both edges, so a cutout on one side does not
      // push the title and timeline off center under the transport.
      val horizontalInset = maxOf(insets.leading, insets.trailing, gutter)
      val safeWidth = max(1.0, width - insets.leading - insets.trailing)
      val contentWidth = max(1.0, width - horizontalInset * 2)
      val inlineSideTimes = contentWidth >= 520 && fontScale <= 1.3
      val stackTitleAndTools = !landscape && (contentWidth < 340 || fontScale > 1.3)
      val titleFontSize = if (tablet) 28.0 else 22.0
      val titleLineHeight = if (tablet) 34.0 else 28.0
      val titleMaxLines = if (landscape && !tablet) 1 else 2
      val chromeButtonSize = if (tablet) 40.0 else 36.0
      // the top bar's circles sit inside 48-point touch targets. on a
      // tablet the circle's top edge lands on the gutter, as its side does.
      val circleSlack = (48 - chromeButtonSize) / 2
      val topPadding = if (tablet) {
        max(insets.top + 8, gutter) - circleSlack
      } else if (landscape) {
        max(insets.top + 2, 20.0)
      } else {
        max(insets.top + 6, 14.0)
      }
      val bottomPadding = if (tablet) {
        max(insets.bottom + 12, 32.0)
      } else if (landscape) {
        max(insets.bottom + 8, 24.0)
      } else {
        max(insets.bottom + 12, 24.0)
      }
      val chromeBottomPadding = if (inlineSideTimes) max(insets.bottom, bottomPadding - inlineTimelineSlack) else bottomPadding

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
      // a tablet drawer holds long track names and larger chapter frames
      // without wrapping, so it is wider than the phone's. a landscape
      // phone gives the drawer 42% of its safe width, so a track name such
      // as "English - Dolby Digital+ 5.1" fits on one line and the picture
      // keeps more than half the screen.
      val drawerWidth = minOf(
        drawerAvailable,
        if (tablet) 420.0 else 360.0,
        max(260.0, swiftRound(safeWidth * (if (landscape) 0.42 else 0.86))),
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
 * held by its sides, so the thumb rests higher, about 40 % up. The share
 * follows the window height between the two, so split screen and small
 * windows land in between. The anchor always clears the chrome (the title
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
    public const val tallShare: Double = 0.40
    public const val shortHeight: Double = 430.0
    public const val tallHeight: Double = 744.0

    /**
     * The Swift initializer.
     *
     * @param chromeTop from the window bottom to just above the chrome's
     *   title and utility row while it shows.
     */
    public operator fun invoke(height: Double, tablet: Boolean, trailing: Double, chromeTop: Double): PlayerSkipAnchor {
      // a tablet scales by the transport's ratio (72 / 64 points).
      val scale = if (tablet) 1.125 else 1.0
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
