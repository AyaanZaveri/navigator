package app.navigator.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import app.navigator.core.PlaybackSession
import app.navigator.platform.downloads.DownloadNetworkPolicy
import app.navigator.platform.downloads.NetworkSnapshot
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient

/**
 * The disk cache that holds warmed opening bytes: the Android stand-in
 * for AetherEngine's prewarm store. [CacheByteWarmer] writes a stream's
 * first bytes here, and the player reads direct play urls through a
 * read-only [CacheDataSource] over it, so a warmed start comes from disk.
 *
 * Entries are keyed by the exact stream url. Each lookup's url carries a
 * fresh play session id, so bytes never serve another session.
 */
@OptIn(UnstableApi::class)
object PlaybackByteCache {
  /** The most the cache keeps before it drops the least recently used. */
  // 32 warms of 8 MB; old ones are worthless after five minutes anyway.
  const val MAX_BYTES: Long = 256L shl 20

  @Volatile private var cache: SimpleCache? = null

  /** The one cache. Media3 allows a single SimpleCache per folder in a process. */
  fun get(context: Context): Cache = cache ?: synchronized(this) {
    cache ?: SimpleCache(
      File(context.applicationContext.cacheDir, "Navigator/PlaybackWarm"),
      LeastRecentlyUsedCacheEvictor(MAX_BYTES),
      StandaloneDatabaseProvider(context.applicationContext),
    ).also { cache = it }
  }

  /**
   * The player's source for a direct play url: warmed bytes from disk,
   * the rest from [upstream].
   */
  // read only: without a write sink, bytes that were never warmed stream
  // straight through instead of filling the cache with the whole film.
  // a span a warm still holds is read from the network, not waited on.
  fun readThrough(cache: Cache, upstream: DataSource.Factory): DataSource.Factory =
    CacheDataSource.Factory()
      .setCache(cache)
      .setUpstreamDataSourceFactory(upstream)
      .setCacheWriteDataSinkFactory(null)
      .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
      .setEventListener(readLog)

  // the engine side of the measurement: how much of a start came from disk.
  // media3 reports it when the player closes the source (a seek or the end).
  private val readLog = object : CacheDataSource.EventListener {
    override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
      PlaybackPrefetch.note(String.format(Locale.US, "player: read %.1f MB from warmed bytes", cachedBytesRead / 1_048_576.0))
    }

    override fun onCacheIgnored(reason: Int) {
      PlaybackPrefetch.note("player: warmed bytes ignored (reason $reason)")
    }
  }
}

/** Writes a session's opening bytes into [PlaybackByteCache] with Media3's [CacheWriter]. */
@OptIn(UnstableApi::class)
class CacheByteWarmer(context: Context, private val http: OkHttpClient) : PlaybackPrefetch.ByteWarmer {
  private val context: Context = context.applicationContext
  private val userAgent = Util.getUserAgent(this.context, "Navigator")

  override suspend fun warm(session: PlaybackSession, bytes: Long): Boolean {
    if (!PlaybackPrefetch.canWarmBytes(session)) return false
    val upstream = OkHttpDataSource.Factory(http)
      .setUserAgent(userAgent)
      // a direct play lookup for the aether profile carries the jellyfin
      // authorization header itself, so the warm asks as the player will.
      .setDefaultRequestProperties(session.httpHeaders)
    val source = CacheDataSource.Factory()
      .setCache(PlaybackByteCache.get(context))
      .setUpstreamDataSourceFactory(upstream)
      .createDataSource()
    // no explicit key: the cache keys by the url, as the player's reads do.
    val spec = DataSpec.Builder().setUri(Uri.parse(session.url)).setPosition(0).setLength(bytes).build()
    val writer = CacheWriter(source, spec, null, null)
    return suspendCancellableCoroutine { continuation ->
      // cache() blocks its thread on network reads. it runs apart from the
      // coroutine so a cancel returns at once; cancel() stops the writer
      // at its next read.
      continuation.invokeOnCancellation { writer.cancel() }
      Dispatchers.IO.asExecutor().execute {
        val warm = try {
          writer.cache()
          true
        } catch (_: IOException) {
          false
        } catch (_: RuntimeException) {
          false
        }
        // ignored when the coroutine was cancelled first.
        continuation.resume(warm)
      }
    }
  }
}

/**
 * Data Saver and metered networks, read from the default network when
 * asked. Matches the downloads rule: Data Saver limits only metered
 * networks.
 */
class AndroidPrefetchNetwork(context: Context) : PlaybackPrefetch.NetworkConditions {
  private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

  val isOnline: Boolean get() = connectivity?.activeNetwork != null

  override val isConstrained: Boolean get() = snapshot().constrained

  override val isExpensive: Boolean get() = snapshot().let { it.metered || it.cellular }

  // asked each time instead of a callback: a process can hold only so
  // many network callbacks, and downloads already hold one.
  private fun snapshot() = connectivity?.let { manager ->
    DownloadNetworkPolicy.snapshot(
      manager.getNetworkCapabilities(manager.activeNetwork),
      dataSaver = manager.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
    )
  } ?: NetworkSnapshot.offline
}
