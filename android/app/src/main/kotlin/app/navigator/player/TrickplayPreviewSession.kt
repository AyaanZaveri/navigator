package app.navigator.player

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.util.Log
import androidx.compose.ui.graphics.asImageBitmap
import app.navigator.core.TrickplayInfo
import app.navigator.core.TrickplayTile
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** One loaded trickplay JPEG tile sheet capable of decoding single cells. */
internal interface TrickplaySheet {
  fun decodeTile(tile: TrickplayTile): PlayerThumbnail?
  fun recycle()

  /** True once [recycle] ran, so a null tile means the sheet was evicted, not broken. */
  val isRecycled: Boolean
}

/** Fetches and prepares a trickplay tile sheet by index. */
internal fun interface TrickplaySheetLoader {
  suspend fun load(sheetIndex: Int): TrickplaySheet?
}

/** Android sheet backed by [BitmapRegionDecoder], decoding only the requested cell. */
private class RegionDecoderSheet(private val decoder: BitmapRegionDecoder) : TrickplaySheet {
  private val lock = Any()
  private var recycled = false

  override val isRecycled: Boolean get() = synchronized(lock) { recycled }

  override fun decodeTile(tile: TrickplayTile): PlayerThumbnail? = synchronized(lock) {
    if (recycled) return null
    val maxW = decoder.width
    val maxH = decoder.height
    if (tile.left >= maxW || tile.top >= maxH) return null
    val rect = Rect(
      tile.left.coerceAtLeast(0),
      tile.top.coerceAtLeast(0),
      tile.right.coerceAtMost(maxW),
      tile.bottom.coerceAtMost(maxH),
    )
    if (rect.isEmpty) return null
    val bitmap = try {
      decoder.decodeRegion(rect, BitmapFactory.Options())
    } catch (_: Throwable) {
      null
    } ?: return null
    PlayerThumbnail(
      width = bitmap.width,
      height = bitmap.height,
      image = bitmap.asImageBitmap(),
      byteCount = bitmap.allocationByteCount,
    )
  }

  override fun recycle() {
    synchronized(lock) {
      if (recycled) return
      recycled = true
      runCatching { decoder.recycle() }
    }
  }
}

/** Downloads one Jellyfin trickplay sheet JPEG over OkHttp with auth headers. */
private class OkHttpTrickplaySheetLoader(
  private val tileUrl: (Int) -> String?,
  private val headers: Map<String, String>,
  private val http: OkHttpClient,
  private val ioDispatcher: CoroutineDispatcher,
) : TrickplaySheetLoader {
  override suspend fun load(sheetIndex: Int): TrickplaySheet? = withContext(ioDispatcher) {
    val url = tileUrl(sheetIndex) ?: return@withContext null
    val request = Request.Builder()
      .url(url)
      .apply { headers.forEach { (k, v) -> header(k, v) } }
      .build()
    try {
      http.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
          Log.w(LOG_TAG, "trickplay sheet $sheetIndex failed: HTTP ${response.code}")
          return@withContext null
        }
        val bytes = response.body.bytes()
        if (bytes.isEmpty()) return@withContext null
        val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
          BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
        } else {
          @Suppress("DEPRECATION")
          BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
        }
        Log.i(LOG_TAG, "trickplay sheet $sheetIndex loaded (${bytes.size / 1024} KB)")
        RegionDecoderSheet(decoder)
      }
    } catch (t: Throwable) {
      if (t is CancellationException) throw t
      Log.w(LOG_TAG, "trickplay sheet $sheetIndex error: ${t.javaClass.simpleName}")
      null
    }
  }

  private companion object {
    const val LOG_TAG = "NavigatorPreview"
  }
}

// parity: player.scrub-trickplay
/**
 * Scrub preview source backed by Jellyfin 10.9+ trickplay tile sheets.
 *
 * Keeps a small bounded LRU cache of [BitmapRegionDecoder] sheets (4 sheets,
 * about 3.4 MB of compressed JPEG bytes) and a bounded decoded tile cache
 * (64 tiles / 24 MB), prefetches the sheet at the playhead and the next sheet,
 * and marks [failed] on any HTTP or decode error so [ScrubPreviewLoader]
 * falls back to native keyframe extraction for the rest of the session.
 */
class TrickplayPreviewSession internal constructor(
  private val info: TrickplayInfo,
  private val loader: TrickplaySheetLoader,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val sheetCacheLimit: Int = SHEET_CACHE_LIMIT,
  playhead: Double = 0.0,
) : OriginPreviewSource {
  private val tileCache = OriginStillCache(ScrubPreviewLoader.CACHE_LIMIT, OriginStillCache.MAX_BYTES)
  private val sheetLock = Any()
  private val sheets = LinkedHashMap<Int, TrickplaySheet>(sheetCacheLimit, 0.75f, true)
  private val inFlight = mutableMapOf<Int, Deferred<TrickplaySheet?>>()
  private val closed = AtomicBoolean(false)
  private val _failed = AtomicBoolean(false)
  private val prefetchedAnchor = AtomicInteger(-1)
  private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

  init {
    prefetchAround(playhead)
  }

  override val count: Int get() = tileCache.count

  override val failed: Boolean get() = _failed.get()

  override suspend fun frame(at: Double): OriginStill? {
    if (closed.get() || _failed.get() || !at.isFinite() || at < 0.0) return null
    val tile = info.tileAt(at) ?: return null
    tileCache.get(at)?.let { hit ->
      prefetchSheet(tile.sheetIndex + 1)
      return hit
    }
    var thumbnail: PlayerThumbnail? = null
    // a fast scrub can load past the sheet cache and evict this sheet between the load and
    // the crop; that is not a server failure, so load it again once instead of giving up
    // on trickplay for the session.
    for (attempt in 0..1) {
      val sheet = getOrLoadSheet(tile.sheetIndex)
      if (sheet == null) {
        if (!closed.get()) _failed.set(true)
        return null
      }
      thumbnail = withContext(ioDispatcher) {
        if (closed.get()) null else sheet.decodeTile(tile)
      }
      if (thumbnail != null || !sheet.isRecycled || closed.get()) break
      synchronized(sheetLock) { if (sheets[tile.sheetIndex] === sheet) sheets.remove(tile.sheetIndex) }
    }
    if (thumbnail == null) {
      if (!closed.get()) _failed.set(true)
      return null
    }
    val still = OriginStill(
      image = thumbnail,
      start = tile.startSeconds,
      end = tile.endSeconds,
    )
    tileCache.insert(still)
    prefetchSheet(tile.sheetIndex + 1)
    return still
  }

  override fun nearest(to: Double, within: Double): OriginStill? {
    if (closed.get() || !to.isFinite()) return null
    return tileCache.nearest(to, within)
  }

  override fun release() = Unit

  override fun playback(position: Double, ahead: Double, stalled: Boolean) {
    if (closed.get() || _failed.get() || stalled) return
    prefetchAround(position)
  }

  override suspend fun close() {
    if (!closed.compareAndSet(false, true)) return
    scope.cancel()
    tileCache.clear()
    val toRecycle = synchronized(sheetLock) {
      inFlight.values.forEach { it.cancel() }
      inFlight.clear()
      sheets.values.toList().also { sheets.clear() }
    }
    withContext(ioDispatcher) {
      for (sheet in toRecycle) sheet.recycle()
    }
  }

  private fun prefetchAround(positionSeconds: Double) {
    val sheetIndex = info.sheetIndexAt(positionSeconds) ?: return
    if (prefetchedAnchor.getAndSet(sheetIndex) == sheetIndex) return
    prefetchSheet(sheetIndex)
    prefetchSheet(sheetIndex + 1)
  }

  private fun prefetchSheet(sheetIndex: Int) {
    if (closed.get() || _failed.get() || sheetIndex < 0 || sheetIndex >= info.sheetCount) return
    val already = synchronized(sheetLock) { sheets.containsKey(sheetIndex) || inFlight.containsKey(sheetIndex) }
    if (already) return
    scope.launch {
      val loaded = getOrLoadSheet(sheetIndex)
      if (loaded == null && !closed.get()) _failed.set(true)
    }
  }

  private suspend fun getOrLoadSheet(sheetIndex: Int): TrickplaySheet? {
    if (closed.get() || sheetIndex < 0 || sheetIndex >= info.sheetCount) return null
    val existing: TrickplaySheet?
    val deferred: Deferred<TrickplaySheet?>
    synchronized(sheetLock) {
      existing = sheets[sheetIndex]
      if (existing != null) return existing
      deferred = inFlight.getOrPut(sheetIndex) {
        scope.async {
          val loaded = loader.load(sheetIndex)
          var evicted: TrickplaySheet? = null
          synchronized(sheetLock) {
            inFlight.remove(sheetIndex)
            if (loaded != null) {
              if (closed.get()) {
                evicted = loaded
              } else {
                sheets[sheetIndex] = loaded
                if (sheets.size > sheetCacheLimit) {
                  val eldestKey = sheets.keys.iterator().next()
                  evicted = sheets.remove(eldestKey)
                }
              }
            }
          }
          evicted?.recycle()
          if (closed.get()) null else loaded
        }
      }
    }
    return try {
      deferred.await()
    } catch (t: Throwable) {
      if (t is CancellationException) throw t
      null
    }
  }

  companion object {
    /** Compressed tile sheets kept in memory (4 sheets ~ 3.4 MB of JPEG bytes). */
    const val SHEET_CACHE_LIMIT: Int = 4

    fun open(
      info: TrickplayInfo,
      tileUrl: (Int) -> String?,
      headers: Map<String, String>,
      http: OkHttpClient,
      playhead: Double,
    ): TrickplayPreviewSession? {
      if (!info.isValid) return null
      val loader = OkHttpTrickplaySheetLoader(tileUrl, headers, http, Dispatchers.IO)
      return TrickplayPreviewSession(info = info, loader = loader, playhead = playhead)
    }
  }
}
