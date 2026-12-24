package app.navigator.ui.live

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.navigator.core.ArtworkSize
import app.navigator.core.ChannelLogoCatalog
import app.navigator.core.ChannelLogoSource
import app.navigator.core.EPGLogoDirectory
import app.navigator.core.ImageRef
import app.navigator.core.JellyfinService
import app.navigator.core.LiveChannel
import app.navigator.core.LogoTile
import app.navigator.core.runCatchingCancellable
import app.navigator.ui.components.ImagePipeline
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Size
import coil3.toBitmap
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A channel's logo, measured and ready to draw. */
class LiveLogoTile(
  val tile: LogoTile,
  /** The redrawn logo, or the file's own, at most [LogoTile.maxEdge] pixels long. */
  val bitmap: Bitmap,
  /** Where the logo came from. */
  val url: String?,
) {
  val background = tile.background
  val image: ImageBitmap = bitmap.asImageBitmap()

  // Reuse the colors after a scroll. Only the guide needs them.
  internal val darkTint by lazy { tile.guideTint(dark = true)?.toColor() }
  internal val lightTint by lazy { tile.guideTint(dark = false)?.toColor() }

  fun from(url: String?): LiveLogoTile = LiveLogoTile(tile, bitmap, url)
}

// parity: browse.live-tv
/**
 * Finds the best logo for each channel, measures it once and keeps the
 * finished tile, in memory and on disk ([LiveLogoFiles]). Port of
 * `LiveLogoTiles.swift`. The server's own logo wins while it is sharp
 * enough, because an owner may have chosen it. A small or missing one gives
 * way to [ChannelLogoCatalog]. Settings can put IPTV-EPG first, or keep to
 * the server.
 *
 * Every call happens on the main thread; the slow work does not.
 */
class LiveLogoTiles private constructor(private val context: Context) {
  private class Found(val image: Bitmap, val width: Int)

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  // by size and not count: a tile is about 200 kB, so this keeps some 300. less on a phone with a small heap.
  private val cache = object : LruCache<String, LiveLogoTile>(min(64L shl 20, Runtime.getRuntime().maxMemory() / 6).toInt()) {
    override fun sizeOf(key: String, value: LiveLogoTile): Int = value.bitmap.allocationByteCount
  }
  private val inFlight = HashMap<String, Deferred<LiveLogoTile?>>()
  private val files = LiveLogoFiles(context.cacheDir)

  /** The channels a scroll reaches next, nearest first. */
  private class Pending(val channel: LiveChannel, val source: ChannelLogoSource, val service: JellyfinService?)
  private val upcoming = ArrayDeque<Pending>()
  private var workers = 0
  private var source = ChannelLogoSource.automatic

  /**
   * One address for each logo file. A channel and its SD copy have the same
   * file, and a server gives it another address for each.
   */
  private val addresses = HashMap<String, String?>()

  fun cached(channel: LiveChannel, source: ChannelLogoSource): LiveLogoTile? = cache.get(key(channel, source))

  /**
   * Loads logos before their rows are on screen. A new call replaces what
   * still waits, so a fling does not work through every row it passed.
   */
  fun prepare(channels: List<LiveChannel>, source: ChannelLogoSource, service: JellyfinService?) {
    upcoming.clear()
    for (channel in channels) {
      if (cached(channel, source) == null && key(channel, source) !in inFlight) upcoming.add(Pending(channel, source, service))
    }
    while (workers < min(WORKER_LIMIT, upcoming.size)) {
      workers += 1
      scope.launch {
        while (true) {
          val next = upcoming.removeFirstOrNull() ?: break
          tile(next.channel, next.source, next.service)
        }
        workers -= 1
      }
    }
  }

  /**
   * The channel's logo. Callers for the same one share the work, and it goes
   * on when a row leaves the screen: the row is often back soon.
   */
  suspend fun tile(channel: LiveChannel, source: ChannelLogoSource, service: JellyfinService?): LiveLogoTile? {
    this.source = source
    val key = key(channel, source)
    cache.get(key)?.let { return it }
    val task = inFlight.getOrPut(key) {
      scope.async {
        try {
          runCatchingCancellable { find(channel, source, service) }.getOrNull()
        } finally {
          inFlight.remove(key)
        }
      }
    }
    return task.await()
  }

  private suspend fun find(channel: LiveChannel, source: ChannelLogoSource, service: JellyfinService?): LiveLogoTile? {
    val key = key(channel, source)
    files.read(key)?.let {
      cache.put(key, it)
      return it
    }
    val server = serverURL(channel, service)
    // Automatic compares both sources. IPTV-EPG only needs the server for
    // a missing mark or a white mark that can borrow the banner's color.
    val automatic = if (source == ChannelLogoSource.automatic) scope.async { load(server) } else null
    val prefersPublic = source == ChannelLogoSource.iptvEPG
    val guide = if (prefersPublic) EPGLogoDirectory.shared.logo(channel.name) else null
    val primary = guide?.let { publicTile(it) }
    val match = if (primary == null && source != ChannelLogoSource.server) {
      withContext(Dispatchers.Default) { ChannelLogoCatalog.shared.match(channel.name) }?.takeUnless { it.url == guide }
    } else null
    val exact = match?.takeUnless { it.isSeries }?.url
    val sharp = primary ?: exact?.let { publicTile(it) }
    val missed = (guide != null && primary == null) || (exact != null && sharp == null)
    if (sharp != null && (!sharp.tile.isWhite || server == null)) {
      if (automatic != null) {
        cache.put(key, sharp)
        scope.launch { settle(sharp, server, automatic, key) }
      } else if (!missed) {
        keep(sharp, key)
      }
      return sharp
    }

    val file = automatic ?: scope.async { load(server) }
    val series = match?.takeIf { it.isSeries }?.url
    val finished = scope.async { finish(prefersPublic, series, sharp, server, file, key, missed) }
    if (sharp == null) return finished.await()
    // a host can take ten seconds or more, and an empty tile says nothing.
    // the tile with its color is for the next look.
    val shown = withTimeoutOrNull(COLOR_WAIT_MILLIS) { finished.await() } ?: sharp
    if (cache.get(key) == null) cache.put(key, shown)
    return shown
  }

  private suspend fun publicTile(url: String): LiveLogoTile? = load(url)?.let { make(it) }?.from(url)

  private suspend fun finish(
    prefersPublic: Boolean,
    series: String?,
    sharp: LiveLogoTile?,
    server: String?,
    file: Deferred<Found?>,
    key: String,
    missed: Boolean,
  ): LiveLogoTile? {
    val own = file.await()
    var made = own?.let { make(it) }?.from(server)
    if (sharp != null && (made == null || (own?.width ?: 0) < ChannelLogoCatalog.sharpWidth || prefersPublic)) {
      val color = made?.tile?.takeIf { it.route == LogoTile.Route.border }?.color
      val tile = color?.let { sharp.tile.recolored(it) } ?: sharp.tile
      made = LiveLogoTile(tile, sharp.bitmap, sharp.url)
    } else if (made == null && series != null) {
      made = publicTile(series)
    }
    // Never save a fallback after a failed request. The next look can retry.
    if (made != null && !missed && (own != null || server == null)) keep(made, key)
    return made
  }

  /**
   * The server's own logo comes later than the one on screen. When it is
   * sharp it is the owner's choice, and the next look shows it. A change
   * under the viewer's eyes would only be a flash.
   */
  private suspend fun settle(shown: LiveLogoTile, server: String?, file: Deferred<Found?>, key: String) {
    val own = file.await()
    if (own == null) {
      if (server == null) keep(shown, key)
      return
    }
    val made = if (own.width >= ChannelLogoCatalog.sharpWidth) make(own)?.from(server) else null
    keep(made ?: shown, key)
  }

  private fun keep(tile: LiveLogoTile, key: String) {
    cache.put(key, tile)
    scope.launch { files.write(tile, key) }
  }

  /** A picture for the loading screen and the lock screen, which draw a logo without its tile. */
  fun artworkURL(channel: LiveChannel, service: JellyfinService?): String? {
    // black lettering is lost there, so such a logo stays with the server's version.
    val known = cached(channel, source)?.takeUnless { it.tile.isLostOnDark }
    return known?.url ?: serverURL(channel, service)
  }

  /** One size everywhere: large enough to see whether the file itself is sharp. */
  private fun serverURL(channel: LiveChannel, service: JellyfinService?): String? {
    val logo: ImageRef = channel.logo ?: return null
    return addresses.getOrPut(logo.tag) { service?.imageURL(logo, maxWidth = ArtworkSize.tier(720.0)) }
  }

  /** The file's own pixels. They go into a tile and are not kept, so they never push a poster out of the image cache. */
  private suspend fun load(url: String?): Found? {
    val loader = ImagePipeline.shared?.imageLoader ?: return null
    val request = ImageRequest.Builder(context)
      .data(url ?: return null)
      .size(Size.ORIGINAL)
      .precision(Precision.INEXACT)
      .allowHardware(false)
      .memoryCachePolicy(CachePolicy.DISABLED)
      .build()
    val image = (loader.execute(request) as? SuccessResult)?.image?.toBitmap() ?: return null
    return Found(image, image.width)
  }

  private suspend fun make(found: Found): LiveLogoTile? = withContext(Dispatchers.Default) {
    val source = found.image
    if (source.width <= 0 || source.height <= 0) return@withContext null
    val scale = min(1.0, LogoTile.maxEdge.toDouble() / max(source.width, source.height))
    // the small copy even when nothing changed, so a large file is not
    // kept in memory and scaled down again on every frame.
    var small = source
    // by halves: one bilinear step to under half the size skips pixels, and thin letters break.
    while (small.width * 0.5 > source.width * scale) small = Bitmap.createScaledBitmap(small, small.width / 2, max(1, small.height / 2), true)
    val width = max(1, (source.width * scale).toInt())
    val height = max(1, (source.height * scale).toInt())
    small = Bitmap.createScaledBitmap(small, width, height, true)
    if (small.config != Bitmap.Config.ARGB_8888) small = small.copy(Bitmap.Config.ARGB_8888, false) ?: return@withContext null
    // the bytes of an argb_8888 bitmap are premultiplied rgba, which is what the measure reads.
    val rgba = ByteArray(width * height * 4)
    small.copyPixelsToBuffer(ByteBuffer.wrap(rgba))
    val tile = LogoTile.make(rgba, width, height) ?: return@withContext null
    val bitmap = tile.pixels?.let { pixels ->
      // a picture grows to the shape of a tile, so its size is not the file's.
      Bitmap.createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(ByteBuffer.wrap(pixels)) }
    } ?: small
    bitmap.prepareToDraw()
    LiveLogoTile(tile.copy(pixels = null), bitmap, null)
  }

  companion object {
    private const val WORKER_LIMIT = 10
    private const val COLOR_WAIT_MILLIS = 200L

    /** Set once by `AppContainer.create`. Null in previews and JVM tests. */
    var shared: LiveLogoTiles? = null
      private set

    fun install(context: Context) {
      shared = LiveLogoTiles(context.applicationContext)
    }

    private fun key(channel: LiveChannel, source: ChannelLogoSource): String =
      "${source.rawValue} ${channel.id} ${channel.logo?.tag.orEmpty()}"
  }
}

/**
 * Finished tiles on disk, about 15 kB each. Providers' hosts take a second
 * for a logo and do not let the image cache keep it, so without these every
 * launch would load every logo again.
 */
private class LiveLogoFiles(private val caches: File) {
  @Serializable
  private class Saved(val tile: LogoTile, val url: String? = null)

  /** In the cache folder, which android empties when space is short. Old tiles go once per launch. */
  private val folder: File by lazy {
    caches.listFiles { file -> file.name.startsWith("channel-tiles-") && file.name != NAME }?.forEach { it.deleteRecursively() }
    val folder = File(caches, NAME).apply { mkdirs() }
    val oldest = System.currentTimeMillis() - LIFE_MILLIS
    folder.listFiles().orEmpty().map { it to it.lastModified() }.sortedByDescending { it.second }
      .forEachIndexed { index, (file, time) -> if (index >= LIMIT || time < oldest) file.delete() }
    folder
  }

  // hashed, because a key holds the server's image tag, which can be a whole address.
  private fun file(key: String): File =
    File(folder, MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) })

  suspend fun read(key: String): LiveLogoTile? = withContext(Dispatchers.IO) {
    runCatchingCancellable {
      val file = file(key)
      if (!file.exists()) return@runCatchingCancellable null
      DataInputStream(file.inputStream().buffered()).use { input ->
        val saved = json.decodeFromString<Saved>(input.readUTF())
        // Older picture tiles did not save their accent. Keep all other cached logos.
        if (saved.tile.needsPictureAccent) return@use null
        val bitmap = BitmapFactory.decodeStream(input) ?: return@use null
        bitmap.prepareToDraw()
        LiveLogoTile(saved.tile, bitmap, saved.url)
      }
    }.getOrNull()
  }

  suspend fun write(tile: LiveLogoTile, key: String) {
    withContext(Dispatchers.IO) {
      runCatchingCancellable {
        val file = file(key)
        // another name first, so a reader never finds half a file.
        val part = File.createTempFile("part-", null, folder)
        DataOutputStream(part.outputStream().buffered()).use { output ->
          output.writeUTF(json.encodeToString(Saved(tile.tile, tile.url)))
          tile.bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        if (!part.renameTo(file)) part.delete()
      }
    }
  }

  private companion object {
    /** Change the number when a rule in `LogoTile` or [LiveLogoTiles] changes. */
    const val NAME = "channel-tiles-5"

    /** A channel can change its logo, so a tile is made again after a month. */
    const val LIFE_MILLIS = 30L * 24 * 60 * 60 * 1000
    const val LIMIT = 4000
    val json = Json { ignoreUnknownKeys = true }
  }
}
