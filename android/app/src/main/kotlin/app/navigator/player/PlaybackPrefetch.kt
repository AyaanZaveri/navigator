package app.navigator.player

import android.util.Log
import app.navigator.core.JellyfinService
import app.navigator.core.MediaItem
import app.navigator.core.PlaybackClient
import app.navigator.core.PlaybackMethod
import app.navigator.core.PlaybackPrefetchKey
import app.navigator.core.PlaybackPrefetchPolicy
import app.navigator.core.PlaybackSession
import app.navigator.core.StreamSelection
import app.navigator.core.StreamingQuality
import app.navigator.core.loadMediaSources
import app.navigator.core.playbackSession
import app.navigator.core.sharedTrackPreferences
import java.time.Instant
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// parity: player.prefetch
/**
 * Starts playback before Play is pressed: the server's playback lookup,
 * then the file's opening bytes in the player's disk cache. Ported from
 * `PlaybackPrefetch.swift`.
 *
 * On a Stremio-backed server the first lookup for a title gathers every
 * add-on's releases, 6 to 11 seconds measured, and the debrid link takes
 * another 2 to 3 seconds to send its first bytes. A title page spends
 * both while the viewer reads it, and the stream page warms the first
 * streams in its list.
 *
 * - The player takes a lookup with [take], joining one still in flight.
 *   The lookup carries its play session ID in the stream URL, and the
 *   byte cache keys warmed bytes by that exact URL, so only the session
 *   handed over here can use them.
 * - Play waits up to `PlaybackPrefetchPolicy.warmJoinLimit` for a warm
 *   still downloading, then cancels it and opens the file itself. The
 *   bytes already written still serve the start.
 * - Lookups last five minutes. Playing a title drops its others, because
 *   their resume point is now old.
 * - The default lookup also keeps the title's version list, so the
 *   stream page and the Download button open with it ready.
 * - The account's audio and subtitle preferences load with the lookup,
 *   because the player needs them before it opens the file.
 * - Home prepares the hero title on screen and the Continue Watching card
 *   whose menu is open, because their Play and Resume skip the title page.
 * - Off with the Playback setting, or with Data Saver on a metered
 *   network. On any metered network only the lookups run, not the bytes.
 *
 * Call it on the main thread. Its maps are not locked, like the Swift
 * `@MainActor` class; [scope] must run on the main thread too.
 */
class PlaybackPrefetch(
  private val scope: CoroutineScope,
  private val warmer: ByteWarmer,
  private val network: NetworkConditions,
  private val clock: () -> Instant = Instant::now,
  private val elapsedNanos: () -> Long = System::nanoTime,
  private val log: (String) -> Unit = { Log.i(LOG_TAG, it) },
) {
  /** The server a lookup goes to. [JellyfinServer] is the real one. */
  interface Server {
    /** The server and user, so a lookup never crosses accounts. */
    val account: String

    /** The lookup Play makes: the Aether profile at Original quality. */
    suspend fun playbackSession(item: MediaItem, sourceID: String?): PlaybackSession

    suspend fun versions(item: MediaItem): StreamSelection
  }

  /** Writes a stream's opening bytes where the player reads them. */
  fun interface ByteWarmer {
    /** True when [bytes] (or the whole file, if shorter) are on disk. Cancellable. */
    suspend fun warm(session: PlaybackSession, bytes: Long): Boolean
  }

  /** The network rules that stand in for iOS Low Data Mode and cellular. */
  interface NetworkConditions {
    /** Data Saver is on and the network is metered: nothing runs. */
    val isConstrained: Boolean

    /** Cellular or metered wi-fi: lookups run, bytes do not. */
    val isExpensive: Boolean
  }

  private class Entry(val created: Instant, val lookup: Deferred<PlaybackSession?>) {
    var resolved: PlaybackSession? = null
    var warm: Job? = null
  }

  private class ListEntry(val created: Instant, val task: Deferred<StreamSelection?>)

  private class NextWarm(val url: String, val job: Job)

  private val entries = mutableMapOf<PlaybackPrefetchKey, Entry>()

  /** The next episode's warm, keyed by its stream url. */
  private var nextWarm: NextWarm? = null

  /** Version lists, keyed with a null source. */
  private val lists = mutableMapOf<PlaybackPrefetchKey, ListEntry>()

  /** Whether prefetching may run now, given the viewer's setting. */
  fun allowed(enabled: Boolean): Boolean = enabled && !network.isConstrained

  /** Data Saver is on and the network is metered, so nothing loads ahead. */
  val isConstrained: Boolean get() = network.isConstrained

  /**
   * Starts the lookup for [item] (and its bytes, when the network allows)
   * unless a fresh one exists. [sourceID] null is the default version.
   */
  fun prepare(item: MediaItem, sourceID: String?, server: Server) {
    val key = key(item.id, sourceID, server)
    prune()
    if (entries.containsKey(key)) return
    val name = item.name
    val source = sourceID ?: "default"
    log("lookup start: $name [$source]")
    val lookup = scope.async {
      val started = elapsedNanos()
      try {
        server.playbackSession(item, sourceID).also {
          log("lookup ready: $name [$source] in ${seconds(started)}")
        }
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Exception) {
        log("lookup failed: $name [$source]: ${error.message}")
        null
      }
    }
    entries[key] = Entry(created = clock(), lookup = lookup)
    // read now, as swift does: the page asked on this network.
    val warmBytes = !network.isExpensive
    scope.launch {
      val session = lookup.valueOrNull()
      // the version list follows the default lookup, not alongside it:
      // two cold requests would make the server gather twice.
      if (sourceID == null) prepareList(item, server)
      val entry = entries[key]?.takeIf { it.lookup === lookup }
      if (session == null) {
        // a failed lookup must not block a fresh one on play.
        if (entry != null) entries.remove(key)
        return@launch
      }
      // play took it (or it expired) while it ran; play opens the file itself.
      entry ?: return@launch
      entry.resolved = session
      if (!warmBytes) {
        log("bytes skipped: $name (metered)")
        return@launch
      }
      if (!canWarmBytes(session)) {
        // the cache only sits under a direct play url; hls segments stream as before.
        log("bytes skipped: $name (not direct play)")
        return@launch
      }
      entry.warm = scope.launch {
        val started = elapsedNanos()
        val warm = warmer.warm(session, PlaybackPrefetchPolicy.warmBytes)
        log("bytes ${if (warm) "warm" else "not warm"}: $name in ${seconds(started)}")
      }
    }
  }

  /**
   * The prefetched session for [item], waiting for a lookup still in
   * flight. Null when there is none, it failed or it expired; the player
   * then asks the server itself.
   */
  suspend fun take(item: MediaItem, sourceID: String?, server: Server): PlaybackSession? {
    val request = key(item.id, sourceID, server)
    val stored = entries.mapValues { (_, entry) ->
      PlaybackPrefetchPolicy.StoredLookup(created = entry.created, resolvedSourceID = entry.resolved?.mediaSourceID)
    }
    val name = item.name
    val matched = PlaybackPrefetchPolicy.match(request, stored, clock())
    val entry = matched?.let { entries[it] }
    if (entry == null) {
      log("play: miss, no fresh lookup for $name")
      forget(item.id)
      return null
    }
    // the others carry an old resume point now; their warms finish on their own.
    forget(item.id, cancellingWarms = false)
    val inFlight = entry.resolved == null
    val started = elapsedNanos()
    val session = entry.lookup.valueOrNull()
    if (session == null) {
      log("play: miss, the lookup for $name failed")
      return null
    }
    // a source chosen on the stream page must match what was fetched.
    if (sourceID != null && session.mediaSourceID != sourceID) {
      log("play: miss, $name resolved to another version")
      return null
    }
    log("play: hit for $name, ${if (inFlight) "joined in flight, waited ${seconds(started)}" else "ready"}")
    entry.warm?.let { join(it, name) }
    return session
  }

  /**
   * Warms the next episode's opening bytes while this one plays. One at
   * a time; a newer one replaces it.
   */
  fun warmNext(session: PlaybackSession, name: String, enabled: Boolean, streamingQuality: StreamingQuality) {
    // only a direct play url reads the cache, and a capped quality is the server's hls.
    if (!allowed(enabled) || !canWarmBytes(session) || streamingQuality != StreamingQuality.original) return
    if (network.isExpensive) {
      log("next: bytes skipped for $name (metered)")
      return
    }
    nextWarm?.job?.cancel()
    val job = scope.launch {
      val started = elapsedNanos()
      val warm = warmer.warm(session, PlaybackPrefetchPolicy.warmBytes)
      log("next: bytes ${if (warm) "warm" else "not warm"} for $name in ${seconds(started)}")
    }
    nextWarm = NextWarm(session.url, job)
  }

  /** Lets the next episode's open finish a warm still downloading for it. */
  // not cancelled when the last episode closes: advancing closes it, and
  // the new player joins the warm here.
  suspend fun joinNextWarm(session: PlaybackSession, name: String) {
    val warm = nextWarm?.takeIf { it.url == session.url } ?: return
    nextWarm = null
    join(warm.job, name)
  }

  /**
   * Waits for a byte warm still downloading, up to
   * `PlaybackPrefetchPolicy.warmJoinLimit`, then cancels it. Returns
   * whether it finished in time.
   */
  // opening while a warm runs fetches the same bytes twice over two
  // connections. job.join() is cancellable, so the timeout returns at the
  // limit even while the warm's thread sits in a blocking read; swift's
  // task group waited on the task's value and overran its deadline.
  internal suspend fun join(warm: Job, name: String): Boolean {
    val started = elapsedNanos()
    val finished = withTimeoutOrNull(PlaybackPrefetchPolicy.warmJoinLimit) {
      warm.join()
      true
    } ?: false
    // cancel without waiting: the warm stops on its own thread.
    if (!finished) warm.cancel()
    log("play: ${if (finished) "waited for the warm" else "warm too slow, cancelled after"} ${seconds(started)} for $name")
    return finished
  }

  /**
   * The item's version list: a prefetched one (joining it in flight) or
   * a fresh request.
   */
  suspend fun versions(item: MediaItem, server: Server): StreamSelection {
    val key = key(item.id, null, server)
    val entry = lists[key]
    if (entry != null && PlaybackPrefetchPolicy.isFresh(entry.created, clock())) {
      entry.task.valueOrNull()?.let { return it }
    }
    return server.versions(item)
  }

  private fun prepareList(item: MediaItem, server: Server) {
    val key = key(item.id, null, server)
    val existing = lists[key]
    if (existing != null && PlaybackPrefetchPolicy.isFresh(existing.created, clock())) return
    val task = scope.async {
      try {
        server.versions(item)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Exception) {
        null
      }
    }
    lists[key] = ListEntry(created = clock(), task = task)
    scope.launch {
      // a failed list must not stand in for a fresh request.
      if (task.valueOrNull() == null && lists[key]?.task === task) lists.remove(key)
    }
  }

  /** Drops every lookup for an item, as its resume point moves. */
  fun forget(itemID: String, cancellingWarms: Boolean = true) {
    val iterator = entries.entries.iterator()
    while (iterator.hasNext()) {
      val (key, entry) = iterator.next()
      if (key.itemID != itemID) continue
      if (cancellingWarms) entry.warm?.cancel()
      iterator.remove()
    }
  }

  private fun prune() {
    val now = clock()
    val stale = entries.entries.iterator()
    while (stale.hasNext()) {
      val entry = stale.next().value
      if (PlaybackPrefetchPolicy.isFresh(entry.created, now)) continue
      entry.lookup.cancel()
      entry.warm?.cancel()
      stale.remove()
    }
    val staleLists = lists.entries.iterator()
    while (staleLists.hasNext()) {
      val entry = staleLists.next().value
      if (PlaybackPrefetchPolicy.isFresh(entry.created, now)) continue
      entry.task.cancel()
      staleLists.remove()
    }
  }

  /** Lookups and lists held now, for tests. */
  internal val heldLookups: Set<PlaybackPrefetchKey> get() = entries.keys.toSet()

  internal val heldLists: Set<PlaybackPrefetchKey> get() = lists.keys.toSet()

  private fun seconds(startNanos: Long): String =
    String.format(Locale.US, "%.2fs", (elapsedNanos() - startNanos) / 1e9)

  /** The [Server] for a signed-in Jellyfin account. */
  class JellyfinServer(private val service: JellyfinService) : Server {
    override val account: String get() = account(service)

    // network bodies are read off the main thread, as everywhere on android.
    override suspend fun playbackSession(item: MediaItem, sourceID: String?): PlaybackSession =
      withContext(Dispatchers.IO) { service.playbackSession(item, PlaybackClient.aether, sourceID, StreamingQuality.original) }

    override suspend fun versions(item: MediaItem): StreamSelection =
      withContext(Dispatchers.IO) { service.loadMediaSources(item) }
  }

  companion object {
    /** Read with `adb logcat -s NavPrefetch`. */
    const val LOG_TAG = "NavPrefetch"

    /** The app's prefetch, installed at launch. Null in previews and JVM tests. */
    var shared: PlaybackPrefetch? = null
      private set

    fun install(prefetch: PlaybackPrefetch) {
      shared = prefetch
    }

    /** Logs a line under the prefetch tag, for the player's "not used" note. */
    fun note(message: String) {
      Log.i(LOG_TAG, message)
    }

    /** Only a direct play url reads the byte cache. */
    // hls (transcode or a capped quality) is many small segment urls; the
    // first one is not known until the playlist loads.
    fun canWarmBytes(session: PlaybackSession): Boolean =
      session.method == PlaybackMethod.directPlay && session.url.startsWith("http")

    fun account(service: JellyfinService): String = "${service.session.server}|${service.session.userID}"

    internal fun key(itemID: String, sourceID: String?, server: Server): PlaybackPrefetchKey =
      PlaybackPrefetchKey(account = server.account, itemID = itemID, sourceID = sourceID)

    /** Starts the default or a chosen version's lookup, when the app installed a prefetch. */
    fun prepare(item: MediaItem, sourceID: String?, service: JellyfinService) {
      val prefetch = shared ?: return
      // play waits for these too, so they start with the lookup.
      service.sharedTrackPreferences()
      prefetch.prepare(item, sourceID, JellyfinServer(service))
    }

    /**
     * The item's version list, from the prefetch when it holds a fresh
     * one. Call it on the main thread; the request itself runs on IO.
     */
    suspend fun versions(item: MediaItem, service: JellyfinService): StreamSelection {
      val prefetch = shared ?: return withContext(Dispatchers.IO) { service.loadMediaSources(item) }
      return prefetch.versions(item, JellyfinServer(service))
    }
  }
}

/** The value, or null when the task was cancelled. Waiting is cancellable. */
// awaiting a cancelled deferred throws its cancellation into the caller,
// which would look like the caller itself was cancelled.
private suspend fun <T> Deferred<T?>.valueOrNull(): T? {
  join()
  return if (isCancelled) null else await()
}
