package app.navigator.ui.live

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.navigator.core.ArtworkSize
import app.navigator.core.ChannelLogoCatalog
import app.navigator.core.ChannelLogoSource
import app.navigator.core.EPGDirectory
import app.navigator.core.EPGListing
import app.navigator.core.ImageRef
import app.navigator.core.JellyfinService
import app.navigator.core.LiveChannel
import app.navigator.core.LogoTile
import app.navigator.core.logos
import app.navigator.core.runCatchingCancellable
import app.navigator.core.tileKey
import app.navigator.player.AndroidPrefetchNetwork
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
  val image: ImageBitmap = bitmap.asImageBitmap()

  /** A channel's colors for its row in the guide: its own, and a richer one for the part that has aired. */
  internal class Tint(val color: Color, val aired: Color)

  // Reuse the colors after a scroll. Only the guide needs them.
  internal val dark by lazy { tint(dark = true) }
  internal val light by lazy { tint(dark = false) }

  private fun tint(dark: Boolean): Tint? {
    val color = tile.guideTint(dark) ?: return null
    val aired = tile.guideTint(dark, aired = true) ?: return null
    return Tint(color.toColor(), aired.toColor())
  }

  fun from(url: String?): LiveLogoTile = LiveLogoTile(tile, bitmap, url)
}

// parity: browse.live-tv
/**
 * Finds the best logo for each channel ([ChannelLogoSource.logos]), measures
 * it once and keeps the finished tile, in memory and on disk
 * ([LiveLogoFiles]). A tile on screen never changes: a late color is for the
 * next time its row is drawn, and what a later look finds is for the next
 * launch. Port of `LiveLogoTiles.swift`.
 *
 * Every call happens on the main thread; the slow work does not.
 */
class LiveLogoTiles private constructor(private val context: Context) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  // by size and not count: a tile is about 200 kB, so this keeps some 300. less on a phone with a small heap.
  private val cache = object : LruCache<String, LiveLogoTile>(min(64L shl 20, Runtime.getRuntime().maxMemory() / 6).toInt()) {
    override fun sizeOf(key: String, value: LiveLogoTile): Int = value.bitmap.allocationByteCount
  }
  private val inFlight = HashMap<String, Deferred<LiveLogoTile?>>()
  private val files = LiveLogoFiles(context.cacheDir)
  private val network = AndroidPrefetchNetwork(context)

  /** The channels a scroll reaches next, nearest first. */
  private class Pending(val channel: LiveChannel, val source: ChannelLogoSource, val service: JellyfinService?)
  private val upcoming = ArrayDeque<Pending>()
  private var workers = 0
  private var source = ChannelLogoSource.automatic

  /** The last of the old tiles in line for a new look. */
  private var renewal: Job? = null

  /**
   * One address for each logo file. A channel and its SD copy have the same
   * file, and a server gives it another address for each.
   */
  private val addresses = HashMap<String, String?>()

  /** The addresses that gave no picture, and when. */
  private val silent = HashMap<String, Long>()

  private val colors = LogoTile.SharedColors()

  private fun resolved(logo: LiveLogoTile, channel: LiveChannel, source: ChannelLogoSource): LiveLogoTile {
    val known = colors.count
    val tile = colors.resolve(logo.tile, channel, source)
    if (colors.count > known) saveColors()
    return if (tile === logo.tile) logo else LiveLogoTile(tile, logo.bitmap, logo.url)
  }

  /** The colors of earlier launches. A tile from the disk waits for them, so it is not gray first. */
  private val earlier = scope.async { colors.add(files.readColors()) }

  private var saving: Job? = null

  private fun saveColors() {
    // a list that loads finds many at once.
    saving?.cancel()
    saving = scope.launch {
      delay(COLORS_WAIT_MILLIS)
      earlier.await()
      withContext(NonCancellable) { files.writeColors(colors.saved) }
    }
  }

  fun cached(channel: LiveChannel, source: ChannelLogoSource): LiveLogoTile? {
    val key = key(channel, source)
    val saved = cache.get(key) ?: return null
    // Another group may have found a color since this row was last on screen.
    val logo = resolved(saved, channel, source)
    if (logo !== saved) cache.put(key, logo)
    return logo
  }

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
   * Makes the tiles that no row needs yet, for disk only, so a scroll far
   * down a new list finds them there. It ends with the job that asks.
   */
  suspend fun stock(channels: List<LiveChannel>, source: ChannelLogoSource, service: JellyfinService?) {
    // iptv-epg.org asks robots to leave its pictures alone, and a server has to ask each provider for one.
    if (source == ChannelLogoSource.server || network.isExpensive || network.isConstrained) return
    silent.values.removeAll { it < SystemClock.elapsedRealtime() - SILENCE_MILLIS }
    val (onCDN, elsewhere) = missing(channels, source, besides = silent.keys.toSet())
    coroutineScope {
      // a cdn is made for this. wikimedia wants two requests at a time at most, and imgur turns away those who hurry.
      val quick = async { stock(onCDN, source, service, Coloring.no, atOnce = 6) }
      val slow = async { stock(elsewhere, source, service, Coloring.no, atOnce = 2) }
      // a white logo also needs a picture from the server, for its color, and that can take seconds.
      stock(quick.await() + slow.await(), source, service, Coloring.patient, atOnce = 2)
    }
  }

  /** Returns the channels that still have no tile. */
  private suspend fun stock(
    channels: List<LiveChannel>,
    source: ChannelLogoSource,
    service: JellyfinService?,
    coloring: Coloring,
    atOnce: Int,
  ): List<LiveChannel> = coroutineScope {
    val waiting = channels.iterator()
    List(atOnce) {
      async {
        buildList {
          while (waiting.hasNext()) {
            val channel = waiting.next()
            if (runCatchingCancellable { look(channel, source, service, coloring) }.getOrNull() == null) add(channel)
          }
        }
      }
    }.awaitAll().flatten()
  }

  /** The channels without a tile whose logo the collections have for sure, by where it is: on the CDN or elsewhere. */
  private suspend fun missing(
    channels: List<LiveChannel>,
    source: ChannelLogoSource,
    besides: Set<String>,
  ): Pair<List<LiveChannel>, List<LiveChannel>> =
    withContext(Dispatchers.IO) {
      val new = channels.filterNot { files.has(key(it, source)) }
      // what iptv-epg has is better, and its picture comes when a row asks for it.
      val open = if (new.isEmpty()) emptySet() else EPGDirectory.shared.withoutLogo(new.map { it.identity }.toSet())
      val found = new.mapNotNull { channel ->
        ensureActive()
        if (channel.identity !in open) return@mapNotNull null
        ChannelLogoCatalog.shared.match(channel)?.takeUnless { it.isSeries || it.url in besides }?.let { channel to it.url }
      }
      val (onCDN, elsewhere) = found.partition { (_, url) -> url.startsWith("https://cdn.jsdelivr.net/") }
      onCDN.map { it.first } to elsewhere.map { it.first }
    }

  /**
   * The channel's logo. Callers for the same one share the work, and it goes
   * on when a row leaves the screen: the row is often back soon.
   */
  suspend fun tile(channel: LiveChannel, source: ChannelLogoSource, service: JellyfinService?): LiveLogoTile? {
    this.source = source
    cached(channel, source)?.let { return it }
    val key = key(channel, source)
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
    earlier.await()
    files.read(key)?.let { (saved, isDue) ->
      val logo = resolved(saved, channel, source)
      cache.put(key, logo)
      if (isDue) renew(channel, source, service)
      return logo
    }
    val found = resolved(look(channel, source, service) ?: return null, channel, source)
    cache.put(key, found)
    return found
  }

  /** Looks again for the logo of a tile that is old, for the next launch. */
  private fun renew(channel: LiveChannel, source: ChannelLogoSource, service: JellyfinService?) {
    // one at a time: a month after the first launch, every tile is old.
    val previous = renewal
    renewal = scope.launch {
      previous?.join()
      runCatchingCancellable { look(channel, source, service) }
    }
  }

  /** How long a white logo waits for the server's picture, which gives it a color. Without one it has no tile yet. */
  private enum class Coloring { no, brief, patient }

  /** Finds the logo and saves its tile. */
  private suspend fun look(
    channel: LiveChannel,
    source: ChannelLogoSource,
    service: JellyfinService?,
    coloring: Coloring = Coloring.brief,
  ): LiveLogoTile? {
    val key = key(channel, source)
    val own = channel.logos.mapNotNull { serverURL(it, service) }
    // an address that did not answer may have had a better logo.
    var isSure = true
    var listing: EPGListing? = null
    if (source != ChannelLogoSource.server) {
      // the list of a country comes from the network once a week, and the site can be down.
      val asked = scope.async { runCatchingCancellable { EPGDirectory.shared.listing(channel.identity) } }
      val known = withTimeoutOrNull(LIST_WAIT_MILLIS) { asked.await() }
      if (known != null && known.isSuccess) listing = known.getOrNull() else isSure = false
    }
    val match = if (source == ChannelLogoSource.server) null else withContext(Dispatchers.Default) { ChannelLogoCatalog.shared.match(channel) }
    // the stock takes only what the collections have: the server has to ask a provider for each of its own.
    val urls = if (coloring == Coloring.brief) source.logos(own, match, listing, channel.identity) else listOfNotNull(match?.url)
    var first: LiveLogoTile? = null
    for (url in urls) {
      // The first pass may have just failed, or another channel may share this file.
      if (coloring != Coloring.brief && silent[url]?.let { SystemClock.elapsedRealtime() - it < SILENCE_MILLIS } == true) continue
      first = tile(url)
      if (first != null) {
        silent.remove(url)
        break
      }
      isSure = false
      silent[url] = SystemClock.elapsedRealtime()
    }
    val original = first ?: return null
    val found = resolved(original, channel, source)

    val others = own.filter { it != found.url }
    if (!found.tile.isWhite || found.tile.color != original.tile.color || others.isEmpty()) {
      files.write(found, key, isSure)
      return found
    }
    if (coloring == Coloring.no) return null
    // white artwork takes the color of the server's picture. a host can need ten
    // seconds for that, and an empty tile says nothing, so a late one is for the next time.
    val colored = scope.async {
      val (candidate, answered) = color(found, others)
      val tile = resolved(candidate, channel, source)
      files.write(tile, key, isSure && answered)
      tile
    }
    if (coloring == Coloring.patient) return colored.await()
    withTimeoutOrNull(COLOR_WAIT_MILLIS) { colored.await() }?.let { return it }
    scope.launch { runCatchingCancellable { colored.await() }.onSuccess { cache.put(key, it) } }
    return found
  }

  private suspend fun tile(url: String): LiveLogoTile? = load(url)?.let { make(it) }?.from(url)

  /** White artwork on the color of the first picture that has one, and whether every picture answered. */
  private suspend fun color(white: LiveLogoTile, pictures: List<String>): Pair<LiveLogoTile, Boolean> {
    var answered = true
    for (url in pictures) {
      val picture = tile(url)
      if (picture == null) {
        answered = false
        continue
      }
      white.tile.recolored(like = picture.tile)?.let { return LiveLogoTile(it, white.bitmap, white.url) to true }
    }
    return white to answered
  }

  /** A picture for the loading screen and the lock screen, which draw a logo without its tile. */
  fun artworkURL(channel: LiveChannel, service: JellyfinService?): String? {
    // black lettering is lost there, so such a logo stays with the server's version.
    val known = cached(channel, source)?.takeUnless { it.tile.isLostOnDark }
    return known?.url ?: channel.logo?.let { serverURL(it, service) }
  }

  /** One size everywhere: large enough to see whether the file itself is sharp. */
  private fun serverURL(logo: ImageRef, service: JellyfinService?): String? {
    return addresses.getOrPut(logo.tag) { service?.imageURL(logo, maxWidth = ArtworkSize.tier(720.0)) }
  }

  /** The file's own pixels. They go into a tile and are not kept, so they never push a poster out of the image cache. */
  internal suspend fun load(url: String): Bitmap? {
    val loader = ImagePipeline.shared?.imageLoader ?: return null
    val request = ImageRequest.Builder(context)
      .data(url)
      .size(Size.ORIGINAL)
      .precision(Precision.INEXACT)
      .allowHardware(false)
      .memoryCachePolicy(CachePolicy.DISABLED)
      .build()
    return (loader.execute(request) as? SuccessResult)?.image?.toBitmap()
  }

  private suspend fun make(source: Bitmap): LiveLogoTile? = withContext(Dispatchers.Default) {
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
    private const val LIST_WAIT_MILLIS = 3_000L
    private const val COLOR_WAIT_MILLIS = 1_000L
    private const val COLORS_WAIT_MILLIS = 1_000L

    /** The stock leaves an address that gave no picture alone for this long. A row on screen asks it in any case. */
    private const val SILENCE_MILLIS = 10L * 60 * 1000

    /** Set once by `AppContainer.create`. Null in previews and JVM tests. */
    var shared: LiveLogoTiles? = null
      private set

    fun install(context: Context) {
      shared = LiveLogoTiles(context.applicationContext)
    }

    private fun key(channel: LiveChannel, source: ChannelLogoSource): String = source.tileKey(channel)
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

  /** In the cache folder, which android empties when space is short. Tiles that nobody saw for two months go once per launch. */
  private val folder: File by lazy {
    caches.listFiles { file -> file.name.startsWith("channel-tiles-") && file.name != NAME }?.forEach { it.deleteRecursively() }
    val folder = File(caches, NAME).apply { mkdirs() }
    val oldest = System.currentTimeMillis() - LIFE_MILLIS * 2
    folder.listFiles().orEmpty().map { it to it.lastModified() }.sortedByDescending { it.second }
      .forEachIndexed { index, (file, time) -> if (index >= LIMIT || time < oldest) file.delete() }
    folder
  }

  // hashed, because a key holds the server's image tag, which can be a whole address.
  private fun file(key: String): File =
    File(folder, MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) })

  fun has(key: String): Boolean = file(key).exists()

  /** A saved tile, and whether to look for its logo again. */
  suspend fun read(key: String): Pair<LiveLogoTile, Boolean>? = withContext(Dispatchers.IO) {
    runCatchingCancellable {
      val file = file(key)
      if (!file.exists()) return@runCatchingCancellable null
      DataInputStream(file.inputStream().buffered()).use { input ->
        val saved = json.decodeFromString<Saved>(input.readUTF())
        val bitmap = BitmapFactory.decodeStream(input) ?: return@use null
        bitmap.prepareToDraw()
        LiveLogoTile(saved.tile, bitmap, saved.url) to (file.lastModified() < System.currentTimeMillis() - LIFE_MILLIS)
      }
    }.getOrNull()
  }

  suspend fun write(tile: LiveLogoTile, key: String, isSure: Boolean) {
    withContext(Dispatchers.IO) {
      runCatchingCancellable {
        val file = file(key)
        // android can empty the cache folder while the app runs.
        folder.mkdirs()
        // another name first, so a reader never finds half a file.
        val part = File.createTempFile("part-", null, folder)
        DataOutputStream(part.outputStream().buffered()).use { output ->
          output.writeUTF(json.encodeToString(Saved(tile.tile, tile.url)))
          tile.bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        if (!part.renameTo(file)) {
          part.delete()
        } else if (!isSure) {
          // an earlier date, so its month ends a day from now.
          file.setLastModified(System.currentTimeMillis() + SHORT_LIFE_MILLIS - LIFE_MILLIS)
        }
      }
    }
  }

  suspend fun readColors(): Map<String, LogoTile.RGB> = withContext(Dispatchers.IO) {
    runCatchingCancellable { json.decodeFromString<Map<String, LogoTile.RGB>>(File(folder, COLORS).readText()) }.getOrNull().orEmpty()
  }

  suspend fun writeColors(colors: Map<String, LogoTile.RGB>) {
    withContext(Dispatchers.IO) {
      runCatchingCancellable {
        folder.mkdirs()
        val part = File.createTempFile("part-", null, folder)
        part.writeText(json.encodeToString(colors))
        if (!part.renameTo(File(folder, COLORS))) part.delete()
      }
    }
  }

  private companion object {
    /** The colors that white logos got from another copy of their channel. */
    const val COLORS = "colors.json"

    /** Change the number when a rule in `LogoTile`, [LiveLogoTiles], `ChannelIdentity` or `ChannelLogoCatalog` changes. */
    const val NAME = "channel-tiles-11"

    /** A channel can change its logo, so the app looks again after a month. */
    const val LIFE_MILLIS = 30L * 24 * 60 * 60 * 1000

    /** The same for a tile that a better logo may replace. */
    const val SHORT_LIFE_MILLIS = 24L * 60 * 60 * 1000
    const val LIMIT = 4000
    val json = Json { ignoreUnknownKeys = true }
  }
}
