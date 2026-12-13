package app.navigator.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import org.junit.jupiter.api.Test

class MenuDragTest {
  private val play = Any()
  private val remove = Any()
  private val disabled = Any()

  private fun drag(log: MutableList<String>) = MenuDrag().apply {
    register(play, MenuDrag.Target(Rect(0f, 0f, 200f, 48f), enabled = true) { log += "play" })
    register(remove, MenuDrag.Target(Rect(0f, 65f, 200f, 113f), enabled = true) { log += "remove" })
    register(disabled, MenuDrag.Target(Rect(0f, 120f, 200f, 168f), enabled = false) { log += "disabled" })
  }

  @Test fun `the row under the finger lights up and follows it`() {
    val drag = drag(mutableListOf())
    drag.move(Offset(50f, 20f))
    assertSame(play, drag.highlighted)
    drag.move(Offset(50f, 80f))
    assertSame(remove, drag.highlighted)
    // the rule between groups is not a row.
    drag.move(Offset(50f, 56f))
    assertNull(drag.highlighted)
  }

  @Test fun `lifting on a row runs it once`() {
    val log = mutableListOf<String>()
    val drag = drag(log)
    drag.move(Offset(50f, 80f))
    drag.release(Offset(50f, 80f))
    assertEquals(listOf("remove"), log)
    assertNull(drag.highlighted)
  }

  @Test fun `lifting off the rows leaves the menu open`() {
    val log = mutableListOf<String>()
    val drag = drag(log)
    drag.move(Offset(50f, 20f))
    drag.release(Offset(400f, 400f))
    assertEquals(emptyList(), log)
    assertNull(drag.highlighted)
  }

  @Test fun `a disabled row never lights up or runs`() {
    val log = mutableListOf<String>()
    val drag = drag(log)
    drag.move(Offset(50f, 140f))
    assertNull(drag.highlighted)
    drag.release(Offset(50f, 140f))
    assertEquals(emptyList(), log)
  }

  @Test fun `a row that leaves drops its highlight`() {
    val drag = drag(mutableListOf())
    drag.move(Offset(50f, 20f))
    drag.unregister(play)
    assertNull(drag.highlighted)
  }
}
