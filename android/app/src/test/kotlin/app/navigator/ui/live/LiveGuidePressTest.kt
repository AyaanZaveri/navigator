package app.navigator.ui.live

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class LiveGuidePressTest {
  private val name = Size(180f, 60f)

  @Test
  fun `a wide first event scales around its real center including the part behind the logo`() {
    val bounds = assertNotNull(guidePressBounds(0f, 620f, 32f, name, rtl = false))
    assertEquals(Offset(278f, 30f), bounds.center)
    assertEquals(-32f, bounds.left)
  }

  @Test
  fun `a scrolled event only moves its part of a name across a gap`() {
    val first = assertNotNull(guidePressBounds(100f, 146f, 198.5f, name, rtl = false))
    val second = assertNotNull(guidePressBounds(250f, 146f, 198.5f, name, rtl = false))
    assertEquals(47.5f, first.right)
    assertEquals(51.5f, second.left)
    assertEquals(4f, second.left - first.right)
    val mirrored = assertNotNull(guidePressBounds(250f, 146f, 198.5f, name, rtl = true))
    assertEquals(name.width - second.left, mirrored.right)
    assertEquals(name.width - second.center.x, mirrored.center.x)
  }

  @Test
  fun `presses outside the name leave it still in both directions`() {
    for (rtl in listOf(true, false)) {
      assertNull(guidePressBounds(0f, 150f, 150f, name, rtl))
      assertNull(guidePressBounds(330f, 150f, 150f, name, rtl))
    }
  }
}
