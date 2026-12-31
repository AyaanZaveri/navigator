package app.navigator.ui.components

import androidx.compose.ui.geometry.Rect
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class SegmentedControlTest {
  @Test
  fun `the thumb stays between the ends of its track`() {
    val resting = Rect(0f, 0f, 100f, 36f)
    assertEquals(resting, resting.keptIn(400f))
    // it stretches past an end as it sets off, and past the other one as it lands.
    assertEquals(Rect(0f, -1f, 106f, 37f), Rect(-6f, -1f, 106f, 37f).keptIn(400f))
    assertEquals(Rect(294f, -1f, 400f, 37f), Rect(294f, -1f, 406f, 37f).keptIn(400f))
  }
}
