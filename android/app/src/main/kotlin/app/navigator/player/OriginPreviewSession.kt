package app.navigator.player

import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.compose.ui.graphics.asImageBitmap
import app.navigator.core.player.PreviewPlanning
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Bucket math for [MediaMetadataOriginSession]. Quantizes timestamps using
 * [PreviewPlanning.scrubStep] so back-and-forth scrubbing hits the cache and
 * never requests the very last frame.
 */
internal object OriginBucket {
  data class Span(val start: Double, val end: Double, val decodeTime: Double)

  fun span(seconds: Double, duration: Double): Span {
    val step = PreviewPlanning.scrubStep(duration).toDouble()
    val clamped = max(0.0, seconds)
    val start = floor(clamped / step) * step
    val end = max(start + step, clamped + 0.001)
    val decodeTime = if (duration.isFinite() && duration > 0.0) min(max(0.0, duration - 0.1), start) else start
    return Span(start = start, end = end, decodeTime = decodeTime)
  }
}

/**
 * Thread-safe bounded LRU cache of [OriginStill]s for one playback session,
 * capped by both entry count ([maxEntries]) and decoded pixel bytes ([maxBytes]).
 * Pure Kotlin so JVM tests exercise hit, nearest and eviction behavior directly.
 */
internal class OriginStillCache(
  private val maxEntries: Int = ScrubPreviewLoader.CACHE_LIMIT,
  private val maxBytes: Int = MAX_BYTES,
) {
  private val lock = Any()
  private val entries = LinkedHashMap<Double, OriginStill>(maxEntries, 0.75f, true)
  private var totalBytes: Int = 0

  val count: Int get() = synchronized(lock) { entries.size }
  val bytes: Int get() = synchronized(lock) { totalBytes }

  fun get(at: Double): OriginStill? = synchronized(lock) {
    val hit = entries.values.firstOrNull { it.contains(at) } ?: return null
    // touch for lru ordering.
    entries[hit.start]
  }

  fun nearest(to: Double, within: Double): OriginStill? = synchronized(lock) {
    var best: OriginStill? = null
    var bestDistance = Double.POSITIVE_INFINITY
    for (still in entries.values) {
      val dist = ScrubPreviewLoader.distance(still, to)
      if (dist <= within && dist < bestDistance) {
        bestDistance = dist
        best = still
      }
    }
    best
  }

  fun insert(still: OriginStill) = synchronized(lock) {
    entries.remove(still.start)?.let { old -> totalBytes -= old.image.byteCount }
    entries[still.start] = still
    totalBytes += still.image.byteCount
    while (entries.size > maxEntries || (entries.size > 1 && totalBytes > maxBytes)) {
      val eldestKey = entries.keys.iterator().next()
      entries.remove(eldestKey)?.let { removed -> totalBytes -= removed.image.byteCount }
    }
  }

  fun clear() = synchronized(lock) {
    entries.clear()
    totalBytes = 0
  }

  companion object {
    /** 24 MB pixel cap: holds 64 tiles at 320x180 or ~26 native frames at 640x360. */
    const val MAX_BYTES: Int = 24 * 1024 * 1024
  }
}

/**
 * Media servers often answer a stream request with a redirect to the file's
 * host. Following it once without OkHttp's automatic redirect keeps the
 * server's `Authorization` header off another host, as `OriginRedirect` in
 * `OriginPreviewSession.swift` does.
 */
internal object OriginRedirect {
  data class Target(
    val url: String,
    val headers: Map<String, String>,
    /** Total file length in bytes when the probe confirmed HTTP range support, else null. */
    val contentLength: Long? = null,
  )

  fun resolve(url: String, headers: Map<String, String>, http: OkHttpClient): Target {
    val client = http.newBuilder()
      .followRedirects(false)
      .followSslRedirects(false)
      .callTimeout(20, TimeUnit.SECONDS)
      .build()
    var currentUrl = url
    var currentHeaders = headers
    // follow at most two redirects while stripping auth if the host changes.
    repeat(3) {
      val request = Request.Builder()
        .url(currentUrl)
        .apply { currentHeaders.forEach { (k, v) -> header(k, v) } }
        .header("Range", "bytes=0-0")
        .build()
      try {
        client.newCall(request).execute().use { response ->
          if (response.code in 300..399) {
            val location = response.header("Location")
            val resolved = location?.let { request.url.resolve(it)?.toString() }
            if (resolved != null) {
              currentHeaders = if (sameOrigin(resolved, currentUrl)) currentHeaders else emptyMap()
              currentUrl = resolved
              return@repeat
            }
            return Target(currentUrl, currentHeaders)
          }
          val length = if (response.code == 206) parseTotalLength(response.header("Content-Range")) else null
          return Target(currentUrl, currentHeaders, contentLength = length)
        }
      } catch (_: Throwable) {
        return Target(currentUrl, currentHeaders)
      }
    }
    return Target(currentUrl, currentHeaders)
  }

  /** Parses total byte length from a `Content-Range: bytes 0-0/12345` header. */
  fun parseTotalLength(contentRange: String?): Long? {
    if (contentRange.isNullOrBlank()) return null
    val slash = contentRange.lastIndexOf('/')
    if (slash < 0 || slash + 1 >= contentRange.length) return null
    val total = contentRange.substring(slash + 1).trim()
    return total.toLongOrNull()?.takeIf { it > 0L }
  }

  fun sameOrigin(a: String, b: String): Boolean {
    val left = a.toHttpUrlOrNull() ?: return false
    val right = b.toHttpUrlOrNull() ?: return false
    return left.scheme.equals(right.scheme, ignoreCase = true) &&
      left.host.equals(right.host, ignoreCase = true) &&
      left.port == right.port
  }
}

/**
 * How many 256 KB chunks one range request fetches. Android's MKV reader
 * scans the first 16 MB of a file in order before its first frame; at one
 * chunk per request that was 63 requests and 20 to 30 s on a debrid link.
 * A read that continues the last one doubles the request, up to 4 MB, so
 * the scan takes about 8 requests. A jump elsewhere starts at one chunk,
 * since a seek to one keyframe needs only a few.
 */
internal object RangeReadAhead {
  const val MAX_CHUNKS: Int = 16

  fun chunks(nextSequential: Long, lastRun: Int, chunkIndex: Long): Int =
    if (chunkIndex == nextSequential && lastRun > 0) min(lastRun * 2, MAX_CHUNKS) else 1
}

/**
 * Random-access HTTP range [MediaDataSource] for [MediaMetadataRetriever].
 *
 * AOSP's `MediaMetadataRetriever.setDataSource(url, headers)` wraps HTTP
 * streams in `NuCachedSource2`, which makes `MatroskaExtractor` skip the
 * Cues index at the end of MKV files and return frame 0 for every seek.
 * Providing a range-backed [MediaDataSource] lets Stagefright read MKV Cues
 * and MP4 sample tables directly via small HTTP range requests.
 */
private class HttpRangeMediaDataSource(
  private val url: String,
  private val headers: Map<String, String>,
  private val totalSize: Long,
  private val http: OkHttpClient,
) : MediaDataSource() {
  private val lock = Any()
  private val chunks = LinkedHashMap<Long, ByteArray>(MAX_CACHED_CHUNKS, 0.75f, true)
  @Volatile private var closed = false

  // the chunk right after the last fetch, and that fetch's length in chunks,
  // so a reader moving forward through the file gets longer requests.
  private var nextChunk: Long = -1L
  private var lastRun: Int = 0

  // range requests and bytes since the last [takeStats], for the per-frame log.
  private val requests = AtomicLong(0L)
  private val fetched = AtomicLong(0L)

  /** Requests and bytes fetched since the last call, then resets both. */
  fun takeStats(): Pair<Long, Long> = requests.getAndSet(0L) to fetched.getAndSet(0L)

  override fun getSize(): Long = totalSize

  override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
    if (closed || position < 0L || position >= totalSize) return -1
    if (size <= 0) return 0
    val chunkIndex = position / CHUNK_SIZE
    val chunkStart = chunkIndex * CHUNK_SIZE
    val chunk = loadChunk(chunkIndex, chunkStart) ?: throw IOException("Range read failed at $position")
    val inChunk = (position - chunkStart).toInt()
    if (inChunk >= chunk.size) return -1
    val toCopy = min(size, chunk.size - inChunk)
    System.arraycopy(chunk, inChunk, buffer, offset, toCopy)
    return toCopy
  }

  private fun loadChunk(chunkIndex: Long, chunkStart: Long): ByteArray? {
    val count: Int
    synchronized(lock) {
      if (closed) return null
      chunks[chunkIndex]?.let { return it }
      count = RangeReadAhead.chunks(nextSequential = nextChunk, lastRun = lastRun, chunkIndex = chunkIndex)
    }
    val rangeEnd = min(totalSize - 1L, chunkStart + count * CHUNK_SIZE - 1L)
    val length = rangeEnd - chunkStart + 1L
    val request = Request.Builder()
      .url(url)
      .apply { headers.forEach { (k, v) -> header(k, v) } }
      .header("Range", "bytes=$chunkStart-$rangeEnd")
      .build()
    requests.incrementAndGet()
    val bytes = try {
      http.newCall(request).execute().use { response ->
        if (response.code != 206 && !(response.code == 200 && chunkStart == 0L)) return null
        // read only what was asked: a server that ignores the range sends the whole file.
        val source = response.body.source()
        source.request(length)
        source.readByteArray(min(length, source.buffer.size))
      }
    } catch (_: Throwable) {
      return null
    }
    if (bytes.isEmpty()) return null
    fetched.addAndGet(bytes.size.toLong())
    synchronized(lock) {
      if (closed) return null
      var offset = 0
      var index = chunkIndex
      while (offset < bytes.size) {
        val next = min(bytes.size, offset + CHUNK_SIZE.toInt())
        chunks[index] = bytes.copyOfRange(offset, next)
        offset = next
        index++
      }
      nextChunk = index
      lastRun = count
      while (chunks.size > MAX_CACHED_CHUNKS) {
        // keep chunk 0 (container headers / seek head) pinned.
        val eldest = chunks.keys.firstOrNull { it != 0L } ?: chunks.keys.first()
        chunks.remove(eldest)
      }
      return chunks[chunkIndex]
    }
  }

  override fun close() {
    closed = true
    synchronized(lock) {
      chunks.clear()
    }
  }

  private companion object {
    // 256 KB chunks: holds EBML headers, MKV Cues and single keyframes in one request each.
    const val CHUNK_SIZE: Long = 256L * 1024L

    // 48 cached chunks cap range-buffer memory at 12 MB, room for the longest
    // read-ahead run (4 MB) plus the index and recent keyframes.
    const val MAX_CACHED_CHUNKS: Int = 48
  }
}

/**
 * Seek-bar stills backed by one Android [MediaMetadataRetriever] on a
 * single-lane IO dispatcher, matching `OriginPreviewSession.swift`.
 *
 * Works for direct-play HTTP(S) streams (with redirect header stripping) and
 * downloaded local `file://` media. Opened after the first frame, warmed with
 * one keyframe at the playhead, and released on close.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaMetadataOriginSession private constructor(
  private val retriever: MediaMetadataRetriever,
  private val dataSource: HttpRangeMediaDataSource?,
  private val dispatcher: CoroutineDispatcher,
  private val duration: Double,
  private val maxWidthPx: Int,
  playhead: Double,
) : OriginPreviewSource {
  private val cache = OriginStillCache(ScrubPreviewLoader.CACHE_LIMIT, OriginStillCache.MAX_BYTES)
  private val closed = AtomicBoolean(false)
  private val activeRequestId = AtomicLong(0L)
  private val warmScope = CoroutineScope(SupervisorJob() + dispatcher)

  init {
    // decode one keyframe at the playhead, so the first scrub finds an
    // open connection and a warm decoder.
    if (playhead.isFinite() && playhead >= 0.0) {
      warmScope.launch {
        if (closed.get() || activeRequestId.get() != 0L) return@launch
        decode(playhead)
      }
    }
  }

  override val count: Int get() = cache.count

  override val decodesKeyframes: Boolean get() = true

  override suspend fun frame(at: Double): OriginStill? {
    if (closed.get() || !at.isFinite() || at < 0.0) return null
    cache.get(at)?.let { return it }
    val requestId = activeRequestId.incrementAndGet()
    return withContext(dispatcher) {
      if (closed.get() || activeRequestId.get() != requestId) return@withContext null
      cache.get(at)?.let { return@withContext it }
      val decoded = decode(at)
      if (closed.get() || activeRequestId.get() != requestId) null else decoded
    }
  }

  override fun nearest(to: Double, within: Double): OriginStill? {
    if (closed.get() || !to.isFinite()) return null
    return cache.nearest(to, within)
  }

  override fun release() {
    activeRequestId.incrementAndGet()
  }

  override suspend fun keyframe(after: Double, maxWidthPx: Int): PlayerThumbnail? {
    if (closed.get() || !after.isFinite() || after < 0.0) return null
    return withContext(dispatcher) {
      if (closed.get()) return@withContext null
      // the next keyframe, not the closest: a chapter image must come from
      // inside the chapter, and the keyframe before its start belongs to the last one.
      val timeUs = (after * 1_000_000.0).toLong()
      val width = maxWidthPx.coerceIn(1, this@MediaMetadataOriginSession.maxWidthPx)
      val bitmap = try {
        retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_NEXT_SYNC, width, width)
      } catch (_: Throwable) {
        null
      }
      dataSource?.takeStats()
      bitmap?.let { PlayerThumbnail(width = it.width, height = it.height, image = it.asImageBitmap(), byteCount = it.allocationByteCount) }
    }
  }

  override fun playback(position: Double, ahead: Double, stalled: Boolean) = Unit

  override suspend fun close() {
    if (!closed.compareAndSet(false, true)) return
    activeRequestId.incrementAndGet()
    warmScope.cancel()
    cache.clear()
    withContext(dispatcher) {
      runCatching { retriever.release() }
      runCatching { dataSource?.close() }
    }
  }

  private fun decode(seconds: Double): OriginStill? {
    val span = OriginBucket.span(seconds, duration)
    val timeUs = (span.decodeTime * 1_000_000.0).toLong().coerceAtLeast(0L)
    val started = System.nanoTime()
    val bitmap = try {
      retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxWidthPx, maxWidthPx)
    } catch (_: Throwable) {
      null
    }
    // one line per frame (no urls) shows where a slow preview spends its time.
    val (requests, bytes) = dataSource?.takeStats() ?: (0L to 0L)
    Log.d(
      LOG_TAG,
      "frame at ${span.decodeTime.toInt()}s ${if (bitmap == null) "failed" else "ok"} in " +
        "${(System.nanoTime() - started) / 1_000_000} ms, $requests range requests, ${bytes / 1024} KB",
    )
    bitmap ?: return null
    val still = OriginStill(
      image = PlayerThumbnail(
        width = bitmap.width,
        height = bitmap.height,
        image = bitmap.asImageBitmap(),
        byteCount = bitmap.allocationByteCount,
      ),
      start = span.start,
      end = span.end,
    )
    cache.insert(still)
    return still
  }

  companion object {
    private const val LOG_TAG = "NavigatorPreview"

    /** Native keyframes decode up to the preview's pixel width, capped at 640px for 3x displays. */
    const val MAX_DECODE_WIDTH_PX: Int = 640

    fun decodeWidthPx(previewWidthDp: Double, density: Float): Int =
      (previewWidthDp * density).toInt().coerceIn(PreviewPlanning.maxFrameWidth, MAX_DECODE_WIDTH_PX)

    /**
     * Opens one [MediaMetadataRetriever] for [url] (local `file://` or remote
     * `http(s)://`), or returns null when the source cannot be probed.
     */
    suspend fun open(
      url: String,
      headers: Map<String, String>,
      playhead: Double,
      duration: Double,
      maxWidthPx: Int = MAX_DECODE_WIDTH_PX,
      http: OkHttpClient,
    ): OriginPreviewSource? {
      val localPath = localFilePath(url)
      val isHttp = localPath == null && (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true))
      if (localPath == null && !isHttp) return null

      val clampedWidth = maxWidthPx.coerceIn(PreviewPlanning.maxFrameWidth, MAX_DECODE_WIDTH_PX)
      // one retriever is not thread-safe; serialize every probe, decode and release on one lane.
      val dispatcher = Dispatchers.IO.limitedParallelism(1)
      return withContext(dispatcher) {
        val retriever = MediaMetadataRetriever()
        var rangeSource: HttpRangeMediaDataSource? = null
        try {
          if (localPath != null) {
            retriever.setDataSource(localPath)
          } else {
            val target = OriginRedirect.resolve(url, headers, http)
            val totalSize = target.contentLength
            if (totalSize != null) {
              rangeSource = HttpRangeMediaDataSource(target.url, target.headers, totalSize, http)
              retriever.setDataSource(rangeSource)
            } else {
              retriever.setDataSource(target.url, target.headers)
            }
          }
          val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
          if (hasVideo != null && hasVideo.equals("no", ignoreCase = true)) {
            runCatching { retriever.release() }
            runCatching { rangeSource?.close() }
            return@withContext null
          }
          val probedDuration = if (duration.isFinite() && duration > 0.0) {
            duration
          } else {
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDoubleOrNull()?.div(1000.0) ?: 0.0
          }
          Log.i(LOG_TAG, "origin preview opened (local=${localPath != null}, range=${rangeSource != null}, maxWidth=$clampedWidth)")
          MediaMetadataOriginSession(retriever, rangeSource, dispatcher, probedDuration, clampedWidth, playhead)
        } catch (t: Throwable) {
          runCatching { retriever.release() }
          runCatching { rangeSource?.close() }
          if (t is CancellationException) throw t
          Log.w(LOG_TAG, "origin preview unavailable: ${t.javaClass.simpleName}")
          null
        }
      }
    }

    internal fun localFilePath(url: String): String? {
      if (!url.startsWith("file:", ignoreCase = true)) return null
      val path = try {
        URI(url).path
      } catch (_: Throwable) {
        null
      } ?: return null
      return path.takeIf { File(it).isFile }
    }
  }
}
