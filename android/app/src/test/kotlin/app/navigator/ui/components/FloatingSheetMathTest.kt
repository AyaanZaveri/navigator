package app.navigator.ui.components

import app.navigator.ui.components.FloatingSheetMath.DragPosition
import app.navigator.ui.components.FloatingSheetMath.Insets
import app.navigator.ui.components.FloatingSheetMath.Release
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class FloatingSheetMathTest {
  private val phone = Insets(top = 24f, bottom = 48f)

  @Test
  fun `a phone sheet keeps 12dp side margins and uses the navigation bar inset once`() {
    val frame = FloatingSheetMath.frame(windowWidth = 400f, windowHeight = 800f, insets = phone)
    assertEquals(12f, frame.left)
    assertEquals(12f, frame.right)
    assertEquals(376f, frame.width)
    assertEquals(36f, frame.top)
    assertEquals(48f, frame.bottom)
    assertEquals(800f - 36f - 48f, frame.maxHeight)
  }

  @Test
  fun `an edge-to-edge window without a bottom inset keeps an 8dp gap`() {
    val frame = FloatingSheetMath.frame(windowWidth = 400f, windowHeight = 800f, insets = Insets(top = 24f))
    assertEquals(8f, frame.bottom)
  }

  @Test
  fun `wide windows centre a 440dp sheet and keep a 12dp floor`() {
    val frame = FloatingSheetMath.frame(windowWidth = 1000f, windowHeight = 700f, insets = Insets(top = 24f))
    assertEquals(440f, frame.width)
    assertEquals(280f, frame.left)
    assertEquals(280f, frame.right)
    assertEquals(12f, frame.bottom)
  }

  @Test
  fun `uneven side insets keep the sheet inside the safe area`() {
    val frame = FloatingSheetMath.frame(windowWidth = 400f, windowHeight = 800f, insets = Insets(left = 30f, top = 24f, bottom = 20f))
    assertEquals(42f, frame.left)
    assertEquals(12f, frame.right)
    assertEquals(400f - 42f - 12f, frame.width)
  }

  @Test
  fun `the keyboard lifts the sheet to 8dp above it`() {
    val frame = FloatingSheetMath.frame(windowWidth = 400f, windowHeight = 800f, insets = phone, imeBottom = 300f)
    assertEquals(308f, frame.bottom)
    assertEquals(800f - 36f - 308f, frame.maxHeight)
    // the first frames of the keyboard animation stay on the resting gap.
    val opening = FloatingSheetMath.frame(windowWidth = 400f, windowHeight = 800f, insets = phone, imeBottom = 20f)
    assertEquals(48f, opening.bottom)
  }

  @Test
  fun `the rubber band gives less with every pixel and never passes its limit`() {
    val limit = 56f
    assertEquals(0f, FloatingSheetMath.rubberBand(0f, limit))
    assertEquals(0f, FloatingSheetMath.rubberBand(-10f, limit))
    val first = FloatingSheetMath.rubberBand(20f, limit)
    val second = FloatingSheetMath.rubberBand(40f, limit) - first
    assertTrue(first in 0f..20f)
    assertTrue(second < first, "resistance grows with distance")
    assertTrue(FloatingSheetMath.rubberBand(100_000f, limit) < limit)
    // the slope starts at the coefficient and falls.
    assertEquals(FloatingSheetMath.rubberBandCoefficient, FloatingSheetMath.rubberBandSlope(0f, limit), 0.0001f)
    assertTrue(FloatingSheetMath.rubberBandSlope(200f, limit) < FloatingSheetMath.rubberBandSlope(20f, limit))
  }

  @Test
  fun `the rubber band inverts, so a caught stretch keeps its place`() {
    val limit = 56f
    for (distance in listOf(1f, 12f, 80f, 400f)) {
      val stretch = FloatingSheetMath.rubberBand(distance, limit)
      assertEquals(distance, FloatingSheetMath.rubberBandDistance(stretch, limit), distance * 0.001f + 0.01f)
    }
    assertEquals(0f, FloatingSheetMath.rubberBandDistance(0f, limit))
  }

  @Test
  fun `a drag down follows the finger one to one`() {
    val step = FloatingSheetMath.drag(DragPosition(), 30f, stretchEnabled = true)
    assertEquals(DragPosition(offset = 30f), step.position)
    assertEquals(30f, step.consumed)
  }

  @Test
  fun `a drag up raises a lowered sheet, then pulls against the band`() {
    val step = FloatingSheetMath.drag(DragPosition(offset = 10f), -25f, stretchEnabled = true)
    assertEquals(DragPosition(offset = 0f, pull = 15f), step.position)
    assertEquals(-25f, step.consumed)
  }

  @Test
  fun `a drag down relaxes the stretch before lowering the sheet`() {
    val step = FloatingSheetMath.drag(DragPosition(pull = 10f), 25f, stretchEnabled = true)
    assertEquals(DragPosition(offset = 15f, pull = 0f), step.position)
  }

  @Test
  fun `reduce motion stops a pull at rest`() {
    val step = FloatingSheetMath.drag(DragPosition(offset = 10f), -25f, stretchEnabled = false)
    assertEquals(DragPosition(offset = 0f, pull = 0f), step.position)
    assertEquals(-10f, step.consumed)
  }

  @Test
  fun `content scrolls first unless the sheet must return to rest`() {
    // at rest, scrolling content gets the whole move.
    assertEquals(0f, FloatingSheetMath.preScroll(DragPosition(), -20f).consumed)
    assertEquals(0f, FloatingSheetMath.preScroll(DragPosition(), 20f).consumed)
    // a lowered sheet rises before the content scrolls.
    val rise = FloatingSheetMath.preScroll(DragPosition(offset = 12f), -20f)
    assertEquals(-12f, rise.consumed)
    assertEquals(0f, rise.position.offset)
    // a stretched sheet relaxes before the content scrolls back.
    val relax = FloatingSheetMath.preScroll(DragPosition(pull = 8f), 20f)
    assertEquals(8f, relax.consumed)
    assertEquals(0f, relax.position.pull)
  }

  @Test
  fun `a release closes on a flick or past 40 percent, and springs back otherwise`() {
    val height = 400f
    val fling = 1_500f
    assertEquals(Release.dismiss, FloatingSheetMath.release(offset = 20f, velocity = 2_000f, height = height, flingVelocity = fling))
    assertEquals(Release.rest, FloatingSheetMath.release(offset = 20f, velocity = 300f, height = height, flingVelocity = fling))
    assertEquals(Release.dismiss, FloatingSheetMath.release(offset = 170f, velocity = 0f, height = height, flingVelocity = fling))
    // a flick back up keeps the sheet even far down.
    assertEquals(Release.rest, FloatingSheetMath.release(offset = 300f, velocity = -2_000f, height = height, flingVelocity = fling))
    // nothing to close from rest or a stretch.
    assertEquals(Release.rest, FloatingSheetMath.release(offset = 0f, velocity = 5_000f, height = height, flingVelocity = fling))
  }

  @Test
  fun `the scrim fades with the sheet's travel`() {
    assertEquals(1f, FloatingSheetMath.scrimAlpha(0f, 500f))
    assertEquals(0.5f, FloatingSheetMath.scrimAlpha(250f, 500f))
    assertEquals(0f, FloatingSheetMath.scrimAlpha(600f, 500f))
    assertEquals(1f, FloatingSheetMath.scrimAlpha(-10f, 500f))
    assertEquals(0f, FloatingSheetMath.scrimAlpha(0f, 0f))
  }

  @Test
  fun `predictive back narrows the sheet by up to its shrink`() {
    assertEquals(1f, FloatingSheetMath.backScale(400f, 0f, 48f))
    assertEquals(1f - 48f / 400f, FloatingSheetMath.backScale(400f, 1f, 48f), 0.0001f)
    assertEquals(1f - 24f / 400f, FloatingSheetMath.backScale(400f, 0.5f, 48f), 0.0001f)
    assertEquals(1f, FloatingSheetMath.backScale(0f, 1f, 48f))
  }

  @Test
  fun `the stretch grows the sheet from its bottom edge`() {
    assertEquals(1f, FloatingSheetMath.stretchScale(400f, 0f))
    assertEquals(1.1f, FloatingSheetMath.stretchScale(400f, 40f), 0.0001f)
  }
}
