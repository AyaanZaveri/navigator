package app.navigator.core

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Home provider details keyed by title and title revision, so the hero and
 * Continue Watching draw the selected provider's backdrop and wordmark on
 * their first frame instead of flashing the unmerged summary.
 *
 * Cards read it synchronously during composition. `HomeStore` fills it from
 * the disk snapshot before it publishes the restored rows, and saves what
 * it holds for Home's titles with the rows.
 */
public class HomeDetailCache {
  private val entries = ConcurrentHashMap<String, CatalogTitle>()
  private val _changes = MutableStateFlow(0)

  /** Counts stores, so Home can save the snapshot after details arrive. */
  public val changes: StateFlow<Int> = _changes.asStateFlow()

  public fun cached(kind: CatalogKind, id: String, revision: Int): CatalogTitle? = entries[key(kind, id, revision)]

  public fun put(title: CatalogTitle, revision: Int) {
    val key = key(title.kind, title.id, revision)
    if (entries[key] == title) return
    if (entries.size >= 400) entries.clear()
    entries[key] = title
    _changes.update { it + 1 }
  }

  /** Fills the cache from the disk snapshot; a copy already loaded this launch wins. */
  internal fun seed(titles: List<CatalogTitle>, revision: Int) {
    for (title in titles) entries.putIfAbsent(key(title.kind, title.id, revision), title)
  }

  public companion object {
    /** The app-wide cache every Home card reads. */
    public val shared: HomeDetailCache = HomeDetailCache()

    private fun key(kind: CatalogKind, id: String, revision: Int): String = "${kind.rawValue}:$id-$revision"
  }
}

/**
 * Card artwork lookups for titles without a textless poster, shared by
 * every card, so a title in several rows looks up once. A failed lookup is
 * not kept, so the next card tries again.
 *
 * `HomeStore` fills it from the disk snapshot before it publishes the
 * restored rows, so a cold launch draws the composed poster on the first
 * frame instead of the uncomposed one and then a dissolve.
 */
public class CardArtworkCache {
  private val mutex = Mutex()
  private val found = ConcurrentHashMap<String, CardArtwork>()
  private val pending = HashMap<String, Deferred<CardArtwork?>>()
  private val _changes = MutableStateFlow(0)

  // lookups outlive the card that started them, so a card scrolled away still fills the cache.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** Counts finds, so Home can save the snapshot after lookups land. */
  public val changes: StateFlow<Int> = _changes.asStateFlow()

  /** Returns the cached lookup synchronously, so remounted cards draw composed art on their first frame. */
  public fun cached(key: String): CardArtwork? = found[key]

  public suspend fun artwork(key: String, lookup: suspend () -> CardArtwork?): CardArtwork? {
    found[key]?.let { return it }
    val task = mutex.withLock {
      found[key]?.let { return it }
      pending.getOrPut(key) { scope.async { lookup() } }
    }
    val artwork = task.await()
    mutex.withLock {
      if (pending[key] === task) pending.remove(key)
      if (artwork != null) {
        if (found.size >= 600) found.clear()
        if (found.put(key, artwork) != artwork) _changes.update { it + 1 }
      }
    }
    return artwork
  }

  /** The found artwork for these titles ("kind:id"), under every TMDB revision, by cache key. */
  internal fun entries(titles: Set<String>): Map<String, CardArtwork> =
    found.filterKeys { it.substringBeforeLast('-') in titles }

  /** Fills the cache from the disk snapshot; a lookup already found this launch wins. */
  internal fun seed(artwork: Map<String, CardArtwork>) {
    for ((key, value) in artwork) found.putIfAbsent(key, value)
  }

  public companion object {
    /** The app-wide cache every poster card reads. */
    public val shared: CardArtworkCache = CardArtworkCache()

    /** The cache key: the lookup depends on the TMDB token, so its revision is part of it. */
    public fun key(kind: CatalogKind, id: String, tmdbRevision: Int): String = "${kind.rawValue}:$id-$tmdbRevision"
  }
}
