package app.navigator.core

import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public enum class CatalogKind(public val rawValue: String) {
  @SerialName("movie")
  movie("movie"),

  @SerialName("series")
  series("series"),
  ;

  internal val tmdbPath: String get() = if (this == movie) "movie" else "tv"

  public companion object {
    public fun fromRawValue(raw: String): CatalogKind? = entries.firstOrNull { it.rawValue == raw }
  }
}

@Serializable
public data class CatalogTitle(
  val id: String,
  val kind: CatalogKind,
  val name: String,
  val tmdbID: Int? = null,
  val poster: String? = null,
  /**
   * A TMDB poster with no language: art without the title printed on it.
   * Poster cards draw the logo over it.
   */
  val textlessPoster: String? = null,
  val backdrop: String? = null,
  val textlessBackdrop: String? = null,
  val logo: String? = null,
  val overview: String? = null,
  val year: Int? = null,
  val releaseInfo: String? = null,
  val releaseDate: String? = null,
  val certification: String? = null,
  val imdbRating: Double? = null,
  val genres: List<String>? = null,
  val runtimeLabel: String? = null,
  val castNames: List<String>? = null,
  val people: List<TitlePerson>? = null,
  val networks: List<TitleCompany>? = null,
  val seasons: List<SeriesSeason>? = null,
  val episodes: List<CatalogEpisode>? = null,
) {
  /**
   * Whether this copy has what a title page draws, not only what a card
   * needs. The disk keeps some long titles without their cast and episodes.
   */
  internal val fillsPage: Boolean
    get() = overview?.nonBlank != null && backdrop != null && (!people.isNullOrEmpty() || !castNames.isNullOrEmpty()) &&
      (kind == CatalogKind.movie || !episodes.isNullOrEmpty())

  /** Only what a poster card draws, so a download's manifest stays small. */
  val cardArt: CatalogTitle
    get() = CatalogTitle(
      id = id,
      kind = kind,
      name = name,
      tmdbID = tmdbID,
      poster = poster,
      textlessPoster = textlessPoster,
      textlessBackdrop = textlessBackdrop,
      logo = logo,
      year = year,
      genres = genres,
    )

  val imdbRatingLabel: String?
    get() = imdbRating?.let { posixDecimal(it, minimumFractionDigits = 1, maximumFractionDigits = 1) }

  public companion object {
    public fun merge(summary: CatalogTitle?, detail: CatalogTitle?): CatalogTitle? {
      if (detail == null) return summary
      if (summary == null || summary.id != detail.id || summary.kind != detail.kind) return detail
      return detail.copy(
        tmdbID = detail.tmdbID ?: summary.tmdbID,
        poster = detail.poster ?: summary.poster,
        textlessPoster = detail.textlessPoster ?: summary.textlessPoster,
        backdrop = detail.backdrop ?: summary.backdrop,
        textlessBackdrop = detail.textlessBackdrop ?: summary.textlessBackdrop,
        logo = detail.logo ?: summary.logo,
        overview = detail.overview ?: summary.overview,
        year = detail.year ?: summary.year,
        releaseInfo = detail.releaseInfo ?: summary.releaseInfo,
        releaseDate = detail.releaseDate ?: summary.releaseDate,
        certification = detail.certification ?: summary.certification,
        imdbRating = validRating(detail.imdbRating) ?: validRating(summary.imdbRating),
        genres = detail.genres ?: summary.genres,
        runtimeLabel = detail.runtimeLabel ?: summary.runtimeLabel,
        castNames = detail.castNames ?: summary.castNames,
        people = detail.people ?: summary.people,
        networks = detail.networks ?: summary.networks,
        seasons = detail.seasons ?: summary.seasons,
        episodes = detail.episodes ?: summary.episodes,
      )
    }
  }
}

@Serializable
public data class CatalogEpisode(
  val id: String,
  val coordinates: EpisodeCoordinates,
  val name: String,
  val overview: String? = null,
  val thumbnail: String? = null,
  val releaseDate: String? = null,
  val runtimeLabel: String? = null,
  val imdbRating: Double? = null,
  val rating: Double? = null,
  val ratingSource: RatingSource? = null,
) {
  @Serializable
  public enum class RatingSource(public val rawValue: String) {
    @SerialName("Cinemeta")
    cinemeta("Cinemeta"),

    @SerialName("TMDB")
    tmdb("TMDB"),
    ;

    public companion object {
      public fun fromRawValue(raw: String): RatingSource? = entries.firstOrNull { it.rawValue == raw }
    }
  }

  public fun applying(facts: EpisodeMetadata?): CatalogEpisode {
    if (facts == null) return this
    return CatalogEpisode(
      id = id,
      coordinates = coordinates,
      name = name,
      overview = overview,
      thumbnail = thumbnail,
      releaseDate = releaseDate,
      runtimeLabel = facts.runtimeLabel ?: runtimeLabel,
      imdbRating = imdbRating,
      rating = facts.rating ?: rating,
      ratingSource = if (facts.rating == null) ratingSource else RatingSource.tmdb,
    )
  }
}

@Serializable
public data class CatalogEntry(
  val title: CatalogTitle,
  val libraryItemID: String? = null,
) {
  val id: String get() = "${title.kind.rawValue}:${title.id}"
}

@Serializable
public data class CatalogSection(
  val id: String,
  val name: String,
  val items: List<CatalogEntry>,
)

internal val String.nonBlank: String?
  get() {
    val value = trim()
    return value.ifEmpty { null }
  }

private val imdbIDPattern = Regex("""\Att[0-9]{1,12}\z""")

internal val String.isIMDbID: Boolean get() = imdbIDPattern.containsMatchIn(this)

internal fun validRating(rating: Double?): Double? {
  if (rating == null || !(rating > 0) || !(rating <= 10)) return null
  return rating
}

internal fun <Element, Key> unique(items: List<Element>, by: (Element) -> Key): List<Element> {
  val seen = HashSet<Key>()
  return items.filter { seen.add(by(it)) }
}

internal fun metahubArtwork(kind: String, size: String = "medium", id: String): String? {
  if (!id.isIMDbID) return null
  return "https://images.metahub.space/$kind/$size/$id/img"
}

/**
 * A number the way Foundation's `.number.locale(en_US_POSIX)` format style
 * writes it without grouping: the shortest decimal form of the double,
 * rounded half to even, with between `minimumFractionDigits` and
 * `maximumFractionDigits` digits after the point.
 */
internal fun posixDecimal(value: Double, minimumFractionDigits: Int, maximumFractionDigits: Int): String {
  if (value.isNaN()) return "NaN"
  if (value.isInfinite()) return if (value > 0) "∞" else "-∞"
  // icu formats from the shortest round-trip decimal, not the exact binary value.
  val rounded = BigDecimal(value.toString()).setScale(maximumFractionDigits, RoundingMode.HALF_EVEN)
  var text = rounded.toPlainString()
  val dot = text.indexOf('.')
  if (dot >= 0 && maximumFractionDigits > minimumFractionDigits) {
    var end = text.length
    while (end > dot + 1 + minimumFractionDigits && text[end - 1] == '0') end--
    if (end == dot + 1) end = dot
    text = text.substring(0, end)
  }
  if (text.startsWith("-") && text.trimStart('-').all { it == '0' || it == '.' }) text = text.drop(1)
  return text
}
