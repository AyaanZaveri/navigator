package app.navigator.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.DpSize
import app.navigator.core.Wordmark
import app.navigator.core.WordmarkAnalysis
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/** One decoded image and whether it came from a cache. Only cold images fade in. */
class LoadedImage(val image: ImageBitmap, val fromCache: Boolean)

/**
 * Decoded artwork, blur derivatives and wordmark measurements on top of the
 * shared Coil loader, ported from `ImagePipeline.swift`. A re-created view
 * (a rail cell after a resize, a page after Back) shows its artwork on the
 * first frame. Network, decoding, blurring and measuring run off the main
 * thread.
 *
 * [AppContainer.create][app.navigator.AppContainer.create] installs [shared].
 * It is null in previews and JVM tests, where callers skip loading.
 */
class ImagePipeline(private val context: Context, val imageLoader: ImageLoader) {
  // derivatives live in their own small caches so a screen of backdrops never evicts them.
  private val blurs = object : LruCache<String, Bitmap>(BLUR_CACHE_BYTES) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
  }
  private val wordmarks = LruCache<String, WordmarkAnalysis>(WORDMARK_CACHE_COUNT)
  private val inFlight = ConcurrentHashMap<String, Deferred<Any?>>()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  /** The decoded image for [url] when it is already in memory. */
  fun cached(url: String): ImageBitmap? =
    imageLoader.memoryCache?.get(MemoryCache.Key(url))?.image?.toBitmap()?.asImageBitmap()

  /** True when [url] is decoded in memory, so it can draw on the first frame. */
  fun isCached(url: String): Boolean = imageLoader.memoryCache?.get(MemoryCache.Key(url)) != null

  /**
   * Downloads [url] to the disk cache. Coil always decodes, so this asks
   * for a tiny sampled copy and keeps nothing in memory: a later full load
   * is a fast disk hit.
   */
  suspend fun download(url: String) {
    val request = ImageRequest.Builder(context)
      .data(url)
      .size(64, 64)
      .precision(Precision.INEXACT)
      .memoryCachePolicy(CachePolicy.DISABLED)
      .build()
    imageLoader.execute(request)
  }

  /** Loads and decodes one image at its full size. Returns null on any failure. */
  suspend fun load(url: String): LoadedImage? {
    // the url is the memory key everywhere, so ArtworkImage and this agree.
    val request = ImageRequest.Builder(context).data(url).memoryCacheKey(url).build()
    val result = imageLoader.execute(request) as? SuccessResult ?: return null
    return LoadedImage(result.image.toBitmap().asImageBitmap(), fromCache = result.dataSource != DataSource.NETWORK)
  }

  /** The decoded image, or null on failure. */
  suspend fun image(url: String): ImageBitmap? = load(url)?.image

  /** The measurement of a logo already analyzed, without work. */
  fun cachedWordmark(url: String): WordmarkAnalysis? = wordmarks.get(url)

  /** Measures a logo's visible ink and color once per URL. */
  suspend fun wordmark(url: String): WordmarkAnalysis? {
    wordmarks.get(url)?.let { return it }
    @Suppress("UNCHECKED_CAST")
    val task = inFlight.getOrPut("wordmark|$url") {
      scope.async {
        // a software copy at most 400 by 400, the size mobile measures.
        val request = ImageRequest.Builder(context)
          .data(url)
          .size(MEASURE_SIDE, MEASURE_SIDE)
          .scale(Scale.FIT)
          .precision(Precision.INEXACT)
          .allowHardware(false)
          .memoryCachePolicy(CachePolicy.DISABLED)
          .build()
        val result = imageLoader.execute(request) as? SuccessResult ?: return@async null
        analyze(result.image.toBitmap())?.also { wordmarks.put(url, it) }
      }
    } as Deferred<WordmarkAnalysis?>
    return try {
      task.await()
    } finally {
      inFlight.remove("wordmark|$url", task)
    }
  }

  /** The blurred copy for a frame, when it is already in memory. */
  fun cachedBlur(url: String, sigma: Float, frame: DpSize, density: Float): ImageBitmap? =
    blurs.get(blurKey(url, sigma, frame, density))?.asImageBitmap()

  /**
   * A blurred copy of [url] for progressive blur. [sigma] is in dp at the
   * width the whole image draws when it fills [frame]. The copy is at most
   * 640 pixels wide, and smaller for large blurs, so it is cheap to keep,
   * but at least a third of the width it draws at ([workingScale]).
   */
  suspend fun blurred(url: String, sigma: Float, frame: DpSize, density: Float): ImageBitmap? {
    val key = blurKey(url, sigma, frame, density)
    blurs.get(key)?.let { return it.asImageBitmap() }
    @Suppress("UNCHECKED_CAST")
    val task = inFlight.getOrPut("blur|$key") {
      scope.async {
        val request = ImageRequest.Builder(context)
          .data(url)
          .size(DERIVATIVE_WIDTH, DERIVATIVE_WIDTH)
          .scale(Scale.FIT)
          .precision(Precision.INEXACT)
          .allowHardware(false)
          .memoryCachePolicy(CachePolicy.DISABLED)
          .build()
        val result = imageLoader.execute(request) as? SuccessResult ?: return@async null
        val source = result.image.toBitmap()
        val blurred = blur(source, sigma, frame, density) ?: return@async null
        blurs.put(key, blurred)
        blurred
      }
    } as Deferred<Bitmap?>
    return try {
      task.await()?.asImageBitmap()
    } finally {
      inFlight.remove("blur|$key", task)
    }
  }

  companion object {
    /** Set once by `AppContainer.create`. Null in previews and JVM tests. */
    @Volatile
    var shared: ImagePipeline? = null
      private set

    fun install(pipeline: ImagePipeline) {
      shared = pipeline
    }

    private const val BLUR_CACHE_BYTES = 32 shl 20
    private const val WORDMARK_CACHE_COUNT = 800
    private const val MEASURE_SIDE = 400
    private const val DERIVATIVE_WIDTH = 640

    /** Frame sizes round to a 160dp bucket so live resizing reuses one derivative per size class. */
    fun bucket(value: Float): Float = max(160f, (value / 160f).roundToInt() * 160f)

    private fun blurKey(url: String, sigma: Float, frame: DpSize, density: Float): String =
      "$url|$sigma|${bucket(frame.width.value)}x${bucket(frame.height.value)}|$density"

    /** Premultiplied RGBA bytes for `Wordmark.analyze`, from at most 400 by 400 pixels. */
    internal suspend fun analyze(bitmap: Bitmap): WordmarkAnalysis? = withContext(Dispatchers.Default) {
      var source = bitmap
      if (source.width * source.height > Wordmark.maxMeasuredPixels) {
        val scale = sqrt(Wordmark.maxMeasuredPixels.toDouble() / (source.width * source.height))
        source = Bitmap.createScaledBitmap(
          source,
          max(1, (source.width * scale).toInt()),
          max(1, (source.height * scale).toInt()),
          true,
        )
      }
      val width = source.width
      val height = source.height
      val pixels = IntArray(width * height)
      source.getPixels(pixels, 0, width, 0, 0, width, height)
      val rgba = ByteArray(width * height * 4)
      for (index in pixels.indices) {
        val color = pixels[index]
        val alpha = color ushr 24
        // getPixels gives straight alpha; the core measure expects premultiplied bytes.
        rgba[index * 4] = ((color shr 16 and 0xFF) * alpha / 255).toByte()
        rgba[index * 4 + 1] = ((color shr 8 and 0xFF) * alpha / 255).toByte()
        rgba[index * 4 + 2] = ((color and 0xFF) * alpha / 255).toByte()
        rgba[index * 4 + 3] = alpha.toByte()
      }
      Wordmark.analyze(rgba, width, height)
    }

    /**
     * Blurs [source] for a frame: the sigma in source pixels follows the
     * width the image fills at, then the copy shrinks until that sigma is
     * small, so three box passes stay cheap, but never below a third of the
     * width it draws at, so the stretch back up stays smooth.
     */
    internal suspend fun blur(source: Bitmap, sigma: Float, frame: DpSize, density: Float): Bitmap? =
      withContext(Dispatchers.Default) {
        if (source.width <= 0 || source.height <= 0) return@withContext null
        val (shrink, sigmaPixels) = workingScale(source.width, source.height, sigma, frame, density)
        val width = max(1, (source.width * shrink).roundToInt())
        val height = max(1, (source.height * shrink).roundToInt())
        val working = Bitmap.createScaledBitmap(source, width, height, true).copy(Bitmap.Config.ARGB_8888, true)
        val pixels = IntArray(width * height)
        working.getPixels(pixels, 0, width, 0, 0, width, height)
        boxBlur(pixels, width, height, sigmaPixels * shrink)
        working.setPixels(pixels, 0, width, 0, 0, width, height)
        working
      }

    /**
     * How far a blur source shrinks before blurring, and the blur's sigma in
     * the source's pixels, for a copy that fills [frame].
     */
    internal fun workingScale(sourceWidth: Int, sourceHeight: Int, sigma: Float, frame: DpSize, density: Float): Pair<Float, Float> {
      val frameWidth = bucket(frame.width.value) * density
      val frameHeight = bucket(frame.height.value) * density
      // a fill-mode image draws at least as wide as the frame, wider for a tall frame.
      val drawnWidth = max(frameWidth, frameHeight * sourceWidth / sourceHeight)
      val sigmaPixels = sigma * density * sourceWidth / max(1f, drawnWidth)
      // shrinking makes a wide blur cheap, but the copy is drawn stretched back over the frame
      // with bilinear filtering, which shows each pixel as a soft square once it is stretched far.
      // a poster's 20-point plane shrank to about 35 pixels and drew 14 times larger, a visible
      // grid. so keep the copy at least a third of its drawn width: 3x stretches stay smooth.
      val floor = drawnWidth / MAX_STRETCH / sourceWidth
      return min(1f, max(MAX_WORKING_SIGMA / max(0.01f, sigmaPixels), floor)) to sigmaPixels
    }

    private const val MAX_WORKING_SIGMA = 2.5f
    // the most a blurred copy is stretched when drawn.
    private const val MAX_STRETCH = 3f

    /** Three box passes per axis approximate a Gaussian of [sigma] pixels. */
    internal fun boxBlur(pixels: IntArray, width: Int, height: Int, sigma: Float) {
      if (sigma < 0.5f) return
      // box width for three passes: sigma^2 = 3 * (w^2 - 1) / 12.
      val radius = max(1, ((sqrt(4.0 * sigma * sigma + 1) - 1) / 2).roundToInt())
      val scratch = IntArray(pixels.size)
      repeat(3) {
        pass(pixels, scratch, width, height, radius, horizontal = true)
        pass(scratch, pixels, width, height, radius, horizontal = false)
      }
    }

    private fun pass(from: IntArray, to: IntArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
      val lines = if (horizontal) height else width
      val length = if (horizontal) width else height
      val span = radius * 2 + 1
      for (line in 0 until lines) {
        fun at(i: Int): Int {
          val clamped = i.coerceIn(0, length - 1)
          return if (horizontal) from[line * width + clamped] else from[clamped * width + line]
        }
        var a = 0
        var r = 0
        var g = 0
        var b = 0
        for (i in -radius..radius) {
          val c = at(i)
          a += c ushr 24
          r += c shr 16 and 0xFF
          g += c shr 8 and 0xFF
          b += c and 0xFF
        }
        for (i in 0 until length) {
          val out = (a / span shl 24) or (r / span shl 16) or (g / span shl 8) or (b / span)
          if (horizontal) to[line * width + i] = out else to[i * width + line] = out
          val add = at(i + radius + 1)
          val drop = at(i - radius)
          a += (add ushr 24) - (drop ushr 24)
          r += (add shr 16 and 0xFF) - (drop shr 16 and 0xFF)
          g += (add shr 8 and 0xFF) - (drop shr 8 and 0xFF)
          b += (add and 0xFF) - (drop and 0xFF)
        }
      }
    }
  }
}
