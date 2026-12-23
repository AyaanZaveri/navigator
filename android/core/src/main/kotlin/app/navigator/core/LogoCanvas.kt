package app.navigator.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// in the files of the logo pass a color is an Int, 0xRRGGBB, so a fast scroll
// through many logos allocates nothing per pixel.

/**
 * A logo in straight RGBA8, not premultiplied: premultiplied edges read
 * darker than the file stores them, which moves every lightness test.
 */
internal class LogoCanvas(
  val pixels: ByteArray,
  val width: Int,
  val height: Int,
  /** The pixels that are neither clear nor solid. */
  var soft: Ints = Ints(16),
  /** How many pixels are more clear than solid. */
  val clear: Int = 0,
) {
  val count: Int get() = width * height

  /** The outer pixels of a filled logo often hold a drawn frame or a rounded corner. */
  val margin: Int = max(2, (min(width, height).toDouble() * 0.06).toInt())

  fun copy() = LogoCanvas(pixels.copyOf(), width, height, soft, clear)

  fun color(index: Int): Int = pixels.rgb(index * 4)

  fun alpha(index: Int): Int = pixels.byte(index * 4 + 3)

  fun premultiplied(): ByteArray {
    val drawn = pixels.copyOf()
    // every pixel: a rule can paint a clear one, and a color with no alpha adds light to the tile.
    for (at in drawn.indices step 4) {
      val alpha = drawn.byte(at + 3)
      if (alpha == 255) continue
      for (channel in at until at + 3) drawn[channel] = ((drawn.byte(channel) * alpha + 127) / 255).toByte()
    }
    return drawn
  }

  /**
   * Where the mark is. A filled logo has no clear space to ignore, so
   * each row is compared with its own two ends: many banners have a shine
   * from edge to edge, and it is background, not mark. Null when there is none.
   */
  fun ink(filled: Boolean = false): WordmarkBounds? {
    val margin = if (filled) margin else 0
    if (width <= margin * 2 || height <= margin * 2) return WordmarkBounds.full
    val rows = IntArray(height)
    val columns = IntArray(width)
    for (y in margin until height - margin) {
      val start = color(y * width + margin)
      val end = color(y * width + width - 1 - margin)
      var inked = 0
      for (x in margin until width - margin) {
        if (alpha(y * width + x) < 128) continue
        if (filled) {
          val here = color(y * width + x)
          if (min(distance(here, start), distance(here, end)) < tolerance) continue
        }
        inked += 1
        columns[x] += 1
      }
      rows[y] = inked
    }
    return bounds(rows, columns, width)
  }

  companion object {
    /** How far two pixels of one flat color can be apart. */
    const val tolerance = 28

    /** A solid canvas. */
    fun solid(width: Int, height: Int) = LogoCanvas(ByteArray(width * height * 4) { -1 }, width, height)

    fun premultiplied(source: ByteArray, width: Int, height: Int): LogoCanvas {
      val pixels = source.copyOf(width * height * 4)
      val soft = Ints(1024)
      var clear = 0
      for (index in 0 until width * height) {
        val at = index * 4
        val alpha = pixels.byte(at + 3)
        if (alpha == 255) continue
        if (alpha < 128) clear += 1
        if (alpha == 0) continue
        soft.add(index)
        for (channel in at until at + 3) pixels[channel] = min(255, (pixels.byte(channel) * 255 + alpha / 2) / alpha).toByte()
      }
      return LogoCanvas(pixels, width, height, soft, clear)
    }

    /**
     * The rows and columns that hold ink, by how many pixels of it they have.
     * Two pixels, so one speck does not shrink the logo.
     */
    fun bounds(rows: IntArray, columns: IntArray, width: Int): WordmarkBounds? {
      val height = rows.size
      var top = 0
      while (top < height && rows[top] <= 1) top += 1
      var left = 0
      while (left < width && columns[left] <= 1) left += 1
      if (top == height || left == width) return null
      var bottom = height - 1
      while (rows[bottom] <= 1) bottom -= 1
      var right = width - 1
      while (columns[right] <= 1) right -= 1
      return WordmarkBounds(
        left = left.toDouble() / width.toDouble(),
        top = top.toDouble() / height.toDouble(),
        width = (right - left + 1).toDouble() / width.toDouble(),
        height = (bottom - top + 1).toDouble() / height.toDouble(),
      )
    }
  }
}

/** A list of numbers that needs no object for each. */
internal class Ints(capacity: Int) {
  private var items = IntArray(capacity)
  var size = 0
    private set

  operator fun get(index: Int): Int = items[index]

  operator fun set(index: Int, value: Int) {
    items[index] = value
  }

  fun add(value: Int) {
    if (size == items.size) items = items.copyOf(size * 2)
    items[size] = value
    size += 1
  }

  fun removeLast(): Int {
    size -= 1
    return items[size]
  }
}

internal fun ByteArray.byte(index: Int): Int = this[index].toInt() and 0xFF

internal fun ByteArray.rgb(index: Int): Int = packRGB(byte(index), byte(index + 1), byte(index + 2))

internal fun ByteArray.paint(index: Int, color: Int) {
  this[index] = redOf(color).toByte()
  this[index + 1] = greenOf(color).toByte()
  this[index + 2] = blueOf(color).toByte()
}

internal fun packRGB(red: Int, green: Int, blue: Int): Int = (red shl 16) or (green shl 8) or blue

internal fun redOf(color: Int): Int = color shr 16

internal fun greenOf(color: Int): Int = (color shr 8) and 0xFF

internal fun blueOf(color: Int): Int = color and 0xFF

internal fun highOf(color: Int): Int = max(redOf(color), max(greenOf(color), blueOf(color)))

internal fun lowOf(color: Int): Int = min(redOf(color), min(greenOf(color), blueOf(color)))

/** How far a color is from gray on the screen. For a tile's color, see [LogoColor]. */
internal fun chromaOf(color: Int): Int = highOf(color) - lowOf(color)

internal fun isPaper(color: Int): Boolean = lowOf(color) >= 232 && chromaOf(color) <= 14

internal fun distance(a: Int, b: Int): Int =
  max(abs(redOf(a) - redOf(b)), max(abs(greenOf(a) - greenOf(b)), abs(blueOf(a) - blueOf(b))))
