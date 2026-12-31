package app.navigator.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// the tiles change brand colors, and a brand is a hue. hsl does not hold one: a
// dark hsl blue turns violet and a dark hsl red turns to wine, and one hsl
// lightness is bright in yellow and dark in blue. so a tile's color is made
// here, in oklch.

/** A color by how it looks: its lightness, its hue, and its chroma, which is how far it is from gray. */
internal data class LogoColor(
  /** From 0 to 1. */
  val lightness: Double,
  /** From 0 to about 0.32, the most that a screen has. */
  val chroma: Double,
  /** In degrees: red is near 29, yellow near 110, green near 142 and blue near 264. */
  val hue: Double,
) {
  /**
   * The color for the screen, 0xRRGGBB. Where a screen has less chroma, the chroma
   * goes down until it fits: a channel that is cut off would move the hue.
   */
  val rgb: Int
    get() = light(if (fits(chroma)) chroma else mostChroma) { red, green, blue ->
      fun byte(light: Double): Int {
        val value = min(1.0, max(0.0, light))
        return floor(255 * (if (value <= 0.0031308) value * 12.92 else 1.055 * value.pow(1 / 2.4) - 0.055) + 0.5).toInt()
      }
      packRGB(byte(red), byte(green), byte(blue))
    }

  /** The most chroma that a screen has at this lightness and hue. */
  val mostChroma: Double
    get() {
      var low = 0.0
      var high = 0.4
      repeat(16) {
        val middle = (low + high) / 2
        if (fits(middle)) low = middle else high = middle
      }
      return low
    }

  /**
   * The share of the most chroma. Equal shares look equally rich, and equal
   * chroma does not: a screen has twice as much for blue as for cyan.
   */
  val richness: Double
    get() {
      val most = mostChroma
      return if (most > 0.001) min(1.0, chroma / most) else 0.0
    }

  /**
   * The same color, lighter or darker, with this contrast to white. It keeps
   * its chroma, or its richness when that is more: a pale pink that only gets darker is dusty.
   */
  fun movedToWhiteContrast(limit: Double): LogoColor {
    val richness = richness
    fun at(lightness: Double): LogoColor {
      val color = copy(lightness = lightness)
      return color.copy(chroma = max(chroma, richness * color.mostChroma))
    }
    var low = 0.0
    var high = 1.0
    repeat(16) {
      val middle = (low + high) / 2
      if (whiteContrast(at(middle).rgb) >= limit) low = middle else high = middle
    }
    return at(low)
  }

  /** The red, green and blue light, outside of 0 to 1 where a screen has none. */
  private inline fun <T> light(chroma: Double, body: (red: Double, green: Double, blue: Double) -> T): T {
    val a = chroma * cos(hue * PI / 180)
    val b = chroma * sin(hue * PI / 180)
    val l = lightness + 0.3963377774 * a + 0.2158037573 * b
    val m = lightness - 0.1055613458 * a - 0.0638541728 * b
    val s = lightness - 0.0894841775 * a - 1.2914855480 * b
    val long = l * l * l
    val medium = m * m * m
    val short = s * s * s
    return body(
      4.0767416621 * long - 3.3077115913 * medium + 0.2309699292 * short,
      -1.2684380046 * long + 2.6097574011 * medium - 0.3413193965 * short,
      -0.0041960863 * long - 0.7034186147 * medium + 1.7076147010 * short,
    )
  }

  private fun fits(chroma: Double): Boolean = light(chroma) { red, green, blue ->
    min(red, min(green, blue)) >= -0.0005 && max(red, max(green, blue)) <= 1.0005
  }

  companion object {
    /** Reads a color of the screen, 0xRRGGBB. */
    fun of(rgb: Int): LogoColor {
      val red = linear[redOf(rgb)]
      val green = linear[greenOf(rgb)]
      val blue = linear[blueOf(rgb)]
      val l = cbrt(0.4122214708 * red + 0.5363325363 * green + 0.0514459929 * blue)
      val m = cbrt(0.2119034982 * red + 0.6806995451 * green + 0.1073969566 * blue)
      val s = cbrt(0.0883024619 * red + 0.2817188376 * green + 0.6299787005 * blue)
      val a = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
      val b = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
      val turn = atan2(b, a) * 180 / PI
      return LogoColor(
        lightness = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
        chroma = hypot(a, b),
        hue = if (turn < 0) turn + 360 else turn,
      )
    }

    /** How far apart two hues are, from 0 to 180 degrees. */
    fun turn(one: Double, two: Double): Double {
      val turn = abs(one - two)
      return min(turn, 360 - turn)
    }

    /** Whether two colors are more than two shades of one. */
    fun differs(a: Int, b: Int): Boolean {
      val one = of(a)
      val two = of(b)
      val isGray = one.chroma < 0.04
      if (isGray != two.chroma < 0.04) return true
      return !isGray && turn(one.hue, two.hue) > 20
    }

    /** How much light each of the 256 channel values gives off. */
    private val linear = DoubleArray(256) {
      val c = it.toDouble() / 255
      if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    /** How much light a color gives off, from 0 to 1. */
    fun luminance(rgb: Int): Double = 0.2126 * linear[redOf(rgb)] + 0.7152 * linear[greenOf(rgb)] + 0.0722 * linear[blueOf(rgb)]

    /** The contrast of white on a color, as WCAG counts it. */
    fun whiteContrast(rgb: Int): Double = 1.05 / (luminance(rgb) + 0.05)

    /** The contrast of two colors, as WCAG counts it. */
    fun contrast(one: Int, two: Int): Double {
      val ratio = whiteContrast(one) / whiteContrast(two)
      return if (ratio < 1) 1 / ratio else ratio
    }
  }
}
