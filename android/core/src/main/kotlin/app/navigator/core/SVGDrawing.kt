package app.navigator.core

import javax.xml.parsers.SAXParserFactory
import kotlin.math.abs
import kotlin.math.sqrt
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/**
 * A small SVG reader for the bundled network marks (`NetworkMarks.json`).
 * It covers what those files use: `svg`, `g`, `path`, `rect`, `polygon`,
 * `defs` and `clipPath`, with inherited `fill`, `fill-rule`,
 * `fill-opacity`, `stroke` and `stroke-width`, `translate`, `scale` and
 * `matrix` transforms, and `clip-path` references. Paths come out in
 * view box coordinates, ready to draw.
 */
data class SVGDrawing(val viewBox: Rect, val shapes: List<Shape>) {
  sealed interface Paint {
    /** `__INK__`: the theme's foreground. */
    data object Ink : Paint

    /** `__SURFACE__`: the tile behind the mark. */
    data object Surface : Paint

    /** Any other color, as written in the file. */
    data class Color(val value: String) : Paint
  }

  data class Shape(
    val path: List<PathCommand>,
    val fill: Paint?,
    val fillOpacity: Double,
    val evenOdd: Boolean,
    val stroke: Paint?,
    val strokeWidth: Double,
    /**
     * The clips in view box coordinates, outermost first, when the shape or
     * its groups have them. The visible area is where every clip covers.
     * Swift intersects them into one `CGPath`; there is no path boolean
     * operation here, so the drawer applies them one after another.
     */
    val clips: List<List<PathCommand>>,
  )

  val aspect: Double get() = if (viewBox.height > 0) viewBox.width / viewBox.height else 1.0

  // MARK: Tree walk

  private data class Style(
    val fill: Paint? = Paint.Color("#000"),
    val fillOpacity: Double = 1.0,
    val evenOdd: Boolean = false,
    val stroke: Paint? = null,
    val strokeWidth: Double = 1.0,
  ) {
    fun applying(attributes: Map<String, String>): Style {
      var style = this
      attributes["fill"]?.let { style = style.copy(fill = paint(it)) }
      attributes["fill-opacity"]?.let(::swiftDouble)?.let { style = style.copy(fillOpacity = it) }
      attributes["fill-rule"]?.let { style = style.copy(evenOdd = it == "evenodd") }
      attributes["stroke"]?.let { style = style.copy(stroke = paint(it)) }
      attributes["stroke-width"]?.let(::swiftDouble)?.let { style = style.copy(strokeWidth = it) }
      return style
    }
  }

  // MARK: XML

  private class Node(val name: String, val attributes: Map<String, String>) {
    val children: MutableList<Node> = mutableListOf()

    fun collect(clips: MutableMap<String, Node>) {
      if (name == "clipPath") attributes["id"]?.let { clips[it] = this }
      children.forEach { it.collect(clips) }
    }
  }

  private class Reader : DefaultHandler() {
    var root: Node? = null
    private val stack = ArrayDeque<Node>()

    override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
      val map = LinkedHashMap<String, String>()
      for (index in 0 until attributes.length) map[attributes.getQName(index)] = attributes.getValue(index)
      val node = Node(qName, map)
      val parent = stack.lastOrNull()
      if (parent != null) parent.children.add(node) else root = node
      stack.addLast(node)
    }

    override fun endElement(uri: String?, localName: String?, qName: String?) {
      stack.removeLastOrNull()
    }
  }

  companion object {
    /** Reads an SVG document. Null when it is not well-formed XML or its root is not `svg`. */
    operator fun invoke(svg: String): SVGDrawing? {
      val reader = Reader()
      val parsed =
        runCatching {
          val factory = SAXParserFactory.newInstance()
          // like XMLParser's defaults: no namespace processing and no external entities.
          factory.isNamespaceAware = false
          runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
          runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
          runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
          factory.newSAXParser().parse(InputSource(svg.reader()), reader)
        }.isSuccess
      val root = reader.root
      if (!parsed || root == null || root.name != "svg") return null
      val box = numbers(root.attributes["viewBox"] ?: "")
      val width = swiftDouble(root.attributes["width"] ?: "") ?: 0.0
      val height = swiftDouble(root.attributes["height"] ?: "") ?: 0.0
      val viewBox = if (box.size == 4) Rect(box[0], box[1], box[2], box[3]) else Rect(0.0, 0.0, width, height)
      val clips = mutableMapOf<String, Node>()
      root.collect(clips)
      val output = mutableListOf<Shape>()
      walk(root, Style(), AffineTransform.identity, emptyList(), clips, output)
      return SVGDrawing(viewBox, output.toList())
    }

    private fun walk(
      node: Node,
      style: Style,
      transform: AffineTransform,
      clip: List<List<PathCommand>>,
      clips: Map<String, Node>,
      output: MutableList<Shape>,
    ) {
      if (node.name == "defs" || node.name == "clipPath") return
      val style = style.applying(node.attributes)
      val transform = (node.attributes["transform"]?.let { SVGDrawing.transform(it) } ?: AffineTransform.identity).concatenating(transform)
      var clip = clip
      val clipPath =
        node.attributes["clip-path"]
          ?.let(::reference)
          ?.let { clips[it] }
          ?.let { clipPath(it, transform) }
      if (clipPath != null) clip = clip + listOf(clipPath)
      shapePath(node)?.let { path ->
        output +=
          Shape(
            path = path.applying(transform),
            fill = style.fill,
            fillOpacity = style.fillOpacity,
            evenOdd = style.evenOdd,
            stroke = style.stroke,
            strokeWidth = style.strokeWidth * scale(transform),
            clips = clip,
          )
      }
      for (child in node.children) {
        walk(child, style, transform, clip, clips, output)
      }
    }

    private fun clipPath(node: Node, transform: AffineTransform): List<PathCommand>? {
      val path = MutablePath()

      fun add(node: Node, transform: AffineTransform) {
        val transform = (node.attributes["transform"]?.let { SVGDrawing.transform(it) } ?: AffineTransform.identity).concatenating(transform)
        shapePath(node)?.let { path.addPath(it, transform) }
        node.children.forEach { add(it, transform) }
      }
      node.children.forEach { add(it, transform) }
      return if (path.isEmpty) null else path.build()
    }

    private fun shapePath(node: Node): List<PathCommand>? =
      when (node.name) {
        "path" -> node.attributes["d"]?.let { runCatching { SVGPath.parse(it) }.getOrNull() }
        "rect" -> {
          fun value(key: String): Double = swiftDouble(node.attributes[key] ?: "") ?: 0.0
          val rect = Rect(value("x"), value("y"), value("width"), value("height"))
          if (rect.width == 0.0 || rect.height == 0.0) {
            null
          } else {
            MutablePath().apply { addRect(rect) }.build()
          }
        }
        "polygon" -> {
          val values = numbers(node.attributes["points"] ?: "")
          if (values.size < 4) {
            null
          } else {
            val path = MutablePath()
            path.move(Point(values[0], values[1]))
            for (index in 2 until values.size - 1 step 2) path.addLine(Point(values[index], values[index + 1]))
            path.closeSubpath()
            path.build()
          }
        }
        else -> null
      }

    // MARK: Attribute values

    internal fun paint(value: String): Paint? =
      when (val trimmed = value.trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }) {
        "none" -> null
        "__INK__" -> Paint.Ink
        "__SURFACE__" -> Paint.Surface
        else -> Paint.Color(trimmed)
      }

    internal fun numbers(value: String): List<Double> =
      value.split(' ', ',', '\n', '\t').filter { it.isNotEmpty() }.mapNotNull(::swiftDouble)

    internal fun reference(value: String): String? {
      val start = value.indexOf("url(#")
      if (start < 0) return null
      val contentStart = start + "url(#".length
      val end = value.indexOf(')', contentStart)
      if (end < 0) return null
      return value.substring(contentStart, end)
    }

    /**
     * Composes a transform list such as `translate(10 2) scale(0.5)`. As in
     * SVG, the rightmost transform applies to the shape first.
     */
    internal fun transform(value: String): AffineTransform {
      var result = AffineTransform.identity
      var remaining = value.replace(",", " ")
      val transforms = mutableListOf<AffineTransform>()
      while (true) {
        val open = remaining.indexOf('(')
        if (open < 0) break
        val close = remaining.indexOf(')', open)
        if (close < 0) break
        val name = remaining.substring(0, open).trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }
        val values = numbers(remaining.substring(open + 1, close))
        when {
          name == "translate" && values.isNotEmpty() ->
            transforms += AffineTransform(translationX = values[0], y = if (values.size > 1) values[1] else 0.0)
          name == "scale" && values.isNotEmpty() ->
            transforms += AffineTransform.scale(values[0], if (values.size > 1) values[1] else values[0])
          name == "matrix" && values.size == 6 ->
            transforms += AffineTransform(values[0], values[1], values[2], values[3], values[4], values[5])
        }
        remaining = remaining.substring(close + 1)
      }
      for (transform in transforms.reversed()) result = result.concatenating(transform)
      return result
    }

    private fun scale(transform: AffineTransform): Double = sqrt(abs(transform.a * transform.d - transform.b * transform.c))

    // swift's Double(String) takes only a plain decimal (or inf and nan), with no spaces or
    // java's f and d suffixes, so "12px" and " 3" read as nothing.
    private val decimal = Regex("[+-]?(?:[0-9]+\\.?[0-9]*|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
    private val special = Regex("[+-]?(?:inf|infinity|nan)", RegexOption.IGNORE_CASE)

    internal fun swiftDouble(text: String): Double? =
      when {
        decimal.matches(text) -> text.toDoubleOrNull()
        special.matches(text) -> {
          val negative = text.startsWith("-")
          when {
            text.trimStart('+', '-').lowercase().startsWith("nan") -> Double.NaN
            negative -> Double.NEGATIVE_INFINITY
            else -> Double.POSITIVE_INFINITY
          }
        }
        else -> null
      }
  }
}

/** The mark as drawable shapes, with ink and surface left as roles. */
val NetworkLogo.drawing: SVGDrawing?
  get() = SVGDrawing(svg = svg(ink = "__INK__", surface = "__SURFACE__"))
