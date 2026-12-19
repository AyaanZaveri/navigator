package app.navigator.player

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.navigator.core.player.KeyframeByteReader
import app.navigator.core.player.KeyframeIndex
import app.navigator.core.player.KeyframeIndexer
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

// parity: player.scrub-keyframes
/**
 * Seek-bar and chapter stills read through the file's own keyframe index,
 * ported from `OriginPreviewSession.swift` and `KeyframePreviewer.swift`.
 *
 * It reads the Matroska cues or MP4 sample tables once, then each still is
 * one keyframe fetched with a range request and decoded in hardware. The
 * retriever session ([MediaMetadataOriginSession]) stays as the fallback for
 * files this cannot index, because android's MKV reader scans the first
 * 20 seconds of video before its first frame (44 MB for a 4K remux).
 *
 * Simpler than iOS for now: no background grid, no express slot. Up to
 * [MAX_FETCHES] keyframes download at once, the newest request wins, and
 * decodes run one at a time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class IndexedOriginSession private constructor(
  private val index: KeyframeIndex,
  private val reader: RangeReader,
  private val decoder: KeyframeDecoder,
  private val decodeLane: CoroutineDispatcher,
  playhead: Double,
) : OriginPreviewSource {
  private val cache = OriginStillCache(ScrubPreviewLoader.CACHE_LIMIT, OriginStillCache.MAX_BYTES)
  private val closed = AtomicBoolean(false)
  private val activeRequestId = AtomicLong(0L)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val fetches = Semaphore(MAX_FETCHES)
  private val inFlight = mutableMapOf<Int, Deferred<OriginStill?>>()
  private val lock = Any()
  private val sizes = ArrayDeque<Long>()
  @Volatile private var guessBytes: Long = 160L * 1024L
  @Volatile private var idleRelease: Job? = null

  init {
    // one keyframe at the playhead, so the first scrub finds a warm connection and decoder.
    if (playhead.isFinite() && playhead >= 0.0) scope.launch { still(index.index(playhead)) }
  }

  override val count: Int get() = cache.count

  override val decodesKeyframes: Boolean get() = true

  override suspend fun frame(at: Double): OriginStill? {
    if (closed.get() || !at.isFinite() || at < 0.0) return null
    cache.get(at)?.let { return it }
    val requestId = activeRequestId.incrementAndGet()
    val result = still(index.index(at))
    // a newer request replaced this one: the still is cached for later, not shown.
    return if (closed.get() || activeRequestId.get() != requestId) null else result
  }

  override fun nearest(to: Double, within: Double): OriginStill? {
    if (closed.get() || !to.isFinite()) return null
    return cache.nearest(to, within)
  }

  override fun release() {
    activeRequestId.incrementAndGet()
  }

  override fun playback(position: Double, ahead: Double, stalled: Boolean) = Unit

  override suspend fun keyframe(after: Double, maxWidthPx: Int): PlayerThumbnail? {
    if (closed.get() || !after.isFinite() || after < 0.0) return null
    // the next keyframe, not the one before: a chapter image must come from inside the chapter.
    val targetMs = (after * 1000.0).toLong()
    val idx = index.entries.indexOfFirst { it.timeMs >= targetMs }.takeIf { it >= 0 } ?: return null
    val still = still(idx) ?: return null
    return scaled(still.image, maxWidthPx)
  }

  override suspend fun close() {
    if (!closed.compareAndSet(false, true)) return
    activeRequestId.incrementAndGet()
    scope.cancel()
    cache.clear()
    withContext(decodeLane) { runCatching { decoder.release() } }
    reader.close()
  }

  /** The still for keyframe [idx], shared by every caller that asks while it loads. */
  private suspend fun still(idx: Int): OriginStill? {
    val span = index.span(idx)
    cache.get(span.start)?.let { return it }
    val job = synchronized(lock) {
      inFlight[idx] ?: scope.async {
        try {
          load(idx)
        } catch (t: Throwable) {
          if (t is CancellationException) throw t
          Log.w(LOG_TAG, "keyframe read failed: ${t.javaClass.simpleName}")
          null
        } finally {
          synchronized(lock) { inFlight.remove(idx) }
        }
      }.also { inFlight[idx] = it }
    }
    return try {
      job.await()
    } catch (e: CancellationException) {
      // the session closed under the read; a cancelled caller still rethrows.
      if (closed.get()) null else throw e
    }
  }

  private suspend fun load(idx: Int): OriginStill? {
    val entry = index.entries[idx]
    val started = System.nanoTime()
    val sample = fetches.withPermit {
      KeyframeIndexer.frame(index, entry, guessBytes, reader)
    } ?: return null
    recordSize(sample.size.toLong())
    val fetched = System.nanoTime()
    val bitmap = withContext(decodeLane) {
      if (closed.get()) null else decoder.decode(sample)
    }
    scheduleIdleRelease()
    // one line per frame (no urls) shows where a slow preview spends its time.
    Log.d(
      LOG_TAG,
      "keyframe at ${entry.timeMs / 1000}s ${if (bitmap == null) "failed" else "ok"}: ${sample.size / 1024} KB in " +
        "${(fetched - started) / 1_000_000} ms, decode ${(System.nanoTime() - fetched) / 1_000_000} ms",
    )
    bitmap ?: return null
    val span = index.span(idx)
    val still = OriginStill(
      image = PlayerThumbnail(width = bitmap.width, height = bitmap.height, image = bitmap.asImageBitmap(), byteCount = bitmap.allocationByteCount),
      start = span.start,
      end = span.endInclusive,
    )
    cache.insert(still)
    return still
  }

  /** Sizes the first read of a keyframe the index gives no size for: the 75th percentile of recent ones. */
  private fun recordSize(size: Long) = synchronized(sizes) {
    if (sizes.size >= 32) sizes.removeFirst()
    sizes.addLast(size)
    val sorted = sizes.sorted()
    val p75 = sorted[min(sorted.size - 1, sorted.size * 3 / 4)]
    guessBytes = max(128L * 1024L, min(2L * 1024L * 1024L, p75 + p75 / 16))
  }

  /** The hardware decoder holds memory; release it after 45 s without a frame, as iOS does. */
  private fun scheduleIdleRelease() {
    idleRelease?.cancel()
    idleRelease = scope.launch {
      delay(IDLE_RELEASE_MILLIS)
      withContext(decodeLane) { if (!closed.get()) decoder.release() }
    }
  }

  private fun scaled(image: PlayerThumbnail, maxWidthPx: Int): PlayerThumbnail {
    val bitmap = image.image ?: return image
    if (image.width <= maxWidthPx) return image
    val source = runCatching { bitmap.asAndroidBitmap() }.getOrNull() ?: return image
    val height = (image.height * maxWidthPx.toDouble() / image.width).roundToInt().coerceAtLeast(1)
    val small = Bitmap.createScaledBitmap(source, maxWidthPx, height, true)
    return PlayerThumbnail(width = small.width, height = small.height, image = small.asImageBitmap(), byteCount = small.allocationByteCount)
  }

  /** Range reads against the resolved file address. Each read must answer 206. */
  private class RangeReader(
    private val url: String,
    private val headers: Map<String, String>,
    private val size: Long?,
    http: OkHttpClient,
  ) : KeyframeByteReader {
    private val client = http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
    private val closed = AtomicBoolean(false)

    override suspend fun read(position: Long, length: Long): ByteArray = withContext(Dispatchers.IO) {
      if (closed.get()) throw IOException("closed")
      val end = if (size != null) min(position + length, size) - 1 else position + length - 1
      if (end < position) return@withContext ByteArray(0)
      val request = Request.Builder()
        .url(url)
        .apply { headers.forEach { (name, value) -> header(name, value) } }
        .header("Range", "bytes=$position-$end")
        .header("Accept-Encoding", "identity")
        .build()
      val call = client.newCall(request)
      // a cancelled scrub read stops its download at once.
      val job = currentCoroutineContext()[Job]
      val handle = job?.invokeOnCompletion { if (it != null) call.cancel() }
      try {
        call.execute().use { response ->
          if (response.code != 206) throw IOException("HTTP ${response.code}")
          response.body.bytes()
        }
      } finally {
        handle?.dispose()
      }
    }

    fun close() {
      closed.set(true)
    }
  }

  companion object {
    private const val LOG_TAG = "NavigatorPreview"
    private const val MAX_FETCHES = 3
    private const val IDLE_RELEASE_MILLIS = 45_000L

    /**
     * Reads the index of the HTTP(S) file at [url], or returns null when its
     * container or codec has no index path, so the caller falls back.
     */
    suspend fun open(
      url: String,
      headers: Map<String, String>,
      playhead: Double,
      maxWidthPx: Int,
      http: OkHttpClient,
    ): OriginPreviewSource? = withContext(Dispatchers.IO) {
      if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return@withContext null
      val started = System.nanoTime()
      try {
        val target = OriginRedirect.resolve(url, headers, http)
        // a server without range support cannot serve single keyframes.
        val size = target.contentLength ?: return@withContext null
        val reader = RangeReader(target.url, target.headers, size, http)
        val index = KeyframeIndexer.build(reader)
        if (index == null || index.entries.isEmpty() || !KeyframeDecoder.supports(index.track)) {
          Log.i(LOG_TAG, "keyframe index unavailable (${index?.kind}, ${index?.track?.codec}), falling back")
          reader.close()
          return@withContext null
        }
        Log.i(
          LOG_TAG,
          "keyframe index: ${index.kind} ${index.track.codec} ${index.entries.size} keyframes, " +
            "hdr=${index.track.isHDR}, in ${(System.nanoTime() - started) / 1_000_000} ms",
        )
        val decoder = KeyframeDecoder(index.track, maxWidthPx)
        IndexedOriginSession(index, reader, decoder, Dispatchers.IO.limitedParallelism(1), playhead)
      } catch (t: Throwable) {
        if (t is CancellationException) throw t
        Log.w(LOG_TAG, "keyframe index failed: ${t.javaClass.simpleName}")
        null
      }
    }
  }
}
