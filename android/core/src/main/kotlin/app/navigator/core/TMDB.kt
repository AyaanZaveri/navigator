package app.navigator.core

import java.net.SocketTimeoutException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

@Serializable
public data class EpisodeMetadata(
  val runtimeMinutes: Int? = null,
  val rating: Double? = null,
) {
  val runtimeLabel: String? get() = runtimeMinutes?.let { "$it min" }
}

@Serializable
public data class MovieCollection(
  val name: String,
  val parts: List<Part>,
) {
  @Serializable
  public data class Part(
    val title: CatalogTitle,
    val backdrop: String? = null,
  ) {
    val id: String get() = title.id
  }
}

/** The art a poster card draws: a textless poster with the logo over it. */
@Serializable
public data class CardArtwork(
  val textlessPoster: String? = null,
  /** A backdrop with no language, for a card when no textless poster exists. */
  val textlessBackdrop: String? = null,
  val logo: String? = null,
)

public class TMDBClient private constructor(
  private val token: String,
  private val http: CatalogHTTP,
  /** Answers in TMDB's place when there is no token. */
  private val seerr: SeerrMetadata?,
) {
  public constructor(token: String, session: OkHttpClient = NavigatorHttp.default) : this(token.trim(), CatalogHTTP(session), null)

  /** TMDB's data through a connected Seerr server. */
  internal constructor(seerr: SeerrMetadata) : this("", CatalogHTTP(NavigatorHttp.default), seerr)

  public suspend fun validateToken() {
    validateCredential(token)
    try {
      val result = request("authentication")
      if (result["success"]?.boolean != true) throw CatalogError.RejectedCredential
    } catch (error: CatalogError.HttpStatus) {
      if (error.status in listOf(400, 401, 403)) throw CatalogError.RejectedCredential
      throw error
    }
  }

  public suspend fun title(kind: CatalogKind, imdbID: String): CatalogTitle? {
    val start = System.nanoTime()
    val id = findID(kind = kind, imdbID = imdbID) ?: return null
    val ratings = if (kind == CatalogKind.movie) "release_dates" else "content_ratings"
    val remaining = 4 - (System.nanoTime() - start) / 1e9
    if (!(remaining > 0)) throw SocketTimeoutException("The request timed out.")
    val result = request(
      "${kind.tmdbPath}/$id",
      mapOf(
        "language" to "en-US",
        "append_to_response" to "credits,images,external_ids,$ratings",
        "include_image_language" to "en,null",
      ),
      timeout = remaining,
    )
    val reportedIMDb = result["imdb_id"]?.text ?: result["external_ids"]?.get("imdb_id")?.text
    if (result["id"]?.integer != id || !(reportedIMDb == null || reportedIMDb == imdbID)) return null
    return parseTitle(result, kind = kind, imdbID = imdbID)
  }

  public suspend fun search(
    kind: CatalogKind,
    query: String,
    onResults: (suspend (List<CatalogTitle>) -> Unit)? = null,
  ): List<CatalogTitle> {
    val term = query.nonBlank ?: return emptyList()
    val rows = candidates("search/${kind.tmdbPath}", mapOf("query" to term))
    val byID = HashMap<Int, ProviderJSON>()
    for (row in rows) {
      row["id"]?.positiveInteger?.let { byID[it] = row }
    }
    val ranked = unique(rows) { it["id"]?.integer }.take(20).mapNotNull { row ->
      row["id"]?.integer?.let { byID[it] }
    }
    return resolve(ranked, kind = kind, limit = 20, width = 6, replacingDuplicates = true, onResults = onResults)
  }

  /**
   * A title's English and language-free logos, best first: English
   * before language-free, then by votes, as TMDB's own logo tab orders
   * them. Each is the TMDB file path, such as "/abc.png". One request.
   */
  public suspend fun logoPaths(kind: CatalogKind, imdbID: String, tmdbID: Int? = null): List<String> {
    val id = if (tmdbID != null && tmdbID > 0) tmdbID else findID(kind = kind, imdbID = imdbID)
    if (id == null) return emptyList()
    val data = request("${kind.tmdbPath}/$id/images", mapOf("include_image_language" to "en,null"))
    if (data["id"]?.integer != id) throw CatalogError.InvalidResponse
    return rankedLogoPaths(data["logos"]?.rows ?: emptyList())
  }

  /**
   * A title's textless poster and logo for a poster card, for a title
   * from another source (Cinemeta). Two requests at most: the IMDb lookup
   * (skipped with a TMDB ID) and the images.
   */
  public suspend fun cardArtwork(kind: CatalogKind, imdbID: String, tmdbID: Int? = null): CardArtwork {
    val id = if (tmdbID != null && tmdbID > 0) tmdbID else findID(kind = kind, imdbID = imdbID)
    if (id == null) return CardArtwork()
    val data = request("${kind.tmdbPath}/$id/images", mapOf("include_image_language" to "en,null"))
    if (data["id"]?.integer != id) throw CatalogError.InvalidResponse
    return CardArtwork(
      textlessPoster = textlessPoster(data["posters"]?.rows ?: emptyList()),
      textlessBackdrop = textless(data["backdrops"]?.rows ?: emptyList(), size = "w1280"),
      logo = logo(data["logos"]?.rows ?: emptyList()),
    )
  }

  public suspend fun seriesCast(tmdbID: Int): List<TitlePerson> {
    if (tmdbID <= 0) return emptyList()
    val data = request("tv/$tmdbID/aggregate_credits", mapOf("language" to "en-US"))
    val rows = data["cast"]?.rows
    if (data["id"]?.integer != tmdbID || rows == null) throw CatalogError.InvalidResponse
    return cast(rows)
  }

  public suspend fun seasonFacts(tmdbID: Int, season: Int): Map<Int, EpisodeMetadata> {
    if (tmdbID <= 0 || season < 0) return emptyMap()
    val data = request("tv/$tmdbID/season/$season", mapOf("language" to "en-US"))
    return parseSeasonFacts(data, season = season)
  }

  public suspend fun recommendations(title: CatalogTitle, limit: Int = 12): List<CatalogTitle> {
    if (limit <= 0) return emptyList()
    val id = numericID(title) ?: return emptyList()
    val rows = candidates("${title.kind.tmdbPath}/$id/recommendations")
    val ranked = unique(rows.filter { it["id"]?.integer != id }) { it["id"]?.integer }
    return resolve(ranked, kind = title.kind, limit = limit, width = 4, excluding = title.id)
  }

  public suspend fun movieCollection(title: CatalogTitle): MovieCollection? {
    if (title.kind != CatalogKind.movie) return null
    val id = numericID(title) ?: return null
    val movie = request("movie/$id", mapOf("language" to "en-US"))
    if (movie["id"]?.integer != id) return null
    val collectionID = movie["belongs_to_collection"]?.get("id")?.positiveInteger ?: return null
    val collection = request("collection/$collectionID", mapOf("language" to "en-US"))
    if (collection["id"]?.integer != collectionID) return null
    val name = collection["name"]?.text ?: return null
    val rows = collection["parts"]?.rows ?: return null
    val candidates = unique(
      rows.filter { it["adult"]?.boolean != true && it["id"]?.positiveInteger != null && it["id"]?.integer != id },
    ) { it["id"]?.integer }.sortedBy { it["release_date"]?.text ?: "9999" }
    val parts = resolve(candidates, kind = CatalogKind.movie, limit = Int.MAX_VALUE, width = 4, excluding = title.id)
    val results = ArrayList<MovieCollection.Part>()
    for (batch in parts.chunked(4)) {
      val resolved = coroutineScope {
        batch.map { part ->
          async {
            val partID = part.tmdbID
            val images = if (partID != null) {
              runCatchingCancellable { request("movie/$partID/images", mapOf("include_image_language" to "en,null")) }.getOrNull()
            } else {
              null
            }
            MovieCollection.Part(title = part, backdrop = englishBackdrop(images))
          }
        }.awaitAll()
      }
      currentCoroutineContext().ensureActive()
      results += resolved
    }
    return if (results.isEmpty()) null else MovieCollection(name = name, parts = results)
  }

  internal enum class Feed {
    trendingMovies,
    trendingSeries,
    netflixMovies,
    netflixSeries,
    topMovies,
    topSeries,
    ;

    data class Configuration(val key: String, val name: String, val path: String, val kind: CatalogKind)

    val configuration: Configuration
      get() = when (this) {
        trendingMovies -> Configuration("trending-movies", "Trending movies", "trending/movie/week", CatalogKind.movie)
        trendingSeries -> Configuration("trending-series", "Trending TV shows", "trending/tv/week", CatalogKind.series)
        netflixMovies -> Configuration("netflix-movies", "Popular on Netflix • Movies • US", "discover/movie", CatalogKind.movie)
        netflixSeries -> Configuration("netflix-series", "Popular on Netflix • TV Shows • US", "discover/tv", CatalogKind.series)
        topMovies -> Configuration("top-rated-movies", "Top-rated movies", "movie/top_rated", CatalogKind.movie)
        topSeries -> Configuration("top-rated-series", "Top-rated TV shows", "tv/top_rated", CatalogKind.series)
      }
  }

  internal suspend fun discovery(feed: Feed): CatalogSection {
    val (key, name, path, kind) = feed.configuration
    val parameters: Map<String, String> = if (path.startsWith("discover/")) {
      mapOf(
        "with_watch_providers" to "8",
        "watch_region" to "US",
        "with_watch_monetization_types" to "flatrate",
        "sort_by" to "popularity.desc",
      )
    } else {
      emptyMap()
    }
    val rows = candidates(path, parameters)
    val ranked = unique(rows.take(20)) { it["id"]?.integer }
    val titles = resolve(ranked, kind = kind, limit = 20, width = 2)
    return CatalogSection(id = "tmdb-$key", name = name, items = titles.map { CatalogEntry(title = it) })
  }

  internal suspend fun featured(kind: CatalogKind, today: String): List<CatalogTitle> {
    val key = if (kind == CatalogKind.movie) "primary_release_date.lte" else "first_air_date.lte"
    val date = if (kind == CatalogKind.movie) "release_date" else "first_air_date"
    val rows = candidates(
      "discover/${kind.tmdbPath}",
      mapOf(
        "watch_region" to "US",
        "with_watch_monetization_types" to "flatrate|free|ads",
        "sort_by" to "popularity.desc",
        "vote_count.gte" to "30",
        key to today,
      ),
    )
    val ranked = unique(
      rows.filter {
        (it["vote_count"]?.number ?: 0.0) >= 30 && hasPremiered(it[date]?.text, today = today) && image(it["backdrop_path"], "w1280") != null
      },
    ) { it["id"]?.integer }
    return resolve(ranked, kind = kind, limit = HomeLayout.heroLimit, width = 3)
  }

  private suspend fun numericID(title: CatalogTitle): Int? {
    val id = title.tmdbID
    if (id != null && id > 0) return id
    return findID(kind = title.kind, imdbID = title.id)
  }

  /** The TMDB id of a title known by its IMDb id, for a Seerr request. Null when TMDB does not know it. */
  public suspend fun tmdbID(kind: CatalogKind, imdbID: String): Int? = findID(kind = kind, imdbID = imdbID)

  private suspend fun findID(kind: CatalogKind, imdbID: String): Int? {
    if (!imdbID.isIMDbID) return null
    val data = request("find/$imdbID", mapOf("external_source" to "imdb_id"))
    return data["${kind.tmdbPath}_results"]?.rows?.mapNotNull { it["id"]?.positiveInteger }?.firstOrNull()
  }

  private suspend fun candidates(path: String, additional: Map<String, String> = emptyMap()): List<ProviderJSON> {
    val parameters = mapOf("language" to "en-US", "include_adult" to "false") + additional
    val data = request(path, parameters)
    val rows = data["results"]?.rows ?: throw CatalogError.InvalidResponse
    return rows.filter { it["adult"]?.boolean != true && it["id"]?.positiveInteger != null }
  }

  private suspend fun resolve(
    rows: List<ProviderJSON>,
    kind: CatalogKind,
    limit: Int,
    width: Int,
    excluding: String? = null,
    replacingDuplicates: Boolean = false,
    onResults: (suspend (List<CatalogTitle>) -> Unit)? = null,
  ): List<CatalogTitle> {
    val items = ArrayList<CatalogTitle>()
    val indices = HashMap<String, Int>()
    var failures = 0
    for (batch in rows.chunked(width)) {
      val values = coroutineScope {
        batch.map { row -> async { runCatchingCancellable { resolve(row, kind = kind) } } }.awaitAll()
      }
      currentCoroutineContext().ensureActive()
      var changed = false
      for (result in values) {
        if (result.isFailure) {
          failures += 1
          continue
        }
        val title = result.getOrNull() ?: continue
        if (title.id == excluding) continue
        val index = indices[title.id]
        if (index != null) {
          if (replacingDuplicates) {
            items[index] = title
            changed = true
          }
        } else {
          indices[title.id] = items.size
          items += title
          changed = true
        }
      }
      if (changed && onResults != null) onResults(items.take(limit))
      if (items.size >= limit) break
    }
    if (items.isEmpty() && failures > 0) throw CatalogError.Unavailable
    return items.take(limit)
  }

  private suspend fun resolve(row: ProviderJSON, kind: CatalogKind): CatalogTitle? {
    val id = row["id"]?.positiveInteger ?: return null
    // One request for the IMDb ID and the images, so a list row also
    // carries the logo and textless poster its card draws.
    val detail = request(
      "${kind.tmdbPath}/$id",
      mapOf("language" to "en-US", "append_to_response" to "external_ids,images", "include_image_language" to "en,null"),
    )
    val imdb = detail["external_ids"]?.get("imdb_id")?.string
    if (detail["id"]?.integer != id || imdb == null || !imdb.isIMDbID) return null
    var title = parseTitle(row, kind = kind, imdbID = imdb) ?: return null
    // A list row has only genre IDs; the details name them.
    if (title.genres == null) {
      val genres = (detail["genres"]?.rows ?: emptyList()).mapNotNull { it["name"]?.text }
      if (genres.isNotEmpty()) title = title.copy(genres = genres.take(4))
    }
    val images = detail["images"]
    title = title.copy(
      logo = title.logo ?: logo(images?.get("logos")?.rows ?: emptyList()),
      textlessPoster = textlessPoster(images?.get("posters")?.rows ?: emptyList()),
    )
    if (title.textlessBackdrop == null) {
      title = title.copy(
        textlessBackdrop = images?.get("backdrops")?.rows
          ?.filter { it["iso_639_1"]?.isNull == true }
          ?.mapNotNull { image(it["file_path"], "w1280") }
          ?.firstOrNull(),
      )
    }
    return title
  }

  private suspend fun request(path: String, query: Map<String, String> = emptyMap(), timeout: Double = 4.0): ProviderJSON {
    // seerr often runs at home and asks tmdb itself, so it gets a little longer
    if (seerr != null) return seerr.json(path, query, timeout = timeout + 2)
    val url = providerURL(base = "https://api.themoviedb.org/3", path = path, query = query)
    return http.json(url, timeout = timeout, token = token)
  }

  public companion object {
    /** The best voted poster with no language, as TMDB marks textless art. */
    internal fun textlessPoster(rows: List<ProviderJSON>): String? = textless(rows, size = "w500")

    /** The best voted image with no language, at `size`. */
    internal fun textless(rows: List<ProviderJSON>, size: String): String? {
      val candidates = rows.filter {
        (it["iso_639_1"] == null || it["iso_639_1"]?.isNull == true) && image(it["file_path"], size) != null
      }
      val ranked = candidates.sortedWith(
        compareByDescending<ProviderJSON> { it["vote_average"]?.number ?: 0.0 }.thenByDescending { it["vote_count"]?.number ?: 0.0 },
      )
      return image(ranked.firstOrNull()?.get("file_path"), size)
    }

    // PNG only: an SVG logo (Severance's best voted) cannot be decoded.
    // some originals are 14,000 pixels wide and 12 MB, so a logo that was the
    // last thing on the page to arrive. a smaller original stays as it is,
    // because the sized copy is a larger file.
    internal fun logo(rows: List<ProviderJSON>): String? {
      val path = rankedLogoPaths(rows).firstOrNull { artwork("https://image.tmdb.org/t/p/original$it") != null } ?: return null
      val width = rows.firstOrNull { it["file_path"]?.string == path }?.get("width")?.number ?: 0.0
      return imageURL(path = path, size = if (width > ArtworkURL.LOGO_WIDTH) "w${ArtworkURL.LOGO_WIDTH}" else "original")
    }

    private data class KeyedLogo(val path: String, val english: Boolean, val votes: List<Double>, val index: Int)

    internal fun rankedLogoPaths(rows: List<ProviderJSON>): List<String> {
      val keyed = rows.mapIndexedNotNull { index, row ->
        val path = row["file_path"]?.string ?: return@mapIndexedNotNull null
        if (!path.startsWith("/") || !path.lowercase().endsWith(".png")) return@mapIndexedNotNull null
        val english = row["iso_639_1"]?.string == "en"
        if (!(english || row["iso_639_1"] == null || row["iso_639_1"]?.isNull == true)) return@mapIndexedNotNull null
        KeyedLogo(path, english, listOf(row["vote_average"]?.number ?: 0.0, row["vote_count"]?.number ?: 0.0), index)
      }
      return keyed.sortedWith(
        compareByDescending<KeyedLogo> { it.english }
          .thenByDescending { it.votes[0] }
          .thenByDescending { it.votes[1] }
          .thenBy { it.index },
      ).map { it.path }
    }

    /** A TMDB image URL for a file path at a size such as "w185" or "original". */
    public fun imageURL(path: String, size: String): String? {
      if (!path.startsWith("/")) return null
      return "https://image.tmdb.org/t/p/$size$path"
    }

    internal fun parseSeasonFacts(data: ProviderJSON, season: Int): Map<Int, EpisodeMetadata> {
      val rows = data["episodes"]?.rows
      if (data["season_number"]?.integer != season || rows == null) throw CatalogError.InvalidResponse
      val facts = LinkedHashMap<Int, EpisodeMetadata>()
      for (row in rows) {
        if (row["season_number"]?.integer != season) continue
        val number = row["episode_number"]?.positiveInteger ?: continue
        facts[number] = EpisodeMetadata(
          runtimeMinutes = row["runtime"]?.positiveInteger,
          rating = if (row["vote_count"]?.positiveInteger == null) null else row["vote_average"]?.rating,
        )
      }
      return facts
    }

    private fun englishBackdrop(images: ProviderJSON?): String? {
      val candidates = (images?.get("backdrops")?.rows ?: emptyList()).filter {
        it["iso_639_1"]?.string == "en" && image(it["file_path"], "w780") != null
      }
      val ranked = candidates.sortedWith(
        compareByDescending<ProviderJSON> { it["vote_average"]?.number ?: 0.0 }
          .thenByDescending { it["vote_count"]?.number ?: 0.0 }
          .thenByDescending { it["width"]?.number ?: 0.0 },
      )
      return image(ranked.firstOrNull()?.get("file_path"), "w780")
    }

    internal fun parseTitle(row: ProviderJSON, kind: CatalogKind, imdbID: String): CatalogTitle? {
      val movie = kind == CatalogKind.movie
      val name = row[if (movie) "title" else "name"]?.text
        ?: row[if (movie) "original_title" else "original_name"]?.text
        ?: return null
      val date = row[if (movie) "release_date" else "first_air_date"]
      val runtime = if (movie) {
        row["runtime"]?.positiveInteger
      } else {
        row["episode_run_time"]?.array?.mapNotNull { it.positiveInteger }?.firstOrNull()
      }
      val genres = (row["genres"]?.rows ?: emptyList()).mapNotNull { it["name"]?.text }
      val castPeople = cast(row["credits"]?.get("cast")?.rows ?: emptyList())
      val crew = (row["credits"]?.get("crew")?.rows ?: emptyList()).mapNotNull { person ->
        val personName = person["name"]?.text ?: return@mapNotNull null
        val job = person["job"]?.text ?: return@mapNotNull null
        if (job !in listOf("Director", "Writer", "Screenplay")) return@mapNotNull null
        val personID = person["id"]?.positiveInteger?.toString() ?: personName
        TitlePerson(id = "$job:$personID", name = personName, credit = job, publicImage = image(person["profile_path"], "w185"))
      }
      // A series names its creators, not a show-level director.
      val creators = if (movie) {
        emptyList()
      } else {
        (row["created_by"]?.rows ?: emptyList()).mapNotNull { person ->
          val personName = person["name"]?.text ?: return@mapNotNull null
          val personID = person["id"]?.positiveInteger?.toString() ?: personName
          TitlePerson(id = "Creator:$personID", name = personName, credit = "Creator", publicImage = image(person["profile_path"], "w185"))
        }
      }
      val credited = unique(creators + crew) { it.id }
      val networks = if (movie) {
        null
      } else {
        distinctCompanies(
          (row["networks"]?.rows ?: emptyList()).mapNotNull { network ->
            val networkID = network["id"]?.positiveInteger ?: return@mapNotNull null
            val networkName = network["name"]?.text ?: return@mapNotNull null
            TitleCompany(id = networkID.toString(), name = networkName, logo = image(network["logo_path"], "w300"))
          },
        )
      }
      return CatalogTitle(
        id = imdbID,
        kind = kind,
        name = name,
        tmdbID = row["id"]?.positiveInteger,
        poster = image(row["poster_path"], "w500"),
        backdrop = image(row["backdrop_path"], "w1280"),
        logo = logo(row["images"]?.get("logos")?.rows ?: emptyList()),
        textlessPoster = textlessPoster(row["images"]?.get("posters")?.rows ?: emptyList()),
        textlessBackdrop = row["images"]?.get("backdrops")?.rows
          ?.filter { it["iso_639_1"]?.isNull == true }
          ?.mapNotNull { image(it["file_path"], "w1280") }
          ?.firstOrNull(),
        overview = row["overview"]?.text,
        releaseDate = date?.text,
        releaseInfo = date?.text,
        year = releaseYear(null, date),
        runtimeLabel = runtime?.let { "$it min" },
        certification = certification(row, kind = kind),
        genres = if (genres.isNotEmpty()) genres.take(4) else null,
        castNames = if (castPeople.isNotEmpty()) castPeople.map { it.name } else null,
        people = if (castPeople.isNotEmpty() || credited.isNotEmpty()) castPeople + credited else null,
        networks = networks,
      )
    }

    private fun certification(row: ProviderJSON, kind: CatalogKind): String? {
      if (kind == CatalogKind.series) {
        val codes = listOf("TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "TV-PG", "TV-14", "TV-MA")
        return row["content_ratings"]?.get("results")?.rows
          ?.filter { it["iso_3166_1"]?.string == "US" }
          ?.mapNotNull { it["rating"]?.text }
          ?.firstOrNull { it in codes }
      }
      val codes = listOf("G", "PG", "PG-13", "R", "NC-17", "X")
      val order = listOf(3, 2, 1, 4, 5, 6)
      val releases = (row["release_dates"]?.get("results")?.rows ?: emptyList())
        .filter { it["iso_3166_1"]?.string == "US" }
        .flatMap { it["release_dates"]?.rows ?: emptyList() }
      fun rank(release: ProviderJSON): Int = order.indexOf(release["type"]?.integer ?: 0).let { if (it < 0) order.size else it }
      return releases.sortedBy { rank(it) }.mapNotNull { it["certification"]?.text }.firstOrNull { it in codes }
    }

    private fun cast(rows: List<ProviderJSON>): List<TitlePerson> =
      unique(
        rows.mapNotNull { person ->
          val id = person["id"]?.positiveInteger ?: return@mapNotNull null
          val name = person["name"]?.text ?: return@mapNotNull null
          val characters = unique((person["roles"]?.rows ?: emptyList()).mapNotNull { it["character"]?.text }) { it }
          val role = if (characters.isEmpty()) person["character"]?.text else characters.joinToString(" / ")
          TitlePerson(id = id.toString(), name = name, role = role, credit = "Actor", publicImage = image(person["profile_path"], "w185"))
        },
      ) { it.id }

    private fun image(path: ProviderJSON?, size: String): String? {
      val value = path?.string ?: return null
      if (!value.startsWith("/")) return null
      return artwork("https://image.tmdb.org/t/p/$size$value")
    }
  }
}

internal const val providerQueryAllowed = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

internal fun providerURL(base: String, path: String, query: Map<String, String>): HttpUrl {
  val builder = base.toHttpUrl().newBuilder().addPathSegments(path)
  // keys sorted, values encoded down to the unreserved set, so "+" and "/" reach the server as %2B and %2F.
  for ((key, value) in query.toSortedMap()) {
    builder.addEncodedQueryParameter(key, percentEncodedForProvider(value, providerQueryAllowed))
  }
  return builder.build()
}

internal fun validateCredential(value: String) {
  val bytes = value.toByteArray(Charsets.UTF_8)
  if (bytes.size !in 1..2048 || !bytes.all { (it.toInt() and 0xff) in 0x21..0x7e }) {
    throw CatalogError.InvalidCredential
  }
}
