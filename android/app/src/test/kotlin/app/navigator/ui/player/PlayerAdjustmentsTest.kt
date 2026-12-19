package app.navigator.ui.player

import kotlin.test.assertEquals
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
  fun `system brightness reads as a fraction of 255`() {
    assertEquals(0.0, PlayerAdjustMath.systemBrightnessLevel(0))
    assertEquals(1.0, PlayerAdjustMath.systemBrightnessLevel(255))
    assertEquals(1.0, PlayerAdjustMath.systemBrightnessLevel(1023))
    assertEquals(51.0 / 255.0, PlayerAdjustMath.systemBrightnessLevel(51))
  }
}
