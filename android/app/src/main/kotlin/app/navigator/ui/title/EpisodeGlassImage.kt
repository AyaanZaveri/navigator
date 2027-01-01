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
import kotlin.math.ceil
import kotlin.math.floor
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
 * Swift uses Core Image; [EpisodeGlassRenderer] blurs plain pixels here with
 * the shared three-pass box blur ([ImagePipeline.boxBlur]). All calls run on
 * the main thread; rendering runs on [Dispatchers.Default].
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

    val composite = EpisodeGlassRenderer.composite(stillPixels, width = width, stillHeight = stillHeight, height = height)
    val imageEnd = stillHeight.toDouble() / height
    val output = Bitmap.createBitmap(composite, width, height, Bitmap.Config.ARGB_8888)
    val rows = brightnessRows(still)
    val start = contentStart.coerceIn(0.12, 0.70)
    val stillStart = min(1.0, start / max(0.12, imageEnd))
    val veil = EpisodeGlass.veil(lowerPeak = EpisodeGlass.lowerPeak(rows = rows, contentStart = stillStart))
    return EpisodeGlassMaterial(output.asImageBitmap(), veil)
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
 * The six blur passes on plain pixels. Core Image runs them on the GPU in a
 * few milliseconds; on the CPU they were most of a card's wait, so each pass
 * here does only the work that shows:
 *
 * - A pass changes nothing above its mask, so it reads and writes only the
 *   rows from there down.
 * - A wide blur has no fine detail, so it runs on a copy 2 to 16 times
 *   smaller and is scaled back up smoothly.
 */
internal object EpisodeGlassRenderer {
  /** The still's pixels, its last row repeated down the card, then the passes. */
  fun composite(still: IntArray, width: Int, stillHeight: Int, height: Int): IntArray {
    // repeating the still's last row down the card, as clamping to extent does.
    val composite = IntArray(width * height)
    System.arraycopy(still, 0, composite, 0, width * stillHeight)
    val lastRow = (stillHeight - 1) * width
    for (y in stillHeight until height) System.arraycopy(still, lastRow, composite, y * width, width)
    val imageEnd = stillHeight.toDouble() / height
    for (layer in EpisodeGlass.layers) {
      blend(
        composite,
        width = width,
        height = height,
        sigma = layer.sigma * width / EpisodeGlass.referenceWidth,
        saturation = layer.saturation,
        start = EpisodeGlass.position(layer.start, imageEnd = imageEnd) * height,
        end = EpisodeGlass.position(layer.end, imageEnd = imageEnd) * height,
      )
    }
    return composite
  }

  /** How many times smaller a blur of [sigma] pixels runs. The small blur keeps at least 4 pixels of sigma, so it stays smooth. */
  fun shrink(sigma: Double): Int {
    var factor = 1
    while (factor < 16 && sigma / (factor * 2) >= 4) factor *= 2
    return factor
  }

  /** Blurs [pixels] and draws the result over them: clear above row [start], opaque below row [end], linear between. */
  private fun blend(pixels: IntArray, width: Int, height: Int, sigma: Double, saturation: Double, start: Double, end: Double) {
    val firstRow = floor(start - 0.5).toInt().coerceIn(0, height)
    if (firstRow >= height) return
    val factor = shrink(sigma)
    // the blur reaches three sigma above the first row it draws.
    val top = max(0, firstRow - ceil(sigma * 3).toInt())
    val smallWidth = (width + factor - 1) / factor
    val smallHeight = (height - top + factor - 1) / factor
    val small = shrunk(pixels, width, height, top, factor, smallWidth, smallHeight)
    ImagePipeline.boxBlur(small, smallWidth, smallHeight, (sigma / factor).toFloat())
    saturate(small, saturation)

    val upper = IntArray(width * 3)
    val lower = IntArray(width * 3)
    var upperRow = -1
    for (y in firstRow until height) {
      val mask = ((y + 0.5 - start) / max(1e-6, end - start)).coerceIn(0.0, 1.0)
      if (mask <= 0.0) continue
      // the pixel's center in the small copy's rows.
      val position = ((y - top + 0.5) / factor - 0.5).coerceIn(0.0, smallHeight - 1.0)
      val row = position.toInt()
      if (row != upperRow) {
        widen(small, smallWidth, row, factor, upper, width)
        widen(small, smallWidth, min(row + 1, smallHeight - 1), factor, lower, width)
        upperRow = row
      }
      val down = ((position - row) * ONE).roundToInt()
      val weight = (mask * ONE).roundToInt()
      val offset = y * width
      for (x in 0 until width) {
        val at = x * 3
        val old = pixels[offset + x]
        val r = channel(old shr 16 and 0xFF, upper[at], lower[at], down, weight)
        val g = channel(old shr 8 and 0xFF, upper[at + 1], lower[at + 1], down, weight)
        val b = channel(old and 0xFF, upper[at + 2], lower[at + 2], down, weight)
        pixels[offset + x] = OPAQUE or (r shl 16) or (g shl 8) or b
      }
    }
  }

  /** One channel: the blur between two widened rows, then mixed over [old] by [weight]. Rows carry 8 bits of fraction. */
  private fun channel(old: Int, upper: Int, lower: Int, down: Int, weight: Int): Int {
    val blurred = upper + ((lower - upper) * down shr 8)
    val base = old shl 8
    return base + ((blurred - base) * weight shr 8) + 128 shr 8
  }

  /** The rows of [pixels] from [top] down, averaged in blocks of [factor]. */
  private fun shrunk(pixels: IntArray, width: Int, height: Int, top: Int, factor: Int, smallWidth: Int, smallHeight: Int): IntArray {
    if (factor == 1) return pixels.copyOfRange(top * width, height * width)
    val small = IntArray(smallWidth * smallHeight)
    for (sy in 0 until smallHeight) {
      val y0 = top + sy * factor
      val y1 = min(y0 + factor, height)
      for (sx in 0 until smallWidth) {
        val x0 = sx * factor
        val x1 = min(x0 + factor, width)
        var r = 0
        var g = 0
        var b = 0
        for (y in y0 until y1) {
          for (i in y * width + x0 until y * width + x1) {
            val c = pixels[i]
            r += c shr 16 and 0xFF
            g += c shr 8 and 0xFF
            b += c and 0xFF
          }
        }
        val count = (y1 - y0) * (x1 - x0)
        val half = count / 2
        small[sy * smallWidth + sx] = OPAQUE or ((r + half) / count shl 16) or ((g + half) / count shl 8) or ((b + half) / count)
      }
    }
    return small
  }

  /** Row [row] of the small copy at the full [width], three channels per pixel with 8 bits of fraction. */
  private fun widen(small: IntArray, smallWidth: Int, row: Int, factor: Int, into: IntArray, width: Int) {
    val offset = row * smallWidth
    for (x in 0 until width) {
      val position = ((x + 0.5f) / factor - 0.5f).coerceIn(0f, smallWidth - 1f)
      val left = position.toInt()
      val across = ((position - left) * ONE).roundToInt()
      val a = small[offset + left]
      val b = small[offset + min(left + 1, smallWidth - 1)]
      into[x * 3] = (a shr 16 and 0xFF) * (ONE - across) + (b shr 16 and 0xFF) * across
      into[x * 3 + 1] = (a shr 8 and 0xFF) * (ONE - across) + (b shr 8 and 0xFF) * across
      into[x * 3 + 2] = (a and 0xFF) * (ONE - across) + (b and 0xFF) * across
    }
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
      pixels[i] = (c and OPAQUE) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }
  }

  private const val ONE = 256
  private const val OPAQUE = 0xFF shl 24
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
