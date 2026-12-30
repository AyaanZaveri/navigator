package app.navigator.core

import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Home's rows for the signed-in library, or public discovery while signed
 * out. It draws the disk snapshot first, then refreshes from the network.
 * With no snapshot, each part of Home shows as it arrives.
 *
 * Swift runs it on the main actor; callers keep it on one thread (the main
 * dispatcher) the same way.
 */
public class HomeStore(
  private val library: JellyfinService? = null,
  private val metadata: MetadataClient = MetadataClient(),
  private val titleRevision: Int = 0,
  private val cache: StartupCache = StartupCache.shared,
  private val includeNextUp: Boolean = true,
  private val libraryOnly: Boolean = true,
  private val details: HomeDetailCache = HomeDetailCache.shared,
  private val cardArtwork: CardArtworkCache = CardArtworkCache.shared,
  /** The TMDB token revision, part of every card artwork key. */
  private val tmdbRevision: Int = 0,
) {
  private val _content = MutableStateFlow<LibraryHomeContent?>(null)
  public val content: StateFlow<LibraryHomeContent?> = _content.asStateFlow()

  private val _isRefreshing = MutableStateFlow(false)
  public val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

  private val _error = MutableStateFlow<String?>(null)
  public val error: StateFlow<String?> = _error.asStateFlow()

  private val scope: StartupCache.Scope =
    library?.let { StartupCache.Scope(session = it.session) } ?: StartupCache.Scope.publicDiscovery
  private var generation = 0
  private var hiddenEpisodeIDs: List<String> = emptyList()
  private var updatedAt: Instant? = null
  private var isActive = true
  // what the record on disk holds, so a save that would change nothing is skipped.
  private var savedDetails: List<CatalogTitle> = emptyList()
  private var savedArtwork: Map<String, CardArtwork> = emptyMap()

  /** Publishes the disk snapshot before any network work. */
  public suspend fun restore() {
    if (!isActive || _content.value != null) return
    val cached = cache.homeRecord(scope = scope, titleRevision = titleRevision) ?: return
    // Rows saved under the other catalog setting are not this Home.
    if (!((cached.libraryOnly ?: true) == libraryOnly || library == null)) return
    if (!isActive || _content.value != null) return
    val seeds = restoredDetails(cached)
    if (!isActive || _content.value != null) return
    hiddenEpisodeIDs = cached.hiddenEpisodeIDs
    updatedAt = cached.updatedAt
    // the provider copies go into the memory caches before the rows publish,
    // so the first frame of the hero, continue watching and poster cards
    // reads the selected provider's artwork, not the summary's.
    savedDetails = cached.details.orEmpty()
    savedArtwork = cached.cardArtwork.orEmpty()
    details.seed(seeds, revision = titleRevision)
    // the cache's own file holds more than the snapshot; read it before the rows publish.
    cardArtwork.ready()
    if (!isActive || _content.value != null) return
    cardArtwork.seed(savedArtwork, savedAt = cached.updatedAt)
    var restored = cached.content
    if (!includeNextUp) {
      restored = restored.copy(
        continueWatching = restored.continueWatching.filter { it.state != ContinueWatchingEntry.State.nextUp },
      )
    }
    _content.value = restored
  }

  public suspend fun load(force: Boolean = false) {
    if (!isActive) return
    restore()
    val saved = updatedAt
    if (!force && saved != null) {
      // Swift's updatedAt.timeIntervalSinceNow: negative for a past time.
      val sinceNow = java.time.Duration.between(Instant.now(), saved).toNanos() / 1_000_000_000.0
      if (sinceNow > (if (library == null) -300.0 else -60.0)) {
        // no refresh: still fill what the disk lacked before those cards scroll into view.
        _content.value?.let(::prefetchCardArtwork)
        return
      }
    }
    refresh()
  }

  public suspend fun refresh() {
    if (!isActive || _isRefreshing.value) return
    generation += 1
    val request = generation
    _isRefreshing.value = true
    _error.value = null
    // with whole rows on screen, a refresh replaces them once, when it has everything.
    val isFirstLoad = _content.value?.pending?.isEmpty() != true
    try {
      val loaded = if (library != null) {
        library.loadLibraryHome(
          metadata = metadata,
          cached = _content.value,
          includeNextUp = includeNextUp,
          libraryOnly = libraryOnly,
          onPart = { part -> if (isFirstLoad && isActive && generation == request) showPart(part) },
        )
      } else {
        metadata.loadPublicHome()
      }
      currentCoroutineContext().ensureActive()
      if (!isActive || generation != request) return
      if (!isFirstLoad) {
        // the first cards of every row look up their composed poster before
        // the rows publish, so they draw it on the first frame. the rest keep
        // filling in the background and land before they scroll into view.
        val firstCards = prefetchCardArtwork(loaded)
        withTimeoutOrNull(firstArtworkDeadlineMillis) { firstCards.join() }
        currentCoroutineContext().ensureActive()
        if (!isActive || generation != request) return
      }
      show(loaded)
      updatedAt = Instant.now()
      persist()
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Throwable) {
      if (generation != request || !currentCoroutineContext().isActive) return
      _error.value = error.message ?: error.toString()
    } finally {
      if (generation == request) _isRefreshing.value = false
    }
  }

  /** Publishes an unfinished Home, unless a load that ended early already showed more of it. */
  private fun showPart(part: LibraryHomeContent) {
    val missing = _content.value?.pending
    if (missing == null || missing.containsAll(part.pending)) show(part)
  }

  /** Publishes rows from the server, without the episodes the person took out of Continue Watching. */
  private fun show(loaded: LibraryHomeContent) {
    val resumed = loaded.continueWatching
      .filter { it.state == ContinueWatchingEntry.State.resume }
      .map { it.playableItem.id }
      .toSet()
    hiddenEpisodeIDs = hiddenEpisodeIDs.filterNot { it in resumed }
    val shown = loaded.copy(
      continueWatching = loaded.continueWatching.filterNot {
        it.state == ContinueWatchingEntry.State.nextUp && it.playableItem.id in hiddenEpisodeIDs
      },
    )
    _content.value = shown
    // titles already found, on their way or waiting are skipped. a card keeps its plain surface until its own lands.
    prefetchCardArtwork(shown)
  }

  public suspend fun removeFromContinueWatching(entry: ContinueWatchingEntry) {
    if (!isActive) return
    val library = library ?: return
    val request = generation
    library.removeFromContinueWatching(itemID = entry.playableItem.id)
    if (!isActive) return
    if (entry.playableItem.kind == MediaKind.episode && entry.playableItem.id !in hiddenEpisodeIDs) {
      hiddenEpisodeIDs = (hiddenEpisodeIDs + entry.playableItem.id).takeLast(96)
    }
    remove(entry, since = request)
  }

  public suspend fun markPlayed(entry: ContinueWatchingEntry) {
    if (!isActive) return
    val library = library ?: return
    val request = generation
    library.setPlayed(true, itemID = entry.playableItem.id)
    if (!isActive) return
    remove(entry, since = request)
  }

  /** Moves the title that just stopped to the front of Continue Watching, or takes it out once watched. */
  // the refresh after the player's last report brings the server's list.
  public fun apply(progress: WatchProgress) {
    if (!isActive) return
    val current = _content.value ?: return
    val entry = current.continueWatching.firstOrNull { it.playableItem.id == progress.itemID } ?: return
    if (_isRefreshing.value) {
      // it may have read the list from before this.
      generation += 1
      _isRefreshing.value = false
    }
    val others = current.continueWatching.filterNot { it.id == entry.id }
    val stopped = entry.copy(
      state = ContinueWatchingEntry.State.resume,
      positionSeconds = progress.positionSeconds,
      durationSeconds = progress.durationSeconds,
    )
    _content.value = current.copy(continueWatching = if (progress.played) others else listOf(stopped) + others)
  }

  private suspend fun remove(entry: ContinueWatchingEntry, since: Int) {
    // An in-flight refresh may have fetched the old resume list.
    if (_isRefreshing.value || generation != since) {
      generation += 1
      _isRefreshing.value = false
    }
    _content.value = _content.value?.let { current ->
      current.copy(continueWatching = current.continueWatching.filterNot { it.id == entry.id })
    }
    // the first load ended above with parts still missing, so it starts over.
    if (_content.value?.pending?.isEmpty() == false) refresh() else persist()
  }

  /**
   * Saves the provider copies and card artwork that Home's cards loaded
   * since the last save, with the rows, so the next launch draws them at
   * once. Does nothing when the snapshot would not change.
   */
  public suspend fun saveDetails() {
    if (!isActive) return
    val content = _content.value?.takeIf { it.pending.isEmpty() } ?: return
    val (titles, artwork) = snapshot(content)
    if (titles == savedDetails && artwork == savedArtwork) return
    persist()
  }

  /**
   * Call when a new store replaces this one. Its cache stays, and an
   * in-flight refresh cannot publish or save.
   */
  public fun retire() {
    isActive = false
    generation += 1
    _isRefreshing.value = false
  }

  /** Call when the account signs out. An in-flight refresh cannot restore its data. */
  public suspend fun clear() {
    isActive = false
    generation += 1
    _isRefreshing.value = false
    _content.value = null
    _error.value = null
    updatedAt = null
    hiddenEpisodeIDs = emptyList()
    savedDetails = emptyList()
    savedArtwork = emptyMap()
    runCatchingCancellable { cache.clearHome(scope) }
  }

  /**
   * The provider copies to seed at launch: the record's, then the title
   * cache's for any hero or Continue Watching title the record lacks (a
   * record saved before it kept copies, or a title page loaded it since).
   * With Jellyfin as the source, library titles keep the server's copy.
   */
  private suspend fun restoredDetails(record: StartupCache.HomeRecord): List<CatalogTitle> {
    val wanted = providerTitles(record.content).map { it.kind to it.id }.toSet()
    val saved = record.details.orEmpty().filter { (it.kind to it.id) in wanted }
    val missing = wanted - saved.map { it.kind to it.id }.toSet()
    val loaded = runCatchingCancellable { cache.titles(missing, titleRevision = titleRevision) }.getOrNull().orEmpty()
    return saved + loaded
  }

  /**
   * Starts the card artwork lookups for Home: the first [firstCardsPerRow]
   * cards of every row, then the hero and Continue Watching titles, then
   * the rest of each row. Rows that show the server's own posters are
   * skipped, as Home draws them. Returns the job of the first batch.
   */
  private fun prefetchCardArtwork(content: LibraryHomeContent): Job {
    val (first, rest) = cardArtworkBatches(content)
    val job = cardArtwork.prefetch(first, metadata, tmdbRevision)
    cardArtwork.prefetch(rest, metadata, tmdbRevision)
    return job
  }

  internal fun cardArtworkBatches(content: LibraryHomeContent): Pair<List<CatalogTitle>, List<CatalogTitle>> {
    // matches HomeSections.showsServerArtwork: those rows pass no artwork title.
    val rows = content.sections.filterNot { it.id.startsWith("jellyfin:") && metadata.usesLibraryMetadata }
    val first = rows.flatMap { row -> row.items.take(firstCardsPerRow) }.map { it.title }
    val shown = (content.featured + content.continueWatching.map { it.entry })
      .filterNot { metadata.usesLibraryMetadata && it.libraryItemID != null }
      .map { it.title }
    val rest = shown + rows.flatMap { row -> row.items.drop(firstCardsPerRow) }.map { it.title }
    return first to rest
  }

  /** The hero and Continue Watching titles whose cards load the provider's copy (see `loadHomeDetail`). */
  private fun providerTitles(content: LibraryHomeContent): List<CatalogTitle> {
    val shown = content.featured + content.continueWatching.map { it.entry }
    return unique(
      shown.filterNot { metadata.usesLibraryMetadata && it.libraryItemID != null }.map { it.title },
    ) { "${it.kind.rawValue}:${it.id}" }
  }

  /**
   * The provider copies of the titles that load them on Home (the hero and
   * Continue Watching), and the card artwork found for every title in it.
   */
  internal fun snapshot(content: LibraryHomeContent): Pair<List<CatalogTitle>, Map<String, CardArtwork>> {
    val shown = content.featured + content.continueWatching.map { it.entry }
    val titles = providerTitles(content).mapNotNull { title ->
      // a home card needs no episode or cast lists, and they would crowd the record.
      details.cached(title.kind, title.id, titleRevision)?.copy(episodes = null, seasons = null, people = null, castNames = null)
    }
    val cards = (shown + content.sections.flatMap { it.items }).map { "${it.title.kind.rawValue}:${it.title.id}" }.toSet()
    return titles to cardArtwork.entries(cards)
  }

  private suspend fun persist() {
    // half a home on disk would be the next launch's whole home.
    val content = _content.value?.takeIf { it.pending.isEmpty() } ?: return
    val (titles, artwork) = snapshot(content)
    runCatchingCancellable {
      cache.saveHomeRecord(
        StartupCache.HomeRecord(
          scope = scope,
          revision = titleRevision,
          updatedAt = updatedAt ?: Instant.now(),
          content = content,
          hiddenEpisodeIDs = hiddenEpisodeIDs,
          libraryOnly = libraryOnly,
          details = titles.ifEmpty { null },
          cardArtwork = artwork.ifEmpty { null },
        ),
      )
      savedDetails = titles
      savedArtwork = artwork
    }
  }

  internal companion object {
    /** The cards of each row whose artwork Home waits for before it publishes. */
    const val firstCardsPerRow: Int = 8

    /** How long Home waits for those cards before it publishes anyway. */
    const val firstArtworkDeadlineMillis: Long = 3_000
  }
}
