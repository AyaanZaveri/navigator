package app.navigator.ui.player.components

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The math behind the player glass: it turns a copy of the video into the
 * small, very soft picture that [videoGlass] stretches under each control.
 *
 * The copy comes in at twice the glass size on each side and every 2 by 2
 * block is averaged, so each glass pixel covers its whole patch of the
 * picture. (The platform copy shrinks with a bilinear filter, which at 1/8
 * reads about 4 of every 64 pixels; detail then aliased into blotches that
 * shimmered as the video moved.)
 *
 * Everything after the read runs in floats: the HDR lift, the three box
 * passes (an approximate gaussian) and the output. 8-bit sums rounded down
 * in every pass, and a lift applied after an 8-bit blur stretched each
 * dark step about 13 times; both showed as contour bands, like a heat map,
 * once the GPU stretched the copy eight times. The result goes out as half
 * floats in linear light, so the GPU's upscale has no 8-bit steps either.
 *
 * Plain arrays only, so it tests on the JVM. Use one instance from one thread.
 */
internal class PlayerGlassBlur {
  /** The sides where the screen shows a black bar next to the picture. */
  data class Bars(val left: Boolean = false, val top: Boolean = false, val right: Boolean = false, val bottom: Boolean = false)

  var width = 0
    private set
  var height = 0
    private set
  private var red = FloatArray(0)
  private var green = FloatArray(0)
  private var blue = FloatArray(0)
  private var scratch = FloatArray(0)

  /**
   * Reads an sRGB ARGB copy of [sourceWidth] by [sourceHeight] px into the
   * glass planes at half that size. With [lift], each channel is read as
   * linear light and encoded, which undoes the dim copy of an HDR surface.
   *
   * [pad] glass pixels go around the picture before the blur: black on the
   * sides in [bars], and the picture's own edge on the others. So glass
   * over a black bar is dark, and glass across the picture's edge fades.
   */
  fun readArgb(source: IntArray, sourceWidth: Int, sourceHeight: Int, lift: Boolean, pad: Int = 0, bars: Bars = Bars()) {
    val w = sourceWidth / 2
    val h = sourceHeight / 2
    resize(w + 2 * pad, h + 2 * pad)
    val curve = if (lift) argbLifted else argbPlain
    for (y in 0 until h) {
      val row0 = (2 * y) * sourceWidth
      val row1 = row0 + sourceWidth
      var o = (y + pad) * width + pad
      for (x in 0 until w) {
        val a = source[row0 + 2 * x]
        val b = source[row0 + 2 * x + 1]
        val c = source[row1 + 2 * x]
        val d = source[row1 + 2 * x + 1]
        red[o] = 0.25f * (curve[(a shr 16) and 0xFF] + curve[(b shr 16) and 0xFF] + curve[(c shr 16) and 0xFF] + curve[(d shr 16) and 0xFF])
        green[o] = 0.25f * (curve[(a shr 8) and 0xFF] + curve[(b shr 8) and 0xFF] + curve[(c shr 8) and 0xFF] + curve[(d shr 8) and 0xFF])
        blue[o] = 0.25f * (curve[a and 0xFF] + curve[b and 0xFF] + curve[c and 0xFF] + curve[d and 0xFF])
        o++
      }
    }
    surround(w, h, pad, bars)
  }

  /**
   * Reads a half-float RGBA copy in linear light (an HDR surface copied
   * into an F16 bitmap) at half its size. With [lift], as [readArgb].
   */
  fun readHalf(source: ShortArray, sourceWidth: Int, sourceHeight: Int, lift: Boolean, pad: Int = 0, bars: Bars = Bars()) {
    val w = sourceWidth / 2
    val h = sourceHeight / 2
    resize(w + 2 * pad, h + 2 * pad)
    val curve = if (lift) halfLifted else halfPlain
    for (y in 0 until h) {
      val row0 = (2 * y) * sourceWidth * 4
      val row1 = row0 + sourceWidth * 4
      var o = (y + pad) * width + pad
      for (x in 0 until w) {
        val a = row0 + 8 * x
        val c = row1 + 8 * x
        for (channel in 0 until 3) {
          val sum = curve[source[a + channel].toInt() and 0xFFFF] + curve[source[a + 4 + channel].toInt() and 0xFFFF] +
            curve[source[c + channel].toInt() and 0xFFFF] + curve[source[c + 4 + channel].toInt() and 0xFFFF]
          when (channel) {
            0 -> red[o] = 0.25f * sum
            1 -> green[o] = 0.25f * sum
            else -> blue[o] = 0.25f * sum
          }
        }
        o++
      }
    }
    surround(w, h, pad, bars)
  }

  /** Fills the [pad] pixels around the [w] by [h] picture in each plane. */
  private fun surround(w: Int, h: Int, pad: Int, bars: Bars) {
    if (pad <= 0 || w <= 0 || h <= 0) return
    for (plane in arrayOf(red, green, blue)) {
      for (y in pad until pad + h) {
        val row = y * width
        plane.fill(if (bars.left) 0f else plane[row + pad], row, row + pad)
        plane.fill(if (bars.right) 0f else plane[row + pad + w - 1], row + pad + w, row + width)
      }
      for (y in 0 until pad) {
        val below = pad + h + y
        if (bars.top) plane.fill(0f, y * width, (y + 1) * width) else plane.copyInto(plane, y * width, pad * width, (pad + 1) * width)
        if (bars.bottom) plane.fill(0f, below * width, (below + 1) * width) else plane.copyInto(plane, below * width, (pad + h - 1) * width, (pad + h) * width)
      }
    }
  }

  /** Three box passes of [radius] along rows and columns, about a gaussian of sigma `radius * 1.15`. */
  fun blur(radius: Int) {
    if (radius <= 0 || width < 2 || height < 2) return
    for (plane in arrayOf(red, green, blue)) {
      repeat(3) {
        boxPass(plane, scratch, width, height, radius, horizontal = true)
        boxPass(scratch, plane, width, height, radius, horizontal = false)
      }
    }
  }

  /**
   * Writes the planes out: [half] as RGBA half floats in linear light for
   * the F16 glass bitmap, and [argb] as 8-bit sRGB for the veil to read.
   * Returns a digest of [argb], to spot a repeated picture.
   */
  fun write(half: ShortArray, argb: IntArray): Long {
    val count = width * height
    var hash = 1125899906842597L
    for (i in 0 until count) {
      val r = (red[i].coerceIn(0f, 1f) * OUT_STEPS).roundToInt()
      val g = (green[i].coerceIn(0f, 1f) * OUT_STEPS).roundToInt()
      val b = (blue[i].coerceIn(0f, 1f) * OUT_STEPS).roundToInt()
      val h = 4 * i
      half[h] = outHalf[r]
      half[h + 1] = outHalf[g]
      half[h + 2] = outHalf[b]
      half[h + 3] = HALF_ONE
      val pixel = (0xFF shl 24) or (out8[r] shl 16) or (out8[g] shl 8) or out8[b]
      argb[i] = pixel
      // every 7th pixel; after the blur, neighbours carry each other's change.
      if (i % 7 == 0) hash = 31 * hash + pixel
    }
    return hash
  }

  /** The working value (gamma encoded, 0 to 1) of channel [channel] at [x], [y]; for tests. */
  fun value(channel: Int, x: Int, y: Int): Float = when (channel) {
    0 -> red
    1 -> green
    else -> blue
  }[y * width + x]

  private fun resize(w: Int, h: Int) {
    width = maxOf(1, w)
    height = maxOf(1, h)
    val count = width * height
    if (red.size != count) {
      red = FloatArray(count)
      green = FloatArray(count)
      blue = FloatArray(count)
      scratch = FloatArray(count)
    }
  }

  private fun boxPass(source: FloatArray, target: FloatArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
    val lines = if (horizontal) height else width
    val length = if (horizontal) width else height
    val step = if (horizontal) 1 else width
    val scale = 1f / (2 * radius + 1)
    for (line in 0 until lines) {
      val base = if (horizontal) line * width else line
      // edges clamp, so the picture's border colour carries on past it.
      var sum = 0f
      for (i in -radius..radius) sum += source[base + i.coerceIn(0, length - 1) * step]
      for (i in 0 until length) {
        target[base + i * step] = sum * scale
        sum += source[base + minOf(i + radius + 1, length - 1) * step] - source[base + maxOf(i - radius, 0) * step]
      }
    }
  }

  companion object {
    /** Output levels between black and white: 12 bits, finer than any panel shows. */
    const val OUT_STEPS = 4096
    private const val HALF_ONE: Short = 0x3C00

    fun srgbEncode(linear: Double): Double =
      if (linear <= 0.0031308) 12.92 * linear else 1.055 * linear.pow(1 / 2.4) - 0.055

    fun srgbDecode(encoded: Double): Double =
      if (encoded <= 0.04045) encoded / 12.92 else ((encoded + 0.055) / 1.055).pow(2.4)

    private val argbPlain = FloatArray(256) { it / 255f }

    /** An HDR surface copies about one gamma curve too dark: the copy's value is the light the screen shows. */
    private val argbLifted = FloatArray(256) { srgbEncode(it / 255.0).toFloat() }

    // half floats in linear light to working values, built on first use (256 KB each).
    private val halfPlain by lazy { FloatArray(65536) { srgbEncode(halfToFloat(it).toDouble().coerceIn(0.0, 1.0)).toFloat() } }
    private val halfLifted by lazy {
      FloatArray(65536) { srgbEncode(srgbEncode(halfToFloat(it).toDouble().coerceIn(0.0, 1.0))).toFloat() }
    }

    private val outHalf = ShortArray(OUT_STEPS + 1) { halfBits(srgbDecode(it / OUT_STEPS.toDouble()).toFloat()).toShort() }
    private val out8 = IntArray(OUT_STEPS + 1) { (it * 255.0 / OUT_STEPS).roundToInt() }

    /** IEEE half-float bits to a float. */
    fun halfToFloat(bits: Int): Float {
      val sign = if (bits and 0x8000 != 0) -1f else 1f
      val exponent = (bits ushr 10) and 0x1F
      val mantissa = bits and 0x3FF
      return when (exponent) {
        0 -> sign * Math.scalb(mantissa.toFloat(), -24)
        0x1F -> if (mantissa == 0) sign * Float.POSITIVE_INFINITY else Float.NaN
        else -> sign * Math.scalb(1f + mantissa / 1024f, exponent - 15)
      }
    }

    /** A non-negative float to the nearest half-float bits (no infinities or NaN in range). */
    fun halfBits(value: Float): Int {
      if (!(value > 0f)) return 0
      if (value >= 65504f) return 0x7BFF
      val bits = java.lang.Float.floatToRawIntBits(value)
      val exponent = ((bits ushr 23) and 0xFF) - 127 + 15
      val mantissa = bits and 0x7FFFFF
      if (exponent <= 0) {
        // subnormal: the full significand shifted down to a multiple of 2^-24.
        val shift = 14 - exponent
        if (shift > 24) return 0
        val significand = mantissa or 0x800000
        return (significand + (1 shl (shift - 1))) shr shift
      }
      // rounding may carry into the exponent, which is still the right half.
      return ((exponent shl 10) or (mantissa shr 13)) + ((mantissa shr 12) and 1)
    }
  }
}
