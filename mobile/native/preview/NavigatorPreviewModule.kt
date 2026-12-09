package app.navigator.mobile.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.kotlin.sharedobjects.SharedRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Seek bar previews for Android, read straight from the origin.
 *
 * This is the Android counterpart of the desktop KeyframePreviewer
 * (desktop/macos/aether/Sources/NavigatorAetherBridge/KeyframePreviewer.swift).
 * It reads the container index (Matroska cues or MP4 sample tables) with
 * HTTP range requests, fetches one keyframe at a time for each target, and
 * decodes it with MediaCodec. It does not use the player's connection or
 * buffer, so every position on the seek bar can have a picture.
 *
 * The JavaScript contract is in mobile/lib/native-preview.ts.
 */

private const val TAG = "NavigatorPreview"
private const val MAX_WIDTH = 448
private const val MAX_CONCURRENT_FETCHES = 3
private const val IDLE_RELEASE_MS = 45_000L
/** After the finger leaves the seek bar, the grid waits this long. */
private const val HOVER_GRACE_SECONDS = 1.5
/** Background frames for each title: about 320 MB of a 4K remux. */
private const val GRID_LIMIT = 320
/** The grid fetches only while playback has this many seconds buffered. */
private const val GRID_AHEAD_SECONDS = 10.0
/** Every frame() call resolves before this limit, also when a read hangs. */
private const val FRAME_LIMIT_MS = 15_000L
private const val CACHE_MAX_ENTRIES = 512
private const val CACHE_MAX_BYTES = 32L * 1024 * 1024
private const val JPEG_QUALITY = 72
/** No single read may allocate more than this. */
private const val MAX_READ_BYTES = 256L * 1024 * 1024

/**
 * The grid as (radius around the playhead, spacing) in milliseconds, in the
 * order to fetch. A null radius covers the whole title. People most often
 * look a little behind or ahead of the playhead, so it is dense there first.
 */
private val GRID_TIERS: List<Pair<Long?, Long>> = listOf(
  Pair(120_000L, 10_000L), Pair(null, 300_000L), Pair(600_000L, 30_000L),
  Pair(null, 120_000L), Pair(null, 60_000L), Pair(null, 30_000L),
)

private fun uptimeSeconds(): Double = SystemClock.elapsedRealtime() / 1000.0

/** The web chapter check: 98% of a 32 by 18 sample has no channel at 20 or above. */
internal fun previewImageIsDark(source: Bitmap): Boolean {
  if (source.isRecycled || source.width <= 0 || source.height <= 0) return false
  val hardware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source.config == Bitmap.Config.HARDWARE
  val readable = if (hardware) source.copy(Bitmap.Config.ARGB_8888, false) ?: return false else source
  val width = 32
  val height = 18
  val sample = Bitmap.createScaledBitmap(readable, width, height, true)
  val pixels = IntArray(width * height)
  sample.getPixels(pixels, 0, width, 0, 0, width, height)
  if (sample !== readable) sample.recycle()
  if (readable !== source) readable.recycle()
  var dark = 0
  for (pixel in pixels) {
    val red = (pixel shr 16) and 0xff
    val green = (pixel shr 8) and 0xff
    val blue = pixel and 0xff
    if (max(red, max(green, blue)) < 20) dark += 1
  }
  return dark >= width * height * 0.98
}

/** One decoded keyframe. It shows the title from `start` up to `end`, in seconds. */
class NavigatorPreviewStill(bitmap: Bitmap, val start: Double, val end: Double) : SharedRef<Bitmap>(bitmap) {
  val width: Int = bitmap.width
  val height: Int = bitmap.height

  override val nativeRefType: String = "image"

  override fun getAdditionalMemoryPressure(): Int = ref.byteCount
}

class NavigatorPreviewModule : Module() {
  private val sessions = ConcurrentHashMap<Int, PreviewSession>()
  private val nextId = AtomicInteger(0)

  override fun definition() = ModuleDefinition {
    Name("NavigatorPreview")

    AsyncFunction("open") Coroutine { url: String, headers: Map<String, String>, playhead: Double ->
      openSession(url, headers, playhead)
    }

    AsyncFunction("frame") Coroutine { id: Int, seconds: Double ->
      sessions[id]?.frame(seconds)
    }

    AsyncFunction("nearest") Coroutine { id: Int, seconds: Double, within: Double ->
      sessions[id]?.nearest(seconds, within)
    }

    AsyncFunction("release") { id: Int ->
      sessions[id]?.release()
      Unit
    }

    AsyncFunction("playback") { id: Int, position: Double, ahead: Double, stalled: Boolean ->
      sessions[id]?.playback(position, ahead, stalled)
      Unit
    }

    AsyncFunction("count") { id: Int ->
      sessions[id]?.count() ?: 0
    }

    AsyncFunction("close") { id: Int ->
      sessions.remove(id)?.close()
      Unit
    }

    // Chapter images skip black frames, as on web. Takes any image ref,
    // including Expo Video thumbnails.
    AsyncFunction("dark") { image: SharedRef<Bitmap> ->
      previewImageIsDark(image.ref)
    }

    Class(NavigatorPreviewStill::class) {
      Property("width") { still: NavigatorPreviewStill -> still.width }
      Property("height") { still: NavigatorPreviewStill -> still.height }
      Property("start") { still: NavigatorPreviewStill -> still.start }
      Property("end") { still: NavigatorPreviewStill -> still.end }
    }

    OnDestroy {
      for (session in sessions.values) session.close()
      sessions.clear()
    }
  }

  private suspend fun openSession(url: String, headers: Map<String, String>, playhead: Double): Int? {
    if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return null
    val session = PreviewSession(url, headers, if (playhead.isFinite() && playhead > 0) playhead else 0.0)
    val opened = try {
      session.open()
    } catch (error: Throwable) {
      Log.w(TAG, "Preview index unavailable: ${error.message}")
      false
    }
    if (!opened) {
      session.close()
      return null
    }
    val id = nextId.incrementAndGet()
    sessions[id] = session
    session.boost()
    return id
  }
}

// MARK: - Session

private enum class Slot { NORMAL, EXPRESS, PREFETCH, GRID }

/** Stops a read. It closes the HTTP connection, so the read stops using the link. */
private class CancelToken {
  @Volatile var cancelled = false
    private set
  @Volatile var connection: HttpURLConnection? = null

  fun cancel() {
    cancelled = true
    val open = connection ?: return
    // A disconnect can wait for the socket. Never do it under the session lock.
    CLOSER.execute { runCatching { open.disconnect() } }
  }

  fun check() {
    if (cancelled) throw IOException("Preview read cancelled")
  }

  companion object {
    val CLOSER = Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, "navigator-preview-closer").apply { isDaemon = true }
    }
  }
}

private class Fetch(val id: Long, val keyframe: Int, val slot: Slot, val started: Double) {
  val token = CancelToken()
}

private class Pending(val keyframe: Int, val result: CompletableDeferred<NavigatorPreviewStill?>)

private class Decoded(val bitmap: Bitmap, val jpeg: ByteArray, val start: Double, val end: Double)

/**
 * One title. Up to three hover fetches run at once, plus one express slot
 * for the newest target, so a stop at any position starts a read at once.
 * When the finger moves to another keyframe, fetches less than half done
 * and more than three keyframes away stop, so the target gets the link.
 *
 * A 4K keyframe is about 1 MB, so on a slow link a frame that nobody fetched
 * before takes about half a second at best. While nobody scrubs and playback
 * has room, a background grid fetches one keyframe at a time: dense near the
 * playhead, then across the title, coarse first.
 */
private class PreviewSession(url: String, headers: Map<String, String>, playhead: Double) {
  private val fetcher = RangeFetcher(url, headers)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> Log.w(TAG, "Preview task failed: ${error.message}") })
  private val decodeThread = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "navigator-preview-decode").apply { isDaemon = true }
  }
  private val decodeDispatcher = decodeThread.asCoroutineDispatcher()
  private val lock = Any()

  // Everything below is guarded by `lock`.
  private var index: KeyframeIndex? = null
  private var decoder: KeyframeDecoder? = null
  private var closed = false
  private val cache = StillCache()
  private var pending: Pending? = null
  private var wanted: Int? = null
  private val inFlight = HashMap<Int, Fetch>()
  private val normal = HashMap<Long, Fetch>()
  private var express: Fetch? = null
  private var prefetch: Fetch? = null
  private var grid: Fetch? = null
  private var nextFetchId = 1L
  private var lastRequested: Int? = null
  private var scrubDirection = 0
  private val fetchSeconds = ArrayList<Double>()
  private val observedSizes = ArrayList<Long>()
  private var guessBytes = 160L * 1024
  private val gridTried = HashSet<Int>()
  private var playheadMs: Long = (playhead * 1000).toLong()
  private var room = false
  private var hovering = false
  private var lastHover = 0.0
  private var idleJob: Job? = null

  /** Reads the index and checks that this device can decode the track. */
  suspend fun open(): Boolean {
    val parsed = withContext(Dispatchers.IO) { ContainerParser.parse(fetcher) }
    val made = KeyframeDecoder(parsed.track, MAX_WIDTH)
    val ready = try {
      withContext(decodeDispatcher) { made.prepare() }
    } catch (error: Throwable) {
      false
    }
    if (!ready) {
      Log.w(TAG, "No decoder for ${made.mime} ${parsed.track.pixelWidth}x${parsed.track.pixelHeight}")
      runCatching { withContext(decodeDispatcher) { made.release() } }
      return false
    }
    synchronized(lock) {
      if (closed) return false
      index = parsed
      decoder = made
      scheduleIdleRelease()
    }
    return true
  }

  /** The first grid frame, at the playhead, before playback has room. */
  fun boost() {
    synchronized(lock) {
      if (closed || wanted != null || grid != null || normal.isNotEmpty() || express != null || prefetch != null) return
      val next = nextGridIndex() ?: return
      gridTried.add(next)
      grid = start(next, Slot.GRID)
    }
  }

  suspend fun frame(seconds: Double): NavigatorPreviewStill? {
    var hit: CachedStill? = null
    var mine: Pending? = null
    synchronized(lock) {
      pending?.result?.complete(null)
      pending = null
      wanted = null
      val current = index
      if (closed || current == null || !seconds.isFinite()) return null
      noteHover()
      val target = current.indexAt(seconds)
      val moved = lastRequested != target
      recordDirection(target)
      val cached = cache.get(target)
      scheduleIdleRelease()
      if (cached != null) {
        hit = cached
        prefetchAdjacent(target)
      } else {
        val made = Pending(target, CompletableDeferred())
        pending = made
        wanted = target
        mine = made
        if (moved) supersede(target)
        pump()
      }
    }
    hit?.let { cached -> return withContext(Dispatchers.Default) { cached.toStill() } }
    val waiting = mine ?: return null
    val answer = withTimeoutOrNull(FRAME_LIMIT_MS) { waiting.result.await() }
    if (answer == null) {
      synchronized(lock) {
        if (pending === waiting) {
          pending = null
          wanted = null
        }
      }
      waiting.result.complete(null)
    }
    return answer
  }

  suspend fun nearest(seconds: Double, within: Double): NavigatorPreviewStill? {
    if (!seconds.isFinite()) return null
    val found = synchronized(lock) { if (closed) null else cache.nearest(seconds, within) } ?: return null
    return withContext(Dispatchers.Default) { found.toStill() }
  }

  fun release() {
    synchronized(lock) {
      pending?.result?.complete(null)
      pending = null
      wanted = null
      hovering = false
      lastHover = uptimeSeconds()
    }
  }

  fun playback(position: Double, ahead: Double, stalled: Boolean) {
    synchronized(lock) {
      if (position.isFinite() && position >= 0) playheadMs = (position * 1000).toLong()
      room = !stalled && ahead.isFinite() && ahead >= GRID_AHEAD_SECONDS
      gridPump()
    }
  }

  fun count(): Int = synchronized(lock) { cache.size }

  fun close() {
    val tokens = ArrayList<CancelToken>()
    var oldDecoder: KeyframeDecoder? = null
    synchronized(lock) {
      if (closed) return
      closed = true
      pending?.result?.complete(null)
      pending = null
      wanted = null
      for (fetch in inFlight.values) tokens.add(fetch.token)
      for (fetch in normal.values) tokens.add(fetch.token)
      listOfNotNull(express, prefetch, grid).forEach { tokens.add(it.token) }
      inFlight.clear()
      normal.clear()
      express = null
      prefetch = null
      grid = null
      oldDecoder = decoder
      decoder = null
      idleJob?.cancel()
      idleJob = null
    }
    for (token in tokens) token.cancel()
    fetcher.close()
    scope.cancel()
    decodeThread.execute { oldDecoder?.release() }
    decodeThread.shutdown()
  }

  // The functions below run with `lock` held.

  private fun noteHover() {
    hovering = true
    lastHover = uptimeSeconds()
  }

  private fun recordDirection(target: Int) {
    val previous = lastRequested
    if (previous != null && target != previous) {
      val delta = target - previous
      // Look ahead only during a contiguous scrub (1 to 3 keyframes apart).
      // A jump across the title does not speculate.
      scrubDirection = if (abs(delta) <= 3) (if (delta > 0) 1 else -1) else 0
    }
    lastRequested = target
  }

  /**
   * The finger moved to another keyframe: stop fetches less than half done,
   * so the target does not share the link with them. A fetch more than half
   * done finishes soon and goes to the cache. Fetches within a few keyframes
   * of the target continue: a person scrubbing slowly through one scene looks
   * at each of those frames.
   */
  private fun supersede(target: Int) {
    val now = uptimeSeconds()
    val sorted = fetchSeconds.sorted()
    val typical = if (sorted.isEmpty()) 0.6 else sorted[sorted.size / 2]
    fun far(fetch: Fetch) = abs(fetch.keyframe - target) > 3
    fun unfinished(fetch: Fetch) = now - fetch.started < typical / 2
    val stopped = normal.values.filter { far(it) && unfinished(it) }
    for (fetch in stopped) {
      normal.remove(fetch.id)
      cancelFetch(fetch)
    }
    express?.let { if (far(it) && unfinished(it)) { express = null; cancelFetch(it) } }
    prefetch?.let { if (far(it) && unfinished(it)) { prefetch = null; cancelFetch(it) } }
    grid?.let {
      if (far(it) && unfinished(it)) {
        grid = null
        cancelFetch(it)
        // Try it again after the scrub.
        gridTried.remove(it.keyframe)
      }
    }
  }

  private fun cancelFetch(fetch: Fetch) {
    fetch.token.cancel()
    if (inFlight[fetch.keyframe] === fetch) inFlight.remove(fetch.keyframe)
  }

  private fun start(keyframe: Int, slot: Slot): Fetch {
    val fetch = Fetch(nextFetchId++, keyframe, slot, uptimeSeconds())
    inFlight[keyframe] = fetch
    scope.launch {
      val decoded = try {
        fetchAndDecode(keyframe, fetch.token)
      } catch (error: Throwable) {
        null
      }
      finishFetch(fetch, decoded)
    }
    return fetch
  }

  private fun pump() {
    if (closed || index == null || decoder == null) return
    val target = wanted ?: return
    if (inFlight.containsKey(target)) return
    if (normal.size < MAX_CONCURRENT_FETCHES) {
      val fetch = start(target, Slot.NORMAL)
      normal[fetch.id] = fetch
      return
    }
    // All normal slots hold earlier keyframes on the scrub path. The newest
    // target takes the express slot, so a stop starts a read at once. The
    // previous express read stops, so it does not use the link.
    express?.let {
      express = null
      cancelFetch(it)
    }
    express = start(target, Slot.EXPRESS)
  }

  private fun prefetchAdjacent(from: Int) {
    val current = index ?: return
    if (closed || wanted != null || normal.isNotEmpty() || express != null || prefetch != null || grid != null ||
      scrubDirection == 0 || decoder == null) return
    val next = from + scrubDirection
    if (next < 0 || next >= current.entries.size || cache.contains(next) || inFlight.containsKey(next)) return
    prefetch = start(next, Slot.PREFETCH)
  }

  private fun nextGridIndex(): Int? {
    val current = index ?: return null
    if (gridTried.size >= GRID_LIMIT || current.entries.isEmpty()) return null
    return gridOrder(current.durationMs, playheadMs) { ms -> current.indexAt(ms / 1000.0) }
      .firstOrNull { !gridTried.contains(it) && !cache.contains(it) && !inFlight.containsKey(it) }
  }

  /** Starts the next grid fetch when nobody scrubs, playback has room, and no other fetch shares the link. */
  private fun gridPump() {
    if (closed || !room || hovering || grid != null || wanted != null || normal.isNotEmpty() ||
      express != null || prefetch != null || decoder == null) return
    if (uptimeSeconds() - lastHover < HOVER_GRACE_SECONDS) return
    val next = nextGridIndex() ?: return
    gridTried.add(next)
    grid = start(next, Slot.GRID)
  }

  private fun finishFetch(fetch: Fetch, decoded: Decoded?) {
    synchronized(lock) {
      val wasCancelled = when (fetch.slot) {
        Slot.NORMAL -> normal.remove(fetch.id) == null
        Slot.EXPRESS -> (express !== fetch).also { if (!it) express = null }
        Slot.PREFETCH -> (prefetch !== fetch).also { if (!it) prefetch = null }
        Slot.GRID -> (grid !== fetch).also { if (!it) grid = null }
      }
      if (inFlight[fetch.keyframe] === fetch) inFlight.remove(fetch.keyframe)
      if (closed) return
      scheduleIdleRelease()
      if (decoded != null) {
        cache.put(fetch.keyframe, CachedStill(decoded.jpeg, decoded.start, decoded.end))
        if (wanted == fetch.keyframe) {
          wanted = null
          pending?.result?.complete(NavigatorPreviewStill(decoded.bitmap, decoded.start, decoded.end))
          pending = null
        }
        if (wanted == null && hovering) prefetchAdjacent(fetch.keyframe)
      } else if (!wasCancelled && fetch.slot != Slot.PREFETCH && fetch.slot != Slot.GRID && wanted == fetch.keyframe) {
        wanted = null
        pending?.result?.complete(null)
        pending = null
      }
      pump()
      gridPump()
    }
  }

  private fun scheduleIdleRelease() {
    idleJob?.cancel()
    if (closed) return
    idleJob = scope.launch {
      delay(IDLE_RELEASE_MS)
      val idle = synchronized(lock) {
        if (closed || wanted != null || normal.isNotEmpty() || express != null || prefetch != null || grid != null) null else decoder
      }
      // The next decode opens the codec again.
      if (idle != null) withContext(decodeDispatcher) { idle.release() }
    }
  }

  /**
   * Sizes the first read of a Matroska keyframe whose size the index does not
   * give. A short read costs one more request for the rest of the block. A
   * long read costs bytes on every keyframe. Most keyframes of a title are
   * close in size, so the read covers about three in four.
   */
  private fun recordFrameSize(size: Long) {
    if (observedSizes.size >= 32) observedSizes.removeAt(0)
    observedSizes.add(size)
    val sorted = observedSizes.sorted()
    val p75 = sorted[min(sorted.size - 1, sorted.size * 3 / 4)]
    guessBytes = max(128L * 1024, min(2L * 1024 * 1024, p75 + p75 / 16))
  }

  // This runs on Dispatchers.IO without the lock.
  private suspend fun fetchAndDecode(keyframe: Int, token: CancelToken): Decoded? {
    val (current, codec, guess) = synchronized(lock) {
      Triple(index ?: return null, decoder ?: return null, guessBytes)
    }
    val entry = current.entries[keyframe]
    val started = uptimeSeconds()
    val data = ContainerParser.extractFrame(current, entry, guess, fetcher, token)
    val fetched = uptimeSeconds()
    synchronized(lock) {
      recordFrameSize(data.size.toLong())
      if (fetchSeconds.size >= 16) fetchSeconds.removeAt(0)
      fetchSeconds.add(fetched - started)
      if (closed) return null
    }
    val bitmap = withContext(decodeDispatcher) { codec.decode(data) } ?: return null
    val jpeg = ByteArrayOutputStream(64 * 1024).use { out ->
      if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return null
      out.toByteArray()
    }
    return Decoded(bitmap, jpeg, current.startSeconds(keyframe), current.endSeconds(keyframe))
  }

  companion object {
    /** Keyframe indices of the background grid, in the order to fetch them. */
    fun gridOrder(durationMs: Long, playheadMs: Long, at: (Long) -> Int): List<Int> {
      val last = if (durationMs > 0) durationMs - 1 else 0L
      val playhead = min(max(0L, playheadMs), last)
      val seen = HashSet<Int>()
      val order = ArrayList<Int>()
      for ((radius, step) in GRID_TIERS) {
        val low = if (radius != null) max(0L, playhead - radius) else 0L
        val high = if (radius != null) min(playhead + radius, last) else last
        val first = (low + step - 1) / step
        if (first > high / step) continue
        // Nearest first; ahead of the playhead before behind it.
        val times = (first..(high / step)).map { it * step }
          .sortedWith(compareBy<Long> { abs(it - playhead) }.thenByDescending { it })
        for (time in times) {
          val keyframe = at(time)
          if (seen.add(keyframe)) order.add(keyframe)
        }
      }
      return order
    }
  }
}

// MARK: - Still cache

private class CachedStill(val jpeg: ByteArray, val start: Double, val end: Double) {
  fun toStill(): NavigatorPreviewStill? {
    val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
    return NavigatorPreviewStill(bitmap, start, end)
  }
}

/** Session LRU of JPEG stills, keyed by keyframe. Not thread safe: the session lock guards it. */
private class StillCache {
  private val entries = LinkedHashMap<Int, CachedStill>(64, 0.75f, true)
  private var bytes = 0L

  val size: Int get() = entries.size

  fun get(keyframe: Int): CachedStill? = entries[keyframe]

  fun contains(keyframe: Int): Boolean = entries.containsKey(keyframe)

  fun put(keyframe: Int, still: CachedStill) {
    if (still.jpeg.size > CACHE_MAX_BYTES) return
    entries.remove(keyframe)?.let { bytes -= it.jpeg.size }
    entries[keyframe] = still
    bytes += still.jpeg.size
    val order = entries.entries.iterator()
    while ((entries.size > CACHE_MAX_ENTRIES || bytes > CACHE_MAX_BYTES) && order.hasNext()) {
      val oldest = order.next()
      if (oldest.key == keyframe) continue
      bytes -= oldest.value.jpeg.size
      order.remove()
    }
  }

  /** The still closest to `seconds`. Distance is 0 inside its interval, else the distance to its start. */
  fun nearest(seconds: Double, within: Double): CachedStill? {
    var bestKey: Int? = null
    var bestDistance = Double.MAX_VALUE
    for ((key, still) in entries) {
      val distance = if (seconds >= still.start && seconds < still.end) 0.0 else abs(still.start - seconds)
      if (distance <= within && distance < bestDistance) {
        bestDistance = distance
        bestKey = key
      }
    }
    return bestKey?.let { entries[it] }
  }
}

// MARK: - HTTP range reads

/** HTTP range reads with the source headers. It keeps the connection alive and pins redirects. */
private class RangeFetcher(private val origin: String, private val headers: Map<String, String>) {
  @Volatile private var active = origin
  @Volatile var fileSize: Long? = null
    private set
  @Volatile private var closed = false

  fun close() {
    closed = true
  }

  fun read(start: Long, length: Long, token: CancelToken?): ByteArray {
    if (closed) throw IOException("Preview session closed")
    var len = length
    fileSize?.let { size ->
      if (start >= size) return ByteArray(0)
      len = min(len, size - start)
    }
    if (len <= 0) return ByteArray(0)
    if (len > MAX_READ_BYTES) throw IndexException("Read too large")
    return try {
      fetch(active, start, len, token)
    } catch (error: IOException) {
      if (active != origin && !closed && token?.cancelled != true) {
        active = origin
        fetch(origin, start, len, token)
      } else {
        throw error
      }
    }
  }

  private fun fetch(url: String, start: Long, len: Long, token: CancelToken?): ByteArray {
    token?.check()
    val connection = URL(url).openConnection() as HttpURLConnection
    token?.connection = connection
    var reusable = false
    try {
      token?.check()
      connection.connectTimeout = 4000
      connection.readTimeout = 6000
      connection.instanceFollowRedirects = true
      connection.useCaches = false
      connection.requestMethod = "GET"
      for ((key, value) in headers) {
        val lower = key.lowercase()
        if (lower != "range" && lower != "host" && lower != "accept-encoding") connection.setRequestProperty(key, value)
      }
      connection.setRequestProperty("Range", "bytes=$start-${start + len - 1}")
      connection.setRequestProperty("Accept-Encoding", "identity")
      val status = connection.responseCode
      if (status == 416) return ByteArray(0)
      // A server that ignores Range sends the whole file. Only a read from the
      // start can use it: read what is needed, then close the connection.
      val whole = status == 200 && start == 0L
      if (status != 206 && !whole) throw IOException("Range request answered with HTTP $status")
      connection.url?.toString()?.let { active = it }
      if (fileSize == null) {
        if (status == 206) {
          connection.getHeaderField("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull()?.let { fileSize = it }
        } else {
          connection.contentLengthLong.takeIf { it > 0 }?.let { fileSize = it }
        }
      }
      val want = len.toInt()
      val out = ByteArray(want)
      var got = 0
      connection.inputStream.use { input ->
        while (got < want) {
          token?.check()
          val count = input.read(out, got, want - got)
          if (count < 0) break
          got += count
        }
        // The connection returns to the pool only when the body is complete.
        reusable = !whole && (connection.contentLengthLong < 0 || connection.contentLengthLong == got.toLong())
      }
      return if (got == want) out else out.copyOf(got)
    } finally {
      token?.connection = null
      if (!reusable) runCatching { connection.disconnect() }
    }
  }
}

// MARK: - Container keyframe index (Matroska and MP4/MOV)

private class IndexException(message: String) : IOException(message)

private enum class VideoCodec { AVC, HEVC }

private class TrackInfo(
  val number: Long,
  val codec: VideoCodec,
  val codecPrivate: ByteArray,
  val headerStrip: ByteArray,
  val pixelWidth: Int,
  val pixelHeight: Int,
  val displayWidth: Int,
  val displayHeight: Int,
  val matrix: Int,
  val range: Int,
)

private class KeyframeEntry(val timeMs: Long, val offset: Long, val relative: Long?, val size: Long?)

private class KeyframeIndex(val track: TrackInfo, durationMs: Long, val scaleNs: Long, val entries: List<KeyframeEntry>) {
  val durationMs: Long = max(durationMs, (entries.lastOrNull()?.timeMs ?: 0L) + 1000)

  fun indexAt(seconds: Double): Int {
    val target = (max(0.0, seconds) * 1000.0).toLong()
    var low = 0
    var high = entries.size
    while (low < high) {
      val mid = (low + high) ushr 1
      if (entries[mid].timeMs <= target) low = mid + 1 else high = mid
    }
    return max(0, low - 1)
  }

  fun startSeconds(keyframe: Int): Double = entries[keyframe].timeMs / 1000.0

  fun endSeconds(keyframe: Int): Double {
    val start = startSeconds(keyframe)
    val endMs = if (keyframe + 1 < entries.size) entries[keyframe + 1].timeMs else max(durationMs, entries[keyframe].timeMs + 1000)
    return max(start + 0.001, endMs / 1000.0)
  }
}

/** A view of part of a byte array. */
private class Bytes(val data: ByteArray, val offset: Int = 0, val length: Int = data.size) {
  operator fun get(i: Int): Int = data[offset + i].toInt() and 0xFF

  fun slice(from: Int, to: Int): Bytes = Bytes(data, offset + from, to - from)

  fun copy(): ByteArray = data.copyOfRange(offset, offset + length)

  fun ascii(from: Int, count: Int): String = String(data, offset + from, count, Charsets.ISO_8859_1)
}

private class EbmlHeader(val id: Long, val headerLength: Int, val size: Long)

private object Ebml {
  const val UNKNOWN = -1L

  const val EBML = 0x1A45DFA3L
  const val SEGMENT = 0x18538067L
  const val SEEK_HEAD = 0x114D9B74L
  const val SEEK = 0x4DBBL
  const val SEEK_ID = 0x53ABL
  const val SEEK_POSITION = 0x53ACL
  const val INFO = 0x1549A966L
  const val TIMESTAMP_SCALE = 0x2AD7B1L
  const val DURATION = 0x4489L
  const val TRACKS = 0x1654AE6BL
  const val TRACK_ENTRY = 0xAEL
  const val TRACK_NUMBER = 0xD7L
  const val TRACK_TYPE = 0x83L
  const val CODEC_ID = 0x86L
  const val CODEC_PRIVATE = 0x63A2L
  const val VIDEO = 0xE0L
  const val PIXEL_WIDTH = 0xB0L
  const val PIXEL_HEIGHT = 0xBAL
  const val DISPLAY_WIDTH = 0x54B0L
  const val DISPLAY_HEIGHT = 0x54BAL
  const val COLOUR = 0x55B0L
  const val MATRIX_COEFFICIENTS = 0x55B1L
  const val RANGE = 0x55B9L
  const val CONTENT_ENCODINGS = 0x6D80L
  const val CONTENT_ENCODING = 0x6240L
  const val CONTENT_COMPRESSION = 0x5034L
  const val CONTENT_COMP_ALGO = 0x4254L
  const val CONTENT_COMP_SETTINGS = 0x4255L
  const val BLOCK_ADDITION_MAPPING = 0x41E4L
  const val BLOCK_ADD_ID_TYPE = 0x41E7L
  const val BLOCK_ADD_ID_EXTRA_DATA = 0x41EDL
  const val CUES = 0x1C53BB6BL
  const val CUE_POINT = 0xBBL
  const val CUE_TIME = 0xB3L
  const val CUE_TRACK_POSITIONS = 0xB7L
  const val CUE_TRACK = 0xF7L
  const val CUE_CLUSTER_POSITION = 0xF1L
  const val CUE_RELATIVE_POSITION = 0xF0L
  const val CLUSTER = 0x1F43B675L
  const val CLUSTER_TIMESTAMP = 0xE7L
  const val SIMPLE_BLOCK = 0xA3L
  const val BLOCK_GROUP = 0xA0L
  const val BLOCK = 0xA1L

  /** An EBML variable-length integer. `marker` keeps the length bits, as element IDs do. */
  fun vint(b: Bytes, i: Int, marker: Boolean): Pair<Long, Int>? {
    if (i < 0 || i >= b.length) return null
    val first = b[i]
    if (first == 0) return null
    val len = Integer.numberOfLeadingZeros(first) - 24 + 1
    if (i + len > b.length) return null
    val mask = if (len >= 8) 0 else (0xFF ushr len)
    var value = if (marker) first.toLong() else (first and mask).toLong()
    var allOnes = !marker && (first and mask) == mask
    for (k in 1 until len) {
      val byte = b[i + k]
      value = (value shl 8) or byte.toLong()
      if (!marker && byte != 0xFF) allOnes = false
    }
    if (!marker && allOnes) return Pair(UNKNOWN, i + len)
    return Pair(value, i + len)
  }

  fun header(b: Bytes, i: Int): EbmlHeader? {
    val (id, j) = vint(b, i, true) ?: return null
    val (size, k) = vint(b, j, false) ?: return null
    return EbmlHeader(id, k - i, size)
  }

  fun children(b: Bytes): List<Pair<Long, Bytes>> {
    val result = ArrayList<Pair<Long, Bytes>>()
    var i = 0
    while (true) {
      val h = header(b, i) ?: break
      if (h.size == UNKNOWN || h.size > Int.MAX_VALUE) break
      val start = i + h.headerLength
      val end = start.toLong() + h.size
      if (end > b.length) break
      result.add(Pair(h.id, b.slice(start, end.toInt())))
      i = end.toInt()
    }
    return result
  }

  fun find(b: Bytes, id: Long): Bytes? = children(b).firstOrNull { it.first == id }?.second

  fun uint(b: Bytes): Long {
    var value = 0L
    for (i in 0 until b.length) value = (value shl 8) or b[i].toLong()
    return value
  }

  fun float(b: Bytes): Double = when (b.length) {
    4 -> Float.fromBits(uint(b).toInt()).toDouble()
    8 -> Double.fromBits(uint(b))
    else -> 0.0
  }

  fun string(b: Bytes): String {
    var end = b.length
    while (end > 0 && b[end - 1] == 0) end -= 1
    return String(b.data, b.offset, end, Charsets.UTF_8)
  }

  /** Dolby Vision profiles 5, 20 and 10.0 have no SDR or HDR10 base layer. */
  fun isDolbyVisionNoBaseLayer(record: Bytes): Boolean {
    if (record.length < 4) return false
    val profile = (record[2] shr 1) and 0x7F
    val compat = (record[3] shr 4) and 0x0F
    return profile == 5 || profile == 20 || (profile == 10 && compat == 0)
  }
}

private fun ticksToMs(ticks: Long, scaleNs: Long): Long =
  if (scaleNs % 1_000_000L == 0L) ticks * (scaleNs / 1_000_000L) else (ticks.toDouble() * scaleNs / 1_000_000.0).toLong()

private object ContainerParser {
  private const val HEAD_READ = 256L * 1024
  private const val MAX_FRAME = 64L * 1024 * 1024

  fun parse(fetcher: RangeFetcher): KeyframeIndex {
    val head = fetcher.read(0, HEAD_READ, null)
    if (head.size < 12) throw IndexException("Short container head")
    val b = Bytes(head)
    if (b[0] == 0x1A && b[1] == 0x45 && b[2] == 0xDF && b[3] == 0xA3) return parseMatroska(b, fetcher)
    if (b.ascii(4, 4) == "ftyp") return parseMp4(b, fetcher)
    throw IndexException("Unsupported container")
  }

  private fun readElement(fetcher: RangeFetcher, pos: Long): Pair<Long, Bytes> {
    val first = fetcher.read(pos, 128L * 1024, null)
    val h = Ebml.header(Bytes(first), 0) ?: throw IndexException("Bad element")
    if (h.size == Ebml.UNKNOWN) throw IndexException("Unknown element size")
    val total = h.headerLength + h.size
    if (total > MAX_READ_BYTES) throw IndexException("Element too large")
    if (total <= first.size) return Pair(h.id, Bytes(first).slice(h.headerLength, total.toInt()))
    val rest = fetcher.read(pos + first.size, total - first.size, null)
    val body = first.copyOfRange(h.headerLength, first.size) + rest
    if (body.size < h.size) throw IndexException("Short element")
    return Pair(h.id, Bytes(body, 0, h.size.toInt()))
  }

  private fun parseMatroska(head: Bytes, fetcher: RangeFetcher): KeyframeIndex {
    val ebml = Ebml.header(head, 0) ?: throw IndexException("No EBML header")
    if (ebml.id != Ebml.EBML || ebml.size == Ebml.UNKNOWN) throw IndexException("No EBML header")
    val segPosLong = ebml.headerLength + ebml.size
    if (segPosLong >= head.length) throw IndexException("No segment")
    val segPos = segPosLong.toInt()
    val seg = Ebml.header(head, segPos) ?: throw IndexException("No segment")
    if (seg.id != Ebml.SEGMENT) throw IndexException("No segment")
    val ebmlEnd = segPos + seg.headerLength
    val dataStart = ebmlEnd.toLong()

    val seeks = ArrayList<Pair<Long, Long>>()
    var infoBody: Bytes? = null
    var tracksBody: Bytes? = null
    var cuesBody: Bytes? = null

    fun collectSeeks(body: Bytes) {
      for ((id, child) in Ebml.children(body)) {
        if (id != Ebml.SEEK) continue
        val seekId = Ebml.find(child, Ebml.SEEK_ID) ?: continue
        val seekPos = Ebml.find(child, Ebml.SEEK_POSITION) ?: continue
        seeks.add(Pair(Ebml.uint(seekId), dataStart + Ebml.uint(seekPos)))
      }
    }

    var cursor = ebmlEnd.toLong()
    while (cursor < head.length) {
      val h = Ebml.header(head, cursor.toInt()) ?: break
      if (h.id == Ebml.CLUSTER || h.size == Ebml.UNKNOWN) break
      val end = cursor + h.headerLength + h.size
      val body: Bytes = if (end <= head.length) {
        head.slice((cursor + h.headerLength).toInt(), end.toInt())
      } else if (h.id == Ebml.INFO || h.id == Ebml.TRACKS || h.id == Ebml.SEEK_HEAD || h.id == Ebml.CUES) {
        readElement(fetcher, cursor).second
      } else {
        break
      }
      when (h.id) {
        Ebml.SEEK_HEAD -> collectSeeks(body)
        Ebml.INFO -> infoBody = body
        Ebml.TRACKS -> tracksBody = body
        Ebml.CUES -> cuesBody = body
      }
      cursor = end
    }

    for (pos in seeks.filter { it.first == Ebml.SEEK_HEAD }.map { it.second }) {
      val element = runCatching { readElement(fetcher, pos) }.getOrNull() ?: continue
      if (element.first == Ebml.SEEK_HEAD) collectSeeks(element.second)
    }
    if (infoBody == null) seeks.firstOrNull { it.first == Ebml.INFO }?.let { infoBody = readElement(fetcher, it.second).second }
    if (tracksBody == null) seeks.firstOrNull { it.first == Ebml.TRACKS }?.let { tracksBody = readElement(fetcher, it.second).second }
    val info = infoBody ?: throw IndexException("No segment info")
    val tracks = tracksBody ?: throw IndexException("No tracks")

    val scaleNs = Ebml.find(info, Ebml.TIMESTAMP_SCALE)?.let { Ebml.uint(it) } ?: 1_000_000L
    val durationTicks = Ebml.find(info, Ebml.DURATION)?.let { Ebml.float(it) } ?: 0.0
    val durationMs = max(0.0, durationTicks * scaleNs / 1_000_000.0).toLong()

    var track: TrackInfo? = null
    for ((id, entry) in Ebml.children(tracks)) {
      if (id != Ebml.TRACK_ENTRY) continue
      if (Ebml.find(entry, Ebml.TRACK_TYPE)?.let { Ebml.uint(it) } != 1L) continue
      val number = Ebml.find(entry, Ebml.TRACK_NUMBER)?.let { Ebml.uint(it) } ?: continue
      val codecName = Ebml.find(entry, Ebml.CODEC_ID)?.let { Ebml.string(it) } ?: continue
      val codecPrivate = Ebml.find(entry, Ebml.CODEC_PRIVATE) ?: continue
      if (codecPrivate.length == 0) continue
      val video = Ebml.find(entry, Ebml.VIDEO) ?: continue
      val codec = when (codecName) {
        "V_MPEG4/ISO/AVC" -> VideoCodec.AVC
        "V_MPEGH/ISO/HEVC" -> VideoCodec.HEVC
        else -> continue
      }
      for ((mapId, map) in Ebml.children(entry)) {
        if (mapId != Ebml.BLOCK_ADDITION_MAPPING) continue
        val kind = Ebml.find(map, Ebml.BLOCK_ADD_ID_TYPE)?.let { Ebml.uint(it) }
        val record = Ebml.find(map, Ebml.BLOCK_ADD_ID_EXTRA_DATA)
        if ((kind == 0x64766343L || kind == 0x64767643L) && record != null && Ebml.isDolbyVisionNoBaseLayer(record)) {
          throw IndexException("Dolby Vision without a base layer")
        }
      }
      var headerStrip = ByteArray(0)
      Ebml.find(entry, Ebml.CONTENT_ENCODINGS)?.let { encodings ->
        for ((encId, encoding) in Ebml.children(encodings)) {
          if (encId != Ebml.CONTENT_ENCODING) continue
          val compression = Ebml.find(encoding, Ebml.CONTENT_COMPRESSION) ?: continue
          if (Ebml.find(compression, Ebml.CONTENT_COMP_ALGO)?.let { Ebml.uint(it) } == 3L) {
            Ebml.find(compression, Ebml.CONTENT_COMP_SETTINGS)?.let { headerStrip = it.copy() }
          }
        }
      }
      val pw = (Ebml.find(video, Ebml.PIXEL_WIDTH)?.let { Ebml.uint(it) } ?: 0L).toInt()
      val ph = (Ebml.find(video, Ebml.PIXEL_HEIGHT)?.let { Ebml.uint(it) } ?: 0L).toInt()
      if (pw <= 0 || ph <= 0) continue
      val dw = (Ebml.find(video, Ebml.DISPLAY_WIDTH)?.let { Ebml.uint(it) } ?: pw.toLong()).toInt()
      val dh = (Ebml.find(video, Ebml.DISPLAY_HEIGHT)?.let { Ebml.uint(it) } ?: ph.toLong()).toInt()
      val colour = Ebml.find(video, Ebml.COLOUR)
      val matrix = colour?.let { Ebml.find(it, Ebml.MATRIX_COEFFICIENTS) }?.let { Ebml.uint(it).toInt() } ?: 2
      val range = colour?.let { Ebml.find(it, Ebml.RANGE) }?.let { Ebml.uint(it).toInt() } ?: 0
      track = TrackInfo(number, codec, codecPrivate.copy(), headerStrip, pw, ph, max(1, dw), max(1, dh), matrix, range)
      break
    }
    val video = track ?: throw IndexException("No H.264 or HEVC video track")

    if (cuesBody == null) {
      val cuesPos = seeks.firstOrNull { it.first == Ebml.CUES }?.second ?: throw IndexException("No cues")
      cuesBody = readElement(fetcher, cuesPos).second
    }
    val cues = cuesBody ?: throw IndexException("No cues")

    val raw = ArrayList<KeyframeEntry>()
    for ((cueId, point) in Ebml.children(cues)) {
      if (cueId != Ebml.CUE_POINT) continue
      val ticks = Ebml.find(point, Ebml.CUE_TIME)?.let { Ebml.uint(it) } ?: 0L
      val timeMs = ticksToMs(ticks, scaleNs)
      for ((posId, pos) in Ebml.children(point)) {
        if (posId != Ebml.CUE_TRACK_POSITIONS) continue
        val cueTrack = Ebml.find(pos, Ebml.CUE_TRACK)?.let { Ebml.uint(it) } ?: continue
        if (cueTrack != video.number) continue
        val clusterRel = Ebml.find(pos, Ebml.CUE_CLUSTER_POSITION)?.let { Ebml.uint(it) } ?: continue
        val relative = Ebml.find(pos, Ebml.CUE_RELATIVE_POSITION)?.let { Ebml.uint(it) }
        raw.add(KeyframeEntry(timeMs, dataStart + clusterRel, relative, null))
      }
    }
    val entries = dedupe(raw)
    if (entries.isEmpty()) throw IndexException("Empty cues")
    return KeyframeIndex(video, durationMs, scaleNs, entries)
  }

  private fun dedupe(raw: MutableList<KeyframeEntry>): List<KeyframeEntry> {
    raw.sortBy { it.timeMs }
    val out = ArrayList<KeyframeEntry>(raw.size)
    for (item in raw) if (out.isEmpty() || out.last().timeMs != item.timeMs) out.add(item)
    return out
  }

  // MP4 / MOV

  private fun u16(b: Bytes, i: Int): Long? = if (i < 0 || i + 2 > b.length) null else ((b[i] shl 8) or b[i + 1]).toLong()

  private fun u32(b: Bytes, i: Int): Long? =
    if (i < 0 || i + 4 > b.length) null else (b[i].toLong() shl 24) or (b[i + 1].toLong() shl 16) or (b[i + 2].toLong() shl 8) or b[i + 3].toLong()

  private fun u64(b: Bytes, i: Int): Long? {
    val hi = u32(b, i) ?: return null
    val lo = u32(b, i + 4) ?: return null
    return (hi shl 32) or lo
  }

  private fun boxes(b: Bytes): List<Pair<String, Bytes>> {
    val out = ArrayList<Pair<String, Bytes>>()
    var i = 0
    val count = b.length
    while (i + 8 <= count) {
      val rawSize = u32(b, i) ?: break
      val kind = b.ascii(i + 4, 4)
      val head: Int
      val size: Long
      when (rawSize) {
        1L -> {
          size = u64(b, i + 8) ?: break
          head = 16
        }
        0L -> {
          size = (count - i).toLong()
          head = 8
        }
        else -> {
          size = rawSize
          head = 8
        }
      }
      if (size < head || size > count - i) break
      out.add(Pair(kind, b.slice(i + head, i + size.toInt())))
      i += size.toInt()
    }
    return out
  }

  private fun child(b: Bytes, kind: String): Bytes? = boxes(b).firstOrNull { it.first == kind }?.second

  private fun parseMp4(head: Bytes, fetcher: RangeFetcher): KeyframeIndex {
    var pos = 0L
    var moov: Bytes? = null
    while (moov == null) {
      val header: Bytes = if (pos + 16 <= head.length) head.slice(pos.toInt(), pos.toInt() + 16) else Bytes(fetcher.read(pos, 16, null))
      if (header.length < 8) throw IndexException("No moov box")
      val rawSize = u32(header, 0) ?: throw IndexException("Bad box")
      val kind = header.ascii(4, 4)
      val headLen: Int
      val size: Long
      when (rawSize) {
        1L -> {
          size = u64(header, 8) ?: throw IndexException("Bad box")
          headLen = 16
        }
        0L -> throw IndexException("Box to end of file")
        else -> {
          size = rawSize
          headLen = 8
        }
      }
      if (kind == "moov") {
        if (size > MAX_READ_BYTES) throw IndexException("moov too large")
        val raw: Bytes = if (pos + size <= head.length) head.slice(pos.toInt(), (pos + size).toInt()) else Bytes(fetcher.read(pos, size, null))
        if (raw.length < headLen) throw IndexException("Short moov")
        moov = raw.slice(headLen, raw.length)
        break
      }
      if (kind == "moof") throw IndexException("Fragmented MP4")
      pos += max(8L, size)
      fetcher.fileSize?.let { if (pos >= it) throw IndexException("No moov box") }
    }
    val movie = moov ?: throw IndexException("No moov box")
    if (child(movie, "mvex") != null) throw IndexException("Fragmented MP4")
    for ((kind, trak) in boxes(movie)) {
      if (kind != "trak") continue
      val mdia = child(trak, "mdia") ?: continue
      val hdlr = child(mdia, "hdlr") ?: continue
      if (hdlr.length < 12 || hdlr.ascii(8, 4) != "vide") continue
      return parseMp4VideoTrack(mdia)
    }
    throw IndexException("No video track")
  }

  private fun parseMp4VideoTrack(mdia: Bytes): KeyframeIndex {
    val mdhd = child(mdia, "mdhd") ?: throw IndexException("No mdhd")
    val minf = child(mdia, "minf") ?: throw IndexException("No minf")
    val stbl = child(minf, "stbl") ?: throw IndexException("No stbl")
    val stsd = child(stbl, "stsd") ?: throw IndexException("No stsd")
    if (mdhd.length == 0 || stsd.length <= 8) throw IndexException("Bad sample description")
    val (entryKind, entry) = boxes(stsd.slice(8, stsd.length)).firstOrNull() ?: throw IndexException("No sample entry")
    val version = mdhd[0]
    val timescale = (if (version == 1) u32(mdhd, 20) else u32(mdhd, 12)) ?: throw IndexException("No timescale")
    val duration = if (version == 1) u64(mdhd, 24) else u32(mdhd, 16)
    if (timescale <= 0) throw IndexException("No timescale")

    val codec = when (entryKind) {
      "avc1", "avc3" -> VideoCodec.AVC
      "hvc1", "hev1", "dvh1", "dvhe" -> VideoCodec.HEVC
      else -> throw IndexException("Unsupported codec $entryKind")
    }
    val pw = (u16(entry, 24) ?: 0L).toInt()
    val ph = (u16(entry, 26) ?: 0L).toInt()
    if (pw <= 0 || ph <= 0) throw IndexException("No picture size")
    var dw = pw
    var config = ByteArray(0)
    var matrix = 2
    var range = 0
    if (entry.length > 78) {
      for ((kind, box) in boxes(entry.slice(78, entry.length))) {
        when (kind) {
          "avcC", "hvcC" -> config = box.copy()
          "colr" -> if (box.length >= 11 && box.ascii(0, 4) == "nclx") {
            matrix = (u16(box, 8) ?: 2L).toInt()
            range = if ((box[10] and 0x80) != 0) 2 else 1
          }
          "pasp" -> {
            val h = (u32(box, 0) ?: 1L).toInt()
            val v = (u32(box, 4) ?: 1L).toInt()
            if (h > 0 && v > 0) dw = max(1, (pw.toLong() * h / v).toInt())
          }
          "dvcC", "dvvC" -> if (Ebml.isDolbyVisionNoBaseLayer(box)) throw IndexException("Dolby Vision without a base layer")
        }
      }
    }
    if (config.isEmpty()) throw IndexException("No codec configuration")
    val track = TrackInfo(1, codec, config, ByteArray(0), pw, ph, dw, ph, matrix, range)

    val stsz = child(stbl, "stsz") ?: throw IndexException("No stsz")
    val fixed = u32(stsz, 4) ?: throw IndexException("Bad stsz")
    val sampleCount = (u32(stsz, 8) ?: throw IndexException("Bad stsz")).toInt()
    val stsc = child(stbl, "stsc") ?: throw IndexException("No stsc")
    val stscCount = (u32(stsc, 4) ?: throw IndexException("Bad stsc")).toInt()
    val stts = child(stbl, "stts") ?: throw IndexException("No stts")

    val chunkOffsets: LongArray
    val stco = child(stbl, "stco")
    val co64 = child(stbl, "co64")
    if (stco != null) {
      val n = (u32(stco, 4) ?: throw IndexException("Bad stco")).toInt()
      chunkOffsets = LongArray(n) { u32(stco, 8 + 4 * it) ?: throw IndexException("Bad stco") }
    } else if (co64 != null) {
      val n = (u32(co64, 4) ?: throw IndexException("Bad co64")).toInt()
      chunkOffsets = LongArray(n) { u64(co64, 8 + 8 * it) ?: throw IndexException("Bad co64") }
    } else {
      throw IndexException("No chunk offsets")
    }

    val runFirst = LongArray(stscCount)
    val runSamples = LongArray(stscCount)
    for (i in 0 until stscCount) {
      runFirst[i] = u32(stsc, 8 + 12 * i) ?: throw IndexException("Bad stsc")
      runSamples[i] = u32(stsc, 12 + 12 * i) ?: throw IndexException("Bad stsc")
    }
    if (stscCount == 0) throw IndexException("Empty stsc")

    val ctts = child(stbl, "ctts")
    val syncList: LongArray? = child(stbl, "stss")?.let { stss ->
      val n = (u32(stss, 4) ?: return@let null).toInt()
      val list = ArrayList<Long>(n)
      for (i in 0 until n) u32(stss, 8 + 4 * i)?.let { if (it > 0) list.add(it - 1) }
      list.toLongArray()
    }

    val entries = ArrayList<KeyframeEntry>()
    var sample = 0
    var run = 0
    var dts = 0L
    var sttsIndex = 0
    var sttsLeft = 0L
    var sttsDelta = 0L
    var cttsIndex = 0
    var cttsLeft = 0L
    var cttsOffset = 0L
    var nextSync = 0
    for (chunk in chunkOffsets.indices) {
      while (run + 1 < stscCount && runFirst[run + 1] <= chunk + 1) run += 1
      var at = chunkOffsets[chunk]
      for (k in 0 until runSamples[run]) {
        if (sample >= sampleCount) break
        while (sttsLeft == 0L) {
          sttsLeft = u32(stts, 8 + 8 * sttsIndex) ?: throw IndexException("Bad stts")
          sttsDelta = u32(stts, 12 + 8 * sttsIndex) ?: throw IndexException("Bad stts")
          sttsIndex += 1
        }
        if (ctts != null) {
          while (cttsLeft == 0L) {
            cttsLeft = u32(ctts, 8 + 8 * cttsIndex) ?: throw IndexException("Bad ctts")
            cttsOffset = (u32(ctts, 12 + 8 * cttsIndex) ?: throw IndexException("Bad ctts")).toInt().toLong()
            cttsIndex += 1
          }
          cttsLeft -= 1
        }
        val sampleSize = if (fixed != 0L) fixed else (u32(stsz, 12 + 4 * sample) ?: throw IndexException("Bad stsz"))
        val isSync = if (syncList != null) {
          if (nextSync < syncList.size && syncList[nextSync] == sample.toLong()) {
            nextSync += 1
            true
          } else {
            false
          }
        } else {
          true
        }
        if (isSync) {
          val pts = max(0L, dts + cttsOffset)
          entries.add(KeyframeEntry(pts * 1000 / timescale, at, null, sampleSize))
        }
        at += sampleSize
        dts += sttsDelta
        sttsLeft -= 1
        sample += 1
      }
    }
    val deduped = dedupe(entries)
    if (deduped.isEmpty()) throw IndexException("No sync samples")
    val durationMs = (duration ?: dts) * 1000 / timescale
    return KeyframeIndex(track, durationMs, 1_000_000L, deduped)
  }

  /** Reads one keyframe's coded bytes, with the track's stripped header put back. */
  fun extractFrame(index: KeyframeIndex, entry: KeyframeEntry, guess: Long, fetcher: RangeFetcher, token: CancelToken): ByteArray {
    entry.size?.let { size ->
      if (size > MAX_FRAME) throw IndexException("Keyframe too large")
      return fetcher.read(entry.offset, size, token)
    }
    val relative = entry.relative
    if (relative != null) {
      val near = relative < 256 * 1024
      val buf = fetcher.read(entry.offset, if (near) 12 + relative + guess else 12, token)
      val cluster = Ebml.header(Bytes(buf), 0) ?: throw IndexException("No cluster")
      if (cluster.id != Ebml.CLUSTER) throw IndexException("No cluster")
      if (near) return extractBlock(index, entry.offset, buf, cluster.headerLength + relative.toInt(), fetcher, token)
      val base = entry.offset + cluster.headerLength + relative
      return extractBlock(index, base, fetcher.read(base, guess, token), 0, fetcher, token)
    }
    // No CueRelativePosition: scan the start of the cluster.
    val buf = fetcher.read(entry.offset, 512L * 1024, token)
    val b = Bytes(buf)
    val cluster = Ebml.header(b, 0) ?: throw IndexException("No cluster")
    if (cluster.id != Ebml.CLUSTER) throw IndexException("No cluster")
    var i = cluster.headerLength
    var clusterTs = 0L
    while (i < buf.size) {
      val h = Ebml.header(b, i) ?: break
      if (h.size == Ebml.UNKNOWN) break
      val start = i + h.headerLength
      val end = start.toLong() + h.size
      if (h.id == Ebml.CLUSTER_TIMESTAMP && end <= buf.size) {
        clusterTs = Ebml.uint(b.slice(start, end.toInt()))
      } else if (h.id == Ebml.SIMPLE_BLOCK || h.id == Ebml.BLOCK_GROUP) {
        val first = if (h.id == Ebml.SIMPLE_BLOCK) start else start + (Ebml.header(b, start)?.headerLength ?: 0)
        val parsed = Ebml.vint(b, first, false)
        if (parsed != null && parsed.first == index.track.number && parsed.second + 2 <= buf.size) {
          val j = parsed.second
          val relTs = ((b[j] shl 8) or b[j + 1]).toShort().toLong()
          val ticks = max(0L, clusterTs + relTs)
          if (ticksToMs(ticks, index.scaleNs) + 1 >= entry.timeMs) {
            return extractBlock(index, entry.offset, buf, i, fetcher, token)
          }
        }
      }
      if (end > Int.MAX_VALUE) break
      i = end.toInt()
    }
    throw IndexException("Keyframe not found in cluster")
  }

  private fun extractBlock(index: KeyframeIndex, base: Long, initial: ByteArray, at: Int, fetcher: RangeFetcher, token: CancelToken): ByteArray {
    var buf = initial
    val h = Ebml.header(Bytes(buf), at) ?: throw IndexException("No block header")
    if (h.size == Ebml.UNKNOWN) throw IndexException("Unknown block size")
    val end = at.toLong() + h.headerLength + h.size
    if (end > MAX_FRAME) throw IndexException("Block too large")
    if (end > buf.size) {
      // The first read was short: read the rest of the block.
      val more = fetcher.read(base + buf.size, end - buf.size, token)
      buf += more
      if (buf.size < end) throw IndexException("Short block")
    }
    val body = Bytes(buf).slice(at + h.headerLength, end.toInt())
    val block = when (h.id) {
      Ebml.SIMPLE_BLOCK -> body
      Ebml.BLOCK_GROUP -> Ebml.find(body, Ebml.BLOCK) ?: throw IndexException("No block in group")
      else -> throw IndexException("Not a block")
    }
    val (trackNumber, afterTrack) = Ebml.vint(block, 0, false) ?: throw IndexException("Bad block")
    if (trackNumber != index.track.number || afterTrack + 3 > block.length) throw IndexException("Bad block")
    val flags = block[afterTrack + 2]
    if ((flags and 0x06) != 0) throw IndexException("Laced block")
    return index.track.headerStrip + block.slice(afterTrack + 3, block.length).copy()
  }
}

// MARK: - MediaCodec keyframe decoder

private class InputTooLarge : IOException("Keyframe larger than the decoder input buffer")

/**
 * Decodes one keyframe at a time with MediaCodec and scales it down while it
 * converts YUV to RGB, so no full-size bitmap is made. All calls run on the
 * session's decode thread.
 */
private class KeyframeDecoder(private val track: TrackInfo, maxWidth: Int) {
  val mime: String = if (track.codec == VideoCodec.AVC) MediaFormat.MIMETYPE_VIDEO_AVC else MediaFormat.MIMETYPE_VIDEO_HEVC
  private val hevc = track.codec == VideoCodec.HEVC
  private val nalLength: Int
  private val csd0: ByteArray
  private val csd1: ByteArray?
  private val profile: Int?
  private val dstWidth: Int
  private val dstHeight: Int
  private var codec: MediaCodec? = null
  private var outputFormat: MediaFormat? = null
  private var maxInput = 6 * 1024 * 1024
  private val colors: YuvToRgb

  init {
    val config = Bytes(track.codecPrivate)
    if (hevc) {
      // hvcC: 22 header bytes, then arrays of VPS, SPS, PPS and SEI NAL units.
      if (config.length < 23) throw IndexException("Short hvcC")
      nalLength = (config[21] and 3) + 1
      val arrays = config[22]
      var pos = 23
      val units = ArrayList<ByteArray>()
      for (a in 0 until arrays) {
        if (pos + 3 > config.length) throw IndexException("Short hvcC")
        val count = (config[pos + 1] shl 8) or config[pos + 2]
        pos += 3
        for (n in 0 until count) {
          if (pos + 2 > config.length) throw IndexException("Short hvcC")
          val len = (config[pos] shl 8) or config[pos + 1]
          pos += 2
          if (pos + len > config.length) throw IndexException("Short hvcC")
          units.add(config.slice(pos, pos + len).copy())
          pos += len
        }
      }
      if (units.isEmpty()) throw IndexException("No HEVC parameter sets")
      csd0 = annexB(units)
      csd1 = null
      profile = when (config[1] and 0x1F) {
        1 -> MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
        2 -> MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
        else -> null
      }
    } else {
      // avcC: SPS units, then PPS units.
      if (config.length < 7) throw IndexException("Short avcC")
      nalLength = (config[4] and 3) + 1
      var pos = 6
      val sps = ArrayList<ByteArray>()
      for (n in 0 until (config[5] and 0x1F)) {
        if (pos + 2 > config.length) throw IndexException("Short avcC")
        val len = (config[pos] shl 8) or config[pos + 1]
        pos += 2
        if (pos + len > config.length) throw IndexException("Short avcC")
        sps.add(config.slice(pos, pos + len).copy())
        pos += len
      }
      val pps = ArrayList<ByteArray>()
      if (pos < config.length) {
        val count = config[pos]
        pos += 1
        for (n in 0 until count) {
          if (pos + 2 > config.length) break
          val len = (config[pos] shl 8) or config[pos + 1]
          pos += 2
          if (pos + len > config.length) break
          pps.add(config.slice(pos, pos + len).copy())
          pos += len
        }
      }
      if (sps.isEmpty() || pps.isEmpty()) throw IndexException("No H.264 parameter sets")
      csd0 = annexB(sps)
      csd1 = annexB(pps)
      profile = when (config[1]) {
        66 -> MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
        77 -> MediaCodecInfo.CodecProfileLevel.AVCProfileMain
        88 -> MediaCodecInfo.CodecProfileLevel.AVCProfileExtended
        100 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
        110 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10
        122 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh422
        244 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh444
        else -> null
      }
    }
    val width = max(2, (min(maxWidth, track.displayWidth) / 2) * 2)
    val rawHeight = width.toDouble() * track.displayHeight / max(1, track.displayWidth)
    dstWidth = width
    dstHeight = max(2, ((rawHeight.roundToInt() + 1) / 2) * 2)
    colors = YuvToRgb(track.matrix, track.range == 2, track.pixelHeight)
  }

  /** Opens the codec once, so a device without a decoder for this track fails at open. */
  fun prepare(): Boolean = ensureCodec()

  fun release() {
    val open = codec ?: return
    codec = null
    outputFormat = null
    runCatching { open.stop() }
    runCatching { open.release() }
  }

  private fun ensureCodec(): Boolean {
    if (codec != null) return true
    val query = MediaFormat.createVideoFormat(mime, track.pixelWidth, track.pixelHeight)
    profile?.let { query.setInteger(MediaFormat.KEY_PROFILE, it) }
    val name = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(query) }.getOrNull() ?: return false
    val format = MediaFormat.createVideoFormat(mime, track.pixelWidth, track.pixelHeight)
    format.setByteBuffer("csd-0", ByteBuffer.wrap(csd0))
    csd1?.let { format.setByteBuffer("csd-1", ByteBuffer.wrap(it)) }
    format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
    format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInput)
    val made = try {
      MediaCodec.createByCodecName(name)
    } catch (error: Exception) {
      return false
    }
    try {
      if (Build.VERSION.SDK_INT >= 30) {
        val lowLatency = runCatching {
          made.codecInfo.getCapabilitiesForType(mime).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
        }.getOrDefault(false)
        if (lowLatency) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
      }
      made.configure(format, null, null, 0)
      made.start()
    } catch (error: Exception) {
      Log.w(TAG, "Decoder $name could not start: ${error.message}")
      runCatching { made.release() }
      return false
    }
    codec = made
    outputFormat = null
    return true
  }

  fun decode(sample: ByteArray): Bitmap? {
    val frame = toAnnexB(sample) ?: return null
    // Parameter sets go in front of every keyframe. Then a flush never loses them.
    val input = csd0 + (csd1 ?: ByteArray(0)) + frame
    for (attempt in 0 until 2) {
      if (!ensureCodec()) return null
      val open = codec ?: return null
      try {
        val bitmap = decodeOnce(open, input)
        open.flush()
        return bitmap
      } catch (error: InputTooLarge) {
        release()
        maxInput = input.size + input.size / 4
      } catch (error: Exception) {
        Log.w(TAG, "Keyframe decode failed: ${error.message}")
        release()
        return null
      }
    }
    return null
  }

  private fun dequeueInput(open: MediaCodec): Int? {
    val deadline = SystemClock.elapsedRealtime() + 2000
    while (SystemClock.elapsedRealtime() < deadline) {
      val index = open.dequeueInputBuffer(10_000)
      if (index >= 0) return index
    }
    return null
  }

  private fun decodeOnce(open: MediaCodec, input: ByteArray): Bitmap? {
    val inIndex = dequeueInput(open) ?: throw IOException("No decoder input buffer")
    val buffer = open.getInputBuffer(inIndex) ?: throw IOException("No decoder input buffer")
    buffer.clear()
    if (buffer.capacity() < input.size) {
      open.queueInputBuffer(inIndex, 0, 0, 0, 0)
      throw InputTooLarge()
    }
    buffer.put(input)
    open.queueInputBuffer(inIndex, 0, input.size, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME)
    // End of stream makes decoders that hold one frame back output it at once.
    dequeueInput(open)?.let { open.queueInputBuffer(it, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM) }
    val info = MediaCodec.BufferInfo()
    val deadline = SystemClock.elapsedRealtime() + 4000
    while (SystemClock.elapsedRealtime() < deadline) {
      val outIndex = open.dequeueOutputBuffer(info, 20_000)
      if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
        outputFormat = open.outputFormat
        continue
      }
      if (outIndex < 0) continue
      var bitmap: Bitmap? = null
      try {
        if (info.size > 0) bitmap = convert(open, outIndex, info)
      } finally {
        open.releaseOutputBuffer(outIndex, false)
      }
      if (bitmap != null) return bitmap
      if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return null
    }
    return null
  }

  private fun convert(open: MediaCodec, outIndex: Int, info: MediaCodec.BufferInfo): Bitmap? {
    val image = runCatching { open.getOutputImage(outIndex) }.getOrNull()
    if (image != null) {
      try {
        return fromImage(image)
      } finally {
        image.close()
      }
    }
    val buffer = open.getOutputBuffer(outIndex) ?: return null
    return fromBuffer(buffer, info, outputFormat ?: open.outputFormat)
  }

  private fun sourceX(dx: Int, left: Int, width: Int) = left + ((2L * dx + 1) * width / (2L * dstWidth)).toInt()

  private fun sourceY(dy: Int, top: Int, height: Int) = top + ((2L * dy + 1) * height / (2L * dstHeight)).toInt()

  private fun fromImage(image: Image): Bitmap? {
    val planes = image.planes
    if (planes.size < 3) return null
    val crop = image.cropRect
    val left = max(0, crop.left)
    val top = max(0, crop.top)
    val width = if (crop.width() > 0) crop.width() else image.width
    val height = if (crop.height() > 0) crop.height() else image.height
    // ImageFormat.YCBCR_P010: 16-bit little-endian samples; the high byte is second.
    val high = if (image.format == 0x36) 1 else 0
    val yPlane = planes[0]
    val uPlane = planes[1]
    val vPlane = planes[2]
    val yBuf = yPlane.buffer
    val uBuf = uPlane.buffer
    val vBuf = vPlane.buffer
    val pixels = IntArray(dstWidth * dstHeight)
    for (dy in 0 until dstHeight) {
      val sy = sourceY(dy, top, height)
      val cy = sy / 2
      for (dx in 0 until dstWidth) {
        val sx = sourceX(dx, left, width)
        val cx = sx / 2
        val yIndex = sy * yPlane.rowStride + sx * yPlane.pixelStride + high
        val uIndex = cy * uPlane.rowStride + cx * uPlane.pixelStride + high
        val vIndex = cy * vPlane.rowStride + cx * vPlane.pixelStride + high
        if (yIndex >= yBuf.limit() || uIndex >= uBuf.limit() || vIndex >= vBuf.limit()) return null
        pixels[dy * dstWidth + dx] = colors.argb(
          yBuf.get(yIndex).toInt() and 0xFF, uBuf.get(uIndex).toInt() and 0xFF, vBuf.get(vIndex).toInt() and 0xFF,
        )
      }
    }
    return Bitmap.createBitmap(pixels, dstWidth, dstHeight, Bitmap.Config.ARGB_8888)
  }

  /** Output without an Image: I420, NV12 or P010 in one buffer. */
  private fun fromBuffer(buffer: ByteBuffer, info: MediaCodec.BufferInfo, format: MediaFormat): Bitmap? {
    fun int(key: String, fallback: Int) = if (format.containsKey(key)) format.getInteger(key) else fallback
    val color = int(MediaFormat.KEY_COLOR_FORMAT, 0)
    val width = int(MediaFormat.KEY_WIDTH, track.pixelWidth)
    val height = int(MediaFormat.KEY_HEIGHT, track.pixelHeight)
    val deep = color == 54
    val bytesPerSample = if (deep) 2 else 1
    var stride = int(MediaFormat.KEY_STRIDE, width * bytesPerSample)
    if (deep && stride < width * 2) stride *= 2
    val sliceHeight = int(MediaFormat.KEY_SLICE_HEIGHT, height).let { if (it > 0) it else height }
    val left = int("crop-left", 0)
    val top = int("crop-top", 0)
    val cropWidth = int("crop-right", width - 1) - left + 1
    val cropHeight = int("crop-bottom", height - 1) - top + 1
    val high = if (deep) 1 else 0
    val base = info.offset
    val planar = color == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
    val semiPlanar = color == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar || deep
    if (!planar && !semiPlanar) return null
    val chromaBase = base + stride * sliceHeight
    val chromaStride = stride / 2
    val vBase = chromaBase + chromaStride * (sliceHeight / 2)
    val limit = buffer.limit()
    val pixels = IntArray(dstWidth * dstHeight)
    for (dy in 0 until dstHeight) {
      val sy = sourceY(dy, top, cropHeight)
      val cy = sy / 2
      for (dx in 0 until dstWidth) {
        val sx = sourceX(dx, left, cropWidth)
        val cx = sx / 2
        val yIndex = base + sy * stride + sx * bytesPerSample + high
        val uIndex: Int
        val vIndex: Int
        if (planar) {
          uIndex = chromaBase + cy * chromaStride + cx
          vIndex = vBase + cy * chromaStride + cx
        } else {
          uIndex = chromaBase + cy * stride + cx * 2 * bytesPerSample + high
          vIndex = uIndex + bytesPerSample
        }
        if (yIndex >= limit || uIndex >= limit || vIndex >= limit) return null
        pixels[dy * dstWidth + dx] = colors.argb(
          buffer.get(yIndex).toInt() and 0xFF, buffer.get(uIndex).toInt() and 0xFF, buffer.get(vIndex).toInt() and 0xFF,
        )
      }
    }
    return Bitmap.createBitmap(pixels, dstWidth, dstHeight, Bitmap.Config.ARGB_8888)
  }

  /** Length-prefixed NAL units to Annex B. HEVC NAL types 62 and 63 (Dolby Vision RPU and enhancement layer) are left out. */
  private fun toAnnexB(sample: ByteArray): ByteArray? {
    val out = ByteArrayOutputStream(sample.size + 64)
    var p = 0
    while (p + nalLength <= sample.size) {
      var len = 0L
      for (k in 0 until nalLength) len = (len shl 8) or (sample[p + k].toLong() and 0xFF)
      p += nalLength
      if (len <= 0 || p + len > sample.size) return if (looksAnnexB(sample)) sample else null
      val first = sample[p].toInt() and 0xFF
      val skip = hevc && ((first shr 1) and 0x3F).let { it == 62 || it == 63 }
      if (!skip) {
        out.write(START_CODE)
        out.write(sample, p, len.toInt())
      }
      p += len.toInt()
    }
    return if (out.size() > 0) out.toByteArray() else null
  }

  private fun looksAnnexB(sample: ByteArray): Boolean =
    sample.size > 4 && sample[0].toInt() == 0 && sample[1].toInt() == 0 &&
      (sample[2].toInt() == 1 || (sample[2].toInt() == 0 && sample[3].toInt() == 1))

  companion object {
    private val START_CODE = byteArrayOf(0, 0, 0, 1)

    fun annexB(units: List<ByteArray>): ByteArray {
      val out = ByteArrayOutputStream()
      for (unit in units) {
        out.write(START_CODE)
        out.write(unit)
      }
      return out.toByteArray()
    }
  }
}

/** YUV to RGB with fixed-point coefficients for BT.601, BT.709 or BT.2020, limited or full range. */
private class YuvToRgb(matrix: Int, fullRange: Boolean, height: Int) {
  private val yScale: Int
  private val yOffset: Int
  private val rv: Int
  private val gu: Int
  private val gv: Int
  private val bu: Int

  init {
    // Code 2 is "unspecified": BT.601 for SD, BT.709 for HD.
    val kind = when (matrix) {
      1 -> 709
      5, 6 -> 601
      9, 10 -> 2020
      else -> if (height >= 720) 709 else 601
    }
    val coefficients = if (fullRange) {
      when (kind) {
        601 -> doubleArrayOf(1.402, 0.344, 0.714, 1.772)
        2020 -> doubleArrayOf(1.4746, 0.1646, 0.5714, 1.8814)
        else -> doubleArrayOf(1.5748, 0.1873, 0.4681, 1.8556)
      }
    } else {
      when (kind) {
        601 -> doubleArrayOf(1.596, 0.392, 0.813, 2.017)
        2020 -> doubleArrayOf(1.678, 0.187, 0.650, 2.141)
        else -> doubleArrayOf(1.793, 0.213, 0.533, 2.112)
      }
    }
    yScale = if (fullRange) 1024 else 1192
    yOffset = if (fullRange) 0 else 16
    rv = (coefficients[0] * 1024).roundToInt()
    gu = (coefficients[1] * 1024).roundToInt()
    gv = (coefficients[2] * 1024).roundToInt()
    bu = (coefficients[3] * 1024).roundToInt()
  }

  fun argb(y: Int, u: Int, v: Int): Int {
    val luma = (y - yOffset) * yScale
    val cb = u - 128
    val cr = v - 128
    val r = clamp((luma + rv * cr) shr 10)
    val g = clamp((luma - gu * cb - gv * cr) shr 10)
    val b = clamp((luma + bu * cb) shr 10)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
  }

  private fun clamp(value: Int) = if (value < 0) 0 else if (value > 255) 255 else value
}
