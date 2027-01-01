package app.navigator.core

import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.get
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.sdk.model.api.MediaType
import org.jellyfin.sdk.model.api.SortOrder
import org.jellyfin.sdk.model.api.request.GetItemsRequest

@Serializable
public data class JellyfinLibraryIndex(
  val movies: Map<String, String> = emptyMap(),
  val series: Map<String, String> = emptyMap(),
  @Serializable(with = JellyfinInstantSerializer::class)
  val updatedAt: Instant = Instant.now(),
) {
  public fun itemID(kind: CatalogKind, imdbID: String): String? =
    (if (kind == CatalogKind.movie) movies else series)[imdbID]

  public fun entry(title: CatalogTitle): CatalogEntry =
    CatalogEntry(title = title, libraryItemID = itemID(kind = title.kind, imdbID = title.id))

  public companion object {
    internal operator fun invoke(rows: List<BaseItemDto>): JellyfinLibraryIndex {
      val movies = mutableMapOf<String, String>()
      val series = mutableMapOf<String, String>()
      for (row in rows) {
        val kind = row.catalogKind ?: continue
        val imdbID = row.imdbID ?: continue
        val id = row.id.jellyfinId()
        when (kind) {
          CatalogKind.movie -> movies.putIfAbsent(imdbID, id)
          CatalogKind.series -> series.putIfAbsent(imdbID, id)
        }
      }
      return JellyfinLibraryIndex(movies = movies, series = series)
    }
  }
}

public sealed interface LibraryAvailability {
  public data class Available(val itemID: String) : LibraryAvailability

  public data object Missing : LibraryAvailability

  public data object Unknown : LibraryAvailability
}

internal class LibraryIndexMemory {
  /**
   * The server lists any titles for a provider ID filter, so later lookups
   * go straight to its search.
   */
  @Volatile
  var ignoresProviderFilter: Boolean = false

  private val mutex = Mutex()
  private var cached: JellyfinLibraryIndex? = null
  private var inFlight: Deferred<JellyfinLibraryIndex>? = null

  // swift runs the fetch in an unstructured Task, so it finishes even when the caller
  // that started it goes away. this scope plays that part.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  suspend fun load(force: Boolean, fetch: suspend () -> JellyfinLibraryIndex): JellyfinLibraryIndex {
    val (task, owner) = mutex.withLock {
      val hit = cached
      if (!force && hit != null && hit.updatedAt.isAfter(Instant.now().minusSeconds(300))) return hit
      val running = inFlight
      if (running != null) {
        running to false
      } else {
        val started = scope.async { fetch() }
        inFlight = started
        started to true
      }
    }
    // a caller that joins a running fetch shares its result or error, as in swift.
    if (!owner) return task.await()
    return awaitOwned(task, force)
  }

  private suspend fun awaitOwned(task: Deferred<JellyfinLibraryIndex>, force: Boolean): JellyfinLibraryIndex {
    try {
      val result = task.await()
      mutex.withLock { cached = result }
      return result
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Throwable) {
      val fallback = mutex.withLock { cached }
      if (fallback != null && !force) return fallback
      throw error
    } finally {
      withContext(NonCancellable) {
        mutex.withLock { if (inFlight === task) inFlight = null }
      }
    }
  }
}

@Serializable
public data class ContinueWatchingEntry(
  val entry: CatalogEntry,
  val playableItem: MediaItem,
  val coordinates: EpisodeCoordinates?,
  val state: State,
  val positionSeconds: Double,
  val durationSeconds: Double,
) {
  @Serializable
  public enum class State(public val rawValue: String) {
    @SerialName("resume")
    resume("resume"),

    @SerialName("nextUp")
    nextUp("nextUp"),
    ;

    public companion object {
      public fun fromRawValue(raw: String): State? = entries.firstOrNull { it.rawValue == raw }
    }
  }

  val id: String
    get() = entry.id

  val caption: String?
    get() = coordinates?.code

  val progress: Double?
    get() = if (state == State.resume && durationSeconds > 0) min(1.0, positionSeconds / durationSeconds) else null

  val timeLeft: TimeLeftLabel?
    get() = if (state == State.resume && durationSeconds > 0) TimeLeftLabel(seconds = durationSeconds - positionSeconds) else null

  val resumeMenuSubtitle: String?
    get() {
      val text = listOfNotNull(caption, timeLeft?.label).joinToString(" · ")
      return text.ifEmpty { null }
    }
}

/** The parts of Home that load on their own. */
public enum class HomePart {
  /** The hero and the recently added rows. */
  recent,
  continueWatching,
  catalogs,
}

@Serializable
public data class LibraryHomeContent(
  val featured: List<CatalogEntry> = emptyList(),
  val sections: List<CatalogSection> = emptyList(),
  val continueWatching: List<ContinueWatchingEntry> = emptyList(),
  val index: JellyfinLibraryIndex? = null,
  /**
   * What is still on its way in a first load, which shows each part as it
   * arrives. Home draws a loading shape in its place. Never saved.
   */
  @Transient val pending: Set<HomePart> = emptySet(),
)

public suspend fun JellyfinService.loadLibraryIndex(force: Boolean = false): JellyfinLibraryIndex {
  val index = libraryIndexMemory.load(force) {
    val request = libraryParameters().copy(
      includeItemTypes = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES),
      fields = listOf(ItemFields.PROVIDER_IDS),
    )
    val result = clientWithTimeout(30.0).libraryApi.getItems(request).content
    JellyfinLibraryIndex(result.items)
  }
  currentCoroutineContext().ensureActive()
  return index
}

public suspend fun JellyfinService.findLibraryItem(
  kind: CatalogKind,
  imdbID: String,
  index: JellyfinLibraryIndex? = null,
): String? {
  if (!imdbID.isIMDbID) return null
  val known = index ?: runCatchingCancellable { loadLibraryIndex() }.getOrNull()
  currentCoroutineContext().ensureActive()
  known?.itemID(kind = kind, imdbID = imdbID)?.let { return it }
  if (!libraryIndexMemory.ignoresProviderFilter) {
    val rows = libraryRows(kind, "anyProviderIdEquals" to "imdb.$imdbID")
    // aiostreams ignores this filter and lists any titles, so a row with another
    // id means the server did not look. its search takes an imdb id.
    if (rows.none { it.imdbID != imdbID }) return JellyfinService.exactLibraryMatch(rows, kind = kind, imdbID = imdbID)
    libraryIndexMemory.ignoresProviderFilter = true
  }
  val found = libraryRows(kind, "searchTerm" to imdbID)
  return JellyfinService.exactLibraryMatch(found, kind = kind, imdbID = imdbID)
}

// the kotlin sdk's getItems has no anyProviderIdEquals, so this sends the same
// query getItems would, plus the filter.
private suspend fun JellyfinService.libraryRows(kind: CatalogKind, filter: Pair<String, String>): List<BaseItemDto> {
  val query = mapOf<String, Any?>(
    "userId" to session.userID.jellyfinUUID(),
    "recursive" to true,
    "enableImages" to false,
    "enableUserData" to false,
    "enableTotalRecordCount" to false,
    "includeItemTypes" to listOf(if (kind == CatalogKind.movie) BaseItemKind.MOVIE else BaseItemKind.SERIES),
    "fields" to listOf(ItemFields.PROVIDER_IDS),
    "limit" to 2,
    filter,
  )
  return client.get<BaseItemDtoQueryResult>("/Items", queryParameters = query).content.items
}

/**
 * What the library index says about a title, without asking the server
 * about that one title. A card on screen uses it; the page it opens still
 * checks with [libraryAvailability], which also finds a title added in the
 * last five minutes.
 */
public suspend fun JellyfinService.indexedAvailability(title: CatalogTitle): LibraryAvailability {
  if (!title.id.isIMDbID) return LibraryAvailability.Unknown
  val index = runCatchingCancellable { loadLibraryIndex() }.getOrNull() ?: return LibraryAvailability.Unknown
  return index.itemID(kind = title.kind, imdbID = title.id)?.let { LibraryAvailability.Available(itemID = it) } ?: LibraryAvailability.Missing
}

public suspend fun JellyfinService.libraryAvailability(entry: CatalogEntry): LibraryAvailability =
  entry.libraryItemID?.let { LibraryAvailability.Available(itemID = it) } ?: libraryAvailability(entry.title)

public suspend fun JellyfinService.libraryAvailability(
  title: CatalogTitle,
  index: JellyfinLibraryIndex? = null,
): LibraryAvailability =
  try {
    val id = findLibraryItem(kind = title.kind, imdbID = title.id, index = index)
    if (id != null) LibraryAvailability.Available(itemID = id) else LibraryAvailability.Missing
  } catch (cancel: CancellationException) {
    throw cancel
  } catch (error: Throwable) {
    currentCoroutineContext().ensureActive()
    LibraryAvailability.Unknown
  }

internal fun JellyfinService.Companion.exactLibraryMatch(rows: List<BaseItemDto>, kind: CatalogKind, imdbID: String): String? {
  if (rows.size != 1) return null
  val row = rows.first()
  if (row.catalogKind != kind || row.imdbID != imdbID) return null
  return row.id.jellyfinId()
}

internal fun JellyfinService.libraryArtwork(dto: BaseItemDto): JellyfinService.LibraryArtwork? {
  val item = JellyfinService.mediaItem(dto) ?: return null
  return JellyfinService.LibraryArtwork(
    poster = item.poster?.let { imageURL(it, maxWidth = 780) },
    backdrop = item.backdrop?.let { imageURL(it, maxWidth = 1920) },
    logo = item.logo?.let { imageURL(it, maxWidth = 1000) },
  )
}

public suspend fun JellyfinService.loadRecentlyAdded(
  kind: CatalogKind,
  limit: Int = 24,
  libraryArtwork: Boolean = false,
): List<CatalogEntry> {
  if (limit <= 0) return emptyList()
  val request = libraryParameters().copy(
    includeItemTypes = listOf(if (kind == CatalogKind.movie) BaseItemKind.MOVIE else BaseItemKind.SERIES),
    sortBy = listOf(ItemSortBy.DATE_CREATED),
    sortOrder = listOf(SortOrder.DESCENDING),
    limit = limit,
    fields = listOf(ItemFields.PROVIDER_IDS, ItemFields.GENRES, ItemFields.OVERVIEW),
  ).withCardImages()
  val result = client.libraryApi.getItems(request).content
  return JellyfinService.recentEntries(result.items, kind = kind, libraryArtwork = libraryArtwork) { libraryArtwork(it) }
}

/**
 * Library movies and shows whose names match `term`, as Search cards.
 * Search lists them with the catalog's results, so it finds titles the
 * catalog does not list and titles with no IMDb ID.
 */
public suspend fun JellyfinService.searchLibrary(
  term: String,
  limit: Int = 24,
  libraryArtwork: Boolean = false,
): List<CatalogEntry> {
  val text = term.nonBlank
  if (limit <= 0 || text == null) return emptyList()
  val request = libraryParameters().copy(
    searchTerm = text,
    includeItemTypes = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES),
    limit = limit,
    fields = listOf(ItemFields.PROVIDER_IDS, ItemFields.GENRES, ItemFields.OVERVIEW),
  ).withCardImages()
  // a slow server must not hold the catalog's results back for long.
  val result = clientWithTimeout(10.0).libraryApi.getItems(request).content
  return JellyfinService.searchEntries(result.items, libraryArtwork = libraryArtwork) { libraryArtwork(it) }
}

public suspend fun JellyfinService.loadContinueWatching(
  index: JellyfinLibraryIndex,
  includeNextUp: Boolean = true,
  libraryArtwork: Boolean = false,
): List<ContinueWatchingEntry> {
  val (resume, next) = loadWatchingItems(includeNextUp)
  val items = JellyfinService.continueWatching(
    resume = resume,
    nextUp = next,
    index = index,
    libraryArtwork = libraryArtwork,
  ) { this.libraryArtwork(it) }
  currentCoroutineContext().ensureActive()
  return items
}

/** The titles in progress and the next episodes, as the server lists them. */
private suspend fun JellyfinService.loadWatchingItems(includeNextUp: Boolean): Pair<List<BaseItemDto>, List<BaseItemDto>> =
  coroutineScope {
    val resume = async { loadResumeItems() }
    val next = async {
      if (includeNextUp) runCatchingCancellable { loadNextUpItems() }.getOrNull() ?: emptyList() else emptyList()
    }
    resume.await() to next.await()
  }

/**
 * `libraryOnly` keeps a discovery row only where it has at least three
 * library titles, as the mobile store build does. Without it, every
 * discovery row shows in full, as Home does when signed out.
 *
 * [onPart] gets Home each time another part of it lands, until the last
 * one, which is in the returned content.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public suspend fun JellyfinService.loadLibraryHome(
  metadata: MetadataClient = MetadataClient(),
  cached: LibraryHomeContent? = null,
  includeNextUp: Boolean = true,
  libraryOnly: Boolean = true,
  onPart: ((LibraryHomeContent) -> Unit)? = null,
): LibraryHomeContent {
  // With Jellyfin as the source, library cards show the server's
  // artwork, as the title pages they open do.
  val libraryArtwork = metadata.usesLibraryMetadata
  val content = coroutineScope {
    val recentMovies = async { loadRecentlyAdded(kind = CatalogKind.movie, libraryArtwork = libraryArtwork) }
    val recentSeries = async { loadRecentlyAdded(kind = CatalogKind.series, libraryArtwork = libraryArtwork) }
    val discovery = async { runCatchingCancellable { metadata.discoverySections() }.getOrNull() }
    val library = async { runCatchingCancellable { loadLibraryIndex() }.getOrNull() ?: cached?.index }
    // asked for with the rest. it needs the library list only to name its shows, and that list is the slowest answer.
    val watching = async { runCatchingCancellable { loadWatchingItems(includeNextUp) }.getOrNull() }

    val recent = async {
      val movies = recentMovies.await()
      val shows = recentSeries.await()
      val sections = listOf(
        CatalogSection(id = "jellyfin:recent-movies", name = "Recently added movies", items = movies),
        CatalogSection(id = "jellyfin:recent-shows", name = "Recently added shows", items = shows),
      ).filter { it.items.isNotEmpty() }
      JellyfinService.featuredEntries(movies = movies, shows = shows) to sections
    }
    val resume = async {
      val rows = watching.await()
      fun entries(index: JellyfinLibraryIndex): List<ContinueWatchingEntry> =
        JellyfinService.continueWatching(rows?.first.orEmpty(), rows?.second.orEmpty(), index, libraryArtwork) { libraryArtwork(it) }
      when {
        // nobody is watching anything: the library list would not change that.
        rows != null && entries(JellyfinLibraryIndex()).isEmpty() -> emptyList()
        else -> library.await()?.takeIf { rows != null }?.let(::entries) ?: cached?.continueWatching ?: emptyList()
      }
    }
    val catalogs = async {
      val discovered = discovery.await()
      val index = library.await()
      if (!libraryOnly) {
        // Library titles open their library page; the rest open the
        // provider's title page. A failed fetch keeps the cached rows.
        val rows = discovered ?: (cached?.sections ?: emptyList()).mapNotNull { section ->
          if (section.id.startsWith("catalog:")) {
            CatalogSection(id = section.id.removePrefix("catalog:"), name = section.name, items = section.items)
          } else {
            null
          }
        }
        rows.map { CatalogSection(id = "catalog:${it.id}", name = it.name, items = mapToLibrary(it.items, index)) }
      } else if (discovered != null && index != null) {
        JellyfinService.libraryDiscoverySections(discovered, index = index, shown = recent.await().second)
      } else {
        // Recheck cached matches against the refreshed index and recent rail.
        val previous = (cached?.sections ?: emptyList()).filter { it.id.startsWith("library:") }
        val original = previous.map { CatalogSection(id = it.id.removePrefix("library:"), name = it.name, items = it.items) }
        val shown = recent.await().second
        index?.let { JellyfinService.libraryDiscoverySections(original, index = it, shown = shown) } ?: emptyList()
      }
    }

    if (onPart != null) {
      fun <T> Deferred<T>.arrived(): T? = if (isCompleted) getCompleted() else null
      fun showParts() {
        val rows = recent.arrived()
        val watched = resume.arrived()
        // under the recent rows, so they wait for those and never push them down.
        val below = if (rows == null) null else catalogs.arrived()
        val pending = buildSet {
          if (rows == null) add(HomePart.recent)
          if (watched == null) add(HomePart.continueWatching)
          if (below == null) add(HomePart.catalogs)
        }
        if (pending.isEmpty()) return
        onPart(
          LibraryHomeContent(
            featured = rows?.first.orEmpty(),
            sections = rows?.second.orEmpty() + below.orEmpty(),
            continueWatching = watched.orEmpty(),
            index = library.arrived(),
            pending = pending,
          ),
        )
      }
      // the caller's thread runs these one after another. a failed part ends the whole load below.
      for (part in listOf(recent, resume, catalogs)) launch { part.await(); showParts() }
    }

    val (featured, librarySections) = recent.await()
    LibraryHomeContent(
      featured = featured,
      sections = librarySections + catalogs.await(),
      continueWatching = resume.await(),
      index = library.await(),
    )
  }
  currentCoroutineContext().ensureActive()
  return content
}

/**
 * The Home hero's titles. A slide is a full-width backdrop, so a title
 * without one (often a home video with no IMDb ID) stays on its row.
 */
internal fun JellyfinService.Companion.featuredEntries(movies: List<CatalogEntry>, shows: List<CatalogEntry>): List<CatalogEntry> =
  interleave(movies, shows).filter { it.title.backdrop != null }.take(HomeLayout.heroLimit)

internal fun JellyfinService.Companion.libraryDiscoverySections(
  sections: List<CatalogSection>,
  index: JellyfinLibraryIndex,
  shown: List<CatalogSection>,
  minimum: Int = 3,
): List<CatalogSection> {
  val shownIDs = shown.flatMap { it.items }.map { it.id }.toSet()
  return sections.mapNotNull { section ->
    val matches = mapToLibrary(section.items, index).filter { it.libraryItemID != null && it.id !in shownIDs }
    if (matches.size < minimum) return@mapNotNull null
    CatalogSection(id = "library:${section.id}", name = section.name, items = matches)
  }
}

/**
 * A library movie or show as a card. A title with no IMDb ID keeps its
 * item ID as its title ID, so it still shows on Home and in Search.
 * Its art always comes from the server, because the catalog art
 * services look titles up by IMDb ID.
 */
internal fun JellyfinService.Companion.libraryEntry(
  row: BaseItemDto,
  kind: CatalogKind,
  libraryArtwork: Boolean,
  artwork: (BaseItemDto) -> JellyfinService.LibraryArtwork?,
): CatalogEntry? {
  if (row.catalogKind != kind || row.looksLikeLiveChannel) return null
  val id = row.id.jellyfinId()
  val name = row.name?.nonBlank ?: return null
  val imdb = row.imdbID
  var title = CatalogTitle(id = imdb ?: id, kind = kind, name = name)
  title = if (imdb != null && !libraryArtwork) {
    title.copy(
      poster = metahubArtwork("poster", size = "small", id = imdb),
      backdrop = metahubArtwork("background", id = imdb),
      logo = metahubArtwork("logo", id = imdb),
    )
  } else {
    val server = artwork(row)
    title.copy(poster = server?.poster, backdrop = server?.backdrop, logo = server?.logo)
  }
  title = title.copy(
    overview = row.overview?.nonBlank,
    year = row.productionYear,
    releaseInfo = row.productionYear?.toString(),
    certification = row.officialRating?.nonBlank,
    genres = row.genres?.mapNotNull { it.nonBlank },
  )
  return CatalogEntry(title = title, libraryItemID = id)
}

/**
 * `libraryArtwork` gives every card the server's art, as the Jellyfin
 * metadata source does. Otherwise only titles with no IMDb ID use it.
 */
internal fun JellyfinService.Companion.recentEntries(
  rows: List<BaseItemDto>,
  kind: CatalogKind,
  libraryArtwork: Boolean = false,
  artwork: (BaseItemDto) -> JellyfinService.LibraryArtwork? = { null },
): List<CatalogEntry> =
  unique(rows.mapNotNull { libraryEntry(it, kind = kind, libraryArtwork = libraryArtwork, artwork = artwork) }) { it.id }

internal fun JellyfinService.Companion.searchEntries(
  rows: List<BaseItemDto>,
  libraryArtwork: Boolean = false,
  artwork: (BaseItemDto) -> JellyfinService.LibraryArtwork? = { null },
): List<CatalogEntry> =
  unique(
    rows.mapNotNull { row ->
      row.catalogKind?.let { libraryEntry(row, kind = it, libraryArtwork = libraryArtwork, artwork = artwork) }
    },
  ) { it.id }

internal fun JellyfinService.Companion.continueWatching(
  resume: List<BaseItemDto>,
  nextUp: List<BaseItemDto>,
  index: JellyfinLibraryIndex,
  libraryArtwork: Boolean = false,
  artwork: (BaseItemDto) -> JellyfinService.LibraryArtwork? = { null },
): List<ContinueWatchingEntry> {
  val movieIMDb = mutableMapOf<String, String>()
  val seriesIMDb = mutableMapOf<String, String>()
  for ((imdb, id) in index.movies.entries.sortedBy { it.key }) movieIMDb.putIfAbsent(id, imdb)
  for ((imdb, id) in index.series.entries.sortedBy { it.key }) seriesIMDb.putIfAbsent(id, imdb)

  fun entry(dto: BaseItemDto, state: ContinueWatchingEntry.State): ContinueWatchingEntry? {
    val item = mediaItem(dto) ?: return null
    if (dto.locationType == LocationType.VIRTUAL) return null
    val position = secondsFromTicks(dto.userData?.playbackPositionTicks)
    if (!(state == ContinueWatchingEntry.State.nextUp || position > 0)) return null
    val coordinates = dto.episodeCoordinates
    val title: CatalogTitle
    val titleID: String
    val imdb: String?
    val movieName = dto.name?.nonBlank
    val seriesID = dto.seriesId?.jellyfinId()
    val seriesName = dto.seriesName?.nonBlank
    // a title with no imdb id keeps its item id, as on the recent rows.
    if (item.kind == MediaKind.movie && state == ContinueWatchingEntry.State.resume && movieName != null) {
      imdb = dto.imdbID ?: movieIMDb[item.id]
      titleID = item.id
      title = CatalogTitle(id = imdb ?: item.id, kind = CatalogKind.movie, name = movieName)
    } else if (item.kind == MediaKind.episode && coordinates != null && seriesID != null && seriesName != null) {
      imdb = seriesIMDb[seriesID]
      titleID = seriesID
      title = CatalogTitle(id = imdb ?: seriesID, kind = CatalogKind.series, name = seriesName)
    } else {
      return null
    }
    val artworkTitle = if (imdb != null && !libraryArtwork) {
      title.copy(backdrop = metahubArtwork("background", id = imdb))
    } else {
      // An episode's row carries its show's backdrop and logo.
      val server = artwork(dto)
      title.copy(backdrop = server?.backdrop, logo = server?.logo)
    }
    return ContinueWatchingEntry(
      entry = CatalogEntry(title = artworkTitle, libraryItemID = titleID),
      playableItem = item,
      coordinates = coordinates,
      state = state,
      positionSeconds = if (state == ContinueWatchingEntry.State.resume) position else 0.0,
      durationSeconds = secondsFromTicks(dto.runTimeTicks),
    )
  }

  val merged = resume.mapNotNull { entry(it, ContinueWatchingEntry.State.resume) } +
    nextUp.mapNotNull { entry(it, ContinueWatchingEntry.State.nextUp) }
  return unique(merged) { it.id }.take(24)
}

private suspend fun JellyfinService.loadResumeItems(): List<BaseItemDto> {
  val userID = session.userID.jellyfinUUID()
  return try {
    client.libraryApi.getResumeItems(
      userId = userID,
      limit = 24,
      mediaTypes = listOf(MediaType.VIDEO),
      enableUserData = true,
      fields = listOf(ItemFields.PROVIDER_IDS),
      enableTotalRecordCount = false,
    ).content.items
  } catch (error: InvalidStatusException) {
    if (error.status != 404) throw error
    // servers before 10.9 only serve the per-user path.
    val query = mapOf<String, Any?>(
      "userId" to userID,
      "limit" to 24,
      "mediaTypes" to listOf(MediaType.VIDEO),
      "enableUserData" to true,
      "fields" to listOf(ItemFields.PROVIDER_IDS),
      "enableTotalRecordCount" to false,
    )
    client.get<BaseItemDtoQueryResult>(
      "/Users/{userId}/Items/Resume",
      pathParameters = mapOf("userId" to userID),
      queryParameters = query,
    ).content.items
  }
}

/**
 * Asks for the image tags a card draws, one of each kind. The library
 * index leaves them out to stay small.
 */
private fun GetItemsRequest.withCardImages(): GetItemsRequest = copy(
  enableImages = true,
  imageTypeLimit = 1,
  enableImageTypes = listOf(ImageType.PRIMARY, ImageType.BACKDROP, ImageType.LOGO),
)

private fun JellyfinService.libraryParameters(): GetItemsRequest = GetItemsRequest(
  userId = session.userID.jellyfinUUID(),
  recursive = true,
  enableImages = false,
  enableUserData = false,
  enableTotalRecordCount = false,
)
