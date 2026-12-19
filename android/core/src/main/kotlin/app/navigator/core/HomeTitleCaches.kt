package app.navigator.core

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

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
 * not kept, so the next card tries again. A lookup that succeeds but finds
 * nothing is kept, so it is not retried on every launch.
 *
 * The cache keeps its own JSON file (`card-artwork.json` in the startup
 * cache directory). It loads that file once, off the main thread, and saves
 * a second after the last change. `HomeStore` prefetches the artwork of
 * every row before it publishes them, so cards draw the composed poster on
 * their first frame instead of the plain one and then a swap.
 */
public class CardArtworkCache internal constructor(
  file: File?,
  private val now: () -> Instant,
  private val saveDelayMillis: Long,
) {
  public constructor() : this(file = null, now = Instant::now, saveDelayMillis = 1_000)

  @Serializable
  internal data class Entry(
    val artwork: CardArtwork,
    @Serializable(with = StartupCache.InstantSerializer::class)
    val savedAt: Instant,
  )

  @Serializable
  private data class Stored(val version: Int = 1, val entries: Map<String, Entry> = emptyMap())

  private class Queued(val key: String, val lookup: suspend () -> CardArtwork?) {
    val done = CompletableDeferred<Unit>()
  }

  // guards found's compound updates, pending, queued and the save job.
  private val lock = Any()
  private val saveLock = Any()
  private val found = ConcurrentHashMap<String, Entry>()
  private val pending = HashMap<String, Deferred<CardArtwork?>>()
  private val queued = HashMap<String, Queued>()
  private val queue = Channel<Queued>(Channel.UNLIMITED)
  private var workersStarted = false
  private var saveJob: Job? = null
  private val _changes = MutableStateFlow(0)

  // lookups outlive the card or screen that started them, so a card scrolled away still fills the cache.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  @Volatile private var file: File? = file
  @Volatile private var loading: Deferred<Unit> = newLoad()

  /** Counts finds, so Home can save the snapshot after lookups land. */
  public val changes: StateFlow<Int> = _changes.asStateFlow()

  /**
   * Points the cache at its file and starts reading it in the background.
   * The app calls it at launch, before any card reads the cache.
   */
  public fun configure(file: File) {
    val load = synchronized(lock) {
      this.file = file
      newLoad().also { loading = it }
    }
    load.start()
  }

  /** Waits until the file on disk is in memory, so a lookup never repeats one the last launch saved. */
  public suspend fun ready() {
    loading.also { it.start() }.await()
  }

  /** Returns the cached lookup synchronously, so remounted cards draw composed art on their first frame. */
  public fun cached(key: String): CardArtwork? {
    loading.start()
    return found[key]?.artwork
  }

  public suspend fun artwork(key: String, lookup: suspend () -> CardArtwork?): CardArtwork? {
    found[key]?.let { return it.artwork }
    ready()
    val task = synchronized(lock) {
      found[key]?.let { return it.artwork }
      pending[key] ?: run {
        // the lookup stores its own result, so a caller that stops waiting still fills the cache.
        val created = scope.async(start = CoroutineStart.LAZY) { lookup()?.also { store(key, it) } }
        created.invokeOnCompletion { synchronized(lock) { if (pending[key] === created) pending.remove(key) } }
        pending[key] = created
        created.start()
        created
      }
    }
    return task.await()
  }

  /**
   * Looks up the card artwork of every title that carries no textless
   * poster or backdrop, in order, with at most [maxPrefetches] lookups in
   * flight. Titles already cached, in flight or queued are skipped. The
   * returned job completes when every one of these titles has an answer.
   */
  public fun prefetch(titles: List<CatalogTitle>, client: MetadataClient, tmdbRevision: Int): Job {
    if (!client.findsCardArtwork) return finished()
    val requests = titles
      .filter { it.textlessPoster == null && it.textlessBackdrop == null }
      .map { title ->
        val lookup: suspend () -> CardArtwork? = { runCatchingCancellable { client.cardArtwork(title) }.getOrNull() }
        key(title.kind, title.id, tmdbRevision) to lookup
      }
    return prefetch(requests)
  }

  internal fun prefetch(requests: List<Pair<String, suspend () -> CardArtwork?>>): Job {
    val waits = ArrayList<Job>()
    synchronized(lock) {
      for ((key, lookup) in requests) {
        if (found.containsKey(key)) continue
        pending[key]?.let { waits += it; continue }
        queued[key]?.let { waits += it.done; continue }
        val request = Queued(key, lookup)
        queued[key] = request
        queue.trySend(request)
        waits += request.done
      }
      if (waits.isNotEmpty()) startWorkers()
    }
    if (waits.isEmpty()) return finished()
    return scope.launch { waits.forEach { it.join() } }
  }

  // a fixed pool reading one fifo queue keeps the order (each row's first
  // cards before the rest) and the bound on requests in flight.
  private fun startWorkers() {
    if (workersStarted) return
    workersStarted = true
    repeat(maxPrefetches) {
      scope.launch {
        for (request in queue) {
          try {
            artwork(request.key, request.lookup)
          } catch (cancel: CancellationException) {
            throw cancel
          } catch (_: Throwable) {
            // a failed lookup stays uncached; a card can try again.
          } finally {
            synchronized(lock) { queued.remove(request.key) }
            request.done.complete(Unit)
          }
        }
      }
    }
  }

  /** The found artwork for these titles ("kind:id"), under every TMDB revision, by cache key. */
  internal fun entries(titles: Set<String>): Map<String, CardArtwork> =
    found.filterKeys { it.substringBeforeLast('-') in titles }.mapValues { it.value.artwork }

  /** Fills the cache from the disk snapshot; a lookup already found this launch wins. */
  internal fun seed(artwork: Map<String, CardArtwork>, savedAt: Instant = now()) {
    var added = false
    synchronized(lock) {
      for ((key, value) in artwork) {
        if (found.putIfAbsent(key, Entry(value, savedAt)) == null) added = true
      }
      trim()
    }
    // a snapshot from before the cache had its own file moves into it.
    if (added) scheduleSave()
  }

  /** Writes the cache now instead of after the debounce. */
  internal suspend fun flush() {
    ready()
    synchronized(lock) { saveJob?.cancel() }
    withContext(Dispatchers.IO) { save() }
  }

  private fun store(key: String, artwork: CardArtwork) {
    val changed = synchronized(lock) {
      val previous = found.put(key, Entry(artwork, now()))
      trim()
      previous?.artwork != artwork
    }
    if (changed) {
      _changes.update { it + 1 }
      scheduleSave()
    }
  }

  // drops the oldest entries past the cap, instead of clearing everything.
  private fun trim() {
    val excess = found.size - maxEntries
    if (excess <= 0) return
    found.entries.sortedBy { it.value.savedAt }.take(excess).forEach { found.remove(it.key) }
  }

  private fun newLoad(): Deferred<Unit> = scope.async(start = CoroutineStart.LAZY) { load() }

  private fun load() {
    val file = file ?: return
    val stored = runCatching {
      if (!file.isFile) return@runCatching null
      NavigatorJson.decodeFromString(Stored.serializer(), file.readText(Charsets.UTF_8))
    }.getOrNull() ?: return
    val time = now()
    synchronized(lock) {
      // this launch's finds win over the file.
      for ((key, entry) in stored.entries) {
        if (fresh(entry, time)) found.putIfAbsent(key, entry)
      }
      trim()
    }
  }

  private fun scheduleSave() {
    if (file == null) return
    synchronized(lock) {
      saveJob?.cancel()
      saveJob = scope.launch {
        // saving before the file loads would drop what it holds.
        ready()
        delay(saveDelayMillis)
        save()
      }
    }
  }

  private fun save() {
    val file = file ?: return
    // one write at a time, each with the newest entries, so an older save never lands last.
    synchronized(saveLock) {
      runCatching {
        val entries = synchronized(lock) { HashMap(found) }
        val data = NavigatorJson.encodeToString(Stored.serializer(), Stored(entries = entries)).toByteArray(Charsets.UTF_8)
        val directory = file.absoluteFile.parentFile
        directory.mkdirs()
        val temporary = File.createTempFile(file.name, ".tmp", directory)
        try {
          temporary.writeBytes(data)
          Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
          temporary.delete()
        }
      }
    }
  }

  private fun finished(): Job = Job().apply { complete() }

  public companion object {
    /** The app-wide cache every poster card reads. */
    public val shared: CardArtworkCache = CardArtworkCache()

    /** The file name in the startup cache directory. */
    public const val fileName: String = "card-artwork.json"

    /** The most entries kept; the oldest go first. */
    public const val maxEntries: Int = 4_000

    /** The most lookups a prefetch keeps in flight. TMDB allows about 40 requests a second. */
    public const val maxPrefetches: Int = 8

    /** How long a found artwork stays usable. */
    public val maxAge: Duration = Duration.ofDays(30)

    /** How long an empty result (no poster, backdrop or logo) stays before it is tried again. */
    public val maxEmptyAge: Duration = Duration.ofDays(7)

    /** The cache key: the lookup depends on the TMDB token, so its revision is part of it. */
    public fun key(kind: CatalogKind, id: String, tmdbRevision: Int): String = "${kind.rawValue}:$id-$tmdbRevision"

    private fun fresh(entry: Entry, now: Instant): Boolean {
      val artwork = entry.artwork
      val empty = artwork.textlessPoster == null && artwork.textlessBackdrop == null && artwork.logo == null
      val age = if (empty) maxEmptyAge else maxAge
      return entry.savedAt.isAfter(now.minus(age)) && !entry.savedAt.isAfter(now.plusSeconds(60))
    }
  }
}
