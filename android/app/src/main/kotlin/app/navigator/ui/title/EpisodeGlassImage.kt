package app.navigator.ui.title

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import app.navigator.core.EpisodeGlass
import app.navigator.core.runCatchingCancellable
import app.navigator.ui.components.ImagePipeline
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The frosted episode card background (`mobile/lib/episode-glass.ts`),
 * ported from `EpisodeGlassImage.swift`: the still fitted to its 16:9 frame
 * at the top of the card, its last row extended down the card, then six
 * masked Gaussian passes that each sample the previous composite. The
 * neutral veil is drawn over it as a gradient so its stops stay exact.
 */
class EpisodeGlassMaterial(val image: ImageBitmap, val veil: EpisodeGlass.Veil)

/**
 * Rendered glass by still and card size. Concurrent requests share work.
 * Swift uses Core Image; the masks here are vertical gradients, so the
 * passes blend whole rows of a software bitmap, and the blur is the shared
 * three-pass box blur ([ImagePipeline.boxBlur]). All calls run on the main
 * thread; rendering runs on [Dispatchers.Default].
 */
object EpisodeGlassCache {
  /**
   * By bytes, not count: a card is about a megabyte, and the swift NSCache
   * also yields to memory pressure. An eighth of the heap, from 24 to 48 MB,
   * holds a whole season of 20 to 40 cards, so [EpisodeGlassWarmer] can
   * render it before it scrolls in.
   */
  val capacityBytes: Int = (Runtime.getRuntime().maxMemory() / 8).coerceIn(24L shl 20, 48L shl 20).toInt()

  private val materials = object : LruCache<String, EpisodeGlassMaterial>(capacityBytes) {
    override fun sizeOf(key: String, value: EpisodeGlassMaterial): Int = value.image.width * value.image.height * 4
  }
  private val inFlight = HashMap<String, Deferred<EpisodeGlassMaterial?>>()
  private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

  fun key(url: String, width: Dp, height: Dp, imageHeight: Dp): String =
    "$url|${width.value.toInt()}x${height.value.toInt()}|${imageHeight.value.toInt()}"

  fun cached(url: String, width: Dp, height: Dp, imageHeight: Dp): EpisodeGlassMaterial? = materials.get(key(url, width, height, imageHeight))

  /**
   * The material for a still drawn on a card [width] by [height] whose
   * sharp still is [imageHeight] tall. [contentStart] is where the copy
   * starts, as a share of the card height.
   */
  suspend fun material(url: String, width: Dp, height: Dp, imageHeight: Dp, contentStart: Double, density: Float): EpisodeGlassMaterial? {
    val key = key(url, width, height, imageHeight)
    materials.get(key)?.let { return it }
    val pipeline = ImagePipeline.shared ?: return null
    val task = inFlight.getOrPut(key) {
      scope.async {
        val source = pipeline.image(url) ?: return@async null
        render(source, width.value, height.value, imageHeight.value, contentStart, density)
          ?.also { materials.put(key, it) }
      }
    }
    return try {
      task.await()
    } finally {
      inFlight.remove(key)
    }
  }

  private suspend fun render(
    source: ImageBitmap,
    cardWidth: Float,
    cardHeight: Float,
    imageHeight: Float,
    contentStart: Double,
    density: Float,
  ): EpisodeGlassMaterial? = withContext(Dispatchers.Default) {
    runCatchingCancellable { renderNow(source.asAndroidBitmap(), cardWidth, cardHeight, imageHeight, contentStart, density) }.getOrNull()
  }

  private fun renderNow(input: Bitmap, cardWidth: Float, cardHeight: Float, imageHeight: Float, contentStart: Double, density: Float): EpisodeGlassMaterial? {
    if (input.width <= 1 || input.height <= 1 || cardWidth <= 0 || cardHeight <= imageHeight) return null
    // a hardware bitmap cannot be drawn into a software canvas.
    val source = if (input.config == Bitmap.Config.HARDWARE) input.copy(Bitmap.Config.ARGB_8888, false) else input
    // at most 2x and 520 pixels wide: the still's sharp detail sits above the blur, and the lower card only needs soft color.
    // EpisodeGlassWarmer.materialBytes uses the same scale.
    val pixelScale = minOf(density, 2f, 520f / cardWidth)
    val width = max(1, (cardWidth * pixelScale).roundToInt())
    val height = max(2, (cardHeight * pixelScale).roundToInt())
    val stillHeight = (imageHeight * pixelScale).roundToInt().coerceIn(1, height - 1)

    // fill the still's frame (aspect fill, centered), at the top.
    val still = Bitmap.createBitmap(width, stillHeight, Bitmap.Config.ARGB_8888)
    val fill = max(width.toFloat() / source.width, stillHeight.toFloat() / source.height)
    val cropWidth = (width / fill).roundToInt().coerceIn(1, source.width)
    val cropHeight = (stillHeight / fill).roundToInt().coerceIn(1, source.height)
    val left = (source.width - cropWidth) / 2
    val top = (source.height - cropHeight) / 2
    Canvas(still).drawBitmap(
      source,
      Rect(left, top, left + cropWidth, top + cropHeight),
      Rect(0, 0, width, stillHeight),
      Paint(Paint.FILTER_BITMAP_FLAG),
    )
    val stillPixels = IntArray(width * stillHeight)
    still.getPixels(stillPixels, 0, width, 0, 0, width, stillHeight)

    // repeating the still's last row down the card, as clamping to extent does.
    var composite = IntArray(width * height)
    System.arraycopy(stillPixels, 0, composite, 0, stillPixels.size)
    val lastRow = (stillHeight - 1) * width
    for (y in stillHeight until height) System.arraycopy(stillPixels, lastRow, composite, y * width, width)

    val imageEnd = stillHeight.toDouble() / height
    for (layer in EpisodeGlass.layers) {
      val blurred = composite.copyOf()
      ImagePipeline.boxBlur(blurred, width, height, (layer.sigma * width / EpisodeGlass.referenceWidth).toFloat())
      saturate(blurred, layer.saturation)
      val start = EpisodeGlass.position(layer.start, imageEnd = imageEnd)
      val end = EpisodeGlass.position(layer.end, imageEnd = imageEnd)
      // clear above start, opaque below end, linear between.
      val next = composite.copyOf()
      for (y in 0 until height) {
        val position = (y + 0.5) / height
        val mask = ((position - start) / max(1e-6, end - start)).coerceIn(0.0, 1.0)
        if (mask <= 0.0) continue
        val row = y * width
        if (mask >= 1.0) {
          System.arraycopy(blurred, row, next, row, width)
        } else {
          for (x in row until row + width) next[x] = mix(composite[x], blurred[x], mask)
        }
      }
      composite = next
    }

    val output = Bitmap.createBitmap(composite, width, height, Bitmap.Config.ARGB_8888)
    val rows = brightnessRows(still)
    val start = contentStart.coerceIn(0.12, 0.70)
    val stillStart = min(1.0, start / max(0.12, imageEnd))
    val veil = EpisodeGlass.veil(lowerPeak = EpisodeGlass.lowerPeak(rows = rows, contentStart = stillStart))
    return EpisodeGlassMaterial(output.asImageBitmap(), veil)
  }

  /** Core Image's `CIColorControls` saturation, with its luma weights. */
  private fun saturate(pixels: IntArray, saturation: Double) {
    if (saturation == 1.0) return
    for (i in pixels.indices) {
      val c = pixels[i]
      val r = c shr 16 and 0xFF
      val g = c shr 8 and 0xFF
      val b = c and 0xFF
      val luma = 0.2125 * r + 0.7154 * g + 0.0721 * b
      fun channel(v: Int): Int = (luma + (v - luma) * saturation).roundToInt().coerceIn(0, 255)
      pixels[i] = (c and 0xFF000000.toInt()) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }
  }

  private fun mix(a: Int, b: Int, t: Double): Int {
    fun lerp(shift: Int): Int {
      val x = a shr shift and 0xFF
      val y = b shr shift and 0xFF
      return (x + (y - x) * t).roundToInt().coerceIn(0, 255) shl shift
    }
    return lerp(24) or lerp(16) or lerp(8) or lerp(0)
  }

  /** Sixteen averaged RGB rows of the still, top to bottom, each channel from 0 to 1. */
  private fun brightnessRows(still: Bitmap): List<List<Double>> {
    val small = Bitmap.createScaledBitmap(still, 8, 16, true)
    val pixels = IntArray(8 * 16)
    small.getPixels(pixels, 0, 8, 0, 0, 8, 16)
    return (0 until 16).map { row ->
      val sums = DoubleArray(3)
      for (x in 0 until 8) {
        val c = pixels[row * 8 + x]
        sums[0] += (c shr 16 and 0xFF).toDouble()
        sums[1] += (c shr 8 and 0xFF).toDouble()
        sums[2] += (c and 0xFF).toDouble()
      }
      sums.map { it / 8 / 255 }
    }
  }
}

/**
 * Renders a season's episode glass before the cards scroll in, so each card
 * shows its still and glass on its first frame. Web requests every card's
 * glass at once, nearest the focused card first (`season-episodes.tsx`);
 * this does the same in a small pool.
 *
 * - The cards nearest [focus] go first, then outward, favoring the cards to
 *   the right, which a swipe reveals next.
 * - It renders only as many cards as the cache holds with room to spare,
 *   so warming never evicts the cards on screen. The stills past that are
 *   downloaded to the disk cache, so their glass waits for a disk decode
 *   and a render, not the network.
 * - Rendering runs on [Dispatchers.Default]; every call here runs on the
 *   main thread, as [EpisodeGlassCache] requires.
 */
object EpisodeGlassWarmer {
  /** Glass renders at once. Each is six blur passes, so two keep the cores free for scrolling. */
  private const val PARALLEL_RENDERS = 2

  /** Disk downloads at once, for the stills past the cache's room. */
  private const val PARALLEL_DOWNLOADS = 4

  /** The order to warm [count] cards in: [focus] first, then outward, right before left. */
  fun order(count: Int, focus: Int): List<Int> {
    if (count <= 0) return emptyList()
    val start = focus.coerceIn(0, count - 1)
    val order = ArrayList<Int>(count)
    order += start
    var step = 1
    while (order.size < count) {
      if (start + step < count) order += start + step
      if (start - step >= 0) order += start - step
      step += 1
    }
    return order
  }

  /** The bytes of one rendered card, as [EpisodeGlassCache] sizes it. */
  fun materialBytes(cardWidth: Float, cardHeight: Float, density: Float): Int {
    if (cardWidth <= 0f || cardHeight <= 0f) return 0
    val pixelScale = minOf(density, 2f, 520f / cardWidth)
    return max(1, (cardWidth * pixelScale).roundToInt()) * max(2, (cardHeight * pixelScale).roundToInt()) * 4
  }

  /** How many cards of [materialBytes] to render ahead: three quarters of [capacityBytes], at least the few on screen. */
  fun budget(capacityBytes: Int, materialBytes: Int): Int {
    if (materialBytes <= 0) return 0
    return max(4, (capacityBytes.toLong() * 3 / 4 / materialBytes).toInt())
  }

  /**
   * Warms [stills] (one per card, in rail order; null for a card with no
   * still) for cards [width] by [height] whose sharp still is [imageHeight]
   * tall. Cancelling stops new work; a render already started finishes and
   * is cached.
   */
  suspend fun warm(
    stills: List<String?>,
    focus: Int,
    width: Dp,
    height: Dp,
    imageHeight: Dp,
    contentStart: Double,
    density: Float,
  ) {
    val pipeline = ImagePipeline.shared ?: return
    val ordered = order(stills.size, focus).mapNotNull { stills[it] }.distinct()
    if (ordered.isEmpty()) return
    val budget = budget(EpisodeGlassCache.capacityBytes, materialBytes(width.value, height.value, density))
    val rendered = ordered.take(budget).filter { EpisodeGlassCache.cached(it, width, height, imageHeight) == null }
    val downloaded = ordered.drop(budget).filter { !pipeline.isCached(it) }
    coroutineScope {
      val renders = Channel<String>(Channel.UNLIMITED)
      rendered.forEach { renders.trySend(it) }
      renders.close()
      repeat(PARALLEL_RENDERS) {
        launch {
          for (url in renders) {
            runCatchingCancellable { EpisodeGlassCache.material(url, width, height, imageHeight, contentStart, density) }
          }
        }
      }
      val downloads = Channel<String>(Channel.UNLIMITED)
      downloaded.forEach { downloads.trySend(it) }
      downloads.close()
      repeat(PARALLEL_DOWNLOADS) {
        launch { for (url in downloads) runCatchingCancellable { pipeline.download(url) } }
      }
    }
  }
}
