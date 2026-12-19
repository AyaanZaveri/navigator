package app.navigator.ui.ask

import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class NavigatorBeamTest {
  @Test
  fun `the normal distribution matches known values`() {
    assertEquals(0.5, normalCdf(0.0), 1e-7)
    assertEquals(0.975, normalCdf(1.959964), 1e-6)
    assertEquals(0.158655, normalCdf(-1.0), 1e-6)
    assertEquals(1.0, normalCdf(0.7) + normalCdf(-0.7), 1e-9)
  }

  @Test
  fun `the inset shadow is half strength at its spread and fades inward`() {
    // box-shadow: inset 0 0 9px 1px, a gaussian of 4.5px around a 1px band
    assertEquals(0.5f, insetShadowCoverage(depth = 1f), 1e-5f)
    assertEquals(0.588f, insetShadowCoverage(depth = 0f), 1e-3f)
    assertEquals(0.159f, insetShadowCoverage(depth = 5.5f), 1e-3f)
    assertTrue(insetShadowCoverage(depth = 12f) < 0.01f)
  }

  @Test
  fun `a 135 degree css gradient runs between the top left and bottom right corners`() {
    val square = cssGradientLine(100f, 100f, 135f)
    assertEquals(listOf(0f, 0f, 100f, 100f), square.map { if (abs(it) < 1e-3f) 0f else it })
    // in a wide box the line keeps 45 degrees and passes the corners at its ends, not the diagonal
    val (x0, y0, x1, y1) = cssGradientLine(300f, 100f, 135f).toList()
    assertEquals(x1 - x0, y1 - y0, 1e-3f)
    assertEquals(0f, (0f - x0) + (0f - y0), 1e-3f)
    assertEquals(0f, (300f - x1) + (100f - y1), 1e-3f)
  }

  @Test
  fun `the edge fade keeps css stop order on short boxes`() {
    assertEquals(listOf(200f, 0f, 0.14f, 0.86f, 1f), edgeFadeStops(200f, 28f).rounded())
    // a stop before an earlier one moves up to it
    assertEquals(listOf(40f, 0f, 0.7f, 0.7f, 1f), edgeFadeStops(40f, 28f).rounded())
    // shorter than the fade: the line runs to 28 and the far edge never turns white
    assertEquals(listOf(28f, 0f, 1f, 1f, 1f), edgeFadeStops(20f, 28f).rounded())
  }

  @Test
  fun `conic stops interpolate and wrap around the circle`() {
    assertEquals(0.675f, conicValue(BeamWindowStops, 0.48f), 1e-4f)
    assertEquals(1f, conicValue(BeamWindowStops, 0.6f))
    assertEquals(conicValue(BeamWindowStops, 0.6f), conicValue(BeamWindowStops, 1.6f))
    assertEquals(0f, conicValue(BeamWindowStops, 0.1f))
  }

  @Test
  fun `blurring the bloom softens its peak and keeps its light`() {
    // 8dp at the mean distance of a 360 by 500 card
    val sigma = 8f / (2 * Math.PI.toFloat() * 215f)
    val blurred = blurConicStops(BeamBloomStopsDark, sigma)
    val peak = blurred.maxOf { it.second }
    assertTrue(peak < 0.85f && peak > 0.5f, "peak $peak")
    assertEquals(area(BeamBloomStopsDark), area(blurred), 0.002f)
    assertEquals(0f, conicValue(blurred, 0.3f), 1e-4f)
    assertEquals(0f, blurred.first().first)
    assertEquals(1f, blurred.last().first)
    assertTrue(blurred.zipWithNext().all { (a, b) -> a.first <= b.first })
  }

  @Test
  fun `a negligible blur leaves the stops alone`() {
    assertEquals(BeamBloomStopsLight, blurConicStops(BeamBloomStopsLight, 0f))
  }

  private fun List<Float>.rounded() = map { Math.round(it * 100f) / 100f }

  private fun area(stops: List<Pair<Float, Float>>): Float =
    stops.zipWithNext().sumOf { (a, b) -> ((b.first - a.first) * (a.second + b.second) / 2).toDouble() }.toFloat()
}
