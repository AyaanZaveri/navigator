package app.navigator.ui.title

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.navigator.ui.components.CardArtWarmer
import app.navigator.core.ImageRef
import app.navigator.core.EpisodeCardLayout
import app.navigator.core.ArtworkSize
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.EpisodeCoordinates
import app.navigator.core.JellyfinService
import app.navigator.core.LibraryTitleSnapshot
import app.navigator.core.LocalLikes
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.MetadataClient
import app.navigator.core.MovieCollection
import app.navigator.core.SettingsStore
import app.navigator.core.StartupCache
import app.navigator.core.TitleDetails
import app.navigator.core.TitleLayout
import app.navigator.core.WatchProgress
import app.navigator.core.applying
import app.navigator.core.loadEpisodes
import app.navigator.core.loadNextUpEpisode
import app.navigator.core.loadRelatedItems
import app.navigator.core.loadSeasons
import app.navigator.core.loadTitleDetails
import app.navigator.core.runCatchingCancellable
import app.navigator.core.setPlayed
import app.navigator.ui.components.TitlePageWarmer
import app.navigator.ui.components.TitlePrefetch
import app.navigator.ui.navigation.TitleArtwork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A short notice under the Play row. */
enum class TitleNotice { markWatchedFailed, markUnwatchedFailed }

/**
 * Loads one title page, ported from `TitleModel.swift`.
 *
 * The page draws the summary it was opened with on the first frame, then
 * the details from one source. With Jellyfin as the source, a library title
 * shows the server's details and artwork only. With Cinemeta or TMDB, the
 * server's details wait for the provider's, so the page never draws one
 * source's logo, text or genres and then swaps to another. The Rotten
 * Tomatoes score, a show's full cast, related titles and the movie's
 * collection come after, because they only add to the page.
 *
 * A catalog title (signed out, or not in the library) has no Jellyfin
 * details: the page fills from Cinemeta or TMDB alone.
 *
 * A library title saves what it loaded, in memory for this launch
 * ([LibraryTitleMemory]) and on disk (`StartupCache`) for the next. Opened
 * again, the page draws the saved copy at once, then refreshes it. The copy
 * that [prepare] loads for a page about to open is not loaded twice.
 *
 * Make one with `viewModel { TitleModel(summary, ..., settings = appContainer.settingsStore) }`.
 * Each pushed page has its own ViewModel store, so a page and its loads end
 * when it pops.
 */
class TitleModel(
  summary: MediaItem,
  episode: EpisodeCoordinates? = null,
  catalog: CatalogEntry? = null,
  imdbID: String? = null,
  /** Where local likes live (`UserDefaults.standard` in Swift). */
  private val settings: SettingsStore,
) : ViewModel() {
  private val _state: MutableStateFlow<TitleState>

  /** The page's state. Read it with `collectAsStateWithLifecycle()`. */
  val state: StateFlow<TitleState>

  private val _notice = MutableStateFlow<TitleNotice?>(null)
  val notice: StateFlow<TitleNotice?> = _notice.asStateFlow()

  /** The metadata revision the details came from. A new source clears them, so the old source's art does not stay. */
  private var loadedRevision: Int? = null

  /** The metadata revision a catalog page opened with. After a change its summary art is not a fallback. */
  private var catalogRevision: Int? = null

  /** The IMDb ID the opening card knew, so the provider is asked at the same time as the server. */
  private val knownIMDbID: String? = imdbID?.takeIf { it.startsWith("tt") }

  /** The provider copy on screen came from this device or an earlier visit, so it still needs a refresh. */
  private var providerIsSaved = false

  /** The page moved Play itself when the player closed. */
  private var playMoved = false

  private var startKey: String? = null
  private var startJob: Job? = null

  init {
    var initial = TitleState.initial(
      summary = summary,
      episode = episode,
      catalog = catalog,
      liked = LocalLikes.isLiked(kind = summary.kind, id = summary.id, defaults = settings),
    )
    if (catalog == null) {
      LibraryTitleMemory.saved(summary.id)?.let { (revision, snapshot) ->
        // drawn on the first frame. load drops it if the metadata source changed since.
        initial = initial.restoring(snapshot)
        loadedRevision = revision
      }
    }
    _state = MutableStateFlow(initial)
    state = _state.asStateFlow()
  }

  private val current: TitleState get() = _state.value

  // MARK: screen actions

  /**
   * Loads the page for this server and metadata source. The screen calls it
   * on every change; a call with the same server and source does nothing,
   * so rotation never reloads.
   */
  fun start(service: JellyfinService?, metadata: MetadataClient) {
    val key = "${service?.let { System.identityHashCode(it) } ?: 0}-${metadata.titleRevision}"
    if (key == startKey) return
    startKey = key
    startJob?.cancel()
    startJob = viewModelScope.launch {
      // the open page goes before the cards behind it.
      val hold = TitlePrefetch.shared.hold()
      try {
        if (current.isCatalog) {
          loadCatalog(metadata)
        } else if (service != null) {
          load(service, metadata)
        }
      } finally {
        TitlePrefetch.shared.release(hold)
      }
    }
  }

  /** Play shows where the player stopped at once. The server's copy follows in [reloadAfterPlayback]. */
  fun playbackStopped(progress: WatchProgress) {
    val stopped = current.stopping(progress) ?: return
    playMoved = true
    _state.value = stopped
  }

  /**
   * Reads the server's copy after playback. Play stays on what stopped here;
   * when this page could not tell, it follows the server's Next Up.
   */
  fun reloadAfterPlayback(service: JellyfinService?, metadata: MetadataClient) {
    if (current.isCatalog || service == null) return
    if (!playMoved) _state.update { it.copy(selectedEpisode = null) }
    playMoved = false
    viewModelScope.launch { load(service, metadata, warmOnly = true) }
  }

  // parity: title.like
  fun toggleLike() {
    val liked = !current.liked
    _state.update { it.copy(liked = liked) }
    LocalLikes.set(liked, kind = current.summary.kind, id = current.summary.id, defaults = settings)
  }

  fun selectSeason(season: Int, service: JellyfinService?, metadata: MetadataClient) {
    choose(season, loads = service != null)
    viewModelScope.launch {
      if (service != null) loadEpisodes(service, season)
      current.tmdbID?.let { loadSeasonFacts(metadata, it, season) }
    }
  }

  /** The state after a season menu choice. [loads] says an episode load follows. */
  fun choose(season: Int, loads: Boolean) {
    _state.update { it.choosing(season, loads) }
  }

  /** An ordinary tap never moves the rail again. */
  fun clearRailFocus() {
    _state.update { it.copy(railFocus = null) }
  }

  /** Picks a random released episode of the shown season and scrolls the rail to it. */
  fun shuffle(): MediaItem? {
    val pick = current.shufflePick() ?: return null
    _state.update { it.copy(railFocus = pick.coordinates) }
    return pick.item
  }

  // parity: title.mark-watched
  fun toggleWatched(service: JellyfinService?, metadata: MetadataClient) {
    if (service == null || !current.canMarkWatched) return
    val watched = !current.isWatched
    viewModelScope.launch {
      runCatchingCancellable { setWatched(watched, service, metadata) }
        .onFailure { _notice.value = if (watched) TitleNotice.markWatchedFailed else TitleNotice.markUnwatchedFailed }
    }
  }

  fun clearNotice() {
    _notice.value = null
  }

  // MARK: watched

  /** Marks the movie or series played or unplayed, then reloads so progress, episodes and Play follow. */
  suspend fun setWatched(watched: Boolean, service: JellyfinService, metadata: MetadataClient) {
    _state.update { it.copy(watchedOverride = watched) }
    try {
      service.setPlayed(watched, itemID = current.summary.id)
    } catch (error: Throwable) {
      _state.update { it.copy(watchedOverride = null) }
      throw error
    }
    load(service, metadata, warmOnly = true)
    _state.update { it.copy(watchedOverride = null) }
  }

  // MARK: loading

  /**
   * Loads what the page shows first (the details, seasons and episodes) and
   * keeps it in memory, without the related titles and season facts that
   * load after. [extras] adds a provider's Rotten Tomatoes score and a
   * show's full cast, one more request each.
   */
  suspend fun warm(service: JellyfinService, metadata: MetadataClient, extras: Boolean = true) {
    load(service, metadata, warmOnly = true)
    if (!extras || current.usesLibraryMetadata || current.details == null) return
    coroutineScope {
      launch { loadRating(metadata) }
      launch { refreshProvider(metadata, fetches = false) }
    }
    save(StartupCache.Scope(service.session), metadata.titleRevision)
  }

  /**
   * Loads this library page and keeps it in memory, so the page about to
   * open with it is whole on its first frame.
   */
  suspend fun prepare(service: JellyfinService, metadata: MetadataClient) {
    load(service, metadata, warmOnly = true)
    if (current.details != null) LibraryTitleMemory.markPrepared(current.summary.id)
  }

  suspend fun load(service: JellyfinService, metadata: MetadataClient, warmOnly: Boolean = false) {
    val revision = metadata.titleRevision
    if (loadedRevision != revision) {
      if (loadedRevision != null) _state.update { it.copy(details = null, loadFailed = false, seasonFacts = emptyMap()) }
      loadedRevision = revision
    }
    val usesLibrary = metadata.usesLibraryMetadata
    _state.update { it.copy(usesLibraryMetadata = usesLibrary) }
    val scope = StartupCache.Scope(service.session)
    val id = current.summary.id
    if (current.details == null) {
      val saved = runCatchingCancellable {
        withContext(Dispatchers.IO) { StartupCache.shared.libraryTitle(id = id, scope = scope, titleRevision = revision) }
      }.getOrNull()
      if (saved != null && current.details == null && currentCoroutineContext().isActive) _state.update { it.restoring(saved) }
    }
    val isPrepared = LibraryTitleMemory.takePrepared(id) && !warmOnly && current.details != null &&
      (!current.isSeries || current.seriesLoaded)
    coroutineScope {
      // parity: title.recommendations
      // related titles need only the id, so they do not wait for the rest.
      val similar = if (warmOnly) null else async { loadRelated(service) }
      if (!isPrepared) {
        coroutineScope {
          launch { loadLibrary(service, if (usesLibrary) null else metadata) }
          if (current.isSeries) launch { loadSeries(service) }
        }
        if (current.details == null) {
          similar?.cancel()
          return@coroutineScope
        }
        save(scope, revision)
      }
      if (similar == null) return@coroutineScope
      // these only add to the page, so none of them holds it back.
      launch { loadRating(metadata) }
      if (!usesLibrary) launch { refreshProvider(metadata, fetches = providerIsSaved) }
      launch { loadShownSeasonFacts(metadata) }
      // the collection sits above related titles, so both show at once.
      val collection = libraryCollection(metadata)
      val related = similar.await()
      _state.update { state ->
        val shown = state.copy(collection = collection ?: state.collection)
        if (related != null) shown.showingRelated(related) else shown
      }
    }
    if (!warmOnly) save(scope, revision)
  }

  private suspend fun loadShownSeasonFacts(metadata: MetadataClient) {
    val tmdbID = current.tmdbID ?: return
    if (current.isSeries) loadSeasonFacts(metadata, tmdbID, current.season)
  }

  /** Saves the loaded page for the next visit, after a load that reached the server. */
  private suspend fun save(scope: StartupCache.Scope, revision: Int) {
    if (!currentCoroutineContext().isActive) return
    val snapshot = current.snapshot() ?: return
    val id = current.summary.id
    LibraryTitleMemory.store(snapshot, id = id, revision = revision)
    // detached, as the swift Task: leaving the page must not drop the disk copy.
    diskScope.launch {
      runCatchingCancellable { StartupCache.shared.saveLibraryTitle(snapshot, id = id, scope = scope, titleRevision = revision) }
    }
  }

  /**
   * One publish per source: the server's details alone (Jellyfin), or
   * together with the provider's title (Cinemeta or TMDB). The provider copy
   * already on screen or on this device comes first; a refresh follows in
   * [refreshProvider].
   */
  private suspend fun loadLibrary(service: JellyfinService, metadata: MetadataClient?): Unit = coroutineScope {
    val kind = if (current.isSeries) CatalogKind.series else CatalogKind.movie
    val shown = current.details?.metadata
    val early = if (shown == null) current.details?.imdbID ?: knownIMDbID else null
    val earlyTitle = async { pageTitle(metadata, kind, early) }
    val server = runCatchingCancellable { service.loadTitleDetails(id = current.summary.id) }.getOrNull()
    if (server == null) {
      earlyTitle.cancel()
      if (current.details == null) _state.update { it.copy(loadFailed = true) }
      return@coroutineScope
    }
    var loaded: TitleDetails = server
    val imdbID = server.imdbID
    if (metadata != null) {
      if (shown != null) {
        loaded = server.copy(metadata = shown)
        providerIsSaved = true
      } else if (imdbID != null) {
        val found = if (imdbID == early) earlyTitle.await() else pageTitle(metadata, kind, imdbID)
        loaded = server.copy(metadata = found?.title)
        providerIsSaved = found?.isSaved ?: true
      }
    }
    // the card's id was not this title's.
    earlyTitle.cancel()
    _state.update { it.copy(details = loaded.copy(rottenTomatoesRating = it.details?.rottenTomatoesRating), loadFailed = false) }
  }

  private suspend fun pageTitle(metadata: MetadataClient?, kind: CatalogKind, imdbID: String?): MetadataClient.PageTitle? {
    if (metadata == null || imdbID == null) return null
    return runCatchingCancellable { metadata.pageTitle(kind = kind, imdbID = imdbID) }.getOrNull()
  }

  /**
   * The provider's fresh copy of a page that drew a saved one, with a show's
   * cast across every season. One publish, so the cast on screen does not
   * shrink and grow again.
   */
  private suspend fun refreshProvider(metadata: MetadataClient, fetches: Boolean) {
    val imdbID = current.details?.imdbID ?: return
    val shown = current.details?.metadata
    val kind = if (current.isSeries) CatalogKind.series else CatalogKind.movie
    val fresh = if (fetches) runCatchingCancellable { metadata.title(kind = kind, imdbID = imdbID) }.getOrNull() else null
    var title = fresh ?: shown ?: return
    val full = runCatchingCancellable { metadata.addingFullCast(title) }.getOrNull()
    if (full != null) {
      title = full
    } else if (current.isSeries) {
      title = title.copy(people = shown?.people ?: title.people)
    }
    if (!currentCoroutineContext().isActive || current.details?.metadata == title) return
    _state.update { state -> state.copy(details = state.details?.copy(metadata = title)) }
    providerIsSaved = false
  }

  private suspend fun loadRating(metadata: MetadataClient) {
    val imdbID = current.details?.imdbID ?: return
    val kind = if (current.isSeries) CatalogKind.series else CatalogKind.movie
    val rating = runCatchingCancellable { metadata.rottenTomatoesRating(kind = kind, imdbID = imdbID) }.getOrNull() ?: return
    if (!currentCoroutineContext().isActive) return
    _state.update { state -> state.copy(details = state.details?.copy(rottenTomatoesRating = rating)) }
  }

  /** Null when the request failed, so saved titles stay. */
  private suspend fun loadRelated(service: JellyfinService): List<MediaItem>? =
    runCatchingCancellable { service.loadRelatedItems(id = current.summary.id) }.getOrNull()

  /** A library movie's collection, looked up by the IDs its details carry. */
  private suspend fun libraryCollection(metadata: MetadataClient): MovieCollection? {
    if (current.isSeries) return null
    val imdbID = current.details?.imdbID
    val tmdbID = current.tmdbID
    // the TMDB client finds the TMDB ID from an IMDb ID when only that is known.
    if (tmdbID == null && imdbID == null) return null
    val lookup = CatalogTitle(id = imdbID ?: "tmdb:$tmdbID", kind = CatalogKind.movie, name = current.summary.name, tmdbID = tmdbID)
    return collection(metadata, lookup)
  }

  // parity: title.collection
  private suspend fun collection(metadata: MetadataClient, title: CatalogTitle): MovieCollection? =
    runCatchingCancellable { metadata.movieCollection(title) }.getOrNull()

  private suspend fun loadSeries(service: JellyfinService) {
    val id = current.summary.id
    val (seasons, resume) = coroutineScope {
      val seasons = async { runCatchingCancellable { service.loadSeasons(seriesID = id) }.getOrNull() }
      val nextUp = async { runCatchingCancellable { service.loadNextUpEpisode(seriesID = id) }.getOrNull() }
      seasons.await() to nextUp.await()
    }
    // a failed request keeps the saved seasons and resume episode.
    _state.update { it.copy(seasons = seasons ?: it.seasons, resume = resume ?: it.resume) }
    loadEpisodes(service, current.season, refresh = true)
    // play's season can differ from the one shown, as after a season's last episode.
    if (current.playSeason != current.season) loadEpisodes(service, current.playSeason, refresh = true)
    _state.update { it.copy(seriesLoaded = true) }
  }

  /** Loads a season's episodes once. [refresh] reloads saved episodes, for their watched state. */
  suspend fun loadEpisodes(service: JellyfinService, season: Int, refresh: Boolean = false) {
    _state.update { it.copy(pendingSeasons = it.pendingSeasons - season) }
    val state = current
    if (state.isCatalog || !(refresh || state.episodesBySeason[season] == null) || season in state.loadingSeasons) return
    _state.update { it.copy(loadingSeasons = it.loadingSeasons + season) }
    try {
      val episodes = runCatchingCancellable { service.loadEpisodes(seriesID = state.summary.id, season = season) }.getOrNull()
      if (episodes != null) _state.update { it.copy(episodesBySeason = it.episodesBySeason + (season to episodes)) }
    } finally {
      _state.update { it.copy(loadingSeasons = it.loadingSeasons - season) }
    }
  }

  /** Loads the next season, so picking it shows its cards at once. */
  // in the model's scope: picking the season while it loads must join it, not cancel it.
  fun loadNextSeason(service: JellyfinService?, metadata: MetadataClient) {
    val next = current.nextSeason ?: return
    viewModelScope.launch {
      // refreshed even when saved: the saved copy can hold an old watched state.
      if (service != null) loadEpisodes(service, next, refresh = true)
      current.tmdbID?.let { loadSeasonFacts(metadata, it, next) }
    }
  }

  suspend fun loadSeasonFacts(metadata: MetadataClient, tmdbID: Int, season: Int) {
    // tmdb episode facts apply to provider episodes. library episodes keep the server's.
    val state = current
    if (!state.isCatalog && state.usesLibraryMetadata) return
    if (state.seasonFacts[season] != null) return
    val facts = runCatchingCancellable { metadata.seasonFacts(tmdbID = tmdbID, season = season) }.getOrNull() ?: return
    _state.update { it.copy(seasonFacts = it.seasonFacts + (season to facts)) }
  }

  // MARK: catalog

  /**
   * Fills a catalog page: the cached title first, then the provider's, its
   * Rotten Tomatoes score, a show's full cast, related titles and the shown
   * season's TMDB facts.
   */
  suspend fun loadCatalog(metadata: MetadataClient) {
    val entry = current.catalog ?: return
    val kind = entry.title.kind
    val imdbID = entry.title.id
    var summary = entry.title
    val opened = catalogRevision
    if (opened != null && opened != metadata.titleRevision) {
      summary = summary.copy(poster = null, textlessPoster = null, backdrop = null, textlessBackdrop = null, logo = null)
    }
    catalogRevision = opened ?: metadata.titleRevision
    _state.update { it.copy(loadingCatalog = it.details?.overview.isNullOrEmpty(), awaitsCatalog = true) }
    try {
      metadata.cachedTitle(kind = kind, imdbID = imdbID)?.let { cached ->
        val merged = CatalogTitle.merge(summary, cached) ?: summary
        _state.update { it.applying(merged).copy(loadingCatalog = false) }
      }
      coroutineScope {
        // the score and a show's full cast add to the page; they do not hold it back.
        launch { loadRating(metadata) }
        val fresh = runCatchingCancellable { metadata.title(kind = kind, imdbID = imdbID) }.getOrNull()
        val loaded = fresh?.let { CatalogTitle.merge(summary, it) } ?: return@coroutineScope
        _state.update { it.applying(loaded).copy(loadingCatalog = false, awaitsCatalog = false) }
        launch {
          val full = runCatchingCancellable { metadata.addingFullCast(loaded) }.getOrNull() ?: return@launch
          _state.update { state -> state.copy(details = state.details?.copy(metadata = full)) }
        }
        launch { loadShownSeasonFacts(metadata) }
        // parity: title.recommendations
        val similar = async { runCatchingCancellable { metadata.related(loaded) }.getOrNull() }
        // the collection sits above related titles, so both show at once.
        val collection = if (loaded.kind == CatalogKind.movie) collection(metadata, loaded) else null
        val related = similar.await()?.map { CatalogEntry(title = it) }
        _state.update { it.copy(collection = collection, relatedCatalog = related ?: it.relatedCatalog) }
      }
    } finally {
      _state.update { it.copy(loadingCatalog = false, awaitsCatalog = false) }
    }
  }

  private companion object {
    /** Disk saves outlive the page, as detached Swift tasks do. */
    val diskScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  }
}

/**
 * Library title pages loaded in this launch, by item ID, so a page opened
 * again draws its details on the first frame. The most recent stay: enough
 * for every card on a long tablet Home and a few screens of the Library. At
 * 48, the last rows pushed out the first ones before they were opened.
 */
internal object LibraryTitleMemory {
  private const val LIMIT = 240

  // access order, so the eldest entry is the least recently stored or read.
  private val saved = object : LinkedHashMap<String, Pair<Int, LibraryTitleSnapshot>>(LIMIT, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Int, LibraryTitleSnapshot>>?): Boolean = size > LIMIT
  }

  @Synchronized
  fun saved(id: String): Pair<Int, LibraryTitleSnapshot>? = saved[id]

  @Synchronized
  fun store(snapshot: LibraryTitleSnapshot, id: String, revision: Int) {
    saved.remove(id)
    saved[id] = revision to snapshot
  }

  /** Brings the saved page of the title that just stopped up to date, so opening it again never shows the old position. */
  @Synchronized
  fun apply(progress: WatchProgress) {
    for (entry in saved.entries) entry.value.second.applying(progress)?.let { entry.setValue(entry.value.first to it) }
  }

  /** When `prepare` loaded a page that has not opened yet, in `System.nanoTime()`. */
  private val prepared = HashMap<String, Long>()

  @Synchronized
  fun markPrepared(id: String) {
    prepared[id] = System.nanoTime()
  }

  /**
   * True once, for a page that opens within 10 seconds of `prepare`. A
   * later visit reads the server again, for its watched state.
   */
  @Synchronized
  fun takePrepared(id: String): Boolean =
    prepared.remove(id)?.let { System.nanoTime() - it < 10_000_000_000 } ?: false

  /** True when this library title's page is in memory for the current metadata source. */
  @Synchronized
  fun isSaved(id: String, revision: Int): Boolean = saved[id]?.first == revision
}

/**
 * The title page's rules for [app.navigator.ui.components.TitlePrefetch]:
 * its first load, backdrop and logo, so the page a card warms is the page
 * that opens. `AppContainer.create` installs it.
 */
class TitlePageRules(private val settings: SettingsStore) : TitlePageWarmer {
  override suspend fun warm(
    item: MediaItem,
    service: JellyfinService,
    metadata: MetadataClient,
    revision: Int,
    imdbID: String?,
    extras: Boolean,
  ): TitleDetails? {
    LibraryTitleMemory.saved(item.id)?.takeIf { it.first == revision }?.let { return it.second.details }
    // a model outside any store: only its suspend loads run, never its scope.
    val model = TitleModel(summary = item, imdbID = imdbID, settings = settings)
    model.warm(service, metadata, extras = extras)
    return model.state.value.details
  }

  override fun isSaved(id: String, revision: Int): Boolean = LibraryTitleMemory.isSaved(id, revision)

  override suspend fun prepare(id: String, title: CatalogTitle, service: JellyfinService, metadata: MetadataClient): MediaItem? {
    LibraryTitleMemory.saved(id)?.takeIf { it.first == metadata.titleRevision }?.let { return it.second.details.item }
    val kind = if (title.kind == CatalogKind.series) MediaKind.series else MediaKind.movie
    // the title's imdb id lets the provider's request start with the server's.
    val model = TitleModel(summary = MediaItem(id = id, kind = kind, name = title.name), imdbID = title.id, settings = settings)
    model.prepare(service, metadata)
    return model.state.value.details?.item
  }

  override fun backdropSources(
    artwork: TitleArtwork?,
    details: TitleDetails?,
    item: MediaItem,
    service: JellyfinService?,
    pixels: Double,
  ): List<String> = TitleArtworkRules.backdropSources(artwork, details, item, service, pixels)

  override fun logoSources(artwork: TitleArtwork?, details: TitleDetails?, item: MediaItem, service: JellyfinService?): List<String> =
    TitleArtworkRules.logoSources(artwork, details, item, service)

  override suspend fun warmEpisodes(
    item: MediaItem,
    service: JellyfinService,
    revision: Int,
    window: DpSize,
    density: Float,
    fontScale: Float,
    renders: Boolean,
  ) {
    if (item.kind != MediaKind.series) return
    val snapshot = LibraryTitleMemory.saved(item.id)?.takeIf { it.first == revision }?.second ?: return
    val state = TitleState.initial(item, episode = null, catalog = null, liked = false).restoring(snapshot)
    val width = window.width.value.toDouble()
    val layout = EpisodeCardLayout(availableWidth = width, fontScale = fontScale.toDouble())
    // the same addresses as the page's (`TitleScreen`), so its cards find them.
    fun sized(image: ImageRef?, points: Double): String? =
      image?.let { service.imageURL(it, maxWidth = ArtworkSize.tier(points * density)) }
    val fallback = sized(state.item.backdrop, points = 272.0)
    val stills = state.seasonEpisodes.take(layout.visibleCards(availableWidth = width))
      .mapNotNull { episodeStill(sized(it.image, layout.width), state.catalogEpisode(it), fallback) }
    if (renders) warmGlass(stills, focus = 0, layout, density) else CardArtWarmer.warmImages(stills, memory = 0)
  }

  override fun estimatedBackdropSize(window: DpSize): DpSize {
    val width = window.width.value.toDouble()
    val height = window.height.value.toDouble()
    val roomy = TitleLayout.isRoomy(width)
    val artwork = TitleLayout.artworkHeight(width = width, height = height, roomy = roomy) +
      TitleLayout.artworkOverlap(roomy = roomy, height = height) - 4
    return DpSize(window.width, artwork.dp)
  }
}
