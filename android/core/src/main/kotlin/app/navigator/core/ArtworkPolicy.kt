package app.navigator.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * When to try failed artwork again, from the mobile app's
 * `lib/artwork-retry.ts`.
 */
public object ArtworkRetry {
  /**
   * Delay before retry `attempt` (0 or 1) once every source has failed, or
   * nil when the budget is spent. A small spread keyed by `identity` keeps
   * exhausted cards from all retrying at once.
   */
  public fun delay(attempt: Int, identity: String): Duration? {
    val base = listOf(2000, 6000)
    if (attempt !in base.indices) return null
    // a wrapping 32-bit hash over the UTF-16 units, like the Swift `&*` and `&+`.
    var hash = 0u
    for (unit in identity) {
      hash = hash * 31u + unit.code.toUInt()
    }
    return (base[attempt] + (hash % 1000u).toInt()).milliseconds
  }
}

/** Hero copy rules from the mobile app's `lib/hero-presentation.ts`. */
public object HeroPresentation {
  /**
   * One quiet line: the media type, up to two genres and the age rating.
   * Year, runtime and scores stay on the title page. The title page
   * repeats the line under its logo without the rating, which its fact
   * chips already show.
   */
  public fun metadata(item: MediaItem, rating: Boolean = true): List<String> {
    val seen = HashSet<String>()
    val genres = item.genres
      .map { it.trim() }
      .filter { it.isNotEmpty() && seen.add(it) }
      .take(2)
    val parts = mutableListOf(if (item.kind == MediaKind.series) "TV show" else "Movie")
    parts += genres
    val certification = item.officialRating?.trim()
    if (rating && !certification.isNullOrEmpty()) parts += certification
    return parts
  }
}

/**
 * Server image widths. Requests round up to a tier so one card asks for the
 * same URL at every layout, which keeps caches warm across resizes.
 */
public object ArtworkSize {
  public val tiers: List<Int> = listOf(240, 360, 480, 720, 960, 1280, 1920, 2560, 3840)

  /** The smallest tier at least `pixels` wide, or the largest tier. */
  public fun tier(pixels: Double): Int {
    if (!pixels.isFinite() || pixels <= 0) return tiers[0]
    return tiers.firstOrNull { it.toDouble() >= pixels } ?: tiers[tiers.size - 1]
  }
}

/**
 * Provider artwork sizes from the mobile app's `lib/artwork-quality.ts`
 * (`displayArtworkUrl`, `artworkCandidates`, `heroArtworkCandidates`).
 * Metahub serves different pictures at different sizes for some titles, so
 * asking for the same size as mobile also shows the same image.
 */
public object ArtworkURL {
  public enum class Usage {
    /** Full-bleed backdrops: the original size. */
    full,

    /** 16:9 cards: TMDB w1280, Metahub medium backdrops. */
    episode,

    /** 2:3 posters, sized by the card's pixel width. */
    poster,
  }

  /**
   * The provider size for this display, never smaller than the incoming
   * URL. Other hosts pass through unchanged.
   */
  public fun display(url: String, usage: Usage, pixelWidth: Double = 500.0): String {
    val posterSize = if (pixelWidth > 780) "original" else if (pixelWidth > 500) "w780" else "w500"
    val wanted = when (usage) {
      Usage.full -> "original"
      Usage.episode -> "w1280"
      Usage.poster -> posterSize
    }
    fun upgrade(current: String): String {
      if (current == "original" || wanted == "original") return "original"
      return if ((current.drop(1).toIntOrNull() ?: 0) >= (wanted.drop(1).toIntOrNull() ?: 0)) current else wanted
    }
    val lower = url.lowercase()
    val parts = url.split("/").toMutableList()
    if (lower.startsWith("https://image.tmdb.org/t/p/")) {
      // https: "" image.tmdb.org t p <size> ...
      if (parts.size <= 5 || !isSize(parts[5])) return url
      parts[5] = upgrade(parts[5])
    } else if (lower.startsWith("https://episodes.metahub.space/")) {
      val last = parts.last()
      val dot = last.lastIndexOf('.')
      if (dot < 0) return url
      val size = last.substring(0, dot)
      if (!isSize(size)) return url
      parts[parts.size - 1] = upgrade(size) + last.substring(dot)
    } else if (lower.startsWith("https://images.metahub.space/")) {
      // https: "" images.metahub.space <kind> <size> <id> img
      if (parts.size <= 4 || parts[3] !in listOf("poster", "background")) return url
      val sizes = listOf("small", "medium", "large", "original")
      val current = sizes.indexOf(parts[4])
      if (current < 0) return url
      // Metahub medium backdrops are already large; poster tiers are smaller.
      val desired = if (wanted == "original") {
        "original"
      } else if (parts[3] == "background") {
        "medium"
      } else if (wanted == "w500") {
        "medium"
      } else {
        "large"
      }
      parts[4] = sizes[maxOf(current, sizes.indexOf(desired).let { if (it < 0) 0 else it })]
    } else {
      return url
    }
    return parts.joinToString("/")
  }

  /**
   * Each URL at its display size, then as given, without repeats. Full
   * backdrops also try the card size before the original URL.
   */
  public fun candidates(urls: List<String?>, usage: Usage, pixelWidth: Double = 500.0): List<String> {
    val result = ArrayList<String>()
    for (url in urls.filterNotNull()) {
      val options = mutableListOf(display(url, usage = usage, pixelWidth = pixelWidth))
      if (usage == Usage.full) options += display(url, usage = Usage.episode)
      options += url
      for (option in options) {
        if (option !in result) result += option
      }
    }
    return result
  }

  /** The width of [preview]. */
  private const val PREVIEW_WIDTH = 1280

  /**
   * A lighter copy of a full-size backdrop, or null when its host has none.
   * TMDB's originals are 1 to 2.5 MB and the 1280 pixel copy about 200 KB.
   * A title page draws this one first and the original over it, and a card
   * on screen loads only this one ahead of time. Metahub's medium and
   * original backdrops are the same file, so it has no lighter copy.
   */
  public fun preview(url: String): String? {
    val original = "https://image.tmdb.org/t/p/original/"
    if (url.startsWith(original)) return "https://image.tmdb.org/t/p/w$PREVIEW_WIDTH/" + url.removePrefix(original)
    val address = url.toHttpUrlOrNull() ?: return null
    if ("/Images/" !in address.encodedPath) return null
    val width = address.queryParameter("maxWidth")?.toIntOrNull() ?: return null
    if (width <= PREVIEW_WIDTH) return null
    return address.newBuilder().setQueryParameter("maxWidth", PREVIEW_WIDTH.toString()).build().toString()
  }

  /**
   * The copy of a TMDB original that a download keeps: the smallest size at
   * least [width] wide. A server that redirects its images ignores the width
   * it was asked for, and an original can be several megabytes.
   */
  internal fun saved(url: String, width: Int): String {
    val original = "https://image.tmdb.org/t/p/original/"
    // tmdb keeps an svg logo only as the original.
    if (!url.startsWith(original) || url.endsWith(".svg", ignoreCase = true)) return url
    val size = listOf(500, 780, 1280).firstOrNull { it >= width } ?: return url
    return "https://image.tmdb.org/t/p/w$size/" + url.removePrefix(original)
  }

  /**
   * A TMDB logo at 500 pixels wide for a poster card, in place of the
   * original, which is often thousands of pixels wide. Cards keep many
   * logos decoded in memory, so each must stay small.
   */
  public fun cardLogo(url: String): String {
    val prefix = listOf("original", "w$LOGO_WIDTH").map { "https://image.tmdb.org/t/p/$it/" }.firstOrNull { url.startsWith(it) } ?: return url
    return "https://image.tmdb.org/t/p/w500/" + url.removePrefix(prefix)
  }

  /**
   * The widest logo a page loads. The largest slot, on a tablet, is about
   * 1000 pixels wide.
   */
  internal const val LOGO_WIDTH: Int = 1280

  /** Keep cached ordinary artwork from appearing before the first candidate loads. */
  public fun textlessHeader(title: CatalogTitle?, card: CardArtwork? = null): List<String> {
    val scene = title?.textlessBackdrop ?: card?.textlessBackdrop
    if (scene != null) return candidates(listOf(scene), Usage.full)
    return candidates(listOf(title?.textlessPoster ?: card?.textlessPoster), Usage.poster, pixelWidth = 900.0)
  }

  /** The title page checks untagged backdrops for text before display. */
  public fun titleCandidates(title: CatalogTitle): List<String> =
    textlessHeader(title).ifEmpty { candidates(listOf(title.backdrop), Usage.full) }

  /** A short studio credit can be the only readable part of a stylized title. */
  public fun hasProminentText(width: Double, height: Double, text: String): Boolean =
    (height >= 0.025 || width >= 0.15) && text.count { it.isLetterOrDigit() } >= 2

  /**
   * The Home hero's backdrop order on iOS: the title's backdrop, the public
   * Metahub backdrop, then a large poster rather than an empty hero.
   */
  public fun hero(title: CatalogTitle): List<String> {
    val backdrops = candidates(listOf(title.backdrop, metahubArtwork("background", id = title.id)), usage = Usage.full)
    val posters = candidates(
      listOf(title.poster, metahubArtwork("poster", size = "small", id = title.id)),
      usage = Usage.poster,
      pixelWidth = 780.0,
    )
    return backdrops + posters.filter { it !in backdrops }
  }

  private fun isSize(value: String): Boolean =
    value == "original" || (value.firstOrNull() == 'w' && value.drop(1).toIntOrNull() != null)
}
