package app.navigator.core

import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive

/**
 * Home's rows for the signed-in library, or public discovery while signed
 * out. It draws the disk snapshot first, then refreshes from the network.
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

  /** Publishes the disk snapshot before any network work. */
  public suspend fun restore() {
    if (!isActive || _content.value != null) return
    val cached = cache.homeRecord(scope = scope, titleRevision = titleRevision) ?: return
    // Rows saved under the other catalog setting are not this Home.
    if (!((cached.libraryOnly ?: true) == libraryOnly || library == null)) return
    if (!isActive || _content.value != null) return
    hiddenEpisodeIDs = cached.hiddenEpisodeIDs
    updatedAt = cached.updatedAt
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
      if (sinceNow > (if (library == null) -300.0 else -60.0)) return
    }
    refresh()
  }

  public suspend fun refresh() {
    if (!isActive || _isRefreshing.value) return
    generation += 1
    val request = generation
    _isRefreshing.value = true
    _error.value = null
    try {
      var result = if (library != null) {
        library.loadLibraryHome(
          metadata = metadata,
          cached = _content.value,
          includeNextUp = includeNextUp,
          libraryOnly = libraryOnly,
        )
      } else {
        metadata.loadPublicHome()
      }
      currentCoroutineContext().ensureActive()
      if (!isActive || generation != request) return
      val resumed = result.continueWatching
        .filter { it.state == ContinueWatchingEntry.State.resume }
        .map { it.playableItem.id }
        .toSet()
      hiddenEpisodeIDs = hiddenEpisodeIDs.filterNot { it in resumed }
      result = result.copy(
        continueWatching = result.continueWatching.filterNot {
          it.state == ContinueWatchingEntry.State.nextUp && it.playableItem.id in hiddenEpisodeIDs
        },
      )
      _content.value = result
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

  private suspend fun remove(entry: ContinueWatchingEntry, since: Int) {
    // An in-flight refresh may have fetched the old resume list.
    if (_isRefreshing.value || generation != since) {
      generation += 1
      _isRefreshing.value = false
    }
    _content.value = _content.value?.let { current ->
      current.copy(continueWatching = current.continueWatching.filterNot { it.id == entry.id })
    }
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
    runCatchingCancellable { cache.clearHome(scope) }
  }

  private suspend fun persist() {
    val content = _content.value ?: return
    runCatchingCancellable {
      cache.saveHomeRecord(
        StartupCache.HomeRecord(
          scope = scope,
          revision = titleRevision,
          updatedAt = updatedAt ?: Instant.now(),
          content = content,
          hiddenEpisodeIDs = hiddenEpisodeIDs,
          libraryOnly = libraryOnly,
        ),
      )
    }
  }
}
