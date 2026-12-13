package app.navigator.core

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Layout numbers for the stream (version) page. Ports of
 * `mobile/lib/stream-screen.ts`, `stream-tablet-layout.ts` and
 * `stream-page-motion.ts`, from the window size, never the device.
 */
public object StreamLayout {
  /** The single-column page: a centered column at most 760 points wide. */
  public data class Column(
    val gutter: Double,
    val contentWidth: Double,
    /** Leading and trailing padding that centers the column in the safe width. */
    val sidePadding: Double,
    val artworkHeight: Double,
    val toolbar: ArtworkToolbar,
  )

  public fun column(
    safeWidth: Double,
    height: Double,
    topInset: Double,
    hasArtwork: Boolean,
    fontScale: Double = 1.0,
    tablet: Boolean,
  ): Column {
    val width = max(1.0, safeWidth)
    val gutter = if (width >= 720) 32.0 else 16.0
    val contentWidth = min(760.0, max(1.0, width - gutter * 2))
    val toolbar = ArtworkToolbar(topInset = topInset, fontScale = fontScale, gutter = gutter, tablet = tablet)
    val artworkHeight = if (hasArtwork) {
      max(toolbar.height + (if (height < 500) 80 else 120), minOf(320.0, width * 0.62, height * 0.45))
    } else {
      toolbar.height + 96
    }
    return Column(
      gutter = gutter,
      contentWidth = contentWidth,
      sidePadding = (width - contentWidth) / 2,
      artworkHeight = artworkHeight,
      toolbar = toolbar,
    )
  }

  /** The movie wordmark slot, which fits the shorter stream header. */
  public fun movieWordmark(contentWidth: Double, roomy: Boolean, windowHeight: Double, aspect: Double?, bounds: WordmarkBounds?): Size {
    val optical = Wordmark.opticalAspect(aspect = aspect, bounds = bounds)
    val wide = (optical ?: 0.0) >= 3
    val maxWidth = max(
      1.0,
      min(contentWidth * (if (wide) 0.92 else 0.88), if (roomy) (if (wide) 400.0 else 360.0) else (if (wide) 380.0 else 300.0)),
    )
    val maxHeight = if (windowHeight < 500) 64.0 else if (roomy) (if (wide) 112.0 else 100.0) else (if (wide) 96.0 else 84.0)
    if (optical == null) return Size(width = maxWidth, height = maxHeight)
    val height = min(maxHeight, maxWidth / optical)
    return Size(width = height * optical, height = height)
  }

  /** The iPad split: a fixed identity column and the results column. */
  public data class TabletColumns(
    val leftWidth: Double,
    val rightWidth: Double,
    val gap: Double,
    val inset: Double,
  )

  /** Whether Show results and Clear sit side by side, and the width Clear takes. */
  public data class FilterActions(val inline: Boolean, val clearWidth: Double)

  /**
   * Two columns on a roomy, tall window (an iPad, not a phone turned
   * sideways); nil for the single column.
   */
  public fun tabletColumns(safeWidth: Double, availableHeight: Double, fontScale: Double = 1.0, tablet: Boolean): TabletColumns? {
    val scale = max(1.0, fontScale)
    if (!tablet || availableHeight < 280 * scale || safeWidth < 720 * scale) return null
    // the widest windows have spare width, so the gap grows past the
    // outer margin and the two columns read as separate groups
    val gap = if (safeWidth >= 1200) 88.0 else if (safeWidth >= 1000) 56.0 else if (safeWidth >= 834) 40.0 else 24.0
    val available = safeWidth - 64 - gap
    val left = minOf(400.0, available - 380, max(236.0, (available * 0.4).schoolRounded()))
    val right = min(760.0, available - left)
    return TabletColumns(leftWidth = left, rightWidth = right, gap = gap, inset = (safeWidth - left - right - gap) / 2)
  }

  /** Synopsis lines that fit under the iPad identity. Movies keep at most six. */
  public fun tabletSynopsisLines(
    availableHeight: Double,
    titleHeight: Double,
    fontScale: Double,
    movie: Boolean,
    showsFallbackLabel: Boolean,
  ): Int {
    val scale = max(1.0, fontScale)
    val spacing = 16 + (if (showsFallbackLabel) 16 + 20 * scale else 0.0)
    val lines = max(0, floor((availableHeight - titleHeight - spacing) / (23 * scale)).toInt())
    return if (movie) min(6, lines) else lines
  }

  /** Show results and Clear side by side when both labels fit. */
  public fun filterActions(contentWidth: Double, fontScale: Double): FilterActions {
    val scale = max(1.0, fontScale)
    return FilterActions(inline = fontScale <= 1.2 && contentWidth >= 340 * scale, clearWidth = ceil(88 * scale))
  }
}

/** Stream format artwork keys, as `stream-format-logo.tsx` names them. */
public object StreamFormat {
  /**
   * The artwork for a badge or filter option, if there is one: an asset
   * suffix such as "dolby-vision", or "dd" and "dd+" for the drawn
   * Dolby Digital mark.
   */
  public fun logoKey(format: String): String? {
    val normalized = format.lowercase().split(unicodeWhitespace).filter { it.isNotEmpty() }.joinToString("-")
    val aliases = mapOf("blu-ray" to "bluray", "dolby-atmos" to "atmos", "hdr10+" to "hdr10plus", "dts:x" to "dts-x")
    val key = aliases[normalized] ?: normalized
    val logos = setOf("bluray", "dvd", "dolby-vision", "hdr10plus", "atmos", "truehd", "dts-x", "imax", "av1", "dd", "dd+")
    return if (key in logos) key else null
  }

  /** Point size of each logo at the default text size (compact badges use 80%). */
  public fun logoSize(key: String): Size? =
    when (key) {
      "bluray" -> Size(width = 37.0, height = 20.0)
      "dvd" -> Size(width = 36.0, height = 16.0)
      "dolby-vision", "atmos" -> Size(width = 52.0, height = 52 * 138 / 372.0)
      "hdr10plus" -> Size(width = 63.0, height = 14.0)
      "truehd" -> Size(width = 74.0, height = 18.0)
      "dts-x" -> Size(width = 49.0, height = 16.0)
      "imax" -> Size(width = 68.0, height = 68 * 95 / 500.0)
      "av1" -> Size(width = 32.0, height = 18.0)
      else -> null
    }
}


// android's icu regex rejects the (?U) flag; icuPattern already reads \s as unicode there.
private val unicodeWhitespace: Regex = icuPattern("\\s+").toRegex()
