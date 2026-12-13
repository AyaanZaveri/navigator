package app.navigator.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** One SVG shape element on an icon's 24 x 24 grid, as Lucide defines it. */
sealed interface IconElement {
  data class Path(val data: String) : IconElement

  data class Circle(val cx: Double, val cy: Double, val r: Double) : IconElement

  data class Ellipse(val cx: Double, val cy: Double, val rx: Double, val ry: Double) : IconElement

  data class Rect(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    val rx: Double,
    val ry: Double,
  ) : IconElement

  data class Line(val x1: Double, val y1: Double, val x2: Double, val y2: Double) : IconElement

  /** Flat x, y pairs. */
  data class Polyline(val values: List<Double>) : IconElement

  /** Flat x, y pairs, closed. */
  data class Polygon(val values: List<Double>) : IconElement
}

sealed class SVGPathError(message: String) : Exception(message) {
  data class UnexpectedCharacter(val character: Char, val offset: Int) :
    SVGPathError("unexpected character '$character' at offset $offset")

  data class MissingNumber(val offset: Int) : SVGPathError("missing number at offset $offset")

  data class MissingCommand(val offset: Int) : SVGPathError("missing command at offset $offset")
}

/**
 * Builds vector paths from SVG geometry: every path command
 * (M L H V C S Q T A Z, absolute and relative, with implicit repeats and
 * packed arc flags) and the basic shapes.
 *
 * Paths come out as [PathCommand] lists with the same segments Core Graphics
 * builds: ellipses and arcs become cubic Béziers, as `CGMutablePath` makes them.
 */
object SVGPath {
  /** The combined outline of `elements`. Throws [SVGPathError] for bad path data. */
  fun path(elements: List<IconElement>): List<PathCommand> {
    val path = MutablePath()
    for (element in elements) {
      add(element, path)
    }
    return path.build()
  }

  /** Parses SVG path data such as `M5 12h14`. Throws [SVGPathError] for bad data. */
  fun parse(data: String): List<PathCommand> {
    val path = MutablePath()
    add(data, path)
    return path.build()
  }

  internal fun add(element: IconElement, path: MutablePath) {
    when (element) {
      is IconElement.Path -> add(element.data, path)
      is IconElement.Circle -> {
        val (cx, cy, r) = element
        path.addEllipse(Rect(cx - r, cy - r, 2 * r, 2 * r))
      }
      is IconElement.Ellipse -> {
        val (cx, cy, rx, ry) = element
        path.addEllipse(Rect(cx - rx, cy - ry, 2 * rx, 2 * ry))
      }
      is IconElement.Rect -> {
        val rect = Rect(element.x, element.y, element.width, element.height)
        val cornerWidth = min(max(0.0, element.rx), element.width / 2)
        val cornerHeight = min(max(0.0, element.ry), element.height / 2)
        if (cornerWidth > 0 && cornerHeight > 0) {
          path.addRoundedRect(rect, cornerWidth, cornerHeight)
        } else {
          path.addRect(rect)
        }
      }
      is IconElement.Line -> {
        path.move(Point(element.x1, element.y1))
        path.addLine(Point(element.x2, element.y2))
      }
      is IconElement.Polyline, is IconElement.Polygon -> {
        val values = if (element is IconElement.Polyline) element.values else (element as IconElement.Polygon).values
        val points = (0 until values.size - 1 step 2).map { Point(values[it], values[it + 1]) }
        val first = points.firstOrNull() ?: return
        path.move(first)
        for (point in points.drop(1)) path.addLine(point)
        if (element is IconElement.Polygon) path.closeSubpath()
      }
    }
  }

  internal fun add(data: String, path: MutablePath) {
    val scanner = SVGPathScanner(data.toByteArray(Charsets.UTF_8).map { it.toInt() and 0xFF }.toIntArray())
    var current = Point.zero
    var start = Point.zero
    var lastControl: Point? = null
    var lastCommand: Int? = null

    while (true) {
      scanner.skipSeparators()
      val byte = scanner.peek() ?: break
      val command: Int
      val previous = lastCommand
      if (SVGPathScanner.isCommand(byte)) {
        command = byte
        scanner.advance()
      } else if (previous != null && previous != 'Z'.code && previous != 'z'.code) {
        // A number after a command repeats it. After a move, the
        // repeats are lines.
        command =
          when (previous) {
            'M'.code -> 'L'.code
            'm'.code -> 'l'.code
            else -> previous
          }
      } else {
        if (SVGPathScanner.isNumberStart(byte)) throw SVGPathError.MissingCommand(scanner.offset)
        throw SVGPathError.UnexpectedCharacter(byte.toChar(), scanner.offset)
      }

      val relative = command >= 'a'.code
      val origin = if (relative) current else Point.zero
      var control: Point? = null

      when (command or 0x20) {
        'm'.code -> {
          val point = scanner.point(origin)
          path.move(point)
          current = point
          start = point
        }
        'l'.code -> {
          val point = scanner.point(origin)
          path.addLine(point)
          current = point
        }
        'h'.code -> {
          val x = scanner.number() + (if (relative) current.x else 0.0)
          current = Point(x, current.y)
          path.addLine(current)
        }
        'v'.code -> {
          val y = scanner.number() + (if (relative) current.y else 0.0)
          current = Point(current.x, y)
          path.addLine(current)
        }
        'c'.code -> {
          val first = scanner.point(origin)
          val second = scanner.point(origin)
          val end = scanner.point(origin)
          path.addCurve(end, first, second)
          control = second
          current = end
        }
        's'.code -> {
          val first = reflect(lastControl, current, lastCommand, "CcSs")
          val second = scanner.point(origin)
          val end = scanner.point(origin)
          path.addCurve(end, first, second)
          control = second
          current = end
        }
        'q'.code -> {
          val point = scanner.point(origin)
          val end = scanner.point(origin)
          path.addQuadCurve(end, point)
          control = point
          current = end
        }
        't'.code -> {
          val point = reflect(lastControl, current, lastCommand, "QqTt")
          val end = scanner.point(origin)
          path.addQuadCurve(end, point)
          control = point
          current = end
        }
        'a'.code -> {
          val rx = scanner.number()
          val ry = scanner.number()
          val rotation = scanner.number()
          val largeArc = scanner.flag()
          val sweep = scanner.flag()
          val end = scanner.point(origin)
          addArc(path, current, end, rx, ry, rotation, largeArc, sweep)
          current = end
        }
        'z'.code -> {
          path.closeSubpath()
          current = start
        }
        else -> throw SVGPathError.UnexpectedCharacter(command.toChar(), scanner.offset)
      }
      lastControl = control
      lastCommand = command
    }
  }

  private fun reflect(control: Point?, point: Point, command: Int?, commands: String): Point {
    if (control == null || command == null || commands.none { it.code == command }) return point
    return Point(2 * point.x - control.x, 2 * point.y - control.y)
  }

  /**
   * Converts an SVG endpoint arc to its center form (SVG 1.1, F.6.5) and
   * adds it as a transformed unit circle arc.
   */
  private fun addArc(
    path: MutablePath,
    p1: Point,
    p2: Point,
    rx: Double,
    ry: Double,
    rotation: Double,
    largeArc: Boolean,
    sweep: Boolean,
  ) {
    var rx = abs(rx)
    var ry = abs(ry)
    if (p1 == p2) return
    if (rx == 0.0 || ry == 0.0) {
      path.addLine(p2)
      return
    }
    val phi = rotation * Math.PI / 180
    val cosPhi = cos(phi)
    val sinPhi = sin(phi)
    val dx = (p1.x - p2.x) / 2
    val dy = (p1.y - p2.y) / 2
    val x1 = cosPhi * dx + sinPhi * dy
    val y1 = -sinPhi * dx + cosPhi * dy
    val lambda = (x1 * x1) / (rx * rx) + (y1 * y1) / (ry * ry)
    if (lambda > 1) {
      rx *= sqrt(lambda)
      ry *= sqrt(lambda)
    }
    val numerator = rx * rx * ry * ry - rx * rx * y1 * y1 - ry * ry * x1 * x1
    val denominator = rx * rx * y1 * y1 + ry * ry * x1 * x1
    val coefficient = (if (largeArc != sweep) 1.0 else -1.0) * sqrt(max(0.0, numerator / denominator))
    val cxPrime = coefficient * rx * y1 / ry
    val cyPrime = coefficient * -ry * x1 / rx
    val center =
      Point(
        cosPhi * cxPrime - sinPhi * cyPrime + (p1.x + p2.x) / 2,
        sinPhi * cxPrime + cosPhi * cyPrime + (p1.y + p2.y) / 2,
      )

    fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double = atan2(ux * vy - uy * vx, ux * vx + uy * vy)

    val startAngle = angle(1.0, 0.0, (x1 - cxPrime) / rx, (y1 - cyPrime) / ry)
    var delta = angle((x1 - cxPrime) / rx, (y1 - cyPrime) / ry, (-x1 - cxPrime) / rx, (-y1 - cyPrime) / ry)
    if (!sweep && delta > 0) delta -= 2 * Math.PI
    if (sweep && delta < 0) delta += 2 * Math.PI
    // Scale, then rotate, then move the unit circle to the ellipse.
    val transform =
      AffineTransform(translationX = center.x, y = center.y)
        .rotated(phi)
        .scaledBy(rx, ry)
    path.addArc(Point.zero, 1.0, startAngle, startAngle + delta, clockwise = delta < 0, transform = transform)
  }
}

private class SVGPathScanner(val bytes: IntArray) {
  var offset = 0

  fun peek(): Int? = if (offset < bytes.size) bytes[offset] else null

  fun advance() {
    offset += 1
  }

  companion object {
    private const val COMMANDS = "MmLlHhVvCcSsQqTtAaZz"

    fun isCommand(byte: Int): Boolean = COMMANDS.any { it.code == byte }

    fun isNumberStart(byte: Int): Boolean =
      (byte >= '0'.code && byte <= '9'.code) || byte == '-'.code || byte == '+'.code || byte == '.'.code
  }

  fun skipSeparators() {
    while (true) {
      val byte = peek() ?: return
      if (byte == ' '.code || byte == ','.code || byte == '\n'.code || byte == '\t'.code || byte == '\r'.code) {
        advance()
      } else {
        return
      }
    }
  }

  fun number(): Double {
    skipSeparators()
    val begin = offset
    peek()?.let { if (it == '-'.code || it == '+'.code) advance() }
    var digits = false
    var dot = false
    while (true) {
      val byte = peek() ?: break
      if (byte >= '0'.code && byte <= '9'.code) {
        digits = true
        advance()
      } else if (byte == '.'.code && !dot) {
        // A second dot starts the next number, as in `0.5.5`.
        dot = true
        advance()
      } else {
        break
      }
    }
    val exponent = peek()
    if (digits && exponent != null && (exponent == 'e'.code || exponent == 'E'.code)) {
      advance()
      peek()?.let { if (it == '-'.code || it == '+'.code) advance() }
      while (true) {
        val byte = peek() ?: break
        if (byte >= '0'.code && byte <= '9'.code) advance() else break
      }
    }
    val text = String(CharArray(offset - begin) { bytes[begin + it].toChar() })
    val value = if (digits) text.toDoubleOrNull() else null
    return value ?: throw SVGPathError.MissingNumber(begin)
  }

  /** Arc flags are one digit each and may be packed, as in `a1 1 0 01-1 1`. */
  fun flag(): Boolean {
    skipSeparators()
    val byte = peek()
    if (byte == null || !(byte == '0'.code || byte == '1'.code)) {
      throw SVGPathError.MissingNumber(offset)
    }
    advance()
    return byte == '1'.code
  }

  fun point(origin: Point): Point {
    val x = number()
    val y = number()
    return Point(origin.x + x, origin.y + y)
  }
}

/** The icon outline on the 24 x 24 grid, parsed once per icon. */
val Lucide.path: List<PathCommand>
  get() = lucideOutlines[this] ?: emptyList()

// paths are immutable lists, so the shared map is safe to read from any thread.
private val lucideOutlines: Map<Lucide, List<PathCommand>> by lazy {
  Lucide.entries.associateWith { icon ->
    runCatching { SVGPath.path(icon.elements) }.getOrNull() ?: emptyList()
  }
}

// MARK: Core Graphics stand-ins

/**
 * A 2D affine transform with Core Graphics' layout and order: a point maps
 * to `(a * x + c * y + tx, b * x + d * y + ty)`.
 */
data class AffineTransform(
  val a: Double,
  val b: Double,
  val c: Double,
  val d: Double,
  val tx: Double,
  val ty: Double,
) {
  /** `CGAffineTransform(translationX:y:)`. */
  constructor(translationX: Double, y: Double) : this(1.0, 0.0, 0.0, 1.0, translationX, y)

  /** This transform, then `other`, like `CGAffineTransform.concatenating(_:)`. */
  fun concatenating(other: AffineTransform): AffineTransform =
    AffineTransform(
      a = a * other.a + b * other.c,
      b = a * other.b + b * other.d,
      c = c * other.a + d * other.c,
      d = c * other.b + d * other.d,
      tx = tx * other.a + ty * other.c + other.tx,
      ty = tx * other.b + ty * other.d + other.ty,
    )

  /** A rotation by `angle` radians applied before this transform, like `rotated(by:)`. */
  fun rotated(angle: Double): AffineTransform = rotation(angle).concatenating(this)

  /** A scale applied before this transform, like `scaledBy(x:y:)`. */
  fun scaledBy(x: Double, y: Double): AffineTransform = scale(x, y).concatenating(this)

  /** A translation applied before this transform, like `translatedBy(x:y:)`. */
  fun translatedBy(x: Double, y: Double): AffineTransform = translation(x, y).concatenating(this)

  /** Maps a point, like `CGPoint.applying(_:)`. */
  fun apply(point: Point): Point = Point(a * point.x + c * point.y + tx, b * point.x + d * point.y + ty)

  companion object {
    val identity: AffineTransform = AffineTransform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

    fun translation(x: Double, y: Double): AffineTransform = AffineTransform(1.0, 0.0, 0.0, 1.0, x, y)

    /** `CGAffineTransform(scaleX:y:)`. */
    fun scale(x: Double, y: Double): AffineTransform = AffineTransform(x, 0.0, 0.0, y, 0.0, 0.0)

    fun rotation(angle: Double): AffineTransform {
      val cosine = cos(angle)
      val sine = sin(angle)
      return AffineTransform(cosine, sine, -sine, cosine, 0.0, 0.0)
    }
  }
}

/** The path with every point mapped by `transform`, like `CGPath.copy(using:)`. */
fun List<PathCommand>.applying(transform: AffineTransform): List<PathCommand> =
  map { command ->
    when (command) {
      is PathCommand.MoveTo -> PathCommand.MoveTo(transform.apply(command.point))
      is PathCommand.LineTo -> PathCommand.LineTo(transform.apply(command.point))
      is PathCommand.QuadTo -> PathCommand.QuadTo(transform.apply(command.control), transform.apply(command.end))
      is PathCommand.CubicTo ->
        PathCommand.CubicTo(transform.apply(command.control1), transform.apply(command.control2), transform.apply(command.end))
      PathCommand.Close -> PathCommand.Close
    }
  }

/**
 * The smallest rectangle that holds every point on the path, like
 * `CGPath.boundingBoxOfPath`: curve extremes count, control points do not.
 * Null for an empty path, where Core Graphics returns `CGRect.null`.
 */
// core graphics' boundingBox (not ...OfPath) is the one that includes control points;
// network mark bounds and the lucide grid checks need the tight box.
val List<PathCommand>.boundingBoxOfPath: Rect?
  get() {
    var minX = Double.POSITIVE_INFINITY
    var minY = Double.POSITIVE_INFINITY
    var maxX = Double.NEGATIVE_INFINITY
    var maxY = Double.NEGATIVE_INFINITY
    var any = false

    fun include(point: Point) {
      any = true
      minX = min(minX, point.x)
      minY = min(minY, point.y)
      maxX = max(maxX, point.x)
      maxY = max(maxY, point.y)
    }
    var current: Point? = null
    var start: Point? = null
    for (command in this) {
      when (command) {
        is PathCommand.MoveTo -> {
          include(command.point)
          current = command.point
          start = command.point
        }
        is PathCommand.LineTo -> {
          include(command.point)
          current = command.point
        }
        is PathCommand.QuadTo -> {
          val from = current ?: command.control
          include(command.end)
          for (t in quadExtremes(from.x, command.control.x, command.end.x) + quadExtremes(from.y, command.control.y, command.end.y)) {
            val u = 1 - t
            include(
              Point(
                u * u * from.x + 2 * u * t * command.control.x + t * t * command.end.x,
                u * u * from.y + 2 * u * t * command.control.y + t * t * command.end.y,
              ),
            )
          }
          current = command.end
        }
        is PathCommand.CubicTo -> {
          val from = current ?: command.control1
          val (c1, c2, end) = command
          include(end)
          for (t in cubicExtremes(from.x, c1.x, c2.x, end.x) + cubicExtremes(from.y, c1.y, c2.y, end.y)) {
            val u = 1 - t
            val a = u * u * u
            val b = 3 * u * u * t
            val c = 3 * u * t * t
            val d = t * t * t
            include(Point(a * from.x + b * c1.x + c * c2.x + d * end.x, a * from.y + b * c1.y + c * c2.y + d * end.y))
          }
          current = end
        }
        PathCommand.Close -> current = start
      }
    }
    return if (any) Rect(minX, minY, maxX - minX, maxY - minY) else null
  }

/** Where a quadratic Bézier coordinate turns, for t strictly between 0 and 1. */
private fun quadExtremes(p0: Double, p1: Double, p2: Double): List<Double> {
  val denominator = p0 - 2 * p1 + p2
  if (denominator == 0.0) return emptyList()
  val t = (p0 - p1) / denominator
  return if (t > 0 && t < 1) listOf(t) else emptyList()
}

/** Where a cubic Bézier coordinate turns, for t strictly between 0 and 1. */
private fun cubicExtremes(p0: Double, p1: Double, p2: Double, p3: Double): List<Double> {
  // the derivative over 3 is a t^2 + b t + c
  val a = -p0 + 3 * p1 - 3 * p2 + p3
  val b = 2 * (p0 - 2 * p1 + p2)
  val c = p1 - p0
  val roots =
    if (abs(a) < 1e-12) {
      if (b == 0.0) emptyList() else listOf(-c / b)
    } else {
      val discriminant = b * b - 4 * a * c
      when {
        discriminant < 0 -> emptyList()
        else -> {
          val root = sqrt(discriminant)
          listOf((-b + root) / (2 * a), (-b - root) / (2 * a))
        }
      }
    }
  return roots.filter { it > 0 && it < 1 }
}

/**
 * Builds a [PathCommand] list the way `CGMutablePath` builds a path: lines
 * and curves need a current point, a segment after a close starts a new
 * subpath at the closed subpath's start, and ellipses, rounded rectangles
 * and arcs become cubic Béziers.
 */
internal class MutablePath {
  private val commands = mutableListOf<PathCommand>()

  /** The end of the last segment, or null for an empty path. */
  var currentPoint: Point? = null
    private set

  private var subpathStart: Point? = null
  private var closed = false

  val isEmpty: Boolean get() = commands.isEmpty()

  fun build(): List<PathCommand> = commands.toList()

  fun move(to: Point) {
    // core graphics folds a move that follows a move into one.
    if (commands.lastOrNull() is PathCommand.MoveTo) commands.removeAt(commands.size - 1)
    commands += PathCommand.MoveTo(to)
    currentPoint = to
    subpathStart = to
    closed = false
  }

  /** True when a segment may follow; reopens a closed subpath at its start. */
  private fun beginSegment(): Boolean {
    val current = currentPoint ?: return false
    if (closed) {
      commands += PathCommand.MoveTo(current)
      subpathStart = current
      closed = false
    }
    return true
  }

  fun addLine(to: Point) {
    if (!beginSegment()) return
    commands += PathCommand.LineTo(to)
    currentPoint = to
  }

  fun addQuadCurve(to: Point, control: Point) {
    if (!beginSegment()) return
    commands += PathCommand.QuadTo(control, to)
    currentPoint = to
  }

  fun addCurve(to: Point, control1: Point, control2: Point) {
    if (!beginSegment()) return
    commands += PathCommand.CubicTo(control1, control2, to)
    currentPoint = to
  }

  fun closeSubpath() {
    if (currentPoint == null || closed) return
    commands += PathCommand.Close
    currentPoint = subpathStart
    closed = true
  }

  /** `addRect(_:)`: a closed rectangle from the top left corner, along the top edge first. */
  fun addRect(rect: Rect, transform: AffineTransform = AffineTransform.identity) {
    val minX = min(rect.minX, rect.maxX)
    val maxX = max(rect.minX, rect.maxX)
    val minY = min(rect.minY, rect.maxY)
    val maxY = max(rect.minY, rect.maxY)
    move(transform.apply(Point(minX, minY)))
    addLine(transform.apply(Point(maxX, minY)))
    addLine(transform.apply(Point(maxX, maxY)))
    addLine(transform.apply(Point(minX, maxY)))
    closeSubpath()
  }

  /**
   * `addEllipse(in:)`: four quarter arcs from the right-hand point, with
   * angles that grow from +x toward +y, then a close.
   */
  fun addEllipse(rect: Rect, transform: AffineTransform = AffineTransform.identity) {
    val ellipse =
      AffineTransform(translationX = rect.midX, y = rect.midY)
        .scaledBy(rect.width / 2, rect.height / 2)
        .concatenating(transform)
    val start = ellipse.apply(Point(1.0, 0.0))
    move(start)
    appendArcSegments(ellipse, 0.0, 2 * Math.PI)
    closeSubpath()
  }

  /** `addRoundedRect(in:cornerWidth:cornerHeight:)` with elliptical quarter corners. */
  fun addRoundedRect(rect: Rect, cornerWidth: Double, cornerHeight: Double, transform: AffineTransform = AffineTransform.identity) {
    val minX = min(rect.minX, rect.maxX)
    val maxX = max(rect.minX, rect.maxX)
    val minY = min(rect.minY, rect.maxY)
    val maxY = max(rect.minY, rect.maxY)
    val cw = cornerWidth
    val ch = cornerHeight
    val kw = cw * KAPPA
    val kh = ch * KAPPA

    fun p(x: Double, y: Double): Point = transform.apply(Point(x, y))

    move(p(minX + cw, minY))
    addLine(p(maxX - cw, minY))
    addCurve(p(maxX, minY + ch), p(maxX - cw + kw, minY), p(maxX, minY + ch - kh))
    addLine(p(maxX, maxY - ch))
    addCurve(p(maxX - cw, maxY), p(maxX, maxY - ch + kh), p(maxX - cw + kw, maxY))
    addLine(p(minX + cw, maxY))
    addCurve(p(minX, maxY - ch), p(minX + cw - kw, maxY), p(minX, maxY - ch + kh))
    addLine(p(minX, minY + ch))
    addCurve(p(minX + cw, minY), p(minX, minY + ch - kh), p(minX + cw - kw, minY))
    closeSubpath()
  }

  /**
   * `addArc(center:radius:startAngle:endAngle:clockwise:transform:)`. Angles
   * are in radians from +x; `clockwise` means decreasing angles, as in Core
   * Graphics. A path with a current point gets a line to the arc's start;
   * an empty path moves there. The arc is split into cubic segments of at
   * most a quarter turn.
   */
  fun addArc(
    center: Point,
    radius: Double,
    startAngle: Double,
    endAngle: Double,
    clockwise: Boolean,
    transform: AffineTransform = AffineTransform.identity,
  ) {
    val full = 2 * Math.PI
    var sweep = endAngle - startAngle
    if (clockwise) {
      if (sweep > 0) sweep -= full * ceil(sweep / full)
      if (sweep < -full) sweep = -full
    } else {
      if (sweep < 0) sweep += full * ceil(-sweep / full)
      if (sweep > full) sweep = full
    }
    val arc =
      AffineTransform(translationX = center.x, y = center.y)
        .scaledBy(radius, radius)
        .concatenating(transform)
    val start = arc.apply(Point(cos(startAngle), sin(startAngle)))
    if (currentPoint == null) move(start) else addLine(start)
    appendArcSegments(arc, startAngle, sweep)
  }

  /** Appends the unit circle arc from `start` through `sweep` radians, mapped by `transform`. */
  private fun appendArcSegments(transform: AffineTransform, start: Double, sweep: Double) {
    if (sweep == 0.0) return
    val count = max(1, ceil(abs(sweep) / (Math.PI / 2) - 1e-9).toInt())
    val step = sweep / count
    val k = 4.0 / 3.0 * tan(step / 4)
    var angle = start
    for (index in 0 until count) {
      val next = if (index == count - 1) start + sweep else angle + step
      val cos0 = cos(angle)
      val sin0 = sin(angle)
      val cos1 = cos(next)
      val sin1 = sin(next)
      val control1 = Point(cos0 - k * sin0, sin0 + k * cos0)
      val control2 = Point(cos1 + k * sin1, sin1 - k * cos1)
      addCurve(transform.apply(Point(cos1, sin1)), transform.apply(control1), transform.apply(control2))
      angle = next
    }
  }

  /** `addPath(_:transform:)`: appends another path's segments, mapped by `transform`. */
  fun addPath(path: List<PathCommand>, transform: AffineTransform = AffineTransform.identity) {
    for (command in path) {
      when (command) {
        is PathCommand.MoveTo -> move(transform.apply(command.point))
        is PathCommand.LineTo -> addLine(transform.apply(command.point))
        is PathCommand.QuadTo -> addQuadCurve(transform.apply(command.end), transform.apply(command.control))
        is PathCommand.CubicTo ->
          addCurve(transform.apply(command.end), transform.apply(command.control1), transform.apply(command.control2))
        PathCommand.Close -> closeSubpath()
      }
    }
  }

  private companion object {
    /** The cubic handle length for a quarter circle of radius 1. */
    const val KAPPA = 0.5522847498307936
  }
}
