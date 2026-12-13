package app.navigator.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * A bundled network mark, parsed once and measured so every mark in a row
 * looks about equally heavy.
 *
 * The `bounds` drop any empty canvas around the drawing. The `coverage`
 * says how much of those bounds the ink fills: a solid block such as the HBO
 * mark fills far more than a thin script such as Disney+. `size(fitting)`
 * uses both to give each mark about the same visual weight.
 */
data class MeasuredNetworkMark(
  val drawing: SVGDrawing,
  /** The drawn area in view box coordinates. */
  val bounds: Rect,
  /** The share of `bounds` that ink covers, from 0 to 1. */
  val coverage: Double,
) {
  val aspect: Double get() = bounds.width / bounds.height

  // MARK: Sizing

  /**
   * Tuning for `size(fitting)`. The values come from comparing all
   * bundled marks side by side.
   */
  object Sizing {
    /** The bounding area of a mark with typical coverage, in square points. */
    const val targetArea: Double = 1650.0

    /** The median coverage of the bundled marks. */
    const val referenceCoverage: Double = 0.55

    /**
     * How strongly coverage changes the area. 0 ignores it; 1 would
     * equalize ink area exactly, which makes dense marks too small.
     */
    const val coverageWeight: Double = 0.6

    /** Limits for the coverage factor. */
    val factorRange: ClosedFloatingPointRange<Double> = 0.7..1.6
  }

  /**
   * The drawing size for this mark inside `fitting`, with the aspect
   * ratio kept.
   */
  fun size(fitting: Size): Size {
    val ratio = Sizing.referenceCoverage / max(coverage, 0.01)
    val factor = min(max(ratio.pow(Sizing.coverageWeight), Sizing.factorRange.start), Sizing.factorRange.endInclusive)
    val area = Sizing.targetArea * factor
    var width = sqrt(area * aspect)
    var height = sqrt(area / aspect)
    val fit = min(1.0, min(fitting.width / width, fitting.height / height))
    width *= fit
    height *= fit
    return Size(width, height)
  }

  companion object {
    /** Measures a drawing. Null when it paints nothing inside its view box. */
    operator fun invoke(drawing: SVGDrawing): MeasuredNetworkMark? {
      val bounds = drawnBounds(drawing) ?: return null
      return MeasuredNetworkMark(drawing, bounds, inkCoverage(drawing, bounds))
    }

    // MARK: Measuring

    /** The union of every painted shape, clipped to its clip and the view box. */
    internal fun drawnBounds(drawing: SVGDrawing): Rect? {
      var union: Rect? = null
      for (shape in drawing.shapes) {
        if (shape.fill == null && shape.stroke == null) continue
        var box = shape.path.boundingBoxOfPath
        if (shape.stroke != null) box = box?.insetBy(-shape.strokeWidth / 2, -shape.strokeWidth / 2)
        // swift intersects with the bounding box of the combined clip path; with
        // several clips this intersects each clip's box, which can be a little larger.
        for (clip in shape.clips) box = box.intersection(clip.boundingBoxOfPath)
        if (box != null && !box.isEmptyRect) union = union.union(box)
      }
      val clipped = if (drawing.viewBox.isEmptyRect) union else union.intersection(drawing.viewBox)
      if (clipped == null || clipped.width <= 0 || clipped.height <= 0) return null
      return clipped
    }

    /**
     * Draws the mark in black on white, at about 40,000 pixels, and returns
     * the share of dark pixels. Surface shapes paint white, so knockouts
     * count as empty.
     */
    internal fun inkCoverage(drawing: SVGDrawing, bounds: Rect): Double {
      val aspect = bounds.width / bounds.height
      val width = max(1, swiftRounded(sqrt(40_000 * aspect)).toInt())
      val height = max(1, swiftRounded(sqrt(40_000 / aspect)).toInt())
      if (width <= 0 || height <= 0 || !aspect.isFinite()) return Sizing.referenceCoverage
      val raster = InkRaster(width, height)
      // view box coordinates map straight onto the bitmap; core graphics flips the
      // bitmap rows, which does not change the count.
      val scaleX = width / bounds.width
      val scaleY = height / bounds.height
      val map = { point: Point -> Point((point.x - bounds.minX) * scaleX, (point.y - bounds.minY) * scaleY) }

      for (shape in drawing.shapes) {
        var clip: BooleanArray? = null
        for (path in shape.clips) {
          val mask = raster.newMask()
          raster.fill(flatten(path, map).map { it.points }, evenOdd = false, mask = mask)
          clip = clip?.also { current -> for (index in current.indices) current[index] = current[index] && mask[index] } ?: mask
        }
        shape.fill?.let { fill ->
          val mask = raster.newMask()
          raster.fill(flatten(shape.path, map).map { it.points }, evenOdd = shape.evenOdd, mask = mask)
          raster.paint(mask, clip, gray = if (fill == SVGDrawing.Paint.Surface) 1.0 else 0.0, alpha = shape.fillOpacity)
        }
        shape.stroke?.let { stroke ->
          val mask = raster.newMask()
          raster.stroke(flatten(shape.path, map), halfWidth = shape.strokeWidth / 2 * sqrt(scaleX * scaleY), mask = mask)
          raster.paint(mask, clip, gray = if (stroke == SVGDrawing.Paint.Surface) 1.0 else 0.0, alpha = 1.0)
        }
      }

      var ink = 0L
      for (value in raster.pixels) ink += 255 - value
      return ink.toDouble() / (255.0 * width * height)
    }

    // MARK: Lookup

    /**
     * The measured mark for a credited network name, or `null` when no
     * bundled mark matches. Each mark is parsed and measured once.
     */
    fun matching(companyName: String): MeasuredNetworkMark? {
      val key = TitleCompany.logoMark(companyName) ?: return null
      return named(key)
    }

    /** The measured mark for a bundled mark key. */
    fun named(key: String): MeasuredNetworkMark? =
      cache.value(key) {
        NetworkLogo.named(key)?.drawing?.let { MeasuredNetworkMark(drawing = it) }
      }

    private val cache = Cache()

    private class Cache {
      // guarded by the instance lock; misses are cached too.
      private val marks = HashMap<String, MeasuredNetworkMark?>()

      @Synchronized
      fun value(key: String, make: () -> MeasuredNetworkMark?): MeasuredNetworkMark? {
        if (marks.containsKey(key)) return marks[key]
        val mark = make()
        marks[key] = mark
        return mark
      }
    }
  }
}

/** The bundled mark for this network, parsed and measured. */
val TitleCompany.measuredNetworkMark: MeasuredNetworkMark?
  get() = MeasuredNetworkMark.matching(name)

// MARK: CGRect stand-ins (null stands for CGRect.null)

private val Rect.standardMinX: Double get() = min(origin.x, origin.x + size.width)
private val Rect.standardMinY: Double get() = min(origin.y, origin.y + size.height)
private val Rect.standardMaxX: Double get() = max(origin.x, origin.x + size.width)
private val Rect.standardMaxY: Double get() = max(origin.y, origin.y + size.height)

/** `CGRect.isEmpty`: no width or no height. */
private val Rect.isEmptyRect: Boolean get() = size.width == 0.0 || size.height == 0.0

/** `CGRect.insetBy(dx:dy:)`; null when the inset leaves nothing. */
private fun Rect.insetBy(dx: Double, dy: Double): Rect? {
  val width = standardMaxX - standardMinX - 2 * dx
  val height = standardMaxY - standardMinY - 2 * dy
  if (width < 0 || height < 0) return null
  return Rect(standardMinX + dx, standardMinY + dy, width, height)
}

/** `CGRect.intersection(_:)`; null for no overlap or a null side. */
private fun Rect?.intersection(other: Rect?): Rect? {
  if (this == null || other == null) return null
  val minX = max(standardMinX, other.standardMinX)
  val minY = max(standardMinY, other.standardMinY)
  val maxX = min(standardMaxX, other.standardMaxX)
  val maxY = min(standardMaxY, other.standardMaxY)
  if (maxX < minX || maxY < minY) return null
  return Rect(minX, minY, maxX - minX, maxY - minY)
}

/** `CGRect.union(_:)`; a null side gives the other. */
private fun Rect?.union(other: Rect): Rect {
  if (this == null) return other
  val minX = min(standardMinX, other.standardMinX)
  val minY = min(standardMinY, other.standardMinY)
  val maxX = max(standardMaxX, other.standardMaxX)
  val maxY = max(standardMaxY, other.standardMaxY)
  return Rect(minX, minY, maxX - minX, maxY - minY)
}

/** Swift's `rounded()`: halves round away from zero. */
private fun swiftRounded(value: Double): Double = if (value >= 0) floor(value + 0.5) else ceil(value - 0.5)

// MARK: Rasterizing

// core graphics is not available on the jvm, so ink coverage draws into this small
// antialiased gray bitmap instead: 4 x 4 samples a pixel, nonzero or even-odd fills,
// miter-joined butt-capped strokes, clips as sample masks, and 8-bit gray after each
// paint like a DeviceGray CGContext.

/** One flattened subpath in bitmap coordinates: x, y pairs. */
private class InkContour(val points: DoubleArray, val closed: Boolean)

/** Flattens a path into line contours, after mapping each point with `map`. */
private fun flatten(path: List<PathCommand>, map: (Point) -> Point): List<InkContour> {
  val contours = mutableListOf<InkContour>()
  val points = ArrayList<Double>()
  var current: Point? = null
  var start: Point? = null

  fun finish(closed: Boolean) {
    if (points.size >= 4) contours += InkContour(points.toDoubleArray(), closed)
    points.clear()
  }

  fun add(point: Point) {
    points += point.x
    points += point.y
  }

  fun ensureStart() {
    if (points.isEmpty()) {
      val origin = current ?: start ?: return
      add(origin)
    }
  }
  for (command in path) {
    when (command) {
      is PathCommand.MoveTo -> {
        finish(closed = false)
        val point = map(command.point)
        add(point)
        current = point
        start = point
      }
      is PathCommand.LineTo -> {
        val point = map(command.point)
        if (current == null) {
          start = point
          current = point
        }
        ensureStart()
        add(point)
        current = point
      }
      is PathCommand.QuadTo -> {
        val control = map(command.control)
        val end = map(command.end)
        val from = current ?: control
        if (current == null) start = from
        current = from
        ensureStart()
        val dd = length(from.x - 2 * control.x + end.x, from.y - 2 * control.y + end.y)
        val count = segmentCount(sqrt(dd / (4 * FLATNESS)))
        for (step in 1..count) {
          val t = step.toDouble() / count
          val u = 1 - t
          add(Point(u * u * from.x + 2 * u * t * control.x + t * t * end.x, u * u * from.y + 2 * u * t * control.y + t * t * end.y))
        }
        current = end
      }
      is PathCommand.CubicTo -> {
        val c1 = map(command.control1)
        val c2 = map(command.control2)
        val end = map(command.end)
        val from = current ?: c1
        if (current == null) start = from
        current = from
        ensureStart()
        val dd =
          max(
            length(from.x - 2 * c1.x + c2.x, from.y - 2 * c1.y + c2.y),
            length(c1.x - 2 * c2.x + end.x, c1.y - 2 * c2.y + end.y),
          )
        val count = segmentCount(sqrt(0.75 * dd / FLATNESS))
        for (step in 1..count) {
          val t = step.toDouble() / count
          val u = 1 - t
          val a = u * u * u
          val b = 3 * u * u * t
          val c = 3 * u * t * t
          val d = t * t * t
          add(Point(a * from.x + b * c1.x + c * c2.x + d * end.x, a * from.y + b * c1.y + c * c2.y + d * end.y))
        }
        current = end
      }
      PathCommand.Close -> {
        finish(closed = true)
        current = start
      }
    }
  }
  finish(closed = false)
  return contours
}

/** The largest distance, in pixels, between a curve and its flattened lines. */
private const val FLATNESS = 0.05

private fun segmentCount(value: Double): Int = if (value.isFinite()) ceil(value).toInt().coerceIn(1, 1000) else 1

private fun length(x: Double, y: Double): Double = sqrt(x * x + y * y)

private class InkRaster(val width: Int, val height: Int) {
  /** 8-bit gray per pixel, starting white. */
  val pixels: IntArray = IntArray(width * height) { 255 }
  private val sampleWidth = width * SAMPLES
  private val sampleHeight = height * SAMPLES

  fun newMask(): BooleanArray = BooleanArray(sampleWidth * sampleHeight)

  /** Paints `gray` at `alpha` through the samples set in both `mask` and `clip`. */
  fun paint(mask: BooleanArray, clip: BooleanArray?, gray: Double, alpha: Double) {
    val opacity = alpha.coerceIn(0.0, 1.0)
    if (opacity == 0.0) return
    for (y in 0 until height) {
      for (x in 0 until width) {
        var count = 0
        for (sy in 0 until SAMPLES) {
          val row = (y * SAMPLES + sy) * sampleWidth + x * SAMPLES
          for (sx in 0 until SAMPLES) {
            val index = row + sx
            if (mask[index] && (clip == null || clip[index])) count += 1
          }
        }
        if (count == 0) continue
        val a = opacity * count / (SAMPLES * SAMPLES)
        val pixel = y * width + x
        val value = pixels[pixel] / 255.0 * (1 - a) + gray * a
        pixels[pixel] = swiftRounded(value * 255).toInt().coerceIn(0, 255)
      }
    }
  }

  /** Sets every sample inside the polygons, by the nonzero or even-odd rule. */
  fun fill(polygons: List<DoubleArray>, evenOdd: Boolean, mask: BooleanArray) {
    // edges as y0 < y1 with a winding direction
    var count = 0
    for (polygon in polygons) count += polygon.size / 2
    val ey0 = DoubleArray(count)
    val ey1 = DoubleArray(count)
    val ex0 = DoubleArray(count)
    val slope = DoubleArray(count)
    val dir = IntArray(count)
    var edges = 0
    var top = Double.POSITIVE_INFINITY
    var bottom = Double.NEGATIVE_INFINITY
    for (polygon in polygons) {
      val n = polygon.size / 2
      for (i in 0 until n) {
        val j = (i + 1) % n
        val x0 = polygon[2 * i]
        val y0 = polygon[2 * i + 1]
        val x1 = polygon[2 * j]
        val y1 = polygon[2 * j + 1]
        if (y0 == y1 || !y0.isFinite() || !y1.isFinite() || !x0.isFinite() || !x1.isFinite()) continue
        if (y0 < y1) {
          ey0[edges] = y0
          ey1[edges] = y1
          ex0[edges] = x0
          dir[edges] = 1
        } else {
          ey0[edges] = y1
          ey1[edges] = y0
          ex0[edges] = x1
          dir[edges] = -1
        }
        slope[edges] = (x1 - x0) / (y1 - y0)
        top = min(top, ey0[edges])
        bottom = max(bottom, ey1[edges])
        edges += 1
      }
    }
    if (edges == 0) return
    val order = (0 until edges).sortedBy { ey0[it] }.toIntArray()
    val active = IntArray(edges)
    var activeCount = 0
    var next = 0
    val crossX = DoubleArray(edges)
    val crossDir = IntArray(edges)
    val firstRow = max(0, ceil(top * SAMPLES - 0.5).toInt())
    val lastRow = min(sampleHeight - 1, ceil(bottom * SAMPLES - 0.5).toInt() - 1)
    for (row in firstRow..lastRow) {
      val y = (row + 0.5) / SAMPLES
      while (next < edges && ey0[order[next]] <= y) {
        active[activeCount] = order[next]
        activeCount += 1
        next += 1
      }
      var crossings = 0
      var keep = 0
      for (k in 0 until activeCount) {
        val edge = active[k]
        if (ey1[edge] <= y) continue
        active[keep] = edge
        keep += 1
        if (ey0[edge] > y) continue
        // insertion sort keeps the few crossings of a row in order
        val x = ex0[edge] + (y - ey0[edge]) * slope[edge]
        var position = crossings
        while (position > 0 && crossX[position - 1] > x) {
          crossX[position] = crossX[position - 1]
          crossDir[position] = crossDir[position - 1]
          position -= 1
        }
        crossX[position] = x
        crossDir[position] = dir[edge]
        crossings += 1
      }
      activeCount = keep
      var winding = 0
      val rowStart = row * sampleWidth
      for (k in 0 until crossings - 1) {
        winding += crossDir[k]
        val inside = if (evenOdd) (winding and 1) != 0 else winding != 0
        if (!inside) continue
        val from = max(0, ceil(crossX[k] * SAMPLES - 0.5).toInt())
        val to = min(sampleWidth, ceil(crossX[k + 1] * SAMPLES - 0.5).toInt())
        for (column in from until to) mask[rowStart + column] = true
      }
    }
  }

  /** Sets every sample a stroke covers: butt caps and miter joins, as Core Graphics draws by default. */
  fun stroke(contours: List<InkContour>, halfWidth: Double, mask: BooleanArray) {
    if (!(halfWidth > 0)) return
    for (contour in contours) {
      // drop repeated points so every segment has a direction
      val xs = ArrayList<Double>()
      val ys = ArrayList<Double>()
      for (index in 0 until contour.points.size / 2) {
        val x = contour.points[2 * index]
        val y = contour.points[2 * index + 1]
        if (xs.isEmpty() || xs.last() != x || ys.last() != y) {
          xs += x
          ys += y
        }
      }
      if (contour.closed && xs.size > 1 && xs.first() == xs.last() && ys.first() == ys.last()) {
        xs.removeAt(xs.size - 1)
        ys.removeAt(ys.size - 1)
      }
      val n = xs.size
      if (n < 2) continue
      val segments = if (contour.closed) n else n - 1
      for (s in 0 until segments) {
        val i = s
        val j = (s + 1) % n
        val dx = xs[j] - xs[i]
        val dy = ys[j] - ys[i]
        val len = length(dx, dy)
        val nx = -dy / len * halfWidth
        val ny = dx / len * halfWidth
        fill(
          listOf(doubleArrayOf(xs[i] + nx, ys[i] + ny, xs[j] + nx, ys[j] + ny, xs[j] - nx, ys[j] - ny, xs[i] - nx, ys[i] - ny)),
          evenOdd = false,
          mask = mask,
        )
      }
      val joins = if (contour.closed) 0 until n else 1 until n - 1
      for (v in joins) {
        val previous = (v - 1 + n) % n
        val following = (v + 1) % n
        val d1len = length(xs[v] - xs[previous], ys[v] - ys[previous])
        val d1x = (xs[v] - xs[previous]) / d1len
        val d1y = (ys[v] - ys[previous]) / d1len
        val d2len = length(xs[following] - xs[v], ys[following] - ys[v])
        val d2x = (xs[following] - xs[v]) / d2len
        val d2y = (ys[following] - ys[v]) / d2len
        val cross = d1x * d2y - d1y * d2x
        if (abs(cross) < 1e-12) continue
        // the outer side of the turn is opposite the way it turns
        val side = if (cross > 0) -1.0 else 1.0
        val o1x = -d1y * halfWidth * side
        val o1y = d1x * halfWidth * side
        val o2x = -d2y * halfWidth * side
        val o2y = d2x * halfWidth * side
        val dot = (d1x * d2x + d1y * d2y).coerceIn(-1.0, 1.0)
        val halfTurnCosine = sqrt((1 + dot) / 2)
        val vx = xs[v]
        val vy = ys[v]
        if (halfTurnCosine > 0 && 1 / halfTurnCosine <= MITER_LIMIT) {
          val mx = o1x + o2x
          val my = o1y + o2y
          val ml = length(mx, my)
          val reach = halfWidth / halfTurnCosine
          fill(
            listOf(doubleArrayOf(vx, vy, vx + o1x, vy + o1y, vx + mx / ml * reach, vy + my / ml * reach, vx + o2x, vy + o2y)),
            evenOdd = false,
            mask = mask,
          )
        } else {
          fill(listOf(doubleArrayOf(vx, vy, vx + o1x, vy + o1y, vx + o2x, vy + o2y)), evenOdd = false, mask = mask)
        }
      }
    }
  }

  private companion object {
    const val SAMPLES = 4

    /** Core Graphics' default miter limit. */
    const val MITER_LIMIT = 10.0
  }
}
