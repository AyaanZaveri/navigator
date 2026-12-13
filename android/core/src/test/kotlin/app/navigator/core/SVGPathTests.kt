package app.navigator.core

import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class SVGPathTests {
  private fun close(a: Rect?, b: Rect?, tolerance: Double = 0.01): Boolean {
    if (a == null || b == null) return false
    return abs(a.minX - b.minX) < tolerance && abs(a.minY - b.minY) < tolerance &&
      abs(a.width - b.width) < tolerance && abs(a.height - b.height) < tolerance
  }

  @Test fun `absolute and relative lines`() {
    val path = SVGPath.parse("M5 12h14m-7-7 7 7-7 7")
    assertTrue(close(path.boundingBoxOfPath, Rect(5.0, 5.0, 14.0, 14.0)), "${path.boundingBoxOfPath}")
  }

  @Test fun `implicit lines after move`() {
    val path = SVGPath.parse("M2 2 22 2 22 22")
    assertTrue(close(path.boundingBoxOfPath, Rect(2.0, 2.0, 20.0, 20.0)), "${path.boundingBoxOfPath}")
  }

  @Test fun `half circle arc`() {
    // From (2, 12) to (22, 12) with radius 10, sweeping through y = 2.
    val path = SVGPath.parse("M2 12a10 10 0 0 1 20 0")
    assertTrue(close(path.boundingBoxOfPath, Rect(2.0, 2.0, 20.0, 10.0)), "${path.boundingBoxOfPath}")
  }

  @Test fun `packed arc flags`() {
    val packed = SVGPath.parse("M2 12a10 10 0 0120 0")
    val spaced = SVGPath.parse("M2 12a10 10 0 0 1 20 0")
    assertTrue(close(packed.boundingBoxOfPath, spaced.boundingBoxOfPath))
  }

  @Test fun `undersized arc radius scales up`() {
    val path = SVGPath.parse("M0 0A1 1 0 0 1 10 0")
    assertTrue(close(path.boundingBoxOfPath, Rect(0.0, -5.0, 10.0, 5.0)), "${path.boundingBoxOfPath}")
  }

  @Test fun `smooth curves reflect control points`() {
    val path = SVGPath.parse("M0 0C0 10 10 10 10 0S20-10 20 0")
    val box = assertNotNull(path.boundingBoxOfPath)
    assertTrue(box.minY < 0 && box.maxY > 0, "$box")
    assertTrue(abs(box.maxX - 20) < 0.01, "$box")
  }

  @Test fun `compact numbers`() {
    val path = SVGPath.parse("M.5.5l1-1L3 3e0")
    assertTrue(close(path.boundingBoxOfPath, Rect(0.5, -0.5, 2.5, 3.5)), "${path.boundingBoxOfPath}")
  }

  @Test fun `rejects garbage`() {
    assertFailsWith<SVGPathError> { SVGPath.parse("M0 0 X") }
    assertFailsWith<SVGPathError> { SVGPath.parse("12 12") }
    assertFailsWith<SVGPathError> { SVGPath.parse("M0") }
  }

  @Test fun shapes() {
    val path =
      SVGPath.path(
        listOf(
          IconElement.Circle(cx = 12.0, cy = 12.0, r = 10.0),
          IconElement.Rect(x = 3.0, y = 3.0, width = 4.0, height = 4.0, rx = 1.0, ry = 1.0),
          IconElement.Line(x1 = 1.0, y1 = 1.0, x2 = 2.0, y2 = 2.0),
          IconElement.Polyline(listOf(4.0, 4.0, 5.0, 5.0, 6.0, 4.0)),
        ),
      )
    assertTrue(close(path.boundingBoxOfPath, Rect(1.0, 1.0, 21.0, 21.0)), "${path.boundingBoxOfPath}")
  }
}

class LucideTests {
  @ParameterizedTest
  @EnumSource(Lucide::class)
  fun `every icon parses inside the grid`(icon: Lucide) {
    val path = SVGPath.path(icon.elements)
    assertTrue(path.isNotEmpty())
    val box = assertNotNull(path.boundingBoxOfPath)
    assertTrue(box.minX >= -0.01 && box.minY >= -0.01 && box.maxX <= 24.01 && box.maxY <= 24.01, "$icon $box")
  }

  @Test fun `covers every icon mobile imports`() {
    val expected =
      listOf(
        "ArrowRight", "Captions", "CaptionsOff", "Check", "ChevronLeft", "ChevronRight", "ChevronsLeft",
        "ChevronsRight", "ChevronsUpDown", "CircleHelp", "CircleMinus", "Clapperboard", "Crop", "ExternalLink",
        "FastForward", "Film", "Gauge", "Globe2", "Heart", "House", "Info", "ListVideo", "Lock", "Moon",
        "MoveHorizontal", "Pause", "Play", "RefreshCw", "RotateCcw", "Scan", "Search", "SearchX", "Server",
        "ServerOff", "Settings", "Shuffle", "SlidersHorizontal", "Star", "Sun", "Tv", "User", "X", "Zap",
      )
    val cases = Lucide.entries.map { it.name }.toSet()
    for (name in expected) {
      assertTrue(cases.contains(name.take(1).lowercase() + name.drop(1)), "Missing $name")
    }
    assertEquals("1.82.0", Lucide.packageVersion)
  }

  @Test fun `seek glyphs use their thinner stroke`() {
    assertEquals(1.75, Lucide.seek10Backward.defaultStrokeWidth)
    assertEquals(2.0, Lucide.play.defaultStrokeWidth)
  }

  @Test fun `play matches lucide geometry`() {
    val box = assertNotNull(Lucide.play.path.boundingBoxOfPath)
    assertTrue(abs(box.minX - 5) < 0.01, "$box")
    // The rounded tip: a 2-point arc centered near x = 19.
    assertTrue(abs(box.maxX - 21) < 0.02, "maxX ${box.maxX}")
    assertTrue(abs(box.minY - 3.0) < 0.05 && abs(box.maxY - 21.0) < 0.05, "$box")
  }
}
