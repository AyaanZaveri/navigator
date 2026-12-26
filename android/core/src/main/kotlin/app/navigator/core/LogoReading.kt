package app.navigator.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** What the rules need to know about one pixel, as bits. A clear pixel is zero. */
internal object LogoBit {
  /** A color or something dark. It turns into ink when a logo is redrawn. */
  const val mark = 1

  /** White or light gray. */
  const val light = 2
  const val color = 4

  /** Lost on the dark tile. */
  const val faint = 8

  /** Lost on paper. */
  const val pale = 16

  /** Black or gray to the eye: the navy lettering of many brands is too. */
  const val dull = 32

  /** A light spot inside the mark that took the tile's color. */
  const val hole = 64
}

/**
 * What the rules need to know about one color. These run on every pixel, so
 * they are whole numbers of red, green and blue. OKLCH gives the same tiles
 * here and takes half as long again, and it calls dark navy lettering a color.
 * One object is read into again and again.
 */
private class Reading {
  var bits = 0
  var isDark = false
  var isDim = false

  /** How much light it gives off, from 0 to 255. */
  var light = 0

  // chroma, not saturation: pale pink and pure red are equally saturated.
  var chroma = 0

  fun read(rgb: Int) {
    val sum = highOf(rgb) + lowOf(rgb)
    chroma = chromaOf(rgb)
    // the chroma over what that lightness leaves room for. near black and near white have no color to the eye.
    val hasColor = chroma * 4 > 255 - abs(sum - 255) && sum > 61 && sum < 485
    val luminance = LogoColor.luminance(rgb)
    light = (luminance * 255 + 0.5).toInt()
    // how light a color is, by the contrast of white on it.
    val contrast = 1.05 / (luminance + 0.05)
    isDark = contrast > 4.8
    isDim = contrast > 1.6
    bits = if (hasColor || contrast > 3.95) LogoBit.mark else LogoBit.light
    if (hasColor) bits = bits or LogoBit.color
    // under 2:1 on the dark tile. gray has no color to save it, so it is lost sooner.
    if (contrast > (if (chroma < 32) 4.8 else 7.6)) bits = bits or LogoBit.faint
    if (contrast < 2.2) bits = bits or LogoBit.pale
    if (chroma < 64) bits = bits or LogoBit.dull
  }
}

/** The counts behind every rule. */
internal class LogoTally(canvas: LogoCanvas) {
  val bits = ByteArray(canvas.count)
  var opaque = 0
  var colored = 0
  var dark = 0
  var dim = 0

  /** How far the hues are apart, from 0 to 1. */
  var spread = 0.0

  /** The logo's main color: the one that covers the most, and vivid colors count for more. Under zero when there is none. */
  var accent = -1

  /** How much of the color is near the hue of the accent. Orange and gold are near, blue and green are not. */
  var likeAccent = 0

  /**
   * The one color to know the logo by: the accent when it covers half of the
   * color, or else the family of hues that covers the most. Under zero for a rainbow.
   */
  var main = -1

  /** Where the logo is inside its canvas. Null when there is nothing. */
  val ink: WordmarkBounds?

  /** How many pixels give off how much light, from 0 to 255. */
  private val lights = IntArray(256)

  init {
    val width = canvas.width
    val height = canvas.height
    val pixels = canvas.pixels
    // colors that share the upper half of each channel: how much they cover, and the sum of their pixels.
    val weights = LongArray(4096)
    val counts = IntArray(4096)
    val reds = IntArray(4096)
    val greens = IntArray(4096)
    val blues = IntArray(4096)
    // columns has the change from one column to the next.
    val rows = IntArray(height)
    val columns = IntArray(width + 1)
    // a logo is mostly runs of one color, so a color is read once per run.
    var last = -1
    val reading = Reading()
    for (y in 0 until height) {
      val row = y * width
      val end = row + width
      var index = row
      var wasInk = false
      while (index < end) {
        val start = index
        val color = pixels.rgb(index * 4)
        val alpha = pixels[index * 4 + 3]
        do index += 1 while (index < end && pixels[index * 4 + 3] == alpha && pixels.rgb(index * 4) == color)
        // from 128 on, as a signed byte.
        val isInk = alpha < 0
        if (isInk != wasInk) columns[start - row] += if (isInk) 1 else -1
        wasInk = isInk
        if (!isInk) continue
        if (color != last) {
          last = color
          reading.read(color)
        }
        val run = index - start
        bits.fill(reading.bits.toByte(), start, index)
        rows[y] += run
        opaque += run
        if (reading.isDark) dark += run
        if (reading.isDim) dim += run
        lights[reading.light] += run
        if (reading.bits and LogoBit.color == 0) continue
        colored += run
        // by rgb chroma: the most that oklch has is twice as much for blue as for
        // cyan, so a deep shade would win over the gold or the cyan of a logo.
        val group = (redOf(color) shr 4 shl 8) or (greenOf(color) shr 4 shl 4) or (blueOf(color) shr 4)
        val vivid = (reading.chroma * reading.chroma).toLong()
        weights[group] += run * vivid * vivid
        counts[group] += run
        reds[group] += run * redOf(color)
        greens[group] += run * greenOf(color)
        blues[group] += run * blueOf(color)
      }
      if (wasInk) columns[width] -= 1
    }
    for (x in 1 until width) columns[x] += columns[x - 1]
    ink = LogoCanvas.bounds(rows, columns, width)
    readHues(weights, counts) { packRGB(reds[it] / counts[it], greens[it] / counts[it], blues[it] / counts[it]) }
  }

  /** How well the logo reads on a tile, from 0 to 1. A pixel counts in full from this contrast up. */
  fun reads(tile: Int, contrast: Double): Double {
    val ground = 1.05 / LogoColor.whiteContrast(tile)
    var sum = 0.0
    for (offset in lights.indices) {
      val light = offset.toDouble() / 255 + 0.05
      sum += lights[offset].toDouble() * min(1.0, (max(light, ground) / min(light, ground) - 1) / (contrast - 1))
    }
    return sum / max(1, opaque).toDouble()
  }

  private inline fun readHues(weights: LongArray, counts: IntArray, color: (Int) -> Int) {
    val hues = DoubleArray(counts.size)
    var main = -1
    var x = 0.0
    var y = 0.0
    var lineX = 0.0
    var lineY = 0.0
    for (group in counts.indices) {
      if (counts[group] == 0) continue
      if (weights[group] > (if (main < 0) 0L else weights[main])) main = group
      val hue = LogoColor.of(color(group)).hue
      hues[group] = hue
      // hues are angles and add up as directions: 359 and 1 are both red.
      x += cos(hue * PI / 180) * counts[group].toDouble()
      y += sin(hue * PI / 180) * counts[group].toDouble()
      // twice the angle puts opposite hues in one place.
      lineX += cos(hue * PI / 90) * counts[group].toDouble()
      lineY += sin(hue * PI / 90) * counts[group].toDouble()
    }
    if (main < 0) return
    accent = color(main)
    for (group in counts.indices) if (counts[group] > 0 && LogoColor.turn(hues[group], hues[main]) <= nearHue) likeAccent += counts[group]
    spread = 1 - hypot(x, y) / colored.toDouble()
    if (hypot(x, y) < colored.toDouble() * oneSide && hypot(lineX, lineY) < colored.toDouble() * oneLine) return
    if (likeAccent * 2 >= colored) {
      this.main = accent
      return
    }
    // 10 degrees in a part, and a family is five parts wide.
    val parts = IntArray(36)
    for (group in counts.indices) if (counts[group] > 0) parts[(hues[group] / 10).toInt() % 36] += counts[group]
    var first = 0
    var most = 0
    for (start in parts.indices) {
      val sum = (0 until 5).sumOf { parts[(start + it) % 36] }
      if (sum > most) {
        most = sum
        first = start
      }
    }
    if (most.toDouble() < colored.toDouble() * mainShare) return
    var best = -1
    for (group in counts.indices) {
      if (counts[group] == 0 || weights[group] <= (if (best < 0) 0L else weights[best])) continue
      if (((hues[group] / 10).toInt() - first + 36) % 36 < 5) best = group
    }
    if (best >= 0) this.main = color(best)
  }

  private companion object {
    const val nearHue = 45.0

    /** A red and navy crest has 59% in one family, and a peacock at most 30%. */
    const val mainShare = 0.4

    /**
     * How much the hues of a logo with a main color agree at least, on a side of the color circle or on a
     * line through it. Blue beside orange is on one line, and the feathers of a peacock point every way.
     */
    const val oneSide = 0.3
    const val oneLine = 0.6
  }
}

/**
 * Stretches of pixels in one row that touch the ones above them, and so
 * form one shape: a letter, a sign, the hole of an O. All pixels with one of
 * the bits in `mask` count. With `corners`, shapes that meet at a corner are one.
 */
internal class LogoShapes(bits: ByteArray, width: Int, mask: Int, corners: Boolean) {
  val starts = Ints(2048)
  val ends = Ints(2048)
  val shapes = Ints(2048)
  val size: Int get() = starts.size
  val count: Int

  init {
    // a shape that met another one has it as its root.
    val root = Ints(256)
    fun find(from: Int): Int {
      var shape = from
      while (root[shape] != shape) shape = root[shape]
      return shape
    }
    val reach = if (corners) 1 else 0
    var above: Int
    var first = 0
    for (row in bits.indices step width) {
      above = first
      first = size
      val stop = row + width
      var index = row
      var next = above
      while (index < stop) {
        if (bits[index].toInt() and mask == 0) {
          index += 1
          continue
        }
        val start = index
        while (index < stop && bits[index].toInt() and mask != 0) index += 1
        while (next < first && ends[next] + width + reach <= start) next += 1
        var shape = -1
        var other = next
        while (other < first && starts[other] + width < index + reach) {
          val found = find(shapes[other])
          if (shape < 0) {
            shape = found
          } else if (shape != found) {
            root[max(shape, found)] = min(shape, found)
            shape = min(shape, found)
          }
          other += 1
        }
        if (shape < 0) {
          shape = root.size
          root.add(shape)
        }
        starts.add(start)
        ends.add(index)
        shapes.add(shape)
      }
    }
    count = root.size
    for (index in 0 until size) shapes[index] = find(shapes[index])
  }
}

/** The separate parts of a logo on clear space: letters, signs, crests. */
internal class LogoParts(canvas: LogoCanvas, tally: LogoTally) {
  private val width = canvas.width
  private val spans = LogoShapes(tally.bits, width, mask = 0xFF, corners = true)
  val count = spans.count

  // its pixels, how many of them are lost on each tile, are light or have no color, and its rows.
  private val area = IntArray(count)
  private val faint = IntArray(count)
  private val pale = IntArray(count)
  private val light = IntArray(count)
  private val dull = IntArray(count)
  val rows = IntArray(count)

  // the sum of its colors, and the box around it.
  private val red = IntArray(count)
  private val green = IntArray(count)
  private val blue = IntArray(count)
  private val top = IntArray(count) { Int.MAX_VALUE }
  private val bottom = IntArray(count)
  private val left = IntArray(count) { Int.MAX_VALUE }
  private val right = IntArray(count)

  /** The height of the tile in pixels of the canvas. */
  private val tileHeight: Double

  init {
    // the ink fills the inner box of a tile, and the guide's tiles are 3:2.
    val ink = tally.ink ?: WordmarkBounds.full
    tileHeight = max(ink.width * width / (LogoTile.boxWidth * 1.5), ink.height * canvas.height / LogoTile.boxHeight)
    val bits = tally.bits
    val pixels = canvas.pixels
    for (span in 0 until spans.size) {
      val shape = spans.shapes[span]
      val start = spans.starts[span]
      val end = spans.ends[span]
      for (index in start until end) {
        val here = bits[index].toInt()
        light[shape] += here shr 1 and 1
        faint[shape] += here shr 3 and 1
        pale[shape] += here shr 4 and 1
        dull[shape] += here shr 5 and 1
        red[shape] += pixels.byte(index * 4)
        green[shape] += pixels.byte(index * 4 + 1)
        blue[shape] += pixels.byte(index * 4 + 2)
      }
      area[shape] += end - start
      rows[shape] += 1
      top[shape] = min(top[shape], start / width)
      bottom[shape] = max(bottom[shape], start / width)
      left[shape] = min(left[shape], start % width)
      right[shape] = max(right[shape], (end - 1) % width)
    }
  }

  fun isFaint(part: Int): Boolean = faint[part].toDouble() >= area[part].toDouble() * 0.35

  fun isPale(part: Int): Boolean = pale[part].toDouble() >= area[part].toDouble() * 0.6

  private fun isDull(part: Int): Boolean = dull[part].toDouble() >= area[part].toDouble() * 0.94

  /** Black or gray with no color in it. A dark crest full of light detail is a drawing, and its negative is wrong. */
  fun isDarkLettering(part: Int): Boolean = isFaint(part) && isDull(part) && light[part].toDouble() <= area[part].toDouble() * 0.3

  fun isPaleLettering(part: Int): Boolean = isPale(part) && isDull(part)

  /** Its color on average. */
  private fun color(part: Int): Int = packRGB(red[part] / area[part], green[part] / area[part], blue[part] / area[part])

  /**
   * The contrast that a part needs on a tile. A word in the tile's own hue has only its lightness to
   * stand out. Another hue, large lettering, and a dot or a box are easy to see.
   */
  private fun contrast(part: Int, tile: LogoColor): Double {
    val color = LogoColor.of(color(part))
    val height = (bottom[part] - top[part] + 1).toDouble()
    val width = (right[part] - left[part] + 1).toDouble()
    val isOther = color.chroma >= 0.04 && (tile.chroma < 0.015 || LogoColor.turn(color.hue, tile.hue) > 45)
    val isShape = height >= tileHeight * shapeAbove && area[part] >= height * width * 0.68 && max(height, width) < min(height, width) * 2
    return if (isOther || isShape || height >= tileHeight * largeAbove) LogoTile.contrast else wordContrast
  }

  /** How many pixels are in parts that are hard to read on a dark tile. */
  fun lost(tile: Int): Int {
    val ground = LogoColor.of(tile)
    val against = LogoColor.whiteContrast(tile)
    // black lettering turns white, so it is not lost.
    return (0 until count).sumOf { part ->
      if (area[part] == 0 || isDarkLettering(part)) return@sumOf 0
      if (against / LogoColor.whiteContrast(color(part)) < contrast(part, ground) * lostBelow) area[part] else 0
    }
  }

  /**
   * Makes the parts that are too dim for a dark tile lighter, until they read. Only the lightness
   * changes, since the hue is the brand's.
   */
  fun lift(canvas: LogoCanvas, tile: Int) {
    val ground = LogoColor.of(tile)
    val against = LogoColor.whiteContrast(tile)
    // one step for a whole part, so its shading stays.
    val steps = Array(count) { part ->
      if (area[part] == 0 || isDarkLettering(part)) return@Array null
      // white lettering inside of a box has to read too.
      val limit = max(against / contrast(part, ground), if (light[part] * 50 > area[part]) LogoTile.contrast else 1.0)
      val color = color(part)
      if (LogoColor.whiteContrast(color) <= limit) return@Array null
      val lighter = LogoColor.of(color).movedToWhiteContrast(limit).rgb
      intArrayOf(redOf(lighter) - redOf(color), greenOf(lighter) - greenOf(color), blueOf(lighter) - blueOf(color))
    }
    val pixels = canvas.pixels
    for (span in 0 until spans.size) {
      val step = steps[spans.shapes[span]] ?: continue
      val start = spans.starts[span]
      val end = spans.ends[span]
      // the soft edge lies outside of the span, and so can the next letter.
      val row = start / width * width
      for (index in max(row, start - 2) until min(row + width, end + 2)) {
        if (index !in start until end && pixels.byte(index * 4 + 3) >= 128) continue
        for (channel in 0 until 3) pixels[index * 4 + channel] = (pixels.byte(index * 4 + channel) + step[channel]).coerceIn(0, 255).toByte()
      }
    }
  }

  /** Swaps dark and light in the lettering, so its holes stay holes. White turns into `white`. */
  fun swap(canvas: LogoCanvas, white: Int, isLettering: (Int) -> Boolean) {
    val swaps = BooleanArray(count) { isLettering(it) }
    val room = 255 - redOf(white)
    val pixels = canvas.pixels
    for (span in 0 until spans.size) {
      if (!swaps[spans.shapes[span]]) continue
      // the soft edge lies outside of the span.
      val row = spans.starts[span] / width * width
      for (index in max(row, spans.starts[span] - 2) until min(row + width, spans.ends[span] + 2)) {
        val at = index * 4
        val gray = (pixels.byte(at) + pixels.byte(at + 1) + pixels.byte(at + 2)) / 3
        val swapped = 255 - gray * room / 255
        pixels.paint(at, packRGB(swapped, swapped, swapped))
      }
    }
  }

  private companion object {
    /** The contrast of small lettering, which is what WCAG asks of text. */
    const val wordContrast = 4.5

    /** With less than this part of the contrast it needs, a word is lost. */
    const val lostBelow = 0.75

    /** Lettering from this height on is large, as a part of the tile's height. In the guide it is 17 dp. */
    const val largeAbove = 0.28

    /** A solid shape from this height on is a dot or a box, and not the dot of an i. */
    const val shapeAbove = 0.1
  }
}
