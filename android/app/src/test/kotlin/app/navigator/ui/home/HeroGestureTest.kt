package app.navigator.ui.home

import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** The swipe math, ported from `mobile/tests/hero-carousel.test.mjs`. */
class HeroSwipeMathTest {
  private fun assertClose(expected: Double, actual: Double, tolerance: Double = 1e-9) =
    assertTrue(abs(expected - actual) < tolerance, "expected $expected, got $actual")

  @Test
  fun `the drag follows the finger 1 to 1 until 72 percent`() {
    assertClose(0.5, HeroMotion.resist(180.0 / 360))
    assertClose(-0.5, HeroMotion.resist(-180.0 / 360))
    assertClose(0.72, HeroMotion.resist(0.72))
    assertEquals(1.0, HeroMotion.dragProgress(400.0, 360.0))
    assertEquals(-1.0, HeroMotion.dragProgress(-400.0, 360.0))
  }

  @Test
  fun `large one frame swipes leave visible travel for the settle`() {
    for (translation in listOf(320.0, 360.0, 900.0, 100_000.0)) {
      val progress = HeroMotion.resist(translation / 360)
      assertTrue(progress > 0.72 && progress < 0.9, "$translation gave $progress")
      assertEquals(-progress, HeroMotion.resist(-translation / 360))
      assertEquals(1, HeroMotion.direction(HeroMotion.dragProgress(translation, 360.0), 0.0))
    }
  }

  @Test
  fun `release uses distance or velocity, and a short slow pull cancels`() {
    fun snap(progress: Double, velocity: Double, distance: Double) = HeroMotion.direction(progress, velocity / distance)
    assertEquals(0, snap(0.15, 0.0, 360.0))
    assertEquals(1, snap(0.5, 0.0, 360.0))
    assertEquals(1, snap(0.1, 700.0, 360.0))
    assertEquals(-1, snap(-0.1, -700.0, 360.0))
    assertEquals(1, snap(0.6, -1800.0, 260.0))
    assertEquals(-1, snap(-0.6, 1800.0, 260.0))
    assertEquals(1, snap(0.1, 800.0, 260.0))
  }

  @Test
  fun `the swipe detent ticks at halfway with a small return margin`() {
    fun detent(progress: Double, previous: Int) = HeroMotion.swipeDetent(progress, 1, 0, 2, previous)
    assertEquals(1, detent(0.49, 1))
    assertEquals(2, detent(0.5, 1))
    assertEquals(2, detent(0.49, 2))
    assertEquals(1, detent(0.45, 2))
    assertEquals(0, detent(-0.51, 1))
    assertEquals(0, detent(-0.48, 0))
    assertEquals(1, detent(-0.45, 0))
  }

  @Test
  fun `the critically damped settle is monotonic and keeps its duration at 60 and 120Hz`() {
    for (velocity in listOf(0.0, 1.0, 2.5, 100.0)) {
      assertEquals(0.0, HeroMotion.swipeSettle(-2.0, velocity))
      for (interval in listOf(1000.0 / 60, 1000.0 / 120)) {
        var previous = 0.0
        var elapsed = interval
        while (elapsed < HeroMotion.swipeSettleMillis) {
          val progress = HeroMotion.swipeSettle(elapsed, velocity)
          assertTrue(progress > previous && progress < 1, "v $velocity at $elapsed: $progress")
          assertTrue(progress - previous < 0.15)
          previous = progress
          elapsed += interval
        }
        assertEquals(1.0, HeroMotion.swipeSettle(HeroMotion.swipeSettleMillis.toDouble(), velocity))
      }
    }
    // a faster release starts faster.
    assertTrue(HeroMotion.swipeSettle(16.0, 2.5) > HeroMotion.swipeSettle(16.0, 0.0))
    assertEquals(0.0, HeroMotion.easeOut(0.0))
    assertTrue(HeroMotion.easeOut(0.5) > 0.8)
    assertEquals(1.0, HeroMotion.easeOut(1.0))
  }

  @Test
  fun `the settle velocity scales by what is left to show and caps at 2_5`() {
    assertEquals(1.0, HeroMotion.settleVelocity(1.0, 0.0))
    assertEquals(2.0, HeroMotion.settleVelocity(1.0, 0.5))
    assertEquals(2.5, HeroMotion.settleVelocity(1.0, 0.9))
    assertEquals(0.0, HeroMotion.settleVelocity(-3.0, 0.0))
  }

  @Test
  fun `the magnetic notch is continuous, odd and keeps the ends`() {
    assertEquals(0.0, HeroMotion.magnetic(0.0))
    assertEquals(0.9, HeroMotion.magnetic(0.9))
    for (step in 1..100) {
      val progress = step / 100.0
      assertTrue(HeroMotion.magnetic(progress) > HeroMotion.magnetic((step - 1) / 100.0))
      assertEquals(-HeroMotion.magnetic(progress), HeroMotion.magnetic(-progress))
    }
  }

  @Test
  fun `rail haptics wait for dot centers in either direction`() {
    var index = 0
    val ticks = mutableListOf<Int>()
    for (position in listOf(0.5, 0.99, 1.0, 1.02, 0.98, 1.0, 1.5, 2.0, 1.5, 1.01, 1.0, 0.5, 0.0)) {
      val next = HeroMotion.railDetent(position, index)
      if (next != index) ticks += next
      index = next
    }
    assertEquals(listOf(1, 2, 1, 0), ticks)
    assertEquals(3, HeroMotion.railDetent(3.2, 0))
    assertEquals(1, HeroMotion.railDetent(0.8, 4))
  }

  @Test
  fun `rail scrubbing follows the physical dots and stops at the ends`() {
    fun rail(x: Double, rtl: Boolean = false) = HeroMotion.railPosition(x, 6.0, 24.0, 6, rtl)
    assertEquals(0.0, rail(-15.0))
    assertEquals(0.0, rail(18.0))
    assertEquals(0.5, rail(30.0))
    assertEquals(1.0, rail(42.0))
    assertEquals(5.0, rail(200.0))
    assertEquals(4.0, rail(42.0, rtl = true))
    assertEquals(5.0, rail(-15.0, rtl = true))
    assertEquals(0.0, rail(200.0, rtl = true))
  }

  @Test
  fun `an interrupted fade keeps the visible mix when retargeting or reversing`() {
    val from = HeroFrame(3, 0).toward(1, 1.0, 0.5)
    assertEquals(listOf(0.5, 0.5, 0.0), from.toward(2, 1.0, 0.0).weights)
    assertEquals(listOf(0.25, 0.25, 0.5), from.toward(2, 1.0, 0.5).weights)
    assertEquals(listOf(0.75, 0.25, 0.0), from.toward(0, -1.0, 0.5).weights)
    assertEquals(listOf(0.0, 0.0, 1.0), from.toward(2, 1.0, 1.0).weights)
    assertEquals(2, from.toward(2, 1.0, 0.5).dominant)
  }

  @Test
  fun `a wrapped title still on the outgoing side hides before it re-enters from the right side`() {
    for (side in listOf(1.0, -1.0)) {
      val from = HeroFrame(weights = listOf(0.1, 0.9, 0.0), offsets = listOf(-0.6 * side, 0.2 * side, 0.0))
      var previous = from.offsets[0] * side
      for (step in 1..100) {
        val frame = from.toward(0, side, step / 100.0)
        val position = frame.offsets[0] * side
        if (position > previous) assertTrue(frame.copyWeights[0] < 1e-8, "only a hidden title can jump to the incoming side")
        previous = position
      }
      val done = from.toward(0, side, 1.0)
      assertEquals(1.0, done.copyWeights[0])
      assertEquals(0.0, done.offsets[0])
    }
  }

  @Test
  fun `a drag blends from the screen and pages on from an unfinished settle`() {
    val rest = HeroBlend.rest(0, 4)
    val drag = HeroBlend.drag(rest.from, rest, 4)
    assertEquals(0, drag.anchor)
    assertEquals(3, drag.backward)
    assertEquals(1, drag.forward)
    assertEquals(listOf(0.5, 0.5, 0.0, 0.0), drag.frame(0.5).weights)
    assertEquals(listOf(0.5, 0.0, 0.0, 0.5), drag.frame(-0.5).weights)
    // the copy moves with the finger: forward pushes the current copy toward the start.
    assertEquals(-0.5, drag.frame(0.5).offsets[0])
    assertEquals(0.5, drag.frame(0.5).offsets[1])
    // a settle toward slide 1 that is only a fifth of the way there still pages on from slide 1.
    val settle = HeroBlend(HeroFrame(4, 0), anchor = 1, backward = 1, forward = 1, settleSide = 1.0)
    val caught = settle.frame(0.2)
    val next = HeroBlend.drag(caught, settle, 4)
    assertEquals(1, next.anchor)
    assertEquals(2, next.forward)
    // nothing on screen moves when the drag begins.
    assertEquals(caught.weights, next.frame(0.0).weights)
    assertEquals(caught.copyWeights, next.frame(0.0).copyWeights)
    assertEquals(caught.offsets.take(2), next.frame(0.0).offsets.take(2))
  }
}

class HeroGestureClaimTest {
  @Test
  fun `a touch claims the hero after 6dp across and yields after 12dp down`() {
    val slop = HeroGesture.pageSlop
    val fail = HeroGesture.pageFailSlop
    assertEquals(HeroGesture.Claim.none, HeroGesture.claim(5f, 5f, slop, fail))
    assertEquals(HeroGesture.Claim.horizontal, HeroGesture.claim(7f, 10f, slop, fail))
    assertEquals(HeroGesture.Claim.horizontal, HeroGesture.claim(-7f, 0f, slop, fail))
    assertEquals(HeroGesture.Claim.vertical, HeroGesture.claim(2f, 13f, slop, fail))
    // a vertical fail wins a tie, as the gesture handler checks failure first.
    assertEquals(HeroGesture.Claim.vertical, HeroGesture.claim(20f, -13f, slop, fail))
  }

  @Test
  fun `the rail claims after 5dp across and yields after 8dp down`() {
    assertEquals(HeroGesture.Claim.horizontal, HeroGesture.claim(6f, 0f, HeroGesture.railSlop, HeroGesture.railFailSlop))
    assertEquals(HeroGesture.Claim.vertical, HeroGesture.claim(0f, 9f, HeroGesture.railSlop, HeroGesture.railFailSlop))
    assertTrue(HeroGesture.railHoldMillis < HeroGesture.holdMillis)
  }
}
