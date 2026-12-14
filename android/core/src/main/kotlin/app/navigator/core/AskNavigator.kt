package app.navigator.core

import java.text.BreakIterator
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

// Ask Navigator's deterministic half. The on-device model only pulls out
// what a person said (a title, a year, an episode). This code finds the
// title, decides when a name is ambiguous and formats facts, because the
// small model gets those wrong (see apple/Evals/AskNavigatorOnDevice).

/** A title as a person named it, with the year they gave, if any. */
data class AskTitleQuery(
  val name: String,
  val year: Int? = null,
) {
  companion object {
    // swift's \s and .whitespaces match unicode white space; digits stay ascii, as
    // swift's Int(_:) reads only ascii digits.
    private val trailingYear = Regex("(?s)(.+?)[\\p{IsWhite_Space},]*\\(?((?:18|19|20)[0-9][0-9])\\)?")

    /**
     * Reads a trailing year in the name as the year: "The Batman 2022" and
     * "Dune (1984)". A number that cannot be a release year stays in the
     * name, so "Blade Runner 2049" keeps its title.
     */
    fun parse(raw: String, year: Int? = null, now: Instant = Instant.now()): AskTitleQuery {
      val name = raw.trimWhitespaceAndNewlines()
      // a year after next year is a title number, not a release year
      val latest = now.atZone(ZoneId.systemDefault()).year + 1
      val match = if (year == null) trailingYear.matchEntire(name) else null
      val found = match?.groupValues?.get(2)?.toIntOrNull()
      if (match == null || found == null || found !in 1880..latest) {
        return AskTitleQuery(name = name, year = year)
      }
      return AskTitleQuery(name = match.groupValues[1], year = found)
    }
  }
}

/** What a title request resolved to. */
object AskTitleMatcher {
  /**
   * Picks the title a request means from search results in the search
   * engine's order. It always picks one, as the web does: a question
   * back would stop "play severance" for a choice nobody asked for.
   *
   * - An exact name match wins over the engine's first result, so "Dune"
   *   is never "Dune: Part Two".
   * - Among several exact matches, a real release (artwork and a year)
   *   beats a stub, a library title beats one the server lacks (with
   *   `preferLibrary`), and a higher rating beats a lower one: "Severance"
   *   is the 2022 show, not the 2006 film.
   * - With no exact match, the engine's first result wins. Search engines
   *   already rank typos ("intersteller") to the right title.
   */
  fun match(query: AskTitleQuery, results: List<CatalogEntry>, preferLibrary: Boolean = false): CatalogEntry? {
    val tied = contenders(query, results, preferLibrary = preferLibrary)
    // a stable pick: equal ratings keep the engine's order
    var best: CatalogEntry? = null
    var bestRating = 0.0
    for (entry in tied) {
      val rating = entry.title.imdbRating ?: 0.0
      if (best == null || rating > bestRating) {
        best = entry
        bestRating = rating
      }
    }
    return best
  }

  /**
   * The titles `match` decides between by rating, in the engine's order.
   * Search results carry no rating, so with more than one the caller
   * loads their details first.
   */
  fun contenders(query: AskTitleQuery, results: List<CatalogEntry>, preferLibrary: Boolean = false): List<CatalogEntry> {
    var pool = results
    val year = query.year
    if (year != null) {
      val exactYear = results.filter { it.title.year == year }
      // providers disagree by a year for late december releases
      pool = if (exactYear.isEmpty()) results.filter { abs((it.title.year ?: (Int.MIN_VALUE / 2)) - year) <= 1 } else exactYear
    }
    val first = pool.firstOrNull() ?: return emptyList()

    val key = normalized(query.name)
    val exact = unique(pool.filter { normalized(it.title.name) == key }) { it.id }
    if (exact.isEmpty()) return listOf(first)

    // obscure shorts and stubs share famous names
    val real = exact.filter { it.title.year != null && (it.title.poster != null || it.title.backdrop != null) }
    var candidates = if (real.isEmpty()) exact else real
    if (preferLibrary) {
      // titles the server has are the ones that can play
      val owned = candidates.filter { it.libraryItemID != null }
      if (owned.isNotEmpty()) candidates = owned
    }
    return candidates
  }

  private val marks = Regex("\\p{M}+")

  /**
   * Compares names the way people say them: case, accents, punctuation,
   * "&" and a leading "the" do not matter.
   */
  fun normalized(name: String): String {
    // compatibility decomposition folds width and splits accents off, like foundation's
    // width- and diacritic-insensitive folding.
    var text = Normalizer.normalize(name, Normalizer.Form.NFKD).replace(marks, "").lowercase(Locale.ROOT)
    text = text.replace("&", " and ")
    val words = mutableListOf<String>()
    val word = StringBuilder()
    text.codePoints().forEach { point ->
      if (isLetterOrNumber(point)) {
        word.appendCodePoint(point)
      } else if (word.isNotEmpty()) {
        words += word.toString()
        word.setLength(0)
      }
    }
    if (word.isNotEmpty()) words += word.toString()
    val trimmed = if (words.firstOrNull() == "the" && words.size > 1) words.drop(1) else words
    return trimmed.joinToString(" ")
  }

  /** Swift's `Character.isLetter || isNumber`: letters and every kind of numeral. */
  private fun isLetterOrNumber(point: Int): Boolean {
    if (Character.isLetter(point)) return true
    return when (Character.getType(point)) {
      Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() -> true
      else -> false
    }
  }
}

object AskEpisodeMatcher {
  /**
   * The episode whose name matches `name`: an exact name first, then a
   * name that contains the words, then a close spelling.
   */
  fun <Episode> match(name: String, episodes: List<Episode>, title: (Episode) -> String): Episode? {
    val key = AskTitleMatcher.normalized(name)
    if (key.isEmpty()) return null
    val names = episodes.map { AskTitleMatcher.normalized(title(it)) }
    names.indexOf(key).takeIf { it >= 0 }?.let { return episodes[it] }
    names.indexOfFirst { it.contains(key) || (it.isNotEmpty() && key.contains(it)) }.takeIf { it >= 0 }?.let { return episodes[it] }
    // one typo per five letters, as "ozymandius" for "ozymandias"
    val scored = names.mapIndexed { index, value -> index to editDistance(value, key) }
    val best = scored.minByOrNull { it.second } ?: return null
    if (best.second > max(1, key.characterCount() / 5)) return null
    return episodes[best.first]
  }

  /**
   * The episode a tool call asks for: by name when it has one, else by
   * number. A season alone means its first episode, and an episode
   * alone means the first season's. `last` is the final number of a
   * double episode's range.
   */
  fun <Episode> pick(
    episodes: List<Episode>,
    season: Int?,
    episode: Int?,
    name: String?,
    title: (Episode) -> String,
    at: (Episode) -> EpisodeCoordinates,
    last: (Episode) -> Int,
  ): Episode? {
    val name = name?.trimWhitespaceAndNewlines()?.nilIfEmpty
    if (name != null) {
      val found = match(name, episodes.filter { season == null || at(it).season == season }, title)
      if (found != null) return found
    }
    // the model copies a code such as "s06e01" into the name field. the
    // code is the episode's id, so it is read like one; this reads only
    // the field the model filled, never the person's words
    val code = name?.let { code(it) }
    if (code != null) {
      return episodes.firstOrNull { at(it).season == code.season && at(it).episode <= code.episode && code.episode <= last(it) }
    }
    // the model sometimes repeats a number as a name ("third" beside
    // episode 3), so a given number still decides. a name alone that
    // matches nothing finds nothing: guessing episode 1 played the
    // wrong one while the reply named the asked one
    if (!(episode != null || (season != null && name == null))) return null
    val s = season ?: 1
    val e = episode ?: 1
    return episodes.firstOrNull { at(it).season == s && at(it).episode <= e && e <= last(it) }
  }

  private val episodeCode = Regex("s([0-9]{1,2})\\p{IsWhite_Space}*e([0-9]{1,3})|([0-9]{1,2})x([0-9]{1,3})")

  /** An episode code alone, such as "s06e01", "S6 E1" or "6x01". */
  internal fun code(name: String): EpisodeCoordinates? {
    val text = name.lowercase().trimWhitespaceAndNewlines()
    val match = episodeCode.matchEntire(text) ?: return null
    val season = (match.groups[1]?.value ?: match.groups[3]?.value ?: "").toIntOrNull() ?: return null
    val episode = (match.groups[2]?.value ?: match.groups[4]?.value ?: "").toIntOrNull() ?: return null
    return EpisodeCoordinates(season = season, episode = episode)
  }

  internal fun editDistance(lhs: String, rhs: String): Int {
    val a = lhs.characters()
    val b = rhs.characters()
    if (a.isEmpty()) return b.size
    if (b.isEmpty()) return a.size
    var previous = IntArray(b.size + 1) { it }
    for (i in 1..a.size) {
      val current = IntArray(b.size + 1)
      current[0] = i
      for (j in 1..b.size) {
        current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + (if (a[i - 1] == b[j - 1]) 0 else 1))
      }
      previous = current
    }
    return previous[b.size]
  }
}

object AskTitleFacts {
  /**
   * A short, plain fact sheet the model answers from. Runtimes are
   * already in hours and minutes: the model miscounts minutes.
   */
  fun sheet(title: CatalogTitle): String {
    val lines = mutableListOf("Title: ${title.name}", "Type: ${if (title.kind == CatalogKind.movie) "movie" else "TV show"}")
    title.year?.let { year -> lines += "Year: ${title.releaseInfo ?: year.toString()}" }
    TitleFormat.runtime(title.runtimeLabel)?.let { (text, _) ->
      lines += "${if (title.kind == CatalogKind.movie) "Runtime" else "Episode length"}: $text"
    }
    title.certification?.let { lines += "Age rating: $it" }
    title.imdbRatingLabel?.let { lines += "IMDb rating: $it/10" }
    title.genres?.takeIf { it.isNotEmpty() }?.let { lines += "Genres: ${it.take(4).joinToString(", ")}" }
    val people = title.people ?: emptyList()
    for (credit in listOf("Creator", "Director", "Writer")) {
      val names = people.filter { it.credit == credit }.map { it.name }
      if (names.isNotEmpty()) lines += "${credit}s: ${unique(names) { it }.take(3).joinToString(", ")}"
    }
    // a show credits its creators; without this line the model names a
    // creator when asked who directed it
    if (title.kind != CatalogKind.movie && people.none { it.credit == "Director" }) {
      lines += "Directors: none for the whole show, each episode has its own. The creators are not its directors."
    }
    val cast =
      people.filter { it.credit == "Actor" }.map { person ->
        person.role?.let { "${person.name} as $it" } ?: person.name
      }
    val castNames = if (cast.isEmpty()) (title.castNames ?: emptyList()) else cast
    if (castNames.isNotEmpty()) lines += "Cast: ${castNames.take(6).joinToString(", ")}"
    title.seasons?.filter { it.number > 0 }?.takeIf { it.isNotEmpty() }?.let { lines += "Seasons: ${it.size}" }
    title.overview?.trimWhitespaceAndNewlines()?.takeIf { it.isNotEmpty() }?.let { overview ->
      // the whole plot can crowd an 8k context over a few turns
      lines += "Plot: ${if (overview.characterCount() > 360) overview.characterPrefix(360) + "…" else overview}"
    }
    return lines.joinToString("\n")
  }

  /**
   * One episode's facts from the provider: its name, air date, length
   * and plot.
   */
  fun episodeSheet(show: CatalogTitle, episode: CatalogEpisode): String =
    episodeSheet(
      show = show.name,
      at = episode.coordinates,
      name = episode.name,
      aired = episode.releaseDate?.characterPrefix(10),
      length = episode.runtimeLabel,
      rating = episode.imdbRating,
      plot = episode.overview,
    )

  private val isoDay: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT).withZone(ZoneOffset.UTC)

  /**
   * One episode's facts from the library, as the person's own files
   * name it. A two-part file covers its whole range.
   */
  fun episodeSheet(show: String, episode: SeriesEpisode): String {
    val minutes =
      if (episode.durationSeconds > 0) swiftRounded(episode.durationSeconds / 60).toInt() else episode.item.runtimeMinutes
    return episodeSheet(
      show = show,
      at = episode.coordinates,
      name = episode.item.name,
      // swift's iso8601 style writes the day in utc
      aired = episode.releaseDate?.let { isoDay.format(it) },
      length = minutes?.let { "$it min" },
      rating = null,
      plot = episode.item.overview,
    )
  }

  private fun episodeSheet(
    show: String,
    at: EpisodeCoordinates,
    name: String,
    aired: String?,
    length: String?,
    rating: Double?,
    plot: String?,
  ): String {
    val lines = mutableListOf("Show: $show", "Episode: season ${at.season}, episode ${at.episode}", "Episode title: $name")
    if (!aired.isNullOrEmpty()) lines += "First aired: $aired"
    TitleFormat.runtime(length)?.let { (text, _) -> lines += "Length: $text" }
    if (rating != null) lines += "IMDb rating: ${String.format(Locale.ROOT, "%.1f", rating)}/10"
    plot?.trimWhitespaceAndNewlines()?.takeIf { it.isNotEmpty() }?.let { text ->
      lines += "Plot: ${if (text.characterCount() > 360) text.characterPrefix(360) + "…" else text}"
    }
    return lines.joinToString("\n")
  }

  /** How a choice reads in a list: "Dune (2021 movie)". */
  fun choiceLabel(title: CatalogTitle): String {
    val kind = if (title.kind == CatalogKind.movie) "movie" else "show"
    return title.year?.let { "${title.name} ($it $kind)" } ?: "${title.name} ($kind)"
  }
}

/**
 * The replies Ask Navigator's tools give the model. The app and the
 * on-device eval share them, so the eval sees what ships. Each one is a
 * plain fact the model can pass on: the small model reads a reply out
 * rather than act on advice in it.
 */
object AskToolReply {
  fun playing(label: String): String = "playing: $label"

  fun opened(name: String): String = "opened: $name"

  const val noTitle: String = "noTitle: Nothing is on screen. Ask which movie or show they mean."

  fun notFound(title: String): String = "notFound: No movie or show is called \"$title\"."

  fun notInLibrary(name: String): String = "notInLibrary: $name is not in the library, so it cannot play. Offer to open its page."

  fun episodeNotFound(show: String, season: Int?, episode: Int?, name: String?): String {
    val asked = name?.let { "episode called \"$it\"" } ?: "season ${season ?: 1} episode ${episode ?: 1}"
    return "episodeNotFound: $show has no $asked."
  }

  const val searchFailed: String = "searchFailed: Search is not available right now."
}

private val String.nilIfEmpty: String? get() = if (isEmpty()) null else this

/** Swift's `trimmingCharacters(in: .whitespacesAndNewlines)`. */
private fun String.trimWhitespaceAndNewlines(): String =
  trim { it.isWhitespace() || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }

// swift counts and slices strings by grapheme cluster (what a person sees as one
// character), so these do too.

private fun String.characters(): List<String> {
  val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
  iterator.setText(this)
  val result = mutableListOf<String>()
  var start = iterator.first()
  var end = iterator.next()
  while (end != BreakIterator.DONE) {
    result += substring(start, end)
    start = end
    end = iterator.next()
  }
  return result
}

private fun String.characterCount(): Int = characters().size

private fun String.characterPrefix(count: Int): String = characters().take(count).joinToString("")

/** Swift's `rounded()`: halves round away from zero. */
private fun swiftRounded(value: Double): Double = if (value >= 0) floor(value + 0.5) else ceil(value - 0.5)
