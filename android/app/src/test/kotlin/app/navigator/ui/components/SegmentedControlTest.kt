package app.navigator.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class SegmentedControlTest {
  @Test
  fun `a stationary tap stays a tap and predominant motion chooses a single axis`() {
    assertEquals(SegmentSlide.Pending, segmentSlide(Offset(4f, 7f), slop = 8f))
    assertEquals(SegmentSlide.Vertical, segmentSlide(Offset(-3f, 10f), slop = 8f))
    assertEquals(SegmentSlide.Horizontal, segmentSlide(Offset(-15f, 6f), slop = 8f))
    assertEquals(SegmentSlide.Horizontal, segmentSlide(Offset(15f, 6f), slop = 8f))
  }

  @Test
  fun `sliding from the filter chooses exactly one row and cancellation chooses neither`() {
    val picker = SegmentMenu()
    val choices = mutableListOf<String>()
    picker.drag.register("live", MenuDrag.Target(Rect(10f, 100f, 300f, 148f), enabled = true) { choices += "live" })
    picker.drag.register("sports", MenuDrag.Target(Rect(10f, 148f, 300f, 196f), enabled = true) { choices += "sports" })
    picker.open()
    picker.drag.move(Offset(250f, 125f))
    assertEquals("live", picker.drag.highlighted)
    picker.release(Offset(250f, 175f))
    picker.release(Offset(250f, 125f))
    picker.open()
    picker.dismiss()
    picker.release(Offset(250f, 125f))
    assertEquals(listOf("sports"), choices)
  }

  @Test
  fun `the thumb stays between the ends of its track`() {
    val resting = Rect(0f, 0f, 100f, 36f)
    assertEquals(resting, resting.keptIn(400f))
    // it stretches past an end as it sets off, and past the other one as it lands.
    assertEquals(Rect(0f, -1f, 106f, 37f), Rect(-6f, -1f, 106f, 37f).keptIn(400f))
    assertEquals(Rect(294f, -1f, 400f, 37f), Rect(294f, -1f, 406f, 37f).keptIn(400f))
  }
}
