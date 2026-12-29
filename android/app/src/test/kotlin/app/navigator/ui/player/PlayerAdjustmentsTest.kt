package app.navigator.ui.player

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class PlayerAdjustmentsTest {
  @Test
  fun `a full sweep is three quarters of the height`() {
    assertEquals(0.75, PlayerAdjustMath.travelFraction)
    assertEquals(1.0, PlayerAdjustMath.level(start = 0.0, travel = 0.75), 1e-9)
    assertEquals(0.0, PlayerAdjustMath.level(start = 1.0, travel = -0.75), 1e-9)
    assertEquals(0.7, PlayerAdjustMath.level(start = 0.5, travel = 0.15), 1e-9)
    assertEquals(0.3, PlayerAdjustMath.level(start = 0.5, travel = -0.15), 1e-9)
  }

  @Test
  fun `the level stays between 0 and 1`() {
    assertEquals(1.0, PlayerAdjustMath.level(start = 0.9, travel = 0.5))
    assertEquals(0.0, PlayerAdjustMath.level(start = 0.1, travel = -0.5))
    assertEquals(0.4, PlayerAdjustMath.level(start = 0.4, travel = Double.NaN))
    assertEquals(0.0, PlayerAdjustMath.level(start = Double.NaN, travel = 0.1))
  }

  @Test
  fun `the level shows 600ms after the finger lifts`() {
    assertEquals(600, PlayerAdjustMath.lingerMillis)
  }

  @Test
  fun `volume levels map onto the stream's index range`() {
    assertEquals(0, PlayerAdjustMath.volumeIndex(0.0, min = 0, max = 15))
    assertEquals(15, PlayerAdjustMath.volumeIndex(1.0, min = 0, max = 15))
    assertEquals(8, PlayerAdjustMath.volumeIndex(0.5, min = 0, max = 15))
    assertEquals(1, PlayerAdjustMath.volumeIndex(0.0, min = 1, max = 25))
    assertEquals(13, PlayerAdjustMath.volumeIndex(0.5, min = 1, max = 25))
    assertEquals(15, PlayerAdjustMath.volumeIndex(2.0, min = 0, max = 15))
    assertEquals(0, PlayerAdjustMath.volumeIndex(-1.0, min = 0, max = 15))
    assertEquals(3, PlayerAdjustMath.volumeIndex(0.7, min = 3, max = 3))
  }

  @Test
  fun `stream indexes read back as levels`() {
    assertEquals(0.0, PlayerAdjustMath.volumeLevel(0, min = 0, max = 15))
    assertEquals(1.0, PlayerAdjustMath.volumeLevel(15, min = 0, max = 15))
    assertEquals(0.5, PlayerAdjustMath.volumeLevel(13, min = 1, max = 25))
    assertEquals(0.0, PlayerAdjustMath.volumeLevel(5, min = 5, max = 5))
    for (index in 0..15) {
      assertEquals(index, PlayerAdjustMath.volumeIndex(PlayerAdjustMath.volumeLevel(index, 0, 15), 0, 15))
    }
  }

  @Test
  fun `the system setting reads as a window brightness`() {
    assertEquals(0.0, PlayerAdjustMath.systemWindowBrightness(0))
    assertEquals(0.0, PlayerAdjustMath.systemWindowBrightness(1))
    assertEquals(1.0, PlayerAdjustMath.systemWindowBrightness(255))
    assertEquals(1.0, PlayerAdjustMath.systemWindowBrightness(1023))
    assertEquals(50.0 / 254.0, PlayerAdjustMath.systemWindowBrightness(51))
  }

  @Test
  fun `the bar follows the curve of the system slider`() {
    assertEquals(PlayerAdjustMath.darkest, PlayerAdjustMath.windowBrightness(0.0), 1e-9)
    assertEquals(1.0, PlayerAdjustMath.windowBrightness(1.0), 1e-6)
    // half the light looks like 87% of the brightness.
    assertEquals(0.87, PlayerAdjustMath.brightnessLevel(0.5), 0.005)
    // a living room: 90 nits on a pixel, which stood at 4% of the bar.
    assertEquals(0.34, PlayerAdjustMath.brightnessLevel(0.04), 0.01)
  }

  @Test
  fun `a level comes back from its window brightness`() {
    for (top in listOf(1.0, 0.125)) {
      for (step in 0..20) {
        val level = step / 20.0
        assertEquals(level, PlayerAdjustMath.brightnessLevel(PlayerAdjustMath.windowBrightness(level, top), top), 1e-6)
      }
    }
  }

  @Test
  fun `the bar ends where an hdr picture stops getting brighter`() {
    // sdr video, battery saver, or hdr brightness off.
    assertEquals(1.0, PlayerAdjustMath.topBrightness(window = 0.3, hdrRatio = 1.0, highestHdrRatio = 8.0))
    assertEquals(1.0, PlayerAdjustMath.topBrightness(window = 0.3, hdrRatio = Double.NaN, highestHdrRatio = 8.0))
    // at the limit, in a lit room and in a dark one.
    assertEquals(0.125, PlayerAdjustMath.topBrightness(window = 0.65, hdrRatio = 1.55, highestHdrRatio = 8.0))
    assertEquals(0.125, PlayerAdjustMath.topBrightness(window = 0.2, hdrRatio = 3.58, highestHdrRatio = 8.0))
    // a dim screen gets less than the full boost.
    assertEquals(0.125, PlayerAdjustMath.topBrightness(window = 0.012, hdrRatio = 4.6, highestHdrRatio = 8.0))
    assertEquals(0.125, PlayerAdjustMath.topBrightness(window = 0.07, hdrRatio = 8.0, highestHdrRatio = 8.0))
    // the viewer turned hdr down in settings.
    assertEquals(0.25, PlayerAdjustMath.topBrightness(window = 0.125, hdrRatio = 4.0, highestHdrRatio = 8.0))
  }

  @Test
  fun `every part of a swipe changes an hdr picture on a pixel 10 pro xl`() {
    // the phone's own display config: 1 to 2250 nits, and 8 times the light for hdr from 100 nits.
    fun hdrNits(window: Double) = minOf(2250.0, (1 + 2229 * window) * 8)
    val top = PlayerAdjustMath.topBrightness(window = 0.65, hdrRatio = 1.55, highestHdrRatio = 8.0)
    val steps = (0..10).map { hdrNits(PlayerAdjustMath.windowBrightness(it / 10.0, top)) }
    steps.zipWithNext { darker, brighter -> assertTrue(brighter > darker * 1.1, "$darker to $brighter") }
    // the bar without the hdr top: its upper third changes nothing.
    assertEquals(hdrNits(PlayerAdjustMath.windowBrightness(0.7)), hdrNits(PlayerAdjustMath.windowBrightness(1.0)))
  }

  @Test
  fun `a chosen brightness lasts for one sitting`() {
    assertTrue(PlayerAdjustMath.keepsBrightness(awayMillis = 10 * 60 * 1000))
    assertFalse(PlayerAdjustMath.keepsBrightness(awayMillis = 8 * 60 * 60 * 1000))
  }
}
