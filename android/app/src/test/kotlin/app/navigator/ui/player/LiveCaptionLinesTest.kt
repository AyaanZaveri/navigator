package app.navigator.ui.player

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class LiveCaptionLinesTest {
  private val lines = LiveCaptionLines()

  /** Types [text] after [before] two letters at a time, as the data channel does. */
  private fun type(before: String, text: String): String {
    var shown = ""
    for (end in 2..text.length step 2) shown = lines.update(before + text.take(end), mayType = true)
    return lines.update(before + text, mayType = true).also { check(it == shown || text.length % 2 == 1) }
  }

  @Test
  fun `a typed line shows once it is finished`() {
    assertEquals("", type("", "them the ice time."))
    assertEquals("them the ice time.", lines.update("them the ice time.\n", mayType = true))
    assertEquals("them the ice time.", type("them the ice time.\n", "We're going"))
    assertEquals("We're going", lines.update("We're going\n", mayType = true))
  }

  @Test
  fun `three rows keep the two finished ones`() {
    type("one\ntwo\n", "three")
    assertEquals("two\nthree", lines.update("two\nthree\n", mayType = true))
  }

  @Test
  fun `a roll that came with the next letters still counts`() {
    type("", "first line")
    assertEquals("first line", lines.update("first line\nse", mayType = true))
  }

  @Test
  fun `a rest shows the unfinished line and keeps it while it grows`() {
    type("one\n", "two th")
    assertEquals("one\ntwo th", lines.rest())
    assertEquals("one\ntwo th", lines.update("one\ntwo thre", mayType = true))
    assertEquals("two three", lines.update("two three\n", mayType = true))
    assertEquals("two three", type("two three\n", "four"))
  }

  @Test
  fun `captions that arrive whole show at once`() {
    assertEquals("DOORS OPEN AT SEVEN A.M.!", lines.update(" DOORS OPEN AT SEVEN A.M.! ", mayType = false))
    assertEquals("GET THIS SOFA\nFOR LESS.", lines.update("GET THIS SOFA\nFOR LESS.", mayType = true))
    assertEquals("", lines.update("", mayType = false))
  }
}
