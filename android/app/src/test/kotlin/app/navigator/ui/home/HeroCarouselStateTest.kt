package app.navigator.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.navigator.core.HapticFeedback
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * The carousel state machine with reduce motion on, so every settle lands
 * at once and no animation clock is needed.
 */
class HeroCarouselStateTest {
  private val scope = CoroutineScope(Job())
  private val ids = listOf("a", "b", "c", "d")
  private var ready by mutableStateOf(ids.toSet())
  private val haptics = mutableListOf<HapticFeedback>()

  @AfterEach
  fun tearDown() = scope.cancel()

  private fun carousel(reduceMotion: Boolean = true, initial: Int = 0) =
    HeroCarouselState(ids, initial, scope, readyIDs = { ready }, reduceMotion = { reduceMotion }, haptic = { haptics += it })

  private fun HeroCarouselState.swipe(translation: Float, velocity: Float = 0f, distance: Float = 260f) {
    dragStart()
    // a few samples on the way, as a real drag reports.
    for (step in 1..4) drag(translation * step / 4, distance)
    dragEnd(translation, velocity, distance, success = true)
  }

  @Test
  fun `the composition tracks the finger while dragging`() {
    val carousel = carousel(reduceMotion = false)
    carousel.dragStart()
    carousel.drag(52f, 260f)
    // a fifth of the swipe distance blends a fifth of the next slide in (before the magnetic notch).
    assertTrue(abs(carousel.frame.weights[1] - 0.2) < 1e-9)
    carousel.drag(-52f, 260f)
    assertTrue(abs(carousel.frame.weights[3] - 0.2) < 1e-9)
    assertEquals(0, carousel.selected)
  }

  @Test
  fun `a drag past half way ticks once and lands on the next slide`() {
    val carousel = carousel()
    carousel.swipe(160f)
    assertEquals(1, carousel.selected)
    assertEquals(listOf(HapticFeedback.carousel), haptics)
    assertEquals(listOf(0.0, 1.0, 0.0, 0.0), carousel.frame.weights)
  }

  @Test
  fun `a short slow pull returns without feedback`() {
    val carousel = carousel()
    carousel.swipe(30f)
    assertEquals(0, carousel.selected)
    assertTrue(haptics.isEmpty())
  }

  @Test
  fun `a flick commits before the midpoint and ticks on release`() {
    val carousel = carousel()
    carousel.swipe(40f, velocity = 900f)
    assertEquals(1, carousel.selected)
    assertEquals(listOf(HapticFeedback.carousel), haptics)
  }

  @Test
  fun `a backward swipe from the first slide wraps to the last`() {
    val carousel = carousel()
    carousel.swipe(-160f)
    assertEquals(3, carousel.selected)
  }

  @Test
  fun `a cancelled drag stays on its slide`() {
    val carousel = carousel()
    carousel.dragStart()
    carousel.drag(200f, 260f)
    carousel.dragEnd(200f, 0f, 260f, success = false)
    assertEquals(0, carousel.selected)
  }

  @Test
  fun `a swipe toward unloaded artwork stays put and lands once it loads`() {
    ready = setOf("a")
    val carousel = carousel()
    carousel.dragStart()
    carousel.drag(160f, 260f)
    assertEquals(listOf(1.0, 0.0, 0.0, 0.0), carousel.frame.weights)
    carousel.dragEnd(160f, 0f, 260f, success = true)
    assertEquals(0, carousel.selected)
    assertEquals(1, assertNotNull(carousel.pending).index)
    ready = setOf("a", "b")
    carousel.resolvePending()
    assertNull(carousel.pending)
    assertEquals(1, carousel.selected)
  }

  @Test
  fun `a dot tap settles straight on its slide and a tap on the current dot does nothing`() {
    val carousel = carousel()
    carousel.choose(0)
    assertTrue(haptics.isEmpty())
    carousel.choose(2)
    assertEquals(2, carousel.selected)
    assertEquals(listOf(HapticFeedback.carousel), haptics)
  }

  @Test
  fun `a rail scrub ticks at dot centers and lands where the finger lifts`() {
    val carousel = carousel()
    carousel.scrubStart(0.2)
    carousel.scrub(0.9)
    carousel.scrub(1.0)
    carousel.scrub(2.4)
    assertEquals(listOf(HapticFeedback.railDot, HapticFeedback.railDot), haptics)
    // the nearer dot wins, without a tick: the finger never reached its center.
    carousel.scrubEnd(2.6, success = true)
    assertEquals(3, carousel.selected)
    assertEquals(2, haptics.size)
    // a release that crossed a dot center with no update ticks once more.
    carousel.scrubStart(3.0)
    carousel.scrubEnd(1.0, success = true)
    assertEquals(1, carousel.selected)
    assertEquals(3, haptics.size)
  }

  @Test
  fun `a cancelled scrub returns to the committed slide`() {
    val carousel = carousel(initial = 1)
    carousel.scrubStart(1.0)
    carousel.scrub(3.0)
    carousel.scrubEnd(3.0, success = false)
    assertEquals(1, carousel.selected)
  }

  @Test
  fun `a resting carousel is not moving, so a still tap may open the title`() {
    val carousel = carousel()
    assertEquals(false, carousel.press())
    carousel.lift()
    assertEquals(false, carousel.isMoving)
  }

  @Test
  fun `isScrubbing tracks an active scrub and any cold scrub release`() {
    ready = setOf("a", "b")
    val carousel = carousel()
    assertFalse(carousel.isScrubbing)
    carousel.scrubStart(0.0)
    assertTrue(carousel.isScrubbing)
    carousel.scrub(1.0)
    assertTrue(carousel.isScrubbing)
    carousel.scrubEnd(1.0, success = true)
    assertFalse(carousel.isScrubbing)
    assertEquals(1, carousel.selected)

    // releasing on an unloaded slide keeps isScrubbing true until its artwork arrives.
    carousel.scrubStart(1.0)
    carousel.scrub(2.0)
    carousel.scrubEnd(2.0, success = true)
    assertTrue(carousel.isScrubbing)
    assertEquals(2, assertNotNull(carousel.pending).index)
    ready = setOf("a", "b", "c")
    carousel.resolvePending()
    assertFalse(carousel.isScrubbing)
    assertNull(carousel.pending)
    assertEquals(2, carousel.selected)
  }

  @Test
  fun `a slide that becomes ready mid-scrub appears immediately without another move`() {
    val five = listOf("a", "b", "c", "d", "e")
    var readyFive by mutableStateOf(setOf("a", "b", "e"))
    val carousel = HeroCarouselState(
      ids = five,
      initial = 0,
      scope = scope,
      readyIDs = { readyFive },
      reduceMotion = { true },
      haptic = { haptics += it },
    )
    carousel.scrubStart(0.0)
    carousel.scrub(2.0)
    // slide 2 is not ready yet, so the blend skips it while dots stay at 2.0.
    assertEquals(0.0, carousel.frame.weights[2])
    assertEquals(1.0, carousel.dotWeights[2])

    // as soon as slide 2 loads, frame reacts and shows it immediately.
    readyFive = readyFive + "c"
    assertEquals(listOf(0.0, 0.0, 1.0, 0.0, 0.0), carousel.frame.weights)

    // dragging further once slide 3 is ready reaches slide 3 and commits it on release.
    readyFive = readyFive + "d"
    carousel.scrub(3.0)
    assertEquals(listOf(0.0, 0.0, 0.0, 1.0, 0.0), carousel.frame.weights)
    carousel.scrubEnd(3.0, success = true)
    assertEquals(3, carousel.selected)
    assertFalse(carousel.isScrubbing)
  }
}
