package app.navigator.core

import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * TMDB's titles, text and artwork through a connected Seerr server. Seerr
 * reads TMDB with its own access and answers with the same data under
 * camelCase names, so [TMDBClient] asks here when there is no TMDB token and
 * reads the answer as if TMDB had sent it. From `lib/server/seerr/metadata.ts`.
 */
internal class SeerrMetadata(private val session: SeerrSession, private val client: SeerrClient) {
  /** What to ask Seerr for one TMDB path, and how to turn its answer into TMDB's. */
  class Route(
    val path: String,
    val query: Map<String, String> = emptyMap(),
    val shape: (ProviderJSON) -> ProviderJSON = { it },
  )

  suspend fun json(path: String, query: Map<String, String>, timeout: Double): ProviderJSON {
    // seerr has no image lists and no charts, so those fail here without a request
    val route = route(path, query) ?: throw CatalogError.Unavailable
    if (resting[session.server]?.hasNotPassedNow() == true) throw CatalogError.Unavailable
    try {
      return route.shape(tmdb(client.read(session, path = route.path, query = route.query, timeout = timeout)))
    } catch (error: CatalogError.Unavailable) {
      resting[session.server] = TimeSource.Monotonic.markNow() + 30.seconds
      throw error
    }
  }

  companion object {
    /**
     * Servers that did not answer, and until when to leave them alone. One
     * title makes several requests, and a home server that is asleep would
     * hold each of them for the whole timeout.
     */
    private val resting = ConcurrentHashMap<String, TimeMark>()

    private val lookupPrefix = Regex("""\b(imdb|tmdb|tvdb|year):""", RegexOption.IGNORE_CASE)
    private val capital = Regex("[A-Z]")

    /** Seerr's names for fields that are more than TMDB's in camelCase. */
    private val renamed = mapOf("collection" to "belongs_to_collection", "releases" to "release_dates")

    /** Seerr's own additions, which are large and never read as metadata. */
    private val dropped = setOf("mediaInfo", "relatedVideos", "watchProviders", "keywords")

    /** The routes hold only parameters in Seerr's API file, because Seerr answers 400 to any other. */
    fun route(path: String, query: Map<String, String>): Route? {
      val language = query["language"]?.let { mapOf("language" to it) } ?: emptyMap()
      val parts = path.split("/").filter { it.isNotEmpty() }
      val kind = parts.firstOrNull()
      return when {
        kind == "find" && parts.size == 2 -> Route("search", mapOf("query" to "imdb:${parts[1]}")) { page ->
          ProviderJSON.of(mapOf("movie_results" to page.rows("movie"), "tv_results" to page.rows("tv")))
        }
        kind == "search" && parts.size == 2 -> {
          // "imdb:" and similar prefixes are lookups in seerr, not words to search for
          val words = lookupPrefix.replace(query["query"].orEmpty()) { "${it.groupValues[1]} " }
          Route("search", language + mapOf("query" to words, "page" to (query["page"] ?: "1"))) { page ->
            if (parts[1] == "multi") page else page.with("results", page.rows(parts[1]))
          }
        }
        kind == "trending" && parts.size == 3 -> Route("discover/trending", language) { page -> page.with("results", page.rows(parts[1])) }
        (kind == "movie" || kind == "tv") && parts.size in 2..3 -> {
          if (parts[1].toIntOrNull() == null) return null
          val details = "$kind/${parts[1]}"
          when (parts.getOrNull(2)) {
            null -> Route(details, language)
            "recommendations" -> Route(path, language)
            // seerr keeps the full cast in the title's details
            "aggregate_credits" -> Route(details, language) { title -> title["credits"]?.with("id", title["id"]) ?: title }
            else -> null
          }
        }
        kind == "tv" && parts.size == 4 && parts[2] == "season" -> Route(path, language)
        kind == "collection" && parts.size == 2 -> Route(path, language)
        else -> null
      }
    }

    fun tmdb(value: ProviderJSON): ProviderJSON {
      value.`object`?.let { fields ->
        return ProviderJSON.of(
          fields.filterKeys { it !in dropped }.entries.associate { (key, field) ->
            val name = renamed[key] ?: capital.replace(key) { "_${it.value.lowercase()}" }
            // tmdb sends the file path alone, and seerr sends a full address for an episode's still
            name to if (name == "still_path") filePath(field) else tmdb(field)
          },
        )
      }
      value.array?.let { items -> return ProviderJSON.of(items.map(::tmdb)) }
      return value
    }

    private fun filePath(value: ProviderJSON): ProviderJSON =
      value.text?.split("/")?.lastOrNull { it.isNotEmpty() }?.let { ProviderJSON.of("/$it") } ?: value

    private fun ProviderJSON.with(key: String, value: ProviderJSON?): ProviderJSON =
      if (value == null) this else ProviderJSON.of(`object`.orEmpty() + (key to value))

    private fun ProviderJSON.rows(type: String): ProviderJSON =
      ProviderJSON.of(this["results"]?.rows.orEmpty().filter { it["media_type"]?.text == type })
  }
}
