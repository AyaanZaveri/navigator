package app.navigator.ui.components

import android.graphics.Bitmap
import coil3.ImageLoader
import coil3.Uri
import coil3.asImage
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Dimension
import coil3.size.Precision
import coil3.size.pxOrElse
import coil3.toBitmap
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A 2:3 poster cut from a landscape backdrop, for a card whose title has no
 * textless poster, ported from `PosterCrop.swift`.
 *
 * - The cut centers on the part of the picture most likely to draw the eye,
 *   so a subject off to one side stays in frame. With nothing standing out,
 *   the cut is centered. Android has no Vision saliency request, so
 *   [focus] estimates it from local contrast and color on a small copy.
 * - The crop has its own URL ([url]), so Coil caches it like any other
 *   image and [ArtworkImage] and [ProgressiveArtwork] draw it unchanged.
 *   [FetcherFactory] (registered on the app's image loader) makes it.
 */
object PosterCrop {
  const val scheme: String = "navigator-poster-crop"

  /** The URL that stands for the crop of [backdrop]. */
  fun url(backdrop: String): String? {
    if (backdrop.isBlank()) return null
    return "$scheme://crop?source=${URLEncoder.encode(backdrop, "UTF-8")}"
  }

  /** The backdrop a crop URL stands for, or null for any other URL. */
  fun source(url: String): String? {
    if (!url.startsWith("$scheme://")) return null
    val query = url.substringAfter('?', missingDelimiterValue = "")
    val value = query.split('&').firstOrNull { it.startsWith("source=") }?.substringAfter('=') ?: return null
    return URLDecoder.decode(value, "UTF-8").takeIf { it.isNotEmpty() }
  }

  /**
   * Cuts the full-height 2:3 window around the focus. An image that is
   * already 2:3 or narrower comes back as it is.
   */
  suspend fun crop(bitmap: Bitmap): Bitmap? = withContext(Dispatchers.Default) {
    if (bitmap.width <= 0 || bitmap.height <= 0) return@withContext null
    val width = bitmap.width
    val cropWidth = bitmap.height * 2 / 3
    if (cropWidth >= width) return@withContext bitmap
    val center = (focus(bitmap) ?: 0.5) * width
    val minX = min(max(center - cropWidth / 2.0, 0.0), (width - cropWidth).toDouble()).roundToInt()
    Bitmap.createBitmap(bitmap, minX, 0, cropWidth, bitmap.height)
  }

  /**
   * The horizontal middle of the busiest columns, from 0 (left) to 1, or
   * null when the picture is flat. Faces, figures and titles carry more
   * edges and color than sky, walls and blurred backgrounds.
   */
  internal fun focus(bitmap: Bitmap): Double? {
    // a 48 pixel tall copy is enough to find where the detail is.
    val height = 48
    val width = max(1, bitmap.width * height / max(1, bitmap.height))
    val small = Bitmap.createScaledBitmap(bitmap, width, height, true)
    val pixels = IntArray(width * height)
    small.getPixels(pixels, 0, width, 0, 0, width, height)
    return focus(pixels, width, height)
  }

  /** [focus] on ARGB pixels, for tests. */
  internal fun focus(pixels: IntArray, width: Int, height: Int): Double? {
    if (width < 3 || height < 3) return null
    fun luma(c: Int): Int = ((c shr 16 and 0xFF) * 54 + (c shr 8 and 0xFF) * 183 + (c and 0xFF) * 19) shr 8
    fun chroma(c: Int): Int {
      val r = c shr 16 and 0xFF
      val g = c shr 8 and 0xFF
      val b = c and 0xFF
      return maxOf(r, g, b) - minOf(r, g, b)
    }
    val columns = DoubleArray(width)
    for (y in 1 until height - 1) {
      for (x in 1 until width - 1) {
        val c = pixels[y * width + x]
        val gx = abs(luma(pixels[y * width + x + 1]) - luma(pixels[y * width + x - 1]))
        val gy = abs(luma(pixels[(y + 1) * width + x]) - luma(pixels[(y - 1) * width + x]))
        columns[x] += (gx + gy) + chroma(c) * 0.25
      }
    }
    val mean = columns.average()
    if (mean < 4) return null
    // squaring favors the clear peak over a wash of texture across the frame.
    var total = 0.0
    var weighted = 0.0
    for (x in columns.indices) {
      val energy = max(0.0, columns[x] - mean)
      val weight = energy * energy
      total += weight
      weighted += weight * (x + 0.5)
    }
    if (total <= 0) return null
    return weighted / total / width
  }

  /** Makes crop URLs on the shared Coil loader from the backdrop's disk cache. */
  class FetcherFactory : Fetcher.Factory<Uri> {
    override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
      if (data.scheme != scheme) return null
      val source = source(data.toString()) ?: return null
      return CropFetcher(source, options, imageLoader)
    }
  }

  private class CropFetcher(
    private val source: String,
    private val options: Options,
    private val imageLoader: ImageLoader,
  ) : Fetcher {
    override suspend fun fetch(): FetchResult? {
      // the backdrop only needs to be as tall as the poster the crop fills.
      val targetHeight = options.size.height.pxOrElse { 1280 }
      val request = ImageRequest.Builder(options.context)
        .data(source)
        .size(Dimension.Undefined, Dimension(max(targetHeight, 1)))
        .precision(Precision.INEXACT)
        .allowHardware(false)
        // only the crop is kept in memory; the whole backdrop stays on disk.
        .memoryCachePolicy(CachePolicy.DISABLED)
        .build()
      val result = imageLoader.execute(request) as? SuccessResult ?: return null
      val cropped = crop(result.image.toBitmap()) ?: return null
      return ImageFetchResult(cropped.asImage(), isSampled = true, dataSource = result.dataSource)
    }
  }
}
