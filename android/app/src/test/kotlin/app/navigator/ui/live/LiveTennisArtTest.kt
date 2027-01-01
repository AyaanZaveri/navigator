package app.navigator.ui.live

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class LiveTennisArtTest {
  @Test
  fun shouldersKeepTheFullSquareAndFlagsClearOfTheProgressBar() {
    with(LiveGameDrawing.Shoulders(112, 63)) {
      assertEquals(63f, size)
      assertEquals(31.5f, centerY)
      assertEquals(33.6f, portraitX(0), 0.001f)
      assertEquals(78.4f, portraitX(1), 0.001f)
      assertEquals(16f, flagX(0))
      assertEquals(96f, flagX(1))
      assertEquals(42f, flagY)
      assertEquals(16f, flagWidth)
      assertEquals(10.667f, flagHeight, 0.001f)
      assertTrue(flagY + flagHeight / 2f < 53f)
    }
  }

  @Test
  fun aWideSheetCentersTheArtworkInsteadOfStretchingIt() {
    with(LiveGameDrawing.Shoulders(560, 252)) {
      assertEquals(252f, size)
      assertEquals(89.6f, 280f - portraitX(0), 0.001f)
      assertEquals(89.6f, portraitX(1) - 280f, 0.001f)
      assertEquals(120f, flagX(0))
      assertEquals(440f, flagX(1))
    }
    with(LiveGameDrawing.Shoulders(336, 248)) {
      assertEquals(189f, size)
      assertEquals(124f, centerY)
      assertEquals(155.5f, flagY)
    }
  }
}
