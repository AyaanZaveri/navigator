package app.navigator.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.truncate
import kotlin.random.Random

/**
 * Layout numbers for the title page (movie and series). Ports of
 * `mobile/lib/detail-presentation.ts`, `collapsible-header.ts`,
 * `cast-credits.ts` and `episode-card.ts`, measured in points from the
 * window size, never the device.
 */
public object TitleLayout {
  /** The collapsed header's logo slot: its inset from each side and its size. */
  public data class CompactWordmark(val inset: Double, val width: Double, val height: Double)

  /** Roomy title pages start at 720 points of usable width. */
  public fun isRoomy(width: Double): Boolean = width >= 720

  /**
   * A roomy window that is also tall (an iPad in either orientation, not a
   * phone turned sideways). It puts the compact title and Back control on
   * the leading edge, as the mobile iPad layout does.
   */
  public fun isTablet(width: Double, height: Double): Boolean = width >= 720 && height >= 600

  /** The page gutter: 16 below 720 points, 32 from 720, 40 from 1000 and 48 from 1280. */
  public fun gutter(width: Double): Double = when {
    width >= 1280 -> 48.0
    width >= 1000 -> 40.0
    width >= 720 -> 32.0
    else -> 16.0
  }

  /**
   * The backdrop height above the identity (wordmark) gap. Tall compact
   * windows get more artwork.
   */
  public fun artworkHeight(width: Double, height: Double, roomy: Boolean): Double {
    if (roomy) return min(520.0, max(260.0, min(height * 0.55, width * 0.52)))
    val compact = min(400.0, max(288.0, width * 0.96))
    if (height <= width) return compact
    return max(compact, minOf(480.0, width * 1.16, height * 0.54))
  }

  /** On tall roomy windows the fade runs past the wordmark without moving it. */
  public fun artworkOverlap(roomy: Boolean, height: Double): Double = if (roomy && height >= 600) 48.0 else 0.0

  /** Space between the wordmark and the facts below it. */
  public fun identityGap(roomy: Boolean): Double = if (roomy) 30.0 else 26.0

  /**
   * The collapsed header's logo slot. It clears the 48-point Back control
   * and its 12-point gap, and keeps the same room on both sides so the
   * logo stays centered. [trailingControl] is the width of the control
   * across from Back: the account pill is wider than Back when it holds
   * Ask too, and a wide logo ran under it. A leading (tablet) title is
   * not centered and ends far before the pill, so it clears Back only. The
   * height follows the logo's shape (`Wordmark.opticalHeight`): a 4:1
   * mark is 38 points tall on phones, a square stacked mark grows to the
   * 44-point Back control, and a very long mark shrinks to fit the width.
   */
  public fun compactWordmark(
    safeWidth: Double,
    gutter: Double,
    roomy: Boolean,
    aspect: Double?,
    bounds: WordmarkBounds?,
    leadingTablet: Boolean,
    trailingControl: Double = 48.0,
  ): CompactWordmark {
    val inset = gutter + (if (leadingTablet) 48.0 else max(48.0, trailingControl)) + 12
    val maxWidth = if (leadingTablet) 280.0 else if (roomy) 360.0 else 300.0
    val width = max(1.0, min(safeWidth - 2 * inset, maxWidth))
    val reference = if (leadingTablet) 30.0 else 38.0
    val maximum = if (leadingTablet) 36.0 else 44.0
    val optical = Wordmark.opticalAspect(aspect = aspect, bounds = bounds) ?: return CompactWordmark(inset, width, reference)
    return CompactWordmark(inset, width, Wordmark.opticalHeight(aspect = optical, reference = reference, minimum = 20.0, maximum = maximum))
  }

  /** The width of the content column (facts, actions, synopsis). */
  public fun contentMaxWidth(roomy: Boolean): Double? = if (roomy) 680.0 else null

  /** The width of the Play row. */
  public fun actionsMaxWidth(roomy: Boolean): Double? = if (roomy) 460.0 else null
}

/**
 * The floating header over title artwork: Back on the leading edge and the
 * compact title that fades in once the large wordmark scrolls under it.
 */
public data class ArtworkToolbar private constructor(
  val paddingTop: Double,
  val paddingBottom: Double,
  val height: Double,
  val backGutter: Double,
) {
  /** How far the toolbar surface and the compact title have faded in, each from 0 to 1. */
  public data class Progress(val surface: Double, val title: Double)

  public companion object {
    /** The iPadOS floating tab bar: 8 points below the status bar, 44 tall. */
    public const val tabBarTopGap: Double = 8.0
    public const val tabBarHeight: Double = 44.0

    /**
     * Half the width of the three-tab floating bar (about 270 points),
     * with room for larger text.
     */
    public const val tabBarHalfWidth: Double = 150.0

    /**
     * The floating tab bar's top edge from the top of the window. iPadOS
     * 26 reports a 24-point status bar and puts the bar 8 points under it;
     * iPadOS 27 reports 32 points and puts the bar right at that edge.
     */
    public fun tabBarTop(windowTopInset: Double): Double =
      min(windowTopInset + tabBarTopGap, max(windowTopInset, 32.0))

    /**
     * `tablet` moves Back toward the leading edge and lowers the controls,
     * as the mobile iPad header does.
     *
     * `windowTopInset` is the window's own top inset (the status bar). When
     * the page's `topInset` is larger, the floating tab bar sits at the top,
     * and Back moves up into the tab bar's row, as a navigation bar does on
     * iPadOS. Back then lines up with the content gutter.
     */
    public operator fun invoke(
      topInset: Double,
      fontScale: Double,
      gutter: Double,
      tablet: Boolean,
      windowTopInset: Double? = null,
      tabBarOnTop: Boolean = false,
    ): ArtworkToolbar {
      val controlHeight = max(48.0, 42 * fontScale)
      if (sharesTabBarRow(topInset = topInset, windowTopInset = windowTopInset, tablet = tablet, tabBarOnTop = tabBarOnTop) && windowTopInset != null) {
        val paddingTop = tabBarTop(windowTopInset) + (tabBarHeight - controlHeight) / 2
        val paddingBottom = 16.0
        return ArtworkToolbar(paddingTop, paddingBottom, paddingTop + controlHeight + paddingBottom, gutter)
      }
      // Room under the status bar, so the compact logo has air above it
      // once the page scrolls. The bottom padding gives the same points
      // back, so the header keeps its height.
      val topGap = if (tablet) 8.0 else 6.0
      val paddingTop = topInset + topGap
      val paddingBottom = 24 - topGap
      return ArtworkToolbar(
        paddingTop,
        paddingBottom,
        paddingTop + controlHeight + paddingBottom,
        if (tablet) min(gutter, 16.0) else gutter,
      )
    }

    /** Whether Back shares the row of the iPad floating tab bar. */
    // tabBarOnTop: the window shows ipad's floating tab bar, which a page pushed
    // under a tab root with a navigation bar does not report in its inset.
    public fun sharesTabBarRow(topInset: Double, windowTopInset: Double?, tablet: Boolean, tabBarOnTop: Boolean = false): Boolean {
      if (!tablet || windowTopInset == null) return false
      return tabBarOnTop || topInset > windowTopInset + tabBarHeight / 2
    }

    /**
     * How far the toolbar surface and the compact title have faded in, each
     * from 0 to 1, for a scroll offset and the large title's frame in the
     * scroll content. Both follow the scroll position, so they reverse
     * exactly when scrolling back.
     */
    public fun progress(scrollY: Double, titleTop: Double, titleHeight: Double, toolbarHeight: Double): Progress {
      val offset = max(0.0, scrollY)
      val contact = max(0.0, titleTop - toolbarHeight)
      val surfaceStart = max(0.0, contact - 24)
      val surfaceEnd = max(surfaceStart + 24, contact + 12)
      val titleEnd = max(contact + 24, titleTop + titleHeight - toolbarHeight)
      return Progress(
        surface = max(0.0, min(1.0, (offset - surfaceStart) / (surfaceEnd - surfaceStart))),
        title = max(0.0, min(1.0, (offset - contact) / (titleEnd - contact))),
      )
    }
  }
}

/**
 * Cast rail cells. Every cell reserves three lines of copy so the rail
 * keeps one height whatever the names and roles are.
 */
public data class CastRailLayout private constructor(
  val width: Double,
  val avatarSize: Double,
  val copyHeight: Double,
) {
  val avatarGap: Double get() = 8.0
  val textGap: Double get() = 2.0
  val lineHeight: Double get() = 19.0
  val itemGap: Double get() = 16.0
  val height: Double get() = avatarSize + avatarGap + copyHeight

  public companion object {
    public operator fun invoke(fontScale: Double, roomy: Boolean): CastRailLayout {
      val scale = max(1.0, fontScale)
      val avatarSize = if (roomy) 112.0 else 96.0
      return CastRailLayout(
        width = ceil((avatarSize + 16) * min(scale, 1.6)),
        avatarSize = avatarSize,
        copyHeight = ceil(3 * 19 * scale) + 2,
      )
    }

    /** The role gets the lines the name leaves free, at least one. */
    public fun roleLineLimit(nameLines: Int): Int = 3 - max(1, min(2, nameLines))
  }
}

/**
 * Episode card sizes: a useful preview of the next card on phones, more
 * cards on tablets, and a fixed copy area for the title, three lines of
 * synopsis and the facts.
 */
public data class EpisodeCardLayout private constructor(
  val width: Double,
  /** Where the copy starts: the artwork band above it. */
  val artworkHeight: Double,
  /** The sharp 16:9 still at the top of the card. */
  val imageHeight: Double,
  val copyHeight: Double,
  val titleLines: Int,
) {
  val height: Double get() = artworkHeight + copyHeight

  /** How many cards show, whole or in part, when a rail in a page [availableWidth] wide is at its start. */
  public fun visibleCards(availableWidth: Double): Int =
    max(1, ceil((availableWidth - TitleLayout.gutter(width = availableWidth)) / (width + gap)).toInt())

  public companion object {
    public const val gap: Double = 12.0

    public operator fun invoke(availableWidth: Double, fontScale: Double): EpisodeCardLayout {
      val roomy = availableWidth >= 720
      val preferred = if (roomy) {
        min(272.0, max(216.0, (availableWidth * 0.20).schoolRounded()))
      } else {
        min(264.0, max(216.0, (availableWidth * 0.64).schoolRounded()))
      }
      val width = max(1.0, min(preferred, availableWidth - 32))
      val scale = max(1.0, fontScale)
      val titleLines = if (scale > 1.2) 2 else 1
      val metadataLines = if (scale > 1.2) 2 else 1
      return EpisodeCardLayout(
        width = width,
        artworkHeight = max(1.0, (width * 0.46).schoolRounded()),
        imageHeight = max(1.0, (width * 9 / 16).schoolRounded()),
        copyHeight = ceil((15 + titleLines.toDouble() * 20 + 3 * 18 + metadataLines.toDouble() * 18) * scale) + 26,
        titleLines = titleLines,
      )
    }
  }
}

/**
 * The frosted glass under an episode still (`mobile/lib/episode-glass.ts`).
 * The still keeps its 16:9 frame at the top of the card; its last row is
 * extended down the card, blurred in six masked passes and veiled with a
 * neutral charcoal tint that keeps the copy readable.
 */
public object EpisodeGlass {
  public data class Layer(
    val sigma: Double,
    val start: Double,
    val end: Double,
    val saturation: Double,
  )

  /** One veil stop over the whole card: its location and alpha relative to the peak. */
  public data class VeilStop(val location: Double, val alpha: Double)

  /** The veil color (0 to 255 per channel) and its peak opacity. */
  public data class Veil(val red: Double, val green: Double, val blue: Double, val alpha: Double)

  /** Stops in the approved demo's coordinate space (a 226-point card). */
  public val layers: List<Layer> = listOf(
    Layer(sigma = 1.8, start = 0.44, end = 0.52, saturation = 1.06),
    Layer(sigma = 4.0, start = 0.49, end = 0.58, saturation = 1.08),
    Layer(sigma = 8.0, start = 0.55, end = 0.66, saturation = 1.08),
    Layer(sigma = 14.0, start = 0.62, end = 0.76, saturation = 1.08),
    Layer(sigma = 22.0, start = 0.70, end = 0.86, saturation = 1.06),
    Layer(sigma = 32.0, start = 0.79, end = 0.96, saturation = 1.05),
  )

  /** The width the demo's stops were measured on. */
  public const val referenceWidth: Double = 226.0
  internal const val referenceImageEnd: Double = (393.0 * 9 / 16) / 368

  /** Maps a demo position onto a card whose still ends at `imageEnd`. */
  public fun position(position: Double, imageEnd: Double): Double =
    if (position <= referenceImageEnd) {
      position / referenceImageEnd * imageEnd
    } else {
      imageEnd + (position - referenceImageEnd) / (1 - referenceImageEnd) * (1 - imageEnd)
    }

  /**
   * The still's share of the card height, bounded and rounded so cached
   * glass and the sharp still meet at the same edge.
   */
  public fun imageEnd(imageHeight: Double, cardHeight: Double): Double =
    max(0.12, min(0.98, (imageHeight / max(1.0, cardHeight) * 1000).schoolRounded() / 1000))

  /** Veil stops over the whole card: (location, alpha relative to the peak). */
  public fun veilStops(imageEnd: Double): List<VeilStop> {
    val stops = listOf(0.0, 0.43, 0.50, 0.56, 0.61, 0.68, 0.78, 0.96, 1.0)
    val alphas = listOf(0.0, 0.0, 0.18, 0.31, 0.41, 0.50, 0.58, 0.62, 0.62)
    return stops.zip(alphas).map { (stop, alpha) -> VeilStop(position(stop, imageEnd = imageEnd), alpha / 0.62) }
  }

  /**
   * The veil color and peak opacity for the still's brightest lower row.
   * Ordinary and dark stills get Apple's neutral charcoal glass (62% of
   * rgb 60, 60, 63); bright or unsampled stills deepen toward 72% of
   * rgb 36, 36, 40 so #dedede text keeps 4.5:1 contrast.
   */
  public fun veil(lowerPeak: Double?): Veil {
    if (lowerPeak == null || !lowerPeak.isFinite()) return Veil(36.0, 36.0, 40.0, 0.72)
    if (lowerPeak <= 0.78) return Veil(60.0, 60.0, 63.0, 0.62)
    val t = min(1.0, (lowerPeak - 0.78) / 0.22)
    return Veil(
      (60 + (36 - 60) * t).schoolRounded(),
      (60 + (36 - 60) * t).schoolRounded(),
      (63 + (40 - 63) * t).schoolRounded(),
      0.62 + 0.10 * t,
    )
  }

  /**
   * The perceived brightness (sRGB luma of linear values) of the
   * brightest row in the lower part of the still. `rows` are 16 averaged
   * RGB rows from the top of the still to its bottom, each from 0 to 1.
   */
  public fun lowerPeak(rows: List<List<Double>>, contentStart: Double): Double? {
    if (rows.isEmpty()) return null
    fun linear(v: Double): Double = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    fun srgb(v: Double): Double = if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - 0.055
    val first = max(0, floor((contentStart - 0.12) * rows.size).toInt())
    val lower = rows.drop(min(first, rows.size - 1)).filter { it.size >= 3 }
    val peak = lower.map { srgb(0.2126 * linear(it[0]) + 0.7152 * linear(it[1]) + 0.0722 * linear(it[2])) }.maxOrNull()
    return peak?.let { if (it.isFinite()) it else null }
  }
}

/** Text for title facts and actions, as the mobile app formats them. */
public object TitleFormat {
  /** A fact as shown and as VoiceOver reads it. */
  public data class DurationText(val text: String, val spoken: String)

  private val dateStyle: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US).withZone(ZoneOffset.UTC)

  /**
   * `45m`, `2h` or `2h 32m`, and the spoken form for VoiceOver
   * (`2 hours 32 minutes`).
   */
  public fun duration(minutes: Int): DurationText {
    val total = max(0, minutes)
    val hours = total / 60
    val rest = total % 60
    val text = if (hours > 0) (if (rest > 0) "${hours}h ${rest}m" else "${hours}h") else "${rest}m"
    fun unit(count: Int, word: String): String = "$count $word${if (count == 1) "" else "s"}"
    val spoken = listOfNotNull(
      if (hours > 0) unit(hours, "hour") else null,
      if (rest > 0 || hours == 0) unit(rest, "minute") else null,
    ).joinToString(" ")
    return DurationText(text, spoken)
  }

  private val runtimeMinutes = Regex("""(?i)(\d+)\s*(?:m|min|mins|minutes)?\.?""")

  /**
   * A runtime fact in the hour and minute format. Reads provider labels
   * in minutes (`152 min`, `45 mins`, `98`); other text, such as a
   * label already in hours, shows as written.
   */
  public fun runtime(label: String?): DurationText? {
    val text = label?.trim()
    if (text.isNullOrEmpty()) return null
    val match = runtimeMinutes.matchEntire(text)
    val minutes = match?.groupValues?.get(1)?.toIntOrNull() ?: return DurationText(text, text)
    return if (minutes > 0) duration(minutes) else null
  }

  /** "Jan 21, 2008". */
  public fun releaseDate(date: Instant): String = dateStyle.format(date)

  private val dayPrefix = Regex("""^\d{4}-\d{2}-\d{2}$""")

  /** A day from a provider string such as "2008-01-20" or an ISO date with time. */
  public fun day(value: String?): Instant? {
    if (value == null || value.length < 10) return null
    val prefix = value.take(10)
    if (!dayPrefix.matches(prefix)) return null
    val parts = prefix.split("-").mapNotNull { it.toIntOrNull() }
    // Calendar.date(from:) is lenient: day 0 or month 13 roll over instead of failing.
    return LocalDate.of(parts[0], 1, 1)
      .plusMonths((parts[1] - 1).toLong())
      .plusDays((parts[2] - 1).toLong())
      .atStartOfDay(ZoneOffset.UTC)
      .toInstant()
  }

  /**
   * Title pages show the release year, like Apple TV. A title that is not
   * out yet shows its full date.
   */
  public fun titleRelease(date: Instant?, year: Int?, now: Instant = Instant.now()): String? {
    if (date != null) {
      if (date > now) return releaseDate(date)
      return date.atZone(ZoneOffset.UTC).year.toString()
    }
    return year?.toString()
  }

  /** A rating out of ten with one decimal, or nil outside (0, 10]. */
  public fun rating(value: Double?): String? {
    if (value == null || !value.isFinite() || value <= 0 || value > 10) return null
    // String(format: "%.1f") rounds the exact binary value half to even, as printf does.
    return BigDecimal(value).setScale(1, RoundingMode.HALF_EVEN).toPlainString()
  }

  /** "S01E02", the episode code on Play and in menus. */
  public fun episodeCode(season: Int, episode: Int): String = String.format(Locale.ROOT, "S%02dE%02d", season, episode)

  /** "1:02:03" or "2:03", the Resume position on movies. */
  public fun playbackTime(seconds: Double): String {
    val value = if (seconds.isFinite()) max(0, floor(seconds).toInt()) else 0
    val hours = value / 3600
    val minutes = (value / 60) % 60
    val rest = value % 60
    return if (hours > 0) {
      String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, rest)
    } else {
      String.format(Locale.ROOT, "%d:%02d", minutes, rest)
    }
  }

  /** "1 Season", "5 Seasons". Specials do not count. */
  public fun seasonCount(seasons: List<Int>): String? {
    val count = seasons.count { it > 0 }
    if (count <= 0) return null
    return "$count ${if (count == 1) "Season" else "Seasons"}"
  }
}

public object EpisodeShuffle {
  /**
   * A random released episode other than the current one, when there is
   * one. Unknown release dates count as released.
   */
  public fun <Episode> choose(
    episodes: List<Episode>,
    current: EpisodeCoordinates?,
    coordinates: (Episode) -> EpisodeCoordinates,
    releaseDate: (Episode) -> Instant?,
    now: Instant = Instant.now(),
    random: (Int) -> Int = { Random.nextInt(0, it) },
  ): Episode? {
    val available = episodes.filter { episode -> releaseDate(episode)?.let { it <= now } ?: true }
    if (available.isEmpty()) return null
    val alternatives = available.filter { coordinates(it) != current }
    val choices = alternatives.ifEmpty { available }
    return choices[min(choices.size - 1, max(0, random(choices.size)))]
  }
}

/**
 * Likes stay on this device, as in the mobile app: the server's like is
 * never written. Keys match mobile's `navigator.liked.<type>.<id>`.
 */
public object LocalLikes {
  public fun key(kind: MediaKind, id: String): String =
    "navigator.liked.${if (kind == MediaKind.series) "series" else "movie"}.$id"

  public fun isLiked(kind: MediaKind, id: String, defaults: SettingsStore): Boolean =
    defaults.getString(key(kind = kind, id = id)) == "1"

  public fun set(liked: Boolean, kind: MediaKind, id: String, defaults: SettingsStore) {
    defaults.setString(key(kind = kind, id = id), if (liked) "1" else "0")
  }
}

/** `Double.rounded()`: to the nearest whole number, halves away from zero (kotlin's `round` goes to even). */
internal fun Double.schoolRounded(): Double {
  if (!isFinite()) return this
  val whole = truncate(this)
  // the fraction is exact, so 0.49999999999999994 stays below one half.
  return if (abs(this - whole) >= 0.5) whole + sign(this) else whole
}
