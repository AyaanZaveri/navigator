package app.navigator.core

import kotlin.math.max
import kotlin.math.min

// a logo in one color, white or black on a tile that has its color.

private const val enclosedAbove = 0.55
private const val evenAbove = 0.6

/** Takes away the soft shadow under a logo. A flat tile has none, and one turned white is a smear. */
internal fun LogoCanvas.dropShadow() {
  fun isShade(index: Int): Boolean {
    val alpha = alpha(index)
    if (alpha == 0 || alpha >= 230) return false
    val color = color(index)
    return highOf(color) < 0x50 && chromaOf(color) < 0x20
  }
  val shade = Ints(256)
  for (item in 0 until soft.size) {
    val index = soft[item]
    val x = index % width
    if (index < width || index >= (height - 1) * width || x == 0 || x == width - 1 || !isShade(index)) continue
    if (!isShade(index - 1) || !isShade(index + 1) || !isShade(index - width) || !isShade(index + width)) continue
    // a shadow fades. a glass panel does not.
    if (alpha(index - 1) != alpha(index + 1) || alpha(index - width) != alpha(index + width)) shade.add(index)
  }
  if (shade.size * 100 < count) return
  for (item in 0 until shade.size) {
    val at = shade[item] * 4 + 3
    pixels[at] = 0
    pixels[at - 4] = 0
    pixels[at + 4] = 0
    pixels[at - width * 4] = 0
    pixels[at + width * 4] = 0
  }
}

/** How many pixels fade into the page: a blur or a glow, not the thin soft edge that every letter has. */
internal fun LogoCanvas.faded(): Int {
  fun isSoft(index: Int): Boolean = alpha(index) in 13 until 243
  var faded = 0
  for (item in 0 until soft.size) {
    val index = soft[item]
    val x = index % width
    if (index < width || index >= (height - 1) * width || x == 0 || x == width - 1 || !isSoft(index)) continue
    if (!isSoft(index - 1) || !isSoft(index + 1) || !isSoft(index - width) || !isSoft(index + width)) continue
    // an even glass panel has a clean outline.
    if (alpha(index - 1) != alpha(index + 1) || alpha(index - width) != alpha(index + width)) faded += 1
  }
  return faded
}

/**
 * Paints the light regions inside the mark with the tile's color, so
 * the hole of an O stays a hole when the mark turns white.
 */
internal fun LogoCanvas.fillHoles(bits: ByteArray, ground: Int, mark: Int): LogoHoles {
  val holes = LogoHoles()
  fun level(index: Int): Int = min(pixels.byte(index * 4), min(pixels.byte(index * 4 + 1), pixels.byte(index * 4 + 2)))

  // four neighbors: a diagonal gap would join a hole to the outside.
  val spans = LogoShapes(bits, width, mask = LogoBit.light, corners = false)
  val area = IntArray(spans.count)
  val marks = IntArray(spans.count)
  val rests = IntArray(spans.count)
  for (span in 0 until spans.size) {
    val start = spans.starts[span]
    val end = spans.ends[span]
    var onMark = 0
    var onRest = 0
    if (start % width > 0 && bits[start - 1].toInt() != 0) onMark += 1 else onRest += 1
    if (end % width > 0 && bits[end].toInt() != 0) onMark += 1 else onRest += 1
    if (start < width) {
      onRest += end - start
    } else {
      for (index in start - width until end - width) {
        val near = bits[index].toInt()
        if (near and LogoBit.light == 0) if (near != 0) onMark += 1 else onRest += 1
      }
    }
    if (end + width > count) {
      onRest += end - start
    } else {
      for (index in start + width until end + width) {
        val near = bits[index].toInt()
        if (near and LogoBit.light == 0) if (near != 0) onMark += 1 else onRest += 1
      }
    }
    val shape = spans.shapes[span]
    area[shape] += end - start
    marks[shape] += onMark
    rests[shape] += onRest
  }
  val isHole = BooleanArray(spans.count)
  // where its counts are in `levels`, for a region that can be a shine.
  val slot = IntArray(spans.count) { -1 }
  var slots = 0
  for (shape in area.indices) {
    if (area[shape] == 0) continue
    isHole[shape] = marks[shape].toDouble() >= (marks[shape] + rests[shape]).toDouble() * enclosedAbove
    if (isHole[shape] && area[shape] > 40) {
      slot[shape] = slots
      slots += 1
    }
  }
  // the values inside a region, away from the soft edge.
  val levels = IntArray(slots * 256)
  val inside = IntArray(spans.count)
  val bright = IntArray(spans.count)
  for (span in 0 until spans.size) {
    val start = spans.starts[span]
    val end = spans.ends[span]
    val shape = spans.shapes[span]
    for (index in start until end) if (level(index) >= 0xCC) bright[shape] += 1
    if (slot[shape] < 0 || end - start <= 2 || start < width || end + width > count) continue
    for (index in start + 1 until end - 1) {
      if (bits[index - width].toInt() and bits[index + width].toInt() and LogoBit.light == 0) continue
      levels[slot[shape] * 256 + level(index)] += 1
      inside[shape] += 1
    }
  }
  // a hole is one flat color. a painted shine fades, and cutting it
  // out would take a bite from a glossy logo.
  for (shape in inside.indices) {
    if (inside[shape] <= 40) continue
    val first = slot[shape] * 256
    var middle = 0
    var below = levels[first]
    while (below <= inside[shape] / 2) {
      middle += 1
      below += levels[first + middle]
    }
    var even = 0
    for (value in max(0, middle - LogoCanvas.tolerance + 1)..min(255, middle + LogoCanvas.tolerance - 1)) even += levels[first + value]
    if (even.toDouble() < inside[shape].toDouble() * evenAbove) isHole[shape] = false
  }
  for (shape in area.indices) if (isHole[shape]) holes.painted += area[shape] else holes.loose += area[shape]
  for (span in 0 until spans.size) {
    val shape = spans.shapes[span]
    // gray lettering is hard to read on a colored tile, so it takes the color of the mark.
    if (!isHole[shape] && bright[shape] * 10 >= area[shape]) continue
    for (index in spans.starts[span] until spans.ends[span]) {
      if (isHole[shape]) bits[index] = (bits[index].toInt() or LogoBit.hole).toByte()
      pixels.paint(index * 4, if (isHole[shape]) ground else mark)
    }
  }
  holes.melt(pixels, bits, width)
  return holes
}

/** Paints the mark in one color, and leaves the holes. A black mark takes the free light parts too. */
internal fun LogoCanvas.paintMark(mark: Int, bits: ByteArray, withLight: Boolean) {
  val turns = if (withLight) LogoBit.mark or LogoBit.light else LogoBit.mark
  for (index in bits.indices) {
    val here = bits[index].toInt()
    if (here and turns != 0 && here and LogoBit.hole == 0) pixels.paint(index * 4, mark)
  }
  // the faint outer half of a soft edge is too clear to count, but it has the old color.
  for (item in 0 until soft.size) if (bits[soft[item]].toInt() == 0) pixels.paint(soft[item] * 4, mark)
}

/** What happens to a logo that turns into one color. */
internal class LogoHoles {
  /** How many light pixels stand free, and how many were painted. */
  var loose = 0
  var painted = 0

  /** How many pixels of lettering melt into what is beside them. */
  var lost = 0

  /**
   * How many ends the stretches of the mark have, and how many steps between
   * two colors are inside them. The ends stay, and the steps go.
   */
  var ends = 0
  var merged = 0

  /** What a single color takes from the logo, read from the stretches of each row. */
  fun melt(pixels: ByteArray, bits: ByteArray, width: Int) {
    val clear = 0
    val mark = 1
    val free = 2
    val hole = 3
    val thin = max(4, width / 24)
    for (row in bits.indices step width) {
      val end = row + width
      var index = row
      // the two stretches before this one.
      var before = clear
      var last = clear
      var lastLength = 0
      while (index <= end) {
        val start = index
        var kind = clear
        if (index == end) {
          index += 1
        } else if (bits[index].toInt() == 0) {
          while (index < end && bits[index].toInt() == 0) index += 1
        } else if (bits[index].toInt() and LogoBit.mark != 0) {
          kind = mark
          while (index < end && bits[index].toInt() and LogoBit.mark != 0) index += 1
          countSteps(pixels, start, index, thin)
        } else {
          kind = if (bits[index].toInt() and LogoBit.hole != 0) hole else free
          while (index < end && bits[index].toInt() and LogoBit.light != 0) index += 1
        }
        // light lettering that sticks out of the mark: a part of it melts into the mark, the rest into the tile.
        if (before == mark && last == free && kind == mark || before == clear && last == hole && kind == clear) lost += lastLength
        before = last
        last = kind
        lastLength = index - start
      }
    }
  }

  /** The steps from one even color to another in one stretch of the mark. */
  private fun countSteps(pixels: ByteArray, start: Int, end: Int, thin: Int) {
    ends += 2
    // the end of the last even color, and where it began.
    var even = -1
    var began = 0
    var isEven = false
    var last = pixels.rgb(start * 4)
    var steps = 0
    var isFirst = true
    var isOther = false
    for (index in start + 1 until end) {
      val here = pixels.rgb(index * 4)
      if (here != last && distance(here, last) >= 16) {
        isEven = false
        last = here
        continue
      }
      if (!isEven) {
        if (even < 0) {
          began = index
        } else {
          val old = pixels.rgb(even * 4)
          if (index - even <= 5 && distance(here, old) >= 64) {
            isOther = LogoColor.differs(here, old)
            // a thin line around the mark is an outline, and nobody misses it.
            if (isOther && (!isFirst || even - began > thin)) steps += 1
            isFirst = false
            began = index
          }
        }
        isEven = true
      }
      even = index
      last = here
    }
    if (isOther && end - began <= thin) steps -= 1
    merged += max(0, steps)
  }
}
