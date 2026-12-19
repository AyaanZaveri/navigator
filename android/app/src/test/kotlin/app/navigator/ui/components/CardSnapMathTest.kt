package app.navigator.ui.components

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class CardSnapMathTest {
  // cards 400px apart, the first one at the gutter.
  private val delta = { index: Int -> index * 400f }

  @Test
  fun `a fling projects as far as UIScrollView's normal deceleration`() {
    assertEquals(0.4995, CardSnapMath.TIME_CONSTANT, 0.001)
    assertEquals(2497.5f, CardSnapMath.projection(5000f), 1f)
  }

  @Test
  fun `a fast fling lands on the card nearest its projection`() {
    // 8000 px/s projects to about 3996 px, so card 10 (4000 px).
    assertEquals(10, CardSnapMath.targetIndex(8000f, 650f, 40, estimate = 9, delta = delta))
    assertEquals(10, CardSnapMath.targetIndex(8000f, 650f, 40, estimate = 14, delta = delta))
  }

  @Test
  fun `a flick always moves at least one card in its direction`() {
    assertEquals(1, CardSnapMath.targetIndex(700f, 650f, 40, estimate = 0, delta = delta))
    val fromFive = { index: Int -> (index - 5) * 400f }
    assertEquals(4, CardSnapMath.targetIndex(-700f, 650f, 40, estimate = 5, delta = fromFive))
  }

  @Test
  fun `a slow release goes to the nearest card`() {
    val halfway = { index: Int -> index * 400f - 150f }
    assertEquals(0, CardSnapMath.targetIndex(100f, 650f, 40, estimate = 0, delta = halfway))
    assertEquals(39, CardSnapMath.targetIndex(90_000f, 650f, 40, estimate = 39, delta = delta))
  }

  @Test
  fun `a landing keeps the release velocity and ends on the card`() {
    val tau = CardSnapMath.landingTimeConstant(2400f, 5000f)!!
    assertEquals(0.48, tau, 1e-6)
    assertEquals(5000f, CardSnapMath.velocityAt(2400f, tau, 0.0), 0.01f)
    assertEquals(2400f, CardSnapMath.travelled(2400f, tau, 10.0), 0.01f)
  }

  @Test
  fun `too slow, too short or backward landings spring instead`() {
    assertNull(CardSnapMath.landingTimeConstant(400f, 200f))
    assertNull(CardSnapMath.landingTimeConstant(100f, 5000f))
    assertNull(CardSnapMath.landingTimeConstant(-400f, 1000f))
  }
}
