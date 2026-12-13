package app.navigator.ui.components

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class ShimmerTextMathTest {
  @Test
  fun `progress sweeps linearly for 1300ms then rests until 1800ms`() {
    assertEquals(1_800, ShimmerTextMath.periodMillis)
    assertEquals(1_300, ShimmerTextMath.travelMillis)
    assertEquals(0f, ShimmerTextMath.progress(0f), 1e-6f)
    assertEquals(0.5f, ShimmerTextMath.progress(650f), 1e-6f)
    assertEquals(1f, ShimmerTextMath.progress(1_300f), 1e-6f)
    assertEquals(1f, ShimmerTextMath.progress(1_550f), 1e-6f)
    assertEquals(1f, ShimmerTextMath.progress(1_799.9f), 1e-6f)
    // wraps seamlessly at the period boundary.
    assertEquals(0f, ShimmerTextMath.progress(1_800f), 1e-6f)
    assertEquals(0.5f, ShimmerTextMath.progress(2_450f), 1e-6f)
  }

  @Test
  fun `band width is 30 percent of text width clamped to 40dp through 72dp`() {
    val min = ShimmerTextMath.minBandDp
    val max = ShimmerTextMath.maxBandDp
    assertEquals(40f, ShimmerTextMath.bandWidth(width = 60f, minBand = min, maxBand = max), 1e-4f)
    assertEquals(54f, ShimmerTextMath.bandWidth(width = 180f, minBand = min, maxBand = max), 1e-4f)
    assertEquals(72f, ShimmerTextMath.bandWidth(width = 400f, minBand = min, maxBand = max), 1e-4f)
  }

  @Test
  fun `sweep enters and leaves fully outside the text in ltr and rtl`() {
    val width = 200f
    val band = 60f

    val ltrStart = ShimmerTextMath.bandRange(width, band, progress = 0f, rtl = false)
    assertEquals(-band, ltrStart.startX, 1e-5f)
    assertEquals(0f, ltrStart.endX, 1e-5f)

    val ltrMid = ShimmerTextMath.bandRange(width, band, progress = 0.5f, rtl = false)
    assertEquals(width / 2f - band / 2f, ltrMid.startX, 1e-5f)
    assertEquals(width / 2f + band / 2f, ltrMid.endX, 1e-5f)

    val ltrEnd = ShimmerTextMath.bandRange(width, band, progress = 1f, rtl = false)
    assertEquals(width, ltrEnd.startX, 1e-5f)
    assertEquals(width + band, ltrEnd.endX, 1e-5f)

    // rtl starts off the right edge and finishes off the left edge.
    val rtlStart = ShimmerTextMath.bandRange(width, band, progress = 0f, rtl = true)
    assertEquals(width, rtlStart.startX, 1e-5f)
    assertEquals(width + band, rtlStart.endX, 1e-5f)

    val rtlMid = ShimmerTextMath.bandRange(width, band, progress = 0.5f, rtl = true)
    assertEquals(ltrMid.startX, rtlMid.startX, 1e-5f)
    assertEquals(ltrMid.endX, rtlMid.endX, 1e-5f)

    val rtlEnd = ShimmerTextMath.bandRange(width, band, progress = 1f, rtl = true)
    assertEquals(-band, rtlEnd.startX, 1e-5f)
    assertEquals(0f, rtlEnd.endX, 1e-5f)
  }

  @Test
  fun `raised cosine bell has 9 symmetric stops with zero edges and unit peak`() {
    assertEquals(9, ShimmerTextMath.stopCount)
    val weights = (0 until ShimmerTextMath.stopCount).map { index ->
      ShimmerTextMath.stopWeight(ShimmerTextMath.stopLocation(index))
    }
    assertEquals(0f, weights.first(), 1e-6f)
    assertEquals(1f, weights[4], 1e-6f)
    assertEquals(0f, weights.last(), 1e-6f)
    for (i in 0 until 4) {
      assertEquals(weights[i], weights[8 - i], 1e-6f)
      assertTrue(weights[i + 1] > weights[i], "bell should rise toward center")
    }
  }
}
