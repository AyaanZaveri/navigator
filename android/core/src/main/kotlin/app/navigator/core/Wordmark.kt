package app.navigator.core

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlinx.serialization.Serializable

/** The visible ink of a title logo, as fractions of its image canvas. */
@Serializable
data class WordmarkBounds(
  val left: Double,
  val top: Double,
  val width: Double,
  val height: Double,
) {
  /** Out-of-range or degenerate bounds fall back to the full canvas. */
  internal val normalized: WordmarkBounds
    get() {
      val values = listOf(left, top, width, height)
      if (!values.all { it.isFinite() } || left < 0 || top < 0 || width < 0.01 || height < 0.01 ||
        left + width > 1 + 1e-9 || top + height > 1 + 1e-9
      ) {
        return full
      }
      return this
    }

  companion object {
    val full: WordmarkBounds = WordmarkBounds(left = 0.0, top = 0.0, width = 1.0, height = 1.0)
  }
}

/**
 * What the app learns from one decoded logo: where its ink is and whether it
 * needs a soft outline on light artwork.
 *
 * Swift takes `highlightLuminance: nil` to mean "same as luminance"; here
 * leave the argument out for that.
 */
data class WordmarkAnalysis(
  /** Pixel aspect ratio of the whole canvas, width over height. */
  val aspect: Double,
  val bounds: WordmarkBounds,
  /** Average opacity over the whole canvas, 0...1. */
  val coverage: Double,
  /** Relative luminance of the visible ink, 0...1. */
  val luminance: Double,
  /**
   * Share of the clearly visible ink that carries a real color (chroma
   * above `Wordmark.colorfulChroma`), 0...1. A white, gray or cream logo
   * is near 0; a gold or red one is near 1.
   */
  val colorfulShare: Double = 0.0,
  /**
   * Relative luminance of the brightest tenth of the visible ink, 0...1:
   * the highlights of a metallic logo, which vanish on white first.
   */
  val highlightLuminance: Double = luminance,
  /**
   * Where any visible pixel is, thin details included. Outside it the
   * canvas is empty, so `fit` may push that part off the slot.
   */
  val extent: WordmarkBounds = WordmarkBounds.full,
) {
  /** Width over height of the visible ink, not the padded canvas. */
  val opticalAspect: Double
    get() = Wordmark.opticalAspect(aspect = aspect, bounds = bounds) ?: aspect
}

/**
 * Logo fitting from the mobile app (`lib/detail-presentation.ts` and
 * `lib/wordmark-alpha.ts`). The mobile app estimates the ink from a
 * ThumbHash; the native app measures the decoded logo itself.
 */
object Wordmark {
  /** Mobile measures at most 400 by 400 pixels. Callers downsample first. */
  const val maxMeasuredPixels: Int = 400 * 400

  /**
   * Measures a premultiplied RGBA8 buffer. Returns null for an empty or
   * invalid buffer. Bytes are read unsigned; `threshold` is 0...255.
   */
  fun analyze(rgba: ByteArray, width: Int, height: Int, threshold: Int = 32): WordmarkAnalysis? {
    if (width <= 0 || height <= 0 || rgba.size < width * height * 4) return null
    val alpha = ByteArray(width * height)
    var red = 0.0
    var green = 0.0
    var blue = 0.0
    var opacity = 0.0
    var visible = 0
    var colorful = 0
    // Luminance of visible ink in 100 bins, for the highlight percentile.
    val bins = IntArray(100)
    for (index in 0 until width * height) {
      val a = rgba[index * 4 + 3].toInt() and 0xFF
      alpha[index] = rgba[index * 4 + 3]
      val r = rgba[index * 4].toInt() and 0xFF
      val g = rgba[index * 4 + 1].toInt() and 0xFF
      val b = rgba[index * 4 + 2].toInt() and 0xFF
      red += r
      green += g
      blue += b
      opacity += a
      // Chroma, not HSL saturation: saturation calls cream and pale
      // tints "saturated", and pixels blended toward transparent or
      // neutral always measure lower chroma than the color they came
      // from (the rule from Portalhop's logo pass).
      if (a < 128) continue
      visible += 1
      val chroma = (maxOf(r, g, b) - minOf(r, g, b)).toDouble() / a
      if (chroma > colorfulChroma) colorful += 1
      val pixel = relativeLuminance(red = r.toDouble() / a, green = g.toDouble() / a, blue = b.toDouble() / a)
      bins[min(99, (pixel * 100).toInt())] += 1
    }
    var highlight: Double? = null
    if (visible > 0) {
      // The bin where the brightest 10% of the ink begins.
      var above = 0
      for (bin in 99 downTo 0) {
        above += bins[bin]
        if (above.toDouble() >= visible.toDouble() * 0.1) {
          highlight = (bin + 0.5) / 100
          break
        }
      }
    }
    val coverage = opacity / (width * height).toDouble() / 255
    // Premultiplied sums over total alpha give the average ink color, 0...1.
    val luminance =
      if (opacity > 0) {
        relativeLuminance(red = red / opacity, green = green / opacity, blue = blue / opacity)
      } else {
        0.0
      }
    return WordmarkAnalysis(
      aspect = width.toDouble() / height.toDouble(),
      bounds = alphaBounds(alpha = alpha, width = width, height = height, threshold = threshold) ?: WordmarkBounds.full,
      coverage = coverage,
      luminance = luminance,
      colorfulShare = if (visible > 0) colorful.toDouble() / visible.toDouble() else 0.0,
      highlightLuminance = highlight ?: luminance,
      extent = alphaExtent(alpha = alpha, width = width, height = height, threshold = threshold) ?: WordmarkBounds.full,
    )
  }

  /**
   * Bounds of the visible ink. A row or column counts when a few pixels
   * are clearly visible, so faint glows and stray pixels do not. Bytes are
   * read unsigned; `threshold` is 0...255.
   */
  fun alphaBounds(alpha: ByteArray, width: Int, height: Int, threshold: Int = 32): WordmarkBounds? =
    alphaRange(
      alpha, width, height, threshold,
      rowMinimum = max(1, swiftRounded(width.toDouble() * 0.005).toInt()),
      columnMinimum = max(1, swiftRounded(height.toDouble() * 0.01).toInt()),
    )

  /** Bounds of every visible pixel, down to a single one. */
  fun alphaExtent(alpha: ByteArray, width: Int, height: Int, threshold: Int = 32): WordmarkBounds? =
    alphaRange(alpha, width, height, threshold, rowMinimum = 1, columnMinimum = 1)

  private fun alphaRange(
    alpha: ByteArray,
    width: Int,
    height: Int,
    threshold: Int,
    rowMinimum: Int,
    columnMinimum: Int,
  ): WordmarkBounds? {
    if (width <= 0 || height <= 0 || alpha.size < width * height) return null
    val rows = IntArray(height)
    val columns = IntArray(width)
    for (y in 0 until height) {
      for (x in 0 until width) {
        if ((alpha[y * width + x].toInt() and 0xFF) >= threshold) {
          rows[y] += 1
          columns[x] += 1
        }
      }
    }

    fun range(counts: IntArray, minimum: Int): IntRange? {
      val start = counts.indexOfFirst { it >= minimum }
      val end = counts.indexOfLast { it >= minimum }
      if (start < 0 || end < 0) return null
      return start..end
    }
    val vertical = range(rows, rowMinimum) ?: return null
    val horizontal = range(columns, columnMinimum) ?: return null
    return WordmarkBounds(
      left = horizontal.first.toDouble() / width,
      top = vertical.first.toDouble() / height,
      width = (horizontal.last - horizontal.first + 1).toDouble() / width,
      height = (vertical.last - vertical.first + 1).toDouble() / height,
    )
  }

  /** Width over height of the visible ink. */
  fun opticalAspect(aspect: Double?, bounds: WordmarkBounds?): Double? {
    if (aspect == null || !aspect.isFinite() || aspect <= 0) return null
    val visible = (bounds ?: WordmarkBounds.full).normalized
    val optical = aspect * (visible.width / visible.height)
    return if (optical.isFinite() && optical > 0) optical else aspect
  }

  /**
   * Places the whole logo image so its visible ink fits the slot, aligned
   * by `alignment` (0 is leading or top, 1 is trailing or bottom). The part
   * of the image inside `extent` never leaves `canvasWidth`, so thin edge
   * details stay on screen. Empty margins may leave it: some servers send
   * logos with wide empty sides, and those pushed the ink off its edge.
   * The returned frame is in the slot's coordinates and may extend past it
   * where the canvas has transparent margins.
   */
  fun fit(
    slot: Size,
    aspect: Double,
    bounds: WordmarkBounds,
    alignment: Point = Point(0.5, 0.5),
    canvasWidth: Double? = null,
    extent: WordmarkBounds = WordmarkBounds.full,
  ): Rect {
    val widthLimit = if (slot.width.isFinite() && slot.width > 0) slot.width else 1.0
    val heightLimit = if (slot.height.isFinite() && slot.height > 0) slot.height else 1.0
    val original = if (aspect.isFinite() && aspect > 0) aspect else 1.0
    val visible = bounds.normalized
    val kept = extent.normalized
    val horizontalLimit = canvasWidth?.takeIf { it.isFinite() && it > 0 } ?: widthLimit
    val height = minOf(heightLimit / visible.height, widthLimit / (original * visible.width), horizontalLimit / (original * kept.width))
    val width = height * original
    val visibleWidth = width * visible.width
    val visibleHeight = height * visible.height

    fun clamp(value: Double): Double = if (value.isFinite()) max(0.0, min(1.0, value)) else 0.5
    val x = clamp(alignment.x)
    val canvasLeft = (widthLimit - horizontalLimit) * x
    val minLeft = canvasLeft - width * kept.left
    val maxLeft = canvasLeft + horizontalLimit - width * (kept.left + kept.width)
    val opticalLeft = (widthLimit - visibleWidth) * x - width * visible.left
    return Rect(
      x = max(minLeft, min(maxLeft, opticalLeft)),
      y = (heightLimit - visibleHeight) * clamp(alignment.y) - height * visible.top,
      width = width,
      height = height,
    )
  }

  /**
   * How strongly a logo's height follows its shape. At 0 every logo has
   * the same height, so square marks look tiny beside long ones. At 0.5
   * every logo covers the same area, so long marks look thin. In between,
   * long and short logos read at about the same size.
   */
  internal const val opticalSizeExponent: Double = 0.4

  /**
   * The visible ink height for a logo of `aspect` (visible width over
   * height): `reference` at a 4:1 mark, taller for narrower marks and
   * shorter for wider ones, within `minimum...maximum`. Callers still cap
   * the width; `fit` then shrinks the logo to the slot.
   */
  fun opticalHeight(aspect: Double, reference: Double, minimum: Double, maximum: Double): Double {
    if (!aspect.isFinite() || aspect <= 0) return reference
    val height = reference * (aspect / 4).pow(-opticalSizeExponent)
    return max(minimum, min(maximum, height))
  }

  /**
   * The title page wordmark slot, sized by `opticalHeight` so long and
   * short logos look alike, and capped by the column width.
   */
  fun detailSize(availableWidth: Double, roomy: Boolean, aspect: Double?, bounds: WordmarkBounds?): Size {
    val safeWidth = if (availableWidth.isFinite()) max(1.0, availableWidth) else 1.0
    val maxWidth = min(safeWidth * 0.92, if (roomy) 480.0 else 400.0)
    val maxHeight = if (roomy) 120.0 else 100.0
    val optical = opticalAspect(aspect = aspect, bounds = bounds) ?: return Size(maxWidth, maxHeight)
    val height =
      min(
        opticalHeight(aspect = optical, reference = if (roomy) 104.0 else 76.0, minimum = 1.0, maximum = maxHeight),
        maxWidth / optical,
      )
    return Size(height * optical, height)
  }

  /**
   * The logo size on a 2:3 poster card `cardWidth` wide, sized by
   * `opticalHeight` so a long mark and a stacked one look alike. Long
   * marks stop at 80% of the card width; stacked marks stop at 34% of
   * the width in height.
   */
  fun posterCardSize(cardWidth: Double, aspect: Double?, bounds: WordmarkBounds?): Size {
    val width = if (cardWidth.isFinite()) max(1.0, cardWidth) else 1.0
    val maxWidth = width * 0.8
    val maxHeight = width * 0.34
    val optical = opticalAspect(aspect = aspect, bounds = bounds) ?: return Size(maxWidth, maxHeight)
    val height =
      min(opticalHeight(aspect = optical, reference = width * 0.21, minimum = 1.0, maximum = maxHeight), maxWidth / optical)
    return Size(height * optical, height)
  }

  /**
   * The logo's ink size on the player's loading screen, sized by
   * `opticalHeight` like the title page and capped by `slot`.
   */
  // reference is 18% of the short side (72 pt on a landscape phone, at
  // most 112): big enough to read as the title, not as a loader.
  fun playerLoadingSize(slot: Size, shortSide: Double, aspect: Double?, bounds: WordmarkBounds?): Size {
    val maxWidth = max(1.0, slot.width)
    val maxHeight = max(1.0, slot.height)
    val reference = min(max(1.0, shortSide) * 0.18, 112.0)
    val optical =
      opticalAspect(aspect = aspect, bounds = bounds)
        ?: return Size(maxWidth, min(maxHeight, reference))
    val height = min(opticalHeight(aspect = optical, reference = reference, minimum = 1.0, maximum = maxHeight), maxWidth / optical)
    return Size(height * optical, height)
  }

  /** The chroma (0...1) above which a pixel counts as colored. */
  const val colorfulChroma: Double = 0.15

  /**
   * How a logo draws over the surface behind it: the white wash in
   * light mode, or dark artwork, a dark card or the dark page.
   */
  enum class Treatment {
    /** As it is: marks that already contrast, colored marks, opaque tiles. */
    none,

    /**
     * A colorless logo with its lightness inverted. In light mode a
     * pale one (white, gray, cream) draws in near-black ink like the
     * text around it, and its dark drop shadow turns into a pale glow
     * that disappears on white. On a dark surface a near-black one
     * draws in white.
     */
    ink,
  }

  /** Below this share of colored ink a pale logo counts as colorless. */
  internal const val inkColorfulShare: Double = 0.05

  /** Ink at least this bright (white is 1) is inverted. */
  internal const val inkLuminance: Double = 0.45

  /**
   * On a dark surface, ink at most this bright is inverted, if its
   * brightest tenth stays below `darkInkHighlight` too. A mid-gray or
   * two-tone logo keeps its look.
   */
  internal const val darkInkLuminance: Double = 0.08
  internal const val darkInkHighlight: Double = 0.2

  fun treatment(analysis: WordmarkAnalysis?, light: Boolean): Treatment {
    if (analysis == null || !(analysis.coverage > 0) || !(analysis.coverage < 0.95) ||
      !(analysis.colorfulShare < inkColorfulShare)
    ) {
      return Treatment.none
    }
    if (light) return if (analysis.luminance >= inkLuminance) Treatment.ink else Treatment.none
    return if (analysis.luminance <= darkInkLuminance && analysis.highlightLuminance <= darkInkHighlight) {
      Treatment.ink
    } else {
      Treatment.none
    }
  }

  /**
   * True for a logo light mode replaces with the title's plain logo when
   * it has one: any logo that is not already one color. A colored logo
   * with no plain version draws as it is.
   */
  fun wantsPlainVariant(analysis: WordmarkAnalysis?): Boolean {
    if (analysis == null || !(analysis.coverage > 0) || !(analysis.coverage < 0.95)) return false
    return treatment(analysis, light = true) == Treatment.none && !isPlain(analysis)
  }

  /**
   * True for a one-color logo the light-mode wash can show cleanly: all
   * white (drawn as near-black ink) or already near-black. TMDB often
   * lists one beside a title's colored logos.
   */
  fun isPlain(analysis: WordmarkAnalysis?): Boolean {
    if (analysis == null || !(analysis.coverage > 0) || !(analysis.coverage < 0.95) ||
      !(analysis.colorfulShare < inkColorfulShare)
    ) {
      return false
    }
    return analysis.luminance >= inkLuminance || analysis.highlightLuminance <= 0.08
  }

  /** WCAG relative luminance of an sRGB color given in 0...1. */
  internal fun relativeLuminance(red: Double, green: Double, blue: Double): Double {
    fun linear(channel: Double): Double {
      val value = min(1.0, max(0.0, channel))
      return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
  }

  /** Swift's `rounded()`: halves round away from zero. */
  private fun swiftRounded(value: Double): Double = if (value >= 0) floor(value + 0.5) else ceil(value - 0.5)
}
