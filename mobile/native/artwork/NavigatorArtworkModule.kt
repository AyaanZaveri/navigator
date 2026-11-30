package app.navigator.mobile.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A static, off-main-thread artwork compositor. Nothing here depends on a
 * live View, private platform filters, GPU readback or the Android blur API. */
class NavigatorArtworkModule : Module() {
  override fun definition() = ModuleDefinition {
    Name("NavigatorArtwork")

    AsyncFunction("render") { sourcePath: String, specJSON: String, cacheKey: String, bypassCache: Boolean ->
      val context = appContext.reactContext ?: throw IllegalStateException("Artwork renderer context is unavailable.")
      // Expo's AsyncFunction runs off the UI thread. Serialize these bounded
      // allocations to avoid several large hero and episode buffers at once.
      synchronized(renderLock) {
        renderArtwork(context.cacheDir, sourcePath, specJSON, cacheKey, bypassCache)
      }
    }
  }

  companion object {
    private val renderLock = Any()
  }
}

private const val MAX_WIDTH = 1280
private const val MAX_HEIGHT = 1024
private const val MAX_PIXELS = 1_048_576
private const val MAX_SOURCE_BYTES = 64L * 1024 * 1024
private const val MAX_SOURCE_PIXELS = 8_388_608L
private const val MAX_CACHE_BYTES = 64L * 1024 * 1024
private const val MAX_CACHE_COUNT = 120
private const val CACHE_VERSION = "v1"
private const val REFERENCE_IMAGE_END = (393.0 * 9 / 16) / 368

private data class BlurPlane(val sigma: Double, val start: Double, val end: Double, val saturation: Double)

private data class RenderSpec(
  val width: Int,
  val height: Int,
  val imageEnd: Double,
  val positionX: Double,
  val positionY: Double,
  val layers: List<BlurPlane>,
  val sequential: Boolean,
  val softMask: Boolean,
  val episodeTint: Boolean
) {
  val stillHeight: Int get() = (height * imageEnd).roundToInt().coerceIn(1, height)

  companion object {
    private fun JSONObject.number(key: String, range: ClosedFloatingPointRange<Double>): Double {
      val value = getDouble(key)
      require(value.isFinite() && value in range) { "Invalid artwork $key." }
      return value
    }

    fun parse(json: String): RenderSpec {
      require(json.length <= 16_384) { "Artwork specification is too large." }
      val obj = JSONObject(json)
      val width = obj.getInt("width")
      val height = obj.getInt("height")
      require(width in 1..MAX_WIDTH && height in 1..MAX_HEIGHT && width.toLong() * height <= MAX_PIXELS) {
        "Artwork output dimensions exceed the renderer limit."
      }
      val planes = obj.getJSONArray("layers")
      require(planes.length() <= 8) { "Too many artwork blur planes." }
      return RenderSpec(width, height, obj.number("imageEnd", 0.12..1.0),
        obj.number("positionX", 0.0..1.0), obj.number("positionY", 0.0..1.0),
        List(planes.length()) { index ->
          val layer = planes.getJSONObject(index)
          val start = layer.number("start", 0.0..1.0)
          val end = layer.number("end", 0.0..1.0)
          require(end > start) { "Artwork mask end must follow its start." }
          BlurPlane(layer.number("sigma", 0.0..256.0), start, end, layer.number("saturation", 0.0..2.0))
        }, obj.getBoolean("sequential"), obj.getBoolean("softMask"), obj.getBoolean("episodeTint"))
    }
  }
}

private fun sourceFile(sourcePath: String): File {
  val raw = if (sourcePath.startsWith("file:")) {
    val uri = Uri.parse(sourcePath)
    require(uri.scheme == "file" && uri.authority.isNullOrEmpty()) { "Artwork source must be a local file." }
    uri.path ?: throw IllegalArgumentException("Artwork file path is missing.")
  } else sourcePath
  require(raw.startsWith('/')) { "Artwork source must be an absolute local path." }
  val file = File(raw).canonicalFile
  require(file.isFile && file.length() in 1..MAX_SOURCE_BYTES) { "Artwork source is unavailable or too large." }
  return file
}

private fun cacheName(key: String, specJSON: String, source: File): String {
  require(key.length in 1..128 && key.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }) {
    "Invalid artwork cache key."
  }
  val digest = MessageDigest.getInstance("SHA-256")
    .digest("$CACHE_VERSION\u0000$key\u0000$specJSON\u0000${source.path}\u0000${source.length()}\u0000${source.lastModified()}".toByteArray(Charsets.UTF_8))
  return digest.joinToString("") { "%02x".format(it.toInt() and 255) }
}

private fun elapsedMs(start: Long) = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0

private fun renderArtwork(cacheRoot: File, sourcePath: String, specJSON: String, cacheKey: String, bypassCache: Boolean): Map<String, Any> {
  val start = SystemClock.elapsedRealtimeNanos()
  val source = sourceFile(sourcePath)
  val spec = RenderSpec.parse(specJSON)
  val name = cacheName(cacheKey, specJSON, source)
  val directory = File(cacheRoot, "navigator-artwork-$CACHE_VERSION")
  require(directory.isDirectory || directory.mkdirs()) { "Artwork cache is unavailable." }
  // Bypass recomputes every stage but still warms the canonical output so
  // the following cache-hit trial can verify reuse of the exact derivative.
  val target = File(directory, "$name.png")
  fun result(hit: Boolean) = mapOf<String, Any>(
    "uri" to Uri.fromFile(target).toString(),
    "width" to spec.width,
    "height" to spec.height,
    "renderMs" to elapsedMs(start),
    "cacheHit" to hit
  )
  if (!bypassCache && target.isFile && target.length() > 0) {
    target.setLastModified(System.currentTimeMillis())
    return result(true)
  }

  val bitmap = decodeArtwork(source, spec)
  val fitted = try { fitArtwork(bitmap, spec) } finally { bitmap.recycle() }
  val rendered = composeArtwork(fitted, spec)
  val output = Bitmap.createBitmap(spec.width, spec.height, Bitmap.Config.ARGB_8888)
  val temp = File.createTempFile("render-", ".tmp", directory)
  try {
    output.setPixels(rendered, 0, spec.width, 0, 0, spec.width, spec.height)
    FileOutputStream(temp).use { stream ->
      require(output.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "Artwork encoding failed." }
    }
    require(temp.renameTo(target)) { "Artwork cache write failed." }
  } finally {
    output.recycle()
    temp.delete()
  }
  pruneCache(directory, target)
  return result(false)
}

private fun pruneCache(directory: File, retained: File) {
  val now = System.currentTimeMillis()
  val files = directory.listFiles() ?: return
  files.filter { it.name.endsWith(".tmp") && now - it.lastModified() > 60 * 60 * 1000L }.forEach { it.delete() }
  val images = files.filter { it.isFile && it.name.endsWith(".png") }.sortedBy { it.lastModified() }
  var bytes = images.sumOf { it.length() }
  var count = images.size
  for (file in images) {
    if (bytes <= MAX_CACHE_BYTES && count <= MAX_CACHE_COUNT) break
    if (file == retained) continue
    val size = file.length()
    if (file.delete()) { bytes -= size; count-- }
  }
}

/** Decode with a bounded software bitmap. ImageDecoder handles EXIF orientation
 * on modern devices; BitmapFactory plus the platform ExifInterface covers 24-27. */
private fun decodeArtwork(file: File, spec: RenderSpec): Bitmap {
  if (Build.VERSION.SDK_INT >= 28) {
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
      val width = info.size.width
      val height = info.size.height
      require(width > 0 && height > 0) { "Artwork dimensions are invalid." }
      val cover = max(spec.width.toDouble() / width, spec.stillHeight.toDouble() / height)
      val bounded = min(1.0, min(cover * 1.5, sqrt(MAX_SOURCE_PIXELS.toDouble() / (width.toDouble() * height))))
      decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
      decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
      decoder.setTargetSize(max(1, (width * bounded).roundToInt()), max(1, (height * bounded).roundToInt()))
    }
  }
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeFile(file.path, bounds)
  require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Artwork dimensions are invalid." }
  val orientation = try {
    ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
  } catch (_: Exception) { ExifInterface.ORIENTATION_NORMAL }
  val rotated = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
  val width = if (rotated) bounds.outHeight else bounds.outWidth
  val height = if (rotated) bounds.outWidth else bounds.outHeight
  var sample = 1
  while ((width.toLong() / sample) * (height.toLong() / sample) > MAX_SOURCE_PIXELS ||
    (width / (sample * 2.0) >= spec.width && height / (sample * 2.0) >= spec.stillHeight)) sample *= 2
  val options = BitmapFactory.Options().apply {
    inSampleSize = sample
    inPreferredConfig = Bitmap.Config.ARGB_8888
    if (Build.VERSION.SDK_INT >= 26) inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
  }
  val bitmap = BitmapFactory.decodeFile(file.path, options) ?: throw IllegalArgumentException("Artwork decoding failed.")
  val matrix = Matrix()
  when (orientation) {
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
    ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
    ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
    ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
    ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
  }
  if (matrix.isIdentity) return bitmap
  val oriented = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
  if (oriented !== bitmap) bitmap.recycle()
  return oriented
}

/** Cover once using top-origin normalized position. The bottom extension is an
 * exact row repeat, so a real still's seam cannot be replaced with a crop. */
private fun fitArtwork(source: Bitmap, spec: RenderSpec): IntArray {
  val width = spec.width
  val stillHeight = spec.stillHeight
  val scale = max(width.toDouble() / source.width, stillHeight.toDouble() / source.height)
  val scaledWidth = source.width * scale
  val scaledHeight = source.height * scale
  val x = (width - scaledWidth) * spec.positionX
  val y = (stillHeight - scaledHeight) * spec.positionY
  val fitted = Bitmap.createBitmap(width, stillHeight, Bitmap.Config.ARGB_8888)
  val out = IntArray(width * spec.height)
  try {
    val canvas = Canvas(fitted)
    canvas.drawColor(Color.BLACK)
    canvas.drawBitmap(source, null, RectF(x.toFloat(), y.toFloat(), (x + scaledWidth).toFloat(), (y + scaledHeight).toFloat()),
      Paint(Paint.FILTER_BITMAP_FLAG))
    fitted.getPixels(out, 0, width, 0, 0, width, stillHeight)
  } finally {
    fitted.recycle()
  }
  for (row in stillHeight until spec.height) {
    System.arraycopy(out, (stillHeight - 1) * width, out, row * width, width)
  }
  return out
}

/** Three separable sliding-window box passes approximate a Gaussian with
 * constant work per pixel. Three channel sums in one loop avoid repeating
 * clamping or cache-line traversals, and the two buffers are reused. */
private fun boxPass(source: FloatArray, target: FloatArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
  if (radius == 0) { System.arraycopy(source, 0, target, 0, source.size); return }
  val length = if (horizontal) width else height
  val lines = if (horizontal) height else width
  val stride = if (horizontal) 3 else width * 3
  val lineStride = if (horizontal) width * 3 else 3
  val inverse = 1.0 / (2 * radius + 1)
  for (line in 0 until lines) {
    val base = line * lineStride
    var r = 0.0
    var g = 0.0
    var b = 0.0
    for (i in -radius..radius) {
      val index = base + i.coerceIn(0, length - 1) * stride
      r += source[index]
      g += source[index + 1]
      b += source[index + 2]
    }
    for (i in 0 until length) {
      val index = base + i * stride
      target[index] = (r * inverse).toFloat()
      target[index + 1] = (g * inverse).toFloat()
      target[index + 2] = (b * inverse).toFloat()
      val enter = base + min(length - 1, i + radius + 1) * stride
      val leave = base + max(0, i - radius) * stride
      r += source[enter].toDouble() - source[leave]
      g += source[enter + 1].toDouble() - source[leave + 1]
      b += source[enter + 2].toDouble() - source[leave + 2]
    }
  }
}

private fun gaussian(source: FloatArray, spec: RenderSpec, sigma: Double, a: FloatArray, b: FloatArray): FloatArray {
  if (sigma < 0.01) return source
  val ideal = sqrt(4 * sigma * sigma + 1)
  val lower = max(1, floor(ideal).toInt() or 1)
  val low = if (lower > ideal) lower - 2 else lower
  val count = ((12 * sigma * sigma - 3 * low * low - 12 * low - 9) / (-4 * low - 4)).roundToInt().coerceIn(0, 3)
  var input = source
  for (pass in 0 until 3) {
    val radius = ((if (pass < count) low else low + 2) - 1) / 2
    boxPass(input, a, spec.width, spec.height, radius, true)
    boxPass(a, b, spec.width, spec.height, radius, false)
    input = b
  }
  return b
}

private fun linear(value: Double) = if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
private fun srgb(value: Double) = if (value <= 0.0031308) value * 12.92 else 1.055 * value.pow(1.0 / 2.4) - 0.055

private data class EpisodeVeil(val red: Int, val green: Int, val blue: Int, val alpha: Double, val locations: DoubleArray)

/** Brightness chooses only the neutral glass tint. It never supplies image
 * pixels. This is the same row-peak calibration as the JavaScript renderer. */
private fun episodeVeil(source: IntArray, spec: RenderSpec): EpisodeVeil {
  val seam = spec.stillHeight.toDouble() / spec.height
  // Match episodeArtworkFade(seam * .85, brightness, seam), including clamps.
  val sampleStart = min(1.0, (seam * 0.85).coerceIn(0.12, 0.70) / seam.coerceIn(0.16, 0.98))
  val firstRow = max(0, floor((sampleStart - 0.12) * 16).toInt()).coerceAtMost(15)
  var peak = 0.0
  for (row in firstRow..15) {
    val y = (row * (spec.stillHeight - 1) / 15.0).roundToInt()
    var r = 0
    var g = 0
    var b = 0
    for (x in 0 until spec.width) {
      val rgb = source[y * spec.width + x]
      r += Color.red(rgb)
      g += Color.green(rgb)
      b += Color.blue(rgb)
    }
    val scale = spec.width * 255.0
    peak = max(peak, srgb(0.2126 * linear(r / scale) + 0.7152 * linear(g / scale) + 0.0722 * linear(b / scale)))
  }
  val strength = ((peak - 0.78) / 0.22).coerceIn(0.0, 1.0)
  val locations = doubleArrayOf(0.0, 0.43, 0.50, 0.56, 0.61, 0.68, 0.78, 0.96, 1.0)
  for (i in locations.indices) {
    val p = locations[i]
    locations[i] = if (p <= REFERENCE_IMAGE_END) p / REFERENCE_IMAGE_END * seam
    else seam + (p - REFERENCE_IMAGE_END) / (1 - REFERENCE_IMAGE_END) * (1 - seam)
  }
  return EpisodeVeil((60 - 24 * strength).roundToInt(), (60 - 24 * strength).roundToInt(),
    (63 - 23 * strength).roundToInt(), 0.62 + 0.10 * strength, locations)
}

private val TINT_STOPS = doubleArrayOf(0.0, 0.0, 0.18, 0.31, 0.41, 0.50, 0.58, 0.62, 0.62)

private fun composeArtwork(source: IntArray, spec: RenderSpec): IntArray {
  val veil = if (spec.episodeTint) episodeVeil(source, spec) else null
  val original = FloatArray(source.size * 3)
  for (i in source.indices) {
    val pixel = source[i]
    val j = i * 3
    original[j] = Color.red(pixel).toFloat()
    original[j + 1] = Color.green(pixel).toFloat()
    original[j + 2] = Color.blue(pixel).toFloat()
  }
  // Episode planes filter the previous composite; hero/CW use a masked
  // stack of independently blurred copies of the original artwork.
  val composite = if (spec.sequential) original else original.copyOf()
  val a = FloatArray(original.size)
  val b = FloatArray(original.size)
  for (plane in spec.layers) {
    val blurred = gaussian(if (spec.sequential) composite else original, spec, plane.sigma, a, b)
    for (y in 0 until spec.height) {
      var alpha = (((y + 0.5) / spec.height - plane.start) / (plane.end - plane.start)).coerceIn(0.0, 1.0)
      if (alpha == 0.0) continue
      if (spec.softMask) alpha = alpha * alpha * (3 - 2 * alpha)
      var i = y * spec.width * 3
      for (x in 0 until spec.width) {
        val r = blurred[i]
        val g = blurred[i + 1]
        val bl = blurred[i + 2]
        val luma = 0.213 * r + 0.715 * g + 0.072 * bl
        val satR = (luma + (r - luma) * plane.saturation).coerceIn(0.0, 255.0)
        val satG = (luma + (g - luma) * plane.saturation).coerceIn(0.0, 255.0)
        val satB = (luma + (bl - luma) * plane.saturation).coerceIn(0.0, 255.0)
        composite[i] = (composite[i] + (satR - composite[i]) * alpha).toFloat()
        composite[i + 1] = (composite[i + 1] + (satG - composite[i + 1]) * alpha).toFloat()
        composite[i + 2] = (composite[i + 2] + (satB - composite[i + 2]) * alpha).toFloat()
        i += 3
      }
    }
  }
  // Reuse the original ARGB pixel array for the final opaque output.
  for (y in 0 until spec.height) {
    val alpha = if (veil == null) 0.0 else {
      val position = (y + 0.5) / spec.height
      var j = 1
      while (j < veil.locations.lastIndex && position > veil.locations[j]) j++
      val span = veil.locations[j] - veil.locations[j - 1]
      val t = if (span <= 0) 1.0 else ((position - veil.locations[j - 1]) / span).coerceIn(0.0, 1.0)
      (TINT_STOPS[j - 1] + (TINT_STOPS[j] - TINT_STOPS[j - 1]) * t) / 0.62 * veil.alpha
    }
    for (x in 0 until spec.width) {
      val i = y * spec.width + x
      val j = i * 3
      val r = (composite[j] * (1 - alpha) + (veil?.red ?: 0) * alpha).roundToInt().coerceIn(0, 255)
      val g = (composite[j + 1] * (1 - alpha) + (veil?.green ?: 0) * alpha).roundToInt().coerceIn(0, 255)
      val b = (composite[j + 2] * (1 - alpha) + (veil?.blue ?: 0) * alpha).roundToInt().coerceIn(0, 255)
      source[i] = Color.rgb(r, g, b)
    }
  }
  return source
}
