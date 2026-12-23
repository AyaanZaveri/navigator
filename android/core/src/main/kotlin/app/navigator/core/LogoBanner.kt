package app.navigator.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// logos that fill their canvas: banners, finished pictures, and marks on a white sheet.

/** The shape of the guide's tile. */
private const val tileAspect = 1.5

/** A shine is a tint of its background. A row end farther off is lettering that touches the edge. */
private const val shineReach = 200

internal class LogoBorder(val color: Int, val share: Double)

/**
 * The color most of the outer two pixels share. Grouped and not
 * averaged, so lettering that touches the edge is outvoted.
 */
internal fun LogoCanvas.border(): LogoBorder? {
  // 11 steps of 24 per channel.
  val sizes = IntArray(11 * 11 * 11)
  val reds = IntArray(sizes.size)
  val greens = IntArray(sizes.size)
  val blues = IntArray(sizes.size)
  var total = 0
  eachRingPixel { rgb ->
    val group = (redOf(rgb) / 24 * 11 + greenOf(rgb) / 24) * 11 + blueOf(rgb) / 24
    sizes[group] += 1
    reds[group] += redOf(rgb)
    greens[group] += greenOf(rgb)
    blues[group] += blueOf(rgb)
    total += 1
  }
  if (total == 0) return null
  var main = 0
  for (group in sizes.indices) if (sizes[group] > sizes[main]) main = group
  val shared = packRGB(reds[main] / sizes[main], greens[main] / sizes[main], blues[main] / sizes[main])
  var near = 0
  eachRingPixel { if (distance(it, shared) < LogoCanvas.tolerance) near += 1 }
  return LogoBorder(shared, near.toDouble() / total.toDouble())
}

/** The solid pixels of the two outer rows and columns, corners counted by both as swift counts them. */
private inline fun LogoCanvas.eachRingPixel(body: (Int) -> Unit) {
  for (x in 0 until width) {
    for (side in 0 until 4) {
      val y = if (side < 2) side else height - 4 + side
      if (y >= 0 && y < height && alpha(y * width + x) > 200) body(color(y * width + x))
    }
  }
  for (y in 0 until height) {
    for (side in 0 until 4) {
      val x = if (side < 2) side else width - 4 + side
      if (x >= 0 && x < width && alpha(y * width + x) > 200) body(color(y * width + x))
    }
  }
}

/** Makes the white around a logo clear, and leaves the white inside it. */
internal fun LogoCanvas.cutPaper() {
  val isCut = BooleanArray(count)
  // how far a pixel is from white. a checkerboard drawn as a stand-in for clear space is light gray.
  fun ink(index: Int): Int = 255 - min(pixels.byte(index * 4), min(pixels.byte(index * 4 + 1), pixels.byte(index * 4 + 2)))
  val open = Ints(1024)
  fun visit(index: Int) {
    if (isCut[index] || pixels.byte(index * 4 + 3) >= 128 && ink(index) > LogoCanvas.tolerance) return
    isCut[index] = true
    open.add(index)
  }
  for (x in 0 until width) {
    visit(x)
    visit(count - width + x)
  }
  for (y in 0 until height) {
    visit(y * width)
    visit(y * width + width - 1)
  }
  while (open.size > 0) {
    val index = open.removeLast()
    val x = index % width
    if (x > 0) visit(index - 1)
    if (x < width - 1) visit(index + 1)
    if (index >= width) visit(index - width)
    if (index < count - width) visit(index + width)
  }
  // a pixel at the edge is part ink and part white. the strongest ink beside it says how much.
  val edges = Ints(1024)
  val alphas = Ints(1024)
  for (y in 0 until height) {
    val top = max(0, y - 1)
    val bottom = min(height - 1, y + 1)
    for (x in 0 until width) {
      val index = y * width + x
      if (isCut[index]) continue
      val left = max(0, x - 1)
      val right = min(width - 1, x + 1)
      var touches = false
      var strongest = 72
      for (v in top..bottom) {
        for (u in left..right) if (isCut[v * width + u]) touches = true else strongest = max(strongest, ink(v * width + u))
      }
      if (!touches) continue
      edges.add(index)
      alphas.add(ink(index) * 255 / strongest)
    }
  }
  val soft = Ints(1024)
  for (item in 0 until edges.size) {
    val alpha = alphas[item]
    if (alpha >= 255) continue
    val at = edges[item] * 4
    for (channel in at until at + 3) pixels[channel] = max(0, 255 - (255 - pixels.byte(channel)) * 255 / max(1, alpha)).toByte()
    pixels[at + 3] = alpha.toByte()
    soft.add(edges[item])
  }
  for (index in 0 until count) if (isCut[index]) pixels.fill(0, index * 4, index * 4 + 4)
  this.soft = soft
}

/**
 * Moves a near black background to `color`. White stays white, and what
 * lies between moves by its share.
 */
internal fun LogoCanvas.lift(black: Int, color: Int) {
  fun table(from: Int, to: Int) = ByteArray(256) { (to + max(0, it - from) * (255 - to) / (255 - from)).toByte() }
  val reds = table(redOf(black), redOf(color))
  val greens = table(greenOf(black), greenOf(color))
  val blues = table(blueOf(black), blueOf(color))
  for (at in pixels.indices step 4) {
    pixels[at] = reds[pixels.byte(at)]
    pixels[at + 1] = greens[pixels.byte(at + 1)]
    pixels[at + 2] = blues[pixels.byte(at + 2)]
  }
}

/** How much of a logo's edge does not have the tile's color. */
internal fun LogoCanvas.seam(tile: Int): Double {
  val band = max(2, min(width, height) / 20)
  var total = 0
  var left = 0
  for (y in margin until height - margin) {
    val isEdge = y < margin + band || y >= height - margin - band
    for (x in margin until width - margin) {
      if (!isEdge && x >= margin + band && x < width - margin - band) continue
      total += 1
      if (distance(color(y * width + x), tile) > 6) left += 1
    }
  }
  return left.toDouble() / max(1, total).toDouble()
}

/**
 * A finished picture in the shape of a tile. What it lacks above and
 * below, or at the sides, goes on from its own edges. Null when it cannot.
 */
internal fun LogoCanvas.picture(border: Int?): LogoCanvas? {
  // round corners and a drawn frame would show inside the tile.
  val isRound = alpha(0) < 250 || alpha(width - 1) < 250 || alpha(count - width) < 250 || alpha(count - 1) < 250
  val trim = if (isRound) margin else max(1, min(width, height) / 50)
  val across = width - trim * 2
  val down = height - trim * 2
  if (across <= 4 || down <= 4) return null
  val shape = across.toDouble() / down.toDouble()
  if (shape < 0.8 || shape > 3.2 || !isCalm(trim, border)) return null
  // a mark that is not in the middle can be, on a tile of the border's color.
  val ink = if (border == null) null else ink(filled = true)
  if (ink != null && max(abs(ink.left + ink.width / 2 - 0.5), abs(ink.top + ink.height / 2 - 0.5)) >= 0.07) return null
  // a little air on every side, or a name touches the edge of the tile.
  val wide = across * 28 / 25
  val high = down * 28 / 25
  val picture = LogoCanvas.solid(
    width = max(wide, (high.toDouble() * tileAspect).toInt()),
    height = max(high, (wide.toDouble() / tileAspect).toInt()),
  )
  val left = (picture.width - across) / 2
  val top = (picture.height - down) / 2

  val behind = border ?: LogoTile.base.packed
  for (y in 0 until down) {
    val from = (trim + y) * width + trim
    val to = (top + y) * picture.width + left
    // what is left of a round corner takes the color beside it.
    var first = 0
    var last = across - 1
    while (first < last && alpha(from + first) < 250) first += 1
    while (last > first && alpha(from + last) < 250) last -= 1
    for (x in 0 until across) {
      val source = (from + min(last, max(first, x))) * 4
      val alpha = pixels.byte(source + 3)
      // clear spots inside a picture show what is around it.
      for (channel in 0 until 3) {
        val back = behind shr (16 - channel * 8) and 0xFF
        picture.pixels[(to + x) * 4 + channel] = ((pixels.byte(source + channel) * alpha + back * (255 - alpha)) / 255).toByte()
      }
    }
  }
  picture.extend(left, top, left + across - 1, top + down - 1)
  return picture
}

/** Continues the outer lines of a part of the canvas to the edges of the canvas. */
private fun LogoCanvas.extend(left: Int, top: Int, right: Int, bottom: Int) {
  for (y in top..bottom) {
    for (x in 0 until left) pixels.paint((y * width + x) * 4, color(y * width + left))
    for (x in right + 1 until width) pixels.paint((y * width + x) * 4, color(y * width + right))
  }
  for (y in 0 until top) pixels.copyInto(pixels, y * width * 4, top * width * 4, (top + 1) * width * 4)
  for (y in bottom + 1 until height) pixels.copyInto(pixels, y * width * 4, bottom * width * 4, (bottom + 1) * width * 4)
}

/** Whether each edge of a picture has a few colors at most, so that it can go on outside. */
private fun LogoCanvas.isCalm(trim: Int, border: Int?): Boolean {
  val across = width - trim * 2
  val down = height - trim * 2
  val corner = trim * width + trim
  var solid = 0
  var framed = 0
  for (side in 0 until 4) {
    val from = if (side == 1) corner + (down - 1) * width else if (side == 3) corner + across - 1 else corner
    val step = if (side < 2) 1 else width
    val count = if (side < 2) across else down
    // a step is a change that lasts.
    var steps = 0
    var began = 0
    var isNarrow = false
    var hasGap = false
    var even = -1
    var lastAt = -1
    var last = 0
    for (at in 0 until count) {
      if (alpha(from + at * step) < 250) continue
      val color = color(from + at * step)
      solid += 1
      if (border != null && distance(color, border) >= 60) framed += 1
      if (lastAt >= 0) {
        if ((at - lastAt) * 20 > count) hasGap = true
        if (distance(color, last) < 16) {
          if (even >= 0 && distance(color, even) >= 48) {
            if (steps > 0 && (at - began) * 8 < count) isNarrow = true
            steps += 1
            began = at
          }
          even = color
        }
      }
      lastAt = at
      last = color
    }
    // corners can be round or slanted. a gap in an edge is a shape, and a narrow stretch is a part of the mark.
    if (steps > 3 || isNarrow || hasGap) return false
  }
  // a line in another color runs around the picture: that color is the tile's.
  return framed * 2 < solid
}

/**
 * Takes the shine out of a banner. When a row starts and ends in one
 * color, that color is the row's background, so the whole row can move
 * to the tile's color. Null, and no change, when the rows are not like
 * that: a photo or a texture.
 */
internal fun LogoCanvas.flatten(border: Int?): Int? {
  if (width <= margin * 2 || height <= margin * 2) return null
  val rows = height - margin * 2
  val left = IntArray(rows) { color((margin + it) * width + margin) }
  val right = IntArray(rows) { color((margin + it) * width + width - 1 - margin) }
  // a shine often ends in a curve, so a row's background can be the
  // color a few rows up or down.
  val reach = max(2, rows / 7)
  fun near(row: Int): IntRange = max(0, row - reach) until min(rows, row + reach + 1)
  // light can fall from one side, so the two ends may differ, but each
  // must run smoothly from row to row. a photo or a texture does not.
  fun jumps(ends: IntArray): Int = (1 until ends.size).count { distance(ends[it - 1], ends[it]) >= LogoCanvas.tolerance }
  val matching = left.indices.count { row -> near(row).any { distance(left[row], right[it]) < LogoCanvas.tolerance * 3 } }
  if (matching.toDouble() < rows.toDouble() * 0.9 || max(jumps(left), jumps(right)) > 3) return null
  // two colors, one above the other, are a design. a shine is only paler.
  if ((3 until rows).any { distance(left[it - 3], left[it]) >= 90 && LogoColor.differs(left[it - 3], left[it]) }) return null
  val color = border ?: middleByContrast(left)
  if (!left.all { distance(it, color) < shineReach } || !right.all { distance(it, color) < shineReach }) return null

  val starts = IntArray(reach * 2 + 1)
  val ends = IntArray(reach * 2 + 1)
  for (y in margin until height - margin) {
    // the few different backgrounds this row can have, by their two ends.
    var backgrounds = 0
    // where light falls from no side, equal pixels move equally.
    var isEven = true
    for (row in near(y - margin)) {
      var known = false
      for (index in 0 until backgrounds) {
        if (distance(starts[index], left[row]) < 6 && distance(ends[index], right[row]) < 6) {
          known = true
          break
        }
      }
      if (known) continue
      starts[backgrounds] = left[row]
      ends[backgrounds] = right[row]
      if (left[row] != right[row]) isEven = false
      backgrounds += 1
    }
    var lastFrom = -1
    var lastTo = 0
    for (x in 0 until width) {
      val at = (y * width + x) * 4
      val pixel = pixels.rgb(at)
      if (isEven && pixel == lastFrom) {
        pixels.paint(at, lastTo)
        continue
      }
      val across = x.toDouble() / width.toDouble()
      var nearest = color
      var off = Int.MAX_VALUE
      for (index in 0 until backgrounds) {
        val start = starts[index]
        val end = ends[index]
        val here = packRGB(
          blend(redOf(start), redOf(end), across),
          blend(greenOf(start), greenOf(end), across),
          blend(blueOf(start), blueOf(end), across),
        )
        val away = distance(here, pixel)
        if (away < off) {
          nearest = here
          off = away
        }
      }
      var moved = color
      if (off > 14) {
        // the mark is painted over the shine, so the farther a pixel
        // is from the background, the more of it stays.
        val share = 1 - min(1.0, (off - 14).toDouble() / 80)
        moved = packRGB(
          move(redOf(pixel), redOf(nearest), redOf(color), share),
          move(greenOf(pixel), greenOf(nearest), greenOf(color), share),
          move(blueOf(pixel), blueOf(nearest), blueOf(color), share),
        )
      }
      pixels.paint(at, moved)
      lastFrom = pixel
      lastTo = moved
    }
  }
  // the drawn frame around a banner is not part of its mark.
  for (y in 0 until height) {
    for (x in 0 until width) {
      if (x >= margin && y >= margin && x < width - margin && y < height - margin) continue
      val at = (y * width + x) * 4
      pixels.paint(at, color)
      pixels[at + 3] = -1
    }
  }
  return color
}

private fun blend(a: Int, b: Int, across: Double): Int = (a.toDouble() + (b.toDouble() - a.toDouble()) * across).toInt()

// floor of x + 0.5 rounds as swift does wherever the clamp does not hide the difference.
private fun move(value: Int, from: Int, to: Int, share: Double): Int =
  floor(value.toDouble() - (from - to).toDouble() * share + 0.5).toInt().coerceIn(0, 255)

/** The middle color when sorted from least to most contrast with white, equal ones in their first order. */
private fun middleByContrast(colors: IntArray): Int {
  val contrasts = DoubleArray(colors.size) { LogoColor.whiteContrast(colors[it]) }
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
