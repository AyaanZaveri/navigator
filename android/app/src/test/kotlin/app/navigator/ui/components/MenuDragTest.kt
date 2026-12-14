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

  private val playLocal = Rect(6f, 0f, 206f, 48f)
  private val removeLocal = Rect(6f, 65f, 206f, 113f)
  private val disabledLocal = Rect(6f, 120f, 206f, 168f)

  private fun drag(log: MutableList<String>) = MenuDrag().apply {
    register(
      play,
      MenuDrag.Target(
        bounds = Rect(100f, 300f, 300f, 348f),
        localBounds = playLocal,
        enabled = true,
      ) { log += "play" },
    )
    register(
      remove,
      MenuDrag.Target(
        bounds = Rect(100f, 365f, 300f, 413f),
        localBounds = removeLocal,
        enabled = true,
      ) { log += "remove" },
    )
    register(
      disabled,
      MenuDrag.Target(
        bounds = Rect(100f, 420f, 300f, 468f),
        localBounds = disabledLocal,
        enabled = false,
      ) { log += "disabled" },
    )
  }

  @Test fun `the row under the finger lights up and tracks its local bounds`() {
    val drag = drag(mutableListOf())
    assertNull(drag.highlighted)
    assertNull(drag.highlightedLocalBounds)

    drag.move(Offset(150f, 320f))
    assertSame(play, drag.highlighted)
    assertEquals(playLocal, drag.highlightedLocalBounds)

    drag.move(Offset(150f, 380f))
    assertSame(remove, drag.highlighted)
    assertEquals(removeLocal, drag.highlightedLocalBounds)

    // the rule between groups is not a row.
    drag.move(Offset(150f, 356f))
    assertNull(drag.highlighted)
    assertEquals(removeLocal, drag.highlightedLocalBounds)

    drag.move(Offset(50f, 356f))
    assertNull(drag.highlightedLocalBounds)
  }

  @Test fun `crossing a divider preserves the highlight but lifting there does not select`() {
    val log = mutableListOf<String>()
    val drag = drag(log)
    drag.move(Offset(150f, 320f))
    drag.move(Offset(150f, 356f))
    assertNull(drag.highlighted)
    assertEquals(playLocal, drag.highlightedLocalBounds)
    drag.move(Offset(150f, 380f))
    assertSame(remove, drag.highlighted)
    assertEquals(removeLocal, drag.highlightedLocalBounds)
    drag.release(Offset(150f, 356f))
    assertEquals(emptyList(), log)
    assertNull(drag.highlightedLocalBounds)
  }

  @Test fun `hit testing follows a row that moves after it registers`() {
    val log = mutableListOf<String>()
    var bounds = Rect(100f, 300f, 300f, 348f)
    val drag = MenuDrag().apply {
      register(play, MenuDrag.Target({ bounds }, playLocal, { true }) { log += "play" })
    }
    bounds = bounds.translate(Offset(0f, 76f))
    drag.move(Offset(150f, 320f))
    assertNull(drag.highlighted)
    drag.release(Offset(150f, 400f))
    assertEquals(listOf("play"), log)
  }

  @Test fun `lifting on a row runs it once and clears local bounds`() {
    val log = mutableListOf<String>()
    val drag = drag(log)
    drag.move(Offset(150f, 380f))
    drag.release(Offset(150f, 380f))
    assertEquals(listOf("remove"), log)
    assertNull(drag.highlighted)
    assertNull(drag.highlightedLocalBounds)
  }

  @Test fun `lifting off the rows leaves the menu open and clears local bounds`() {
    val log = mutableListOf<String>()
    val drag = drag(log)
    drag.move(Offset(150f, 320f))
    drag.release(Offset(500f, 700f))
    assertEquals(emptyList(), log)
    assertNull(drag.highlighted)
    assertNull(drag.highlightedLocalBounds)
  }

  @Test fun `a disabled row never lights up or runs`() {
    val log = mutableListOf<String>()
    val drag = drag(log)
    drag.move(Offset(150f, 440f))
    assertNull(drag.highlighted)
    assertNull(drag.highlightedLocalBounds)
    drag.release(Offset(150f, 440f))
    assertEquals(emptyList(), log)
  }

  @Test fun `a row that leaves drops its highlight and local bounds`() {
    val drag = drag(mutableListOf())
    drag.move(Offset(150f, 320f))
    // unregistering a different row keeps the current highlight intact.
    drag.unregister(remove)
    assertSame(play, drag.highlighted)
    assertEquals(playLocal, drag.highlightedLocalBounds)

    drag.unregister(play)
    assertNull(drag.highlighted)
    assertNull(drag.highlightedLocalBounds)
  }

  @Test fun `relayout updates local bounds while a row stays highlighted`() {
    val drag = drag(mutableListOf())
    drag.move(Offset(150f, 320f))
    val resizedLocal = Rect(6f, 0f, 246f, 64f)
    drag.register(
      play,
      MenuDrag.Target(
        bounds = Rect(100f, 300f, 340f, 364f),
        localBounds = resizedLocal,
        enabled = true,
      ) {},
    )
    assertSame(play, drag.highlighted)
    assertEquals(resizedLocal, drag.highlightedLocalBounds)

    // updating another row does not overwrite the highlighted row's local bounds.
    drag.register(
      remove,
      MenuDrag.Target(
        bounds = Rect(100f, 381f, 340f, 429f),
        localBounds = Rect(6f, 81f, 246f, 129f),
        enabled = true,
      ) {},
    )
    assertSame(play, drag.highlighted)
    assertEquals(resizedLocal, drag.highlightedLocalBounds)
  }

  @Test fun `disabling a highlighted row clears its highlight and local bounds`() {
    val drag = drag(mutableListOf())
    drag.move(Offset(150f, 320f))
    drag.register(
      play,
      MenuDrag.Target(
        bounds = Rect(100f, 300f, 300f, 348f),
        localBounds = playLocal,
        enabled = false,
      ) {},
    )
    assertNull(drag.highlighted)
    assertNull(drag.highlightedLocalBounds)
  }
}
