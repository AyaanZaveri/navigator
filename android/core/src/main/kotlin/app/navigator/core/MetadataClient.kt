package app.navigator.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient

public class MetadataClient(
  preferences: MetadataPreferences = MetadataPreferences(),
  session: OkHttpClient = NavigatorHttp.default,
  private val cache: StartupCache? = null,
  public val titleRevision: Int = 0,
  seerr: SeerrSession? = null,
  seerrClient: SeerrClient? = null,
) {
  private val preferences: MetadataPreferences =
    MetadataPreferences(provider = preferences.provider, tmdbToken = preferences.tmdbToken, mdbListKey = preferences.mdbListKey)
  private val session: OkHttpClient = session
  public val cinemeta: CinemetaClient = CinemetaClient(session = session)
  private val http: CatalogHTTP = CatalogHTTP(session)
  private val seerrTMDB: TMDBClient? = seerr?.let { TMDBClient(SeerrMetadata(it, seerrClient ?: SeerrClient(session))) }

  /**
   * Library titles read the server's details and artwork (see
   * `MetadataPreferences.usesLibraryMetadata`).
   */
  public val usesLibraryMetadata: Boolean get() = preferences.usesLibraryMetadata

  private val tmdb: TMDBClient? get() = preferences.tmdbToken?.let { TMDBClient(token = it, session = session) }
  private val selectedTMDB: TMDBClient? get() = if (preferences.provider == MetadataProvider.tmdb) tmdb else null

  /**
   * Where a title outside the library gets TMDB's data: TMDB itself, or the
   * connected Seerr. Null when only Cinemeta is left, or was chosen.
   */
  private val titleTMDB: TMDBClient? get() = selectedTMDB ?: if (usesLibraryMetadata) seerrTMDB else null

  public suspend fun cachedTitle(kind: CatalogKind, imdbID: String): CatalogTitle? {
    if (!imdbID.isIMDbID) return null
    return cache?.title(imdbID = imdbID, kind = kind, titleRevision = titleRevision)
  }

  public suspend fun title(kind: CatalogKind, imdbID: String): CatalogTitle {
    // a library title with no imdb id has nothing to look up in the catalog.
    if (!imdbID.isIMDbID) throw CatalogError.Unavailable
    try {
      val fresh = fetchTitle(kind = kind, imdbID = imdbID)
      val cached = cachedTitle(kind = kind, imdbID = imdbID)
      val title = CatalogTitle.merge(cached, fresh) ?: fresh
      currentCoroutineContext().ensureActive()
      runCatchingCancellable { cache?.saveTitle(title, titleRevision = titleRevision) }
      return title
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Exception) {
      currentCoroutineContext().ensureActive()
      cachedTitle(kind = kind, imdbID = imdbID)?.let { return it }
      throw error
    }
  }

  /** A title a page can draw, and whether it came from this device. */
  public data class PageTitle(val title: CatalogTitle, val isSaved: Boolean)

  /**
   * The title a page draws first: the copy on this device when it has
   * everything the page shows, else the provider's. [PageTitle.isSaved]
   * tells the page to refresh it with [title] after it has drawn.
   */
  public suspend fun pageTitle(kind: CatalogKind, imdbID: String): PageTitle? {
    cachedTitle(kind = kind, imdbID = imdbID)?.takeIf { it.fillsPage }?.let { return PageTitle(it, isSaved = true) }
    return runCatchingCancellable { title(kind = kind, imdbID = imdbID) }.getOrNull()?.let { PageTitle(it, isSaved = false) }
  }

  /**
   * [title] with a show's cast across every season, or null when there is
   * nothing to add.
   */
  public suspend fun addingFullCast(title: CatalogTitle): CatalogTitle? {
    val tmdbID = title.tmdbID ?: return null
    if (title.kind != CatalogKind.series) return null
    val aggregate = runCatchingCancellable { seriesCast(tmdbID = tmdbID) }.getOrNull()
    if (aggregate.isNullOrEmpty()) return null
    val regular = title.people.orEmpty()
    val people = TitlePerson.mergeCast(
      aggregate = aggregate,
      regular = regular.filter { it.credit == "Actor" },
      names = title.castNames.orEmpty(),
    ) + regular.filter { it.credit != "Actor" }
    return title.copy(people = people)
  }

  private suspend fun fetchTitle(kind: CatalogKind, imdbID: String): CatalogTitle {
    val selected = titleTMDB ?: return cinemeta.title(kind = kind, imdbID = imdbID)
    val (base, detail) = coroutineScope {
      val publicTitle = async { runCatchingCancellable { cinemeta.title(kind = kind, imdbID = imdbID) }.getOrNull() }
      val tmdbTitle = async { runCatchingCancellable { selected.title(kind = kind, imdbID = imdbID) }.getOrNull() }
      publicTitle.await() to tmdbTitle.await()
    }
    currentCoroutineContext().ensureActive()
    var merged = CatalogTitle.merge(base, detail) ?: throw CatalogError.Unavailable
    val names = unique((merged.castNames ?: emptyList()) + (base?.castNames ?: emptyList())) { it }
    if (names.isNotEmpty()) merged = merged.copy(castNames = names)
    return merged
  }

  public suspend fun search(
    kind: CatalogKind,
    query: String,
    onResults: (suspend (List<CatalogTitle>) -> Unit)? = null,
  ): List<CatalogTitle> {
    selectedTMDB?.let { return it.search(kind = kind, query = query, onResults = onResults) }
    titleTMDB?.let { seerr ->
      // seerr can be off or signed out, and search must still answer then
      val results = runCatchingCancellable { seerr.search(kind = kind, query = query, onResults = onResults) }.getOrNull()
      currentCoroutineContext().ensureActive()
      if (!results.isNullOrEmpty()) return results
    }
    return withoutMissingPosters(cinemeta.catalog(kind = kind, query = query))
  }

  /** The same titles, with no poster where the picture does not exist. */
  // cinemeta makes a poster address from every id, so only the picture's own
  // server knows. asked before the cards show, so none has to move later.
  private suspend fun withoutMissingPosters(titles: List<CatalogTitle>): List<CatalogTitle> = coroutineScope {
    titles.map { title ->
      async {
        val poster = title.poster
        if (poster != null && http.isMissing(poster, timeout = 1.0)) title.copy(poster = null) else title
      }
    }.awaitAll()
  }

  public suspend fun related(title: CatalogTitle, limit: Int = 12): List<CatalogTitle> {
    if (limit <= 0) return emptyList()
    val selected = titleTMDB
    if (selected != null) {
      val results = runCatchingCancellable { selected.recommendations(title, limit = limit) }.getOrNull()
      currentCoroutineContext().ensureActive()
      if (results != null && results.isNotEmpty()) return results
    }
    val results = cinemeta.catalog(kind = title.kind, limit = Int.MAX_VALUE)
    return results.filter { it.id != title.id }.take(limit)
  }

  /** Whether `cardArtwork(title)` can find art: it needs a TMDB token. */
  public val findsCardArtwork: Boolean get() = tmdb != null

  /**
   * A textless poster and logo for a poster card whose title has none,
   * such as a Cinemeta title. Empty without a TMDB token.
   */
  public suspend fun cardArtwork(title: CatalogTitle): CardArtwork {
    val client = tmdb ?: return CardArtwork()
    return client.cardArtwork(kind = title.kind, imdbID = title.id, tmdbID = title.tmdbID)
  }

  /**
   * The TMDB id Seerr wants for a title, from its IMDb id. Needs a TMDB token,
   * and is null without one or when TMDB does not know the title.
   */
  public suspend fun tmdbID(kind: CatalogKind, imdbID: String): Int? = tmdb?.tmdbID(kind = kind, imdbID = imdbID)

  public suspend fun movieCollection(title: CatalogTitle): MovieCollection? = (tmdb ?: seerrTMDB)?.movieCollection(title)

  public suspend fun seriesCast(tmdbID: Int): List<TitlePerson> = titleTMDB?.seriesCast(tmdbID = tmdbID) ?: emptyList()

  public suspend fun seasonFacts(tmdbID: Int, season: Int): Map<Int, EpisodeMetadata> =
    titleTMDB?.seasonFacts(tmdbID = tmdbID, season = season) ?: emptyMap()

  public suspend fun validateTMDBToken() {
    tmdb?.validateToken()
  }

  public suspend fun validateMDBListKey() {
    val key = preferences.mdbListKey ?: return
    validateCredential(key)
    try {
      val result = mdblist("user", key = key)
      val error = result["error"]
      val accepted = result.`object` != null &&
        (error == null || error.isNull || error.boolean == false) &&
        result["success"]?.boolean != false
      if (!accepted) throw CatalogError.RejectedCredential
    } catch (error: CatalogError.HttpStatus) {
      if (error.status in listOf(400, 401, 403)) throw CatalogError.RejectedCredential
      throw error
    }
  }

  public suspend fun rottenTomatoesRating(kind: CatalogKind, imdbID: String): Int? {
    if (!imdbID.isIMDbID) return null
    val key = preferences.mdbListKey ?: return null
    val type = if (kind == CatalogKind.movie) "movie" else "show"
    val result = try {
      mdblist("imdb/$type/$imdbID", key = key)
    } catch (error: CatalogError.HttpStatus) {
      if (error.status == 404) return null
      throw error
    }
    if (result["type"]?.string != type || result["ids"]?.get("imdb")?.string != imdbID) return null
    val score = result["ratings"]?.rows?.firstOrNull { it["source"]?.string == "tomatoes" }?.get("value")?.integer
    return score?.let { if (it in 0..100) it else null }
  }

  private suspend fun mdblist(path: String, key: String): ProviderJSON =
    http.json(providerURL(base = "https://api.mdblist.com", path = path, query = mapOf("apikey" to key)), timeout = 4.0)

  public suspend fun discoverySections(): List<CatalogSection> {
    val sections = tmdbDiscoverySections()
    currentCoroutineContext().ensureActive()
    return if (sections.isEmpty()) publicCatalogs(limit = 20) else sections
  }

  private suspend fun tmdbDiscoverySections(): List<CatalogSection> {
    val selected = selectedTMDB ?: return emptyList()
    return coroutineScope {
      TMDBClient.Feed.entries.map { feed ->
        async { runCatchingCancellable { selected.discovery(feed) }.getOrNull() }
      }.awaitAll()
    }.filterNotNull().filter { it.items.isNotEmpty() }
  }

  public suspend fun searchDiscovery(kind: CatalogKind = CatalogKind.movie, index: JellyfinLibraryIndex? = null): CatalogSection? {
    val selected = titleTMDB
    if (selected != null) {
      val feed = if (kind == CatalogKind.series) TMDBClient.Feed.trendingSeries else TMDBClient.Feed.trendingMovies
      val trending = runCatchingCancellable { selected.discovery(feed) }.getOrNull()
      currentCoroutineContext().ensureActive()
      if (trending != null && trending.items.isNotEmpty()) {
        return CatalogSection(id = trending.id, name = trending.name, items = mapToLibrary(trending.items, index = index).take(12))
      }
    }
    val titles = cinemeta.catalog(kind = kind, limit = 12)
    if (titles.isEmpty()) return null
    return CatalogSection(
      id = "cinemeta-${kind.rawValue}",
      name = if (kind == CatalogKind.series) "Popular TV shows" else "Popular movies",
      items = titles.map { index?.entry(it) ?: CatalogEntry(title = it) },
    )
  }

  public suspend fun loadPublicHome(today: Instant = Instant.now()): LibraryHomeContent = coroutineScope {
    val catalogs = async { runCatchingCancellable { publicCatalogs(limit = Int.MAX_VALUE) }.getOrNull() }
    val discovery = async { tmdbDiscoverySections() }
    // ISO 8601 calendar day in GMT, as Date.ISO8601FormatStyle writes it.
    val date = today.atOffset(ZoneOffset.UTC).toLocalDate().toString()
    var featured: List<CatalogEntry> = emptyList()
    val selected = selectedTMDB
    if (selected != null) {
      val movies = async { runCatchingCancellable { selected.featured(kind = CatalogKind.movie, today = date) }.getOrNull() }
      val shows = async { runCatchingCancellable { selected.featured(kind = CatalogKind.series, today = date) }.getOrNull() }
      featured = interleave(movies.await() ?: emptyList(), shows.await() ?: emptyList())
        .take(HomeLayout.heroLimit)
        .map { CatalogEntry(title = it) }
    }
    val cinemetaSections = catalogs.await() ?: emptyList()
    if (featured.isEmpty()) featured = cinemetaFeatured(cinemetaSections, today = date)
    val sections = discovery.await()
    val rows = if (sections.isEmpty()) {
      cinemetaSections.map { CatalogSection(id = it.id, name = it.name, items = it.items.take(20)) }
    } else {
      sections
    }
    currentCoroutineContext().ensureActive()
    if (featured.isEmpty() && rows.isEmpty()) throw CatalogError.Unavailable
    LibraryHomeContent(featured = featured, sections = rows)
  }

  private suspend fun publicCatalogs(limit: Int): List<CatalogSection> {
    val (movies, shows) = coroutineScope {
      val movieTask = async { runCatchingCancellable { cinemeta.catalog(kind = CatalogKind.movie, limit = limit) }.getOrNull() }
      val showTask = async { runCatchingCancellable { cinemeta.catalog(kind = CatalogKind.series, limit = limit) }.getOrNull() }
      movieTask.await() to showTask.await()
    }
    val rows = listOf(
      CatalogSection(id = "cinemeta-movie", name = "Popular movies", items = (movies ?: emptyList()).map { CatalogEntry(title = it) }),
      CatalogSection(id = "cinemeta-series", name = "Popular TV shows", items = (shows ?: emptyList()).map { CatalogEntry(title = it) }),
    ).filter { it.items.isNotEmpty() }
    currentCoroutineContext().ensureActive()
    if (rows.isEmpty()) throw CatalogError.Unavailable
    return rows
  }

  public companion object {
    internal fun cinemetaFeatured(sections: List<CatalogSection>, today: String): List<CatalogEntry> {
      val eligible = sections.map { section ->
        section.items.mapNotNull { entry ->
          val title = entry.title
          if (title.backdrop == null || validRating(title.imdbRating) == null ||
            !hasPremiered(title.releaseDate ?: title.releaseInfo, today = today)
          ) {
            return@mapNotNull null
          }
          entry.copy(title = title.copy(logo = title.logo ?: metahubArtwork("logo", id = title.id)))
        }
      }
      return interleave(eligible.getOrNull(0) ?: emptyList(), eligible.getOrNull(1) ?: emptyList()).take(HomeLayout.heroLimit)
    }
  }
}

private val isoDay = Regex("""\A[0-9]{4}-[0-9]{2}-[0-9]{2}\z""")

internal fun hasPremiered(released: String?, today: String): Boolean {
  val date = released?.take(10) ?: return false
  if (!isoDay.containsMatchIn(date) || date > today) return false
  // a strict parse that round-trips rejects days such as 2024-02-30.
  val parsed = runCatching { LocalDate.parse(date) }.getOrNull() ?: return false
  return parsed.toString() == date
}

internal fun <Element> interleave(first: List<Element>, second: List<Element>): List<Element> =
  (0 until maxOf(first.size, second.size)).flatMap { index ->
    buildList {
      if (index < first.size) add(first[index])
      if (index < second.size) add(second[index])
    }
  }

internal fun mapToLibrary(entries: List<CatalogEntry>, index: JellyfinLibraryIndex?): List<CatalogEntry> {
  if (index == null) return entries
  // the index holds imdb ids only; a library title without one keeps its item.
  return entries.map { entry -> if (entry.title.id.isIMDbID) index.entry(entry.title) else entry }
}
