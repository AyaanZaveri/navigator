package app.navigator.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// the logo pass from portal hop, whose /tiles page explains every rule and
// shows the logos behind each number. channel logos come from hosts that agree
// on nothing: white ink, black ink, finished rectangles, wide margins. on one
// neutral tile half of them are hard to read.
//
// inside this file a color is an Int, 0xRRGGBB, so a fast scroll through many
// logos allocates nothing per pixel.

/**
 * How a channel's logo sits on its tile: the tile's color, the logo redrawn
 * in white where that color comes from the logo, and where its ink is.
 */
@Serializable
data class LogoTile(
  val route: Route,
  /** The tile's color, or null for the neutral tile. */
  val color: RGB? = null,
  /** The redrawn logo, premultiplied RGBA8 in the measured size, or null to draw the original. */
  val pixels: ByteArray? = null,
  /** The canvas's width over its height. */
  val aspect: Double,
  /** Where the ink is inside the canvas. */
  val ink: WordmarkBounds,
  /** White artwork with no color of its own, which reads on any dark enough tile. */
  val isWhite: Boolean = false,
) {
  /** Channel values from 0 to 255. */
  @Serializable
  data class RGB(val red: Int, val green: Int, val blue: Int)

  /** Which rule decided. */
  @Serializable
  enum class Route(val rawValue: String) {
    /** Drawn as it is on the neutral tile. */
    @SerialName("plain")
    plain("plain"),

    /** The logo fills its canvas, and the tile continues its edge color. */
    @SerialName("border")
    border("border"),

    /** Many colors beside dark lettering, on a light tile. */
    @SerialName("paper")
    paper("paper"),

    /** Dark ink with no color, turned white. */
    @SerialName("whitened")
    whitened("whitened"),

    /** One color: the tile takes it and the mark turns white. */
    @SerialName("redrawn")
    redrawn("redrawn"),
    ;

    companion object {
      fun fromRawValue(raw: String): Route? = entries.firstOrNull { it.rawValue == raw }
    }
  }

  /** Where the whole canvas goes, as [placement] answers it. */
  data class Placement(val x: Double, val y: Double, val width: Double, val height: Double)

  /**
   * The tile in a color the logo does not have, such as the one behind an
   * older version of it. Null when white is hard to read on it, or when it
   * is as gray as the neutral tile.
   */
  fun recolored(color: RGB): LogoTile? {
    val chroma = max(color.red, max(color.green, color.blue)) - min(color.red, min(color.green, color.blue))
    if (!isWhite || chroma <= 40 || whiteContrast(color) < contrast) return null
    return copy(color = color)
  }

  /**
   * Where to draw the whole canvas so its ink fills `width` by `height`.
   * The logo's own margin hangs outside and is cut off.
   */
  fun placement(width: Double, height: Double): Placement {
    val fitted = min(width, height * aspect)
    // a tiny mark in a large canvas grows, but not until it is soft.
    val drawn = min(width / ink.width, min(height / ink.height * aspect, fitted * (if (route == Route.border) 2.6 else 1.8)))
    val tall = drawn / aspect
    return Placement(width / 2 - drawn * (ink.left + ink.width / 2), height / 2 - tall * (ink.top + ink.height / 2), drawn, tall)
  }

  // a data class compares arrays by identity; swift compares their bytes.
  override fun equals(other: Any?): Boolean =
    this === other ||
      other is LogoTile && route == other.route && color == other.color && pixels.contentEquals(other.pixels) &&
      aspect == other.aspect && ink == other.ink && isWhite == other.isWhite

  override fun hashCode(): Int {
    var result = route.hashCode()
    result = 31 * result + color.hashCode()
    result = 31 * result + pixels.contentHashCode()
    result = 31 * result + aspect.hashCode()
    result = 31 * result + ink.hashCode()
    return 31 * result + isWhite.hashCode()
  }

  /** What the rules need to know about one color. One object is read into again and again. */
  private class Reading {
    var kind: Byte = Kind.clear
    var ink: Byte = Ink.clear
    var isDark = false
    var isFaint = false
    var isDim = false
    var hueX = 0.0
    var hueY = 0.0
    var hue = 0
    var chroma = 0

    fun read(rgb: Int) {
      hsl(rgb) { degrees, saturation, lightness ->
        val hasColor = saturation > 0.25 && lightness > 0.12 && lightness < 0.95
        kind = if (hasColor || lightness < 0.5) Kind.mark else Kind.light
        isDark = lightness < darkInk
        isDim = lightness < 0.8
        ink = if (hasColor) Ink.color else if (isDark) Ink.dark else Ink.light
        isFaint = whiteContrast(rgb) > faintAbove
        if (hasColor) {
          hueX = cos(degrees * PI / 180)
          hueY = sin(degrees * PI / 180)
          hue = (degrees / 10).toInt() % 36
          // chroma, not saturation: pale pink and pure red are equally saturated.
          chroma = max(red(rgb), max(green(rgb), blue(rgb))) - min(red(rgb), min(green(rgb), blue(rgb)))
        } else {
          hueX = 0.0
          hueY = 0.0
          hue = 0
          chroma = 0
        }
      }
    }
  }

  private object Kind {
    const val clear: Byte = 0
    const val mark: Byte = 1
    const val light: Byte = 2
  }

  private object Ink {
    const val clear: Byte = 0
    const val light: Byte = 1
    const val dark: Byte = 2
    const val color: Byte = 3
  }

  private class Holes(val shine: Int, val loose: Int, val painted: Int)

  private class Border(val color: Int, val share: Double)

  companion object {
    /** The longest edge to measure. The largest tile is under 400 pixels wide. */
    const val maxEdge: Int = 384

    /**
     * The neutral tile. One color in light and dark mode: what is left for
     * it is almost all white artwork, which needs a dark tile.
     */
    val base: RGB = RGB(0x26, 0x26, 0x26)
    internal val paper: RGB = RGB(0xFA, 0xFA, 0xFA)

    private const val opaqueBelow = 0.12
    private const val manyHuesAbove = 0.25
    /** The tile's color must be the color of the logo, not of one small part of it. */
    private const val accentShareBelow = 0.8
    private const val colorfulAbove = 0.04
    private const val enclosedAbove = 0.55
    private const val evenAbove = 0.6
    private const val contrast = 3.0
    private const val borderShare = 0.6
    /** A shine is a tint of its background. A row end farther off is lettering that touches the edge. */
    private const val shineReach = 200
    private const val tolerance = 28
    private const val wordmarkShare = 0.15
    private const val wordmarkDark = 0.4
    private const val darkInkShare = 0.35
    private const val darkInk = 0.45
    /** Ink this far from white is under 1.7:1 on the neutral tile. */
    private const val faintAbove = 9.0
    private const val faintShare = 0.35
    private const val looseLightShare = 0.4
    private const val shineShare = 0.02
    private const val engravedShare = 0.03

    /**
     * Measures a premultiplied RGBA8 logo, the byte order
     * `Bitmap.copyPixelsToBuffer` gives for `ARGB_8888`. Null for an empty buffer.
     */
    fun make(rgba: ByteArray, width: Int, height: Int): LogoTile? {
      val count = width * height
      if (width <= 0 || height <= 0 || rgba.size < count * 4) return null

      // premultiplied edges read darker than the file stores them, which moves every lightness test.
      val pixels = rgba.copyOf()
      var at = 0
      while (at < count * 4) {
        val alpha = pixels.byte(at + 3)
        if (alpha > 0 && alpha < 255) {
          pixels[at] = min(255, (pixels.byte(at) * 255 + alpha / 2) / alpha).toByte()
          pixels[at + 1] = min(255, (pixels.byte(at + 1) * 255 + alpha / 2) / alpha).toByte()
          pixels[at + 2] = min(255, (pixels.byte(at + 2) * 255 + alpha / 2) / alpha).toByte()
        }
        at += 4
      }

      val kind = ByteArray(count)
      val inks = ByteArray(count)
      var opaque = 0
      var colored = 0
      var gray = 0
      var darkGray = 0
      var dark = 0
      var faint = 0
      var dim = 0
      // hues are angles and add up as directions: 359 and 1 are both red.
      var hueX = 0.0
      var hueY = 0.0
      val hues = IntArray(36)
      var bestChroma = 0
      var accent = -1
      // a logo is mostly runs of one color, so a color is read once per run.
      var last = -1
      val reading = Reading()
      for (index in 0 until count) {
        val start = index * 4
        if (pixels.byte(start + 3) < 128) continue
        val packed = pixels.rgb(start)
        if (packed != last) {
          last = packed
          reading.read(packed)
          if (reading.chroma > bestChroma) {
            bestChroma = reading.chroma
            accent = packed
          }
        }
        opaque += 1
        kind[index] = reading.kind
        inks[index] = reading.ink
        if (reading.isDark) dark += 1
        if (reading.isDim) dim += 1
        if (reading.isFaint) faint += 1
        if (reading.ink == Ink.color) {
          colored += 1
          hueX += reading.hueX
          hueY += reading.hueY
          hues[reading.hue] += 1
        } else {
          gray += 1
          if (reading.isDark) darkGray += 1
        }
      }

      val aspect = width.toDouble() / height.toDouble()
      fun tile(route: Route, color: RGB? = null) =
        LogoTile(route = route, color = color, aspect = aspect, ink = ink(pixels, width, height, filled = route == Route.border))

      if (1 - opaque.toDouble() / count.toDouble() < opaqueBelow) {
        val edge = border(pixels, width, height)
        val border = if (edge != null && edge.share >= borderShare) edge.color else null
        val color = flatten(pixels, width, height, border)
          ?: return if (border != null) tile(Route.border, unpack(border)) else tile(Route.plain)
        return tile(Route.border, unpack(color)).copy(pixels = pixels)
      }

      val spread = if (colored < 20) 0.0 else 1 - hypot(hueX / colored.toDouble(), hueY / colored.toDouble())
      // the hues within 30 degrees of the accent. a yellow logo with a pink
      // corner is not one color, though its average says so.
      val accentHue = if (accent < 0) 0 else hsl(accent) { degrees, _, _ -> (degrees / 10).toInt() % 36 }
      var likeAccent = 0
      for (step in -3..3) likeAccent += hues[(accentHue + step + 36) % 36]
      if (spread > manyHuesAbove || colored >= 20 && likeAccent.toDouble() / colored.toDouble() < accentShareBelow) {
        val hasLettering = gray.toDouble() / opaque.toDouble() >= wordmarkShare
        val isDark = gray > 0 && darkGray.toDouble() / gray.toDouble() >= wordmarkDark
        // dark blue lettering is as lost on a dark tile as black is.
        val isFaint = faint.toDouble() / opaque.toDouble() >= faintShare
        return if (hasLettering && isDark || isFaint) tile(Route.paper, paper) else tile(Route.plain)
      }

      val color: Int
      val hasColor = opaque > 0 && colored.toDouble() / opaque.toDouble() >= colorfulAbove
      if (hasColor && accent >= 0) {
        color = darkened(accent)
      } else {
        if (!(opaque > 0 && dark.toDouble() / opaque.toDouble() >= darkInkShare)) {
          // no dark or gray parts either: those would sink into a colored tile.
          return tile(Route.plain).copy(
            isWhite = opaque > 0 && dark.toDouble() / opaque.toDouble() < 0.05 && dim.toDouble() / opaque.toDouble() < 0.1,
          )
        }
        color = pack(base)
      }
      if (hasColor && darkGray > 0 && engraved(inks, width, height).toDouble() / opaque.toDouble() >= engravedShare) {
        // dark lettering on a colored box: in one color, both turn into a blank block.
        return if (faint.toDouble() / opaque.toDouble() >= faintShare) tile(Route.paper, paper) else tile(Route.plain)
      }
      val light = fillHoles(pixels, kind, width, height, color)
      // the logo keeps its own colors in two cases, so start from the file again.
      if (light.shine.toDouble() / opaque.toDouble() >= shineShare) {
        // a glossy mark turns to a blob in one color.
        return tile(Route.paper, paper)
      }
      if (light.loose.toDouble() / opaque.toDouble() >= looseLightShare) {
        // white lettering already reads on the dark tile, and one small
        // colored sign beside it is not the channel's color.
        return tile(Route.plain)
      }
      // white ink, and premultiplied again for drawing. where the ink is does not depend on its color.
      val result = tile(if (hasColor) Route.redrawn else Route.whitened, if (hasColor) unpack(color) else null)
      for (index in 0 until count) {
        val start = index * 4
        val alpha = pixels.byte(start + 3)
        if (kind[index] == Kind.mark) {
          val white = alpha.toByte()
          pixels[start] = white
          pixels[start + 1] = white
          pixels[start + 2] = white
        } else if (alpha < 255) {
          pixels[start] = ((pixels.byte(start) * alpha + 127) / 255).toByte()
          pixels[start + 1] = ((pixels.byte(start + 1) * alpha + 127) / 255).toByte()
          pixels[start + 2] = ((pixels.byte(start + 2) * alpha + 127) / 255).toByte()
        }
      }
      // painted holes have the neutral tile's color, so only a logo without them can move.
      return result.copy(pixels = pixels, isWhite = !hasColor && light.painted == 0)
    }

    // MARK: Rules

    /** How many dark gray pixels sit on color: each run of them that has color at both ends. */
    private fun engraved(inks: ByteArray, width: Int, height: Int): Int {
      var total = 0
      var index = 0
      repeat(height) {
        var last = Ink.clear
        var run = 0
        repeat(width) {
          val here = inks[index]
          index += 1
          if (here == Ink.dark) {
            run += 1
          } else {
            if (run > 0 && last == Ink.color && here == Ink.color) total += run
            last = here
            run = 0
          }
        }
      }
      return total
    }

    /**
     * Paints the light regions inside the mark with the tile's color, so
     * the hole of an O stays a hole when the mark turns white. Returns how
     * many light pixels are a painted shine, how many stand free, and how many were painted.
     */
    private fun fillHoles(pixels: ByteArray, kind: ByteArray, width: Int, height: Int, color: Int): Holes {
      var shine = 0
      var loose = 0
      var painted = 0
      val seen = BooleanArray(kind.size)
      val region = IntArray(kind.size)
      // the values inside, away from the soft edge, counted by value so the median needs no sort.
      val inside = IntArray(256)
      for (start in kind.indices) {
        if (kind[start] != Kind.light || seen[start]) continue
        region[0] = start
        var size = 1
        seen[start] = true
        var head = 0
        var onMark = 0
        var onRest = 0
        var insideCount = 0
        inside.fill(0)
        while (head < size) {
          val index = region[head]
          head += 1
          val x = index % width
          val y = index / width
          var edge = false
          // four neighbors: a diagonal gap would join a hole to the outside.
          for (side in 0 until 4) {
            val next = when (side) {
              0 -> if (x > 0) index - 1 else -1
              1 -> if (x < width - 1) index + 1 else -1
              2 -> if (y > 0) index - width else -1
              else -> if (y < height - 1) index + width else -1
            }
            if (next < 0) {
              onRest += 1
              edge = true
            } else if (kind[next] == Kind.light) {
              if (!seen[next]) {
                seen[next] = true
                region[size] = next
                size += 1
              }
            } else {
              edge = true
              if (kind[next] == Kind.mark) onMark += 1 else onRest += 1
            }
          }
          if (!edge) {
            val at = index * 4
            inside[min(pixels.byte(at), min(pixels.byte(at + 1), pixels.byte(at + 2)))] += 1
            insideCount += 1
          }
        }
        if (!(onMark + onRest > 0 && onMark.toDouble() / (onMark + onRest).toDouble() >= enclosedAbove)) {
          loose += size
          continue
        }
        // a hole is one flat color. a painted shine fades, and cutting it
        // out would take a bite from a glossy logo.
        if (insideCount > 40) {
          var middle = 0
          var below = inside[0]
          while (below <= insideCount / 2) {
            middle += 1
            below += inside[middle]
          }
          var even = 0
          for (value in max(0, middle - tolerance + 1)..min(255, middle + tolerance - 1)) even += inside[value]
          if (even.toDouble() / insideCount.toDouble() < evenAbove) {
            shine += size
            continue
          }
        }
        painted += size
        for (member in 0 until size) pixels.paint(region[member] * 4, color)
      }
      return Holes(shine, loose, painted)
    }

    /**
     * Takes the shine out of a banner. When a row starts and ends in one
     * color, that color is the row's background, so the whole row can move
     * to the tile's color. Null, and no change, when the rows are not like
     * that: a photo or a texture.
     */
    private fun flatten(pixels: ByteArray, width: Int, height: Int, border: Int?): Int? {
      val margin = margin(width, height)
      if (width <= margin * 2 || height <= margin * 2) return null
      fun at(x: Int, y: Int): Int = pixels.rgb((y * width + x) * 4)
      val count = height - margin * 2
      val left = IntArray(count) { at(margin, margin + it) }
      val right = IntArray(count) { at(width - 1 - margin, margin + it) }
      // a shine often ends in a curve, so a row's background can be the
      // color a few rows up or down.
      val reach = max(2, count / 7)
      fun near(row: Int): IntRange = max(0, row - reach) until min(count, row + reach + 1)
      // light can fall from one side, so the two ends may differ, but each
      // must run smoothly from row to row. a photo or a texture does not.
      fun jumps(ends: IntArray): Int {
        var total = 0
        for (row in 1 until ends.size) if (distance(ends[row - 1], ends[row]) >= tolerance) total += 1
        return total
      }
      var matching = 0
      for (row in 0 until count) {
        for (other in near(row)) {
          if (distance(left[row], right[other]) < tolerance * 3) {
            matching += 1
            break
          }
        }
      }
      if (matching.toDouble() < count.toDouble() * 0.9 || max(jumps(left), jumps(right)) > 3) return null
      val color = border ?: middleByContrast(left)
      if (!left.all { distance(it, color) < shineReach } || !right.all { distance(it, color) < shineReach }) return null
      val starts = IntArray(reach * 2 + 1)
      val ends = IntArray(reach * 2 + 1)
      for (y in margin until height - margin) {
        // the few different backgrounds this row can have, by their two ends.
        var backgrounds = 0
        for (row in near(y - margin)) {
          var known = false
          for (index in 0 until backgrounds) {
            if (distance(starts[index], left[row]) < 6 && distance(ends[index], right[row]) < 6) {
              known = true
              break
            }
          }
          if (!known) {
            starts[backgrounds] = left[row]
            ends[backgrounds] = right[row]
            backgrounds += 1
          }
        }
        for (x in 0 until width) {
          val pixel = at(x, y)
          val across = x.toDouble() / width.toDouble()
          var nearest = color
          var off = Int.MAX_VALUE
          for (index in 0 until backgrounds) {
            val start = starts[index]
            val end = ends[index]
            val here = pack(
              blend(red(start), red(end), across),
              blend(green(start), green(end), across),
              blend(blue(start), blue(end), across),
            )
            val away = distance(here, pixel)
            if (away < off) {
              nearest = here
              off = away
            }
          }
          val index = (y * width + x) * 4
          if (off <= 14) {
            pixels.paint(index, color)
            continue
          }
          // the mark is painted over the shine, so the farther a pixel
          // is from the background, the more of it stays.
          val share = 1 - min(1.0, (off - 14).toDouble() / 80)
          pixels[index] = moved(red(pixel), red(nearest), red(color), share)
          pixels[index + 1] = moved(green(pixel), green(nearest), green(color), share)
          pixels[index + 2] = moved(blue(pixel), blue(nearest), blue(color), share)
        }
      }
      // the drawn frame around a banner is not part of its mark.
      for (y in 0 until height) {
        for (x in 0 until width) {
          if (x >= margin && y >= margin && x < width - margin && y < height - margin) continue
          val index = (y * width + x) * 4
          pixels.paint(index, color)
          pixels[index + 3] = 255.toByte()
        }
      }
      return color
    }

    private fun blend(a: Int, b: Int, across: Double): Int = (a.toDouble() + (b.toDouble() - a.toDouble()) * across).toInt()

    // floor of x + 0.5 rounds as swift does wherever the clamp does not hide the difference.
    private fun moved(value: Int, from: Int, to: Int, share: Double): Byte =
      floor(value.toDouble() - (from - to).toDouble() * share + 0.5).toInt().coerceIn(0, 255).toByte()

    /** The middle color when sorted from least to most contrast with white, equal ones in their first order. */
    private fun middleByContrast(colors: IntArray): Int {
      val contrasts = DoubleArray(colors.size) { whiteContrast(colors[it]) }
      val sorted = contrasts.copyOf().apply { sort() }
      val middle = sorted[colors.size / 2]
      var skip = colors.size / 2 - sorted.indexOfFirst { it == middle }
      for (index in colors.indices) {
        if (contrasts[index] != middle) continue
        if (skip == 0) return colors[index]
        skip -= 1
      }
      return colors[colors.size / 2]
    }

    /** The outer pixels of a filled logo often hold a drawn frame or a rounded corner. */
    private fun margin(width: Int, height: Int): Int = max(2, (min(width, height).toDouble() * 0.06).toInt())

    /**
     * The color most of the outer two pixels share. Grouped and not
     * averaged, so lettering that touches the edge is outvoted.
     */
    private fun border(pixels: ByteArray, width: Int, height: Int): Border? {
      // 11 steps of 24 per channel.
      val sizes = IntArray(11 * 11 * 11)
      val reds = IntArray(sizes.size)
      val greens = IntArray(sizes.size)
      val blues = IntArray(sizes.size)
      var total = 0
      var largest = -1
      eachRingPixel(pixels, width, height) { rgb ->
        val group = (red(rgb) / 24 * 11 + green(rgb) / 24) * 11 + blue(rgb) / 24
        sizes[group] += 1
        reds[group] += red(rgb)
        greens[group] += green(rgb)
        blues[group] += blue(rgb)
        total += 1
        if (largest < 0 || sizes[group] > sizes[largest]) largest = group
      }
      if (largest < 0) return null
      val size = sizes[largest]
      val color = pack(reds[largest] / size, greens[largest] / size, blues[largest] / size)
      var near = 0
      eachRingPixel(pixels, width, height) { if (distance(it, color) < tolerance) near += 1 }
      return Border(color, near.toDouble() / total.toDouble())
    }

    /** The solid pixels of the two outer rows and columns, corners counted by both as swift counts them. */
    private inline fun eachRingPixel(pixels: ByteArray, width: Int, height: Int, body: (Int) -> Unit) {
      for (x in 0 until width) {
        for (side in 0 until 4) {
          val y = if (side < 2) side else height - 4 + side
          if (y < 0 || y >= height || pixels.byte((y * width + x) * 4 + 3) <= 200) continue
          body(pixels.rgb((y * width + x) * 4))
        }
      }
      for (y in 0 until height) {
        for (side in 0 until 4) {
          val x = if (side < 2) side else width - 4 + side
          if (x < 0 || x >= width || pixels.byte((y * width + x) * 4 + 3) <= 200) continue
          body(pixels.rgb((y * width + x) * 4))
        }
      }
    }

    /**
     * Where the mark is. A filled logo has no clear space to ignore, so
     * each row is compared with its own two ends: many banners have a shine
     * from edge to edge, and it is background, not mark.
     */
    private fun ink(pixels: ByteArray, width: Int, height: Int, filled: Boolean): WordmarkBounds {
      val margin = if (filled) margin(width, height) else 0
      if (width <= margin * 2 || height <= margin * 2) return WordmarkBounds.full
      val rows = IntArray(height)
      val columns = IntArray(width)
      for (y in margin until height - margin) {
        val start = pixels.rgb((y * width + margin) * 4)
        val end = pixels.rgb((y * width + width - 1 - margin) * 4)
        var inked = 0
        var index = (y * width + margin) * 4
        for (x in margin until width - margin) {
          if (pixels.byte(index + 3) >= 128) {
            val here = pixels.rgb(index)
            if (!filled || min(distance(here, start), distance(here, end)) >= tolerance) {
              inked += 1
              columns[x] += 1
            }
          }
          index += 4
        }
        rows[y] = inked
      }
      // two pixels, so one speck does not shrink the logo.
      var top = 0
      while (top < height && rows[top] <= 1) top += 1
      var left = 0
      while (left < width && columns[left] <= 1) left += 1
      if (top == height || left == width) return WordmarkBounds.full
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

    // MARK: Color

    private fun ByteArray.byte(index: Int): Int = this[index].toInt() and 0xFF

    private fun ByteArray.rgb(index: Int): Int = pack(byte(index), byte(index + 1), byte(index + 2))

    private fun ByteArray.paint(index: Int, color: Int) {
      this[index] = red(color).toByte()
      this[index + 1] = green(color).toByte()
      this[index + 2] = blue(color).toByte()
    }

    private fun pack(red: Int, green: Int, blue: Int): Int = (red shl 16) or (green shl 8) or blue

    private fun pack(color: RGB): Int = pack(color.red, color.green, color.blue)

    private fun unpack(color: Int): RGB = RGB(red(color), green(color), blue(color))

    private fun red(color: Int): Int = color shr 16

    private fun green(color: Int): Int = (color shr 8) and 0xFF

    private fun blue(color: Int): Int = color and 0xFF

    private fun distance(a: Int, b: Int): Int =
      max(abs(red(a) - red(b)), max(abs(green(a) - green(b)), abs(blue(a) - blue(b))))

    /** How much light each of the 256 channel values gives off. */
    private val linear = DoubleArray(256) {
      val c = it.toDouble() / 255
      if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun whiteContrast(color: Int): Double =
      1.05 / (0.2126 * linear[red(color)] + 0.7152 * linear[green(color)] + 0.0722 * linear[blue(color)] + 0.05)

    internal fun whiteContrast(color: RGB): Double = whiteContrast(pack(color))

    /**
     * The lightest form of a color that white still reads on, at 3:1. By
     * contrast and not lightness, because yellow gives off far more light than red.
     */
    internal fun darkened(color: RGB): RGB = unpack(darkened(pack(color)))

    private fun darkened(color: Int): Int {
      if (whiteContrast(color) >= contrast) return color
      return hsl(color) { hue, saturation, lightness ->
        var low = 0.0
        var high = lightness
        repeat(20) {
          val middle = (low + high) / 2
          if (whiteContrast(rgb(hue, saturation, middle)) >= contrast) low = middle else high = middle
        }
        rgb(hue, saturation, low)
      }
    }

    // inline, so the three results need no object to travel in.
    private inline fun <T> hsl(color: Int, body: (hue: Double, saturation: Double, lightness: Double) -> T): T {
      val r = red(color).toDouble() / 255
      val g = green(color).toDouble() / 255
      val b = blue(color).toDouble() / 255
      val high = max(r, max(g, b))
      val low = min(r, min(g, b))
      val delta = high - low
      val lightness = (high + low) / 2
      var hue = 0.0
      var saturation = 0.0
      if (delta > 0) {
        hue = if (high == r) ((g - b) / delta) % 6.0 else if (high == g) (b - r) / delta + 2 else (r - g) / delta + 4
        hue *= 60
        if (hue < 0) hue += 360
        saturation = delta / (1 - abs(2 * lightness - 1))
      }
      return body(hue, saturation, lightness)
    }

    private fun rgb(hue: Double, saturation: Double, lightness: Double): Int {
      val c = (1 - abs(2 * lightness - 1)) * saturation
      val m = lightness - c / 2
      val x = c * (1 - abs((hue / 60) % 2.0 - 1))
      fun byte(value: Double): Int = floor((value + m) * 255 + 0.5).toInt().coerceIn(0, 255)
      fun of(r: Double, g: Double, b: Double) = pack(byte(r), byte(g), byte(b))
      return when ((hue / 60).toInt() % 6) {
        0 -> of(c, x, 0.0)
        1 -> of(x, c, 0.0)
        2 -> of(0.0, c, x)
        3 -> of(0.0, x, c)
        4 -> of(x, 0.0, c)
        else -> of(c, 0.0, x)
      }
    }
  }
}
