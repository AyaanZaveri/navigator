package app.navigator.ask.engine

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

class LfmToolCallTextTests {
  private val names = setOf("playTitle", "playEpisode", "openTitlePage", "titleFacts", "episodeFacts", "setAppearance")

  @Test
  fun `a bracketed call list parses with its arguments`() {
    val result = LfmToolCallText.extract("""[playTitle(title="Dune", year=2021)]""", names)
    assertEquals(listOf(LfmToolCallText.Call("playTitle", buildJsonObject { put("title", "Dune"); put("year", 2021) })), result.calls)
    assertEquals("", result.text)
  }

  @Test
  fun `calls between the markers parse and the markers go`() {
    val text = """<|tool_call_start|>[playEpisode(show="tidewater", season=2, episode=5)]<|tool_call_end|>Starting it now."""
    val result = LfmToolCallText.extract(text, names)
    assertEquals(
      listOf(LfmToolCallText.Call("playEpisode", buildJsonObject { put("show", "tidewater"); put("season", 2); put("episode", 5) })),
      result.calls,
    )
    assertEquals("Starting it now.", result.text)
  }

  @Test
  fun `several calls, single quotes, escapes, booleans and None parse`() {
    val text = """[openTitlePage(title='Ocean\'s Eleven'), titleFacts(title="The \"Thing\"", year=None), setAppearance(mode="dark", extra=True)]"""
    val result = LfmToolCallText.extract(text, names)
    assertEquals(
      listOf(
        LfmToolCallText.Call("openTitlePage", buildJsonObject { put("title", "Ocean's Eleven") }),
        LfmToolCallText.Call("titleFacts", buildJsonObject { put("title", "The \"Thing\"") }),
        LfmToolCallText.Call("setAppearance", buildJsonObject { put("mode", "dark"); put("extra", true) }),
      ),
      result.calls,
    )
  }

  @Test
  fun `a bare call at the start of a line parses`() {
    val result = LfmToolCallText.extract("titleFacts(title=\"Up\")", names)
    assertEquals(listOf(LfmToolCallText.Call("titleFacts", buildJsonObject { put("title", "Up") })), result.calls)
  }

  @Test
  fun `a call with no arguments parses`() {
    val result = LfmToolCallText.extract("[titleFacts()]", names)
    assertEquals(listOf(LfmToolCallText.Call("titleFacts", JsonObject(emptyMap()))), result.calls)
  }

  @Test
  fun `text around a call stays`() {
    val result = LfmToolCallText.extract("Sure. [playTitle(title=\"Up\")] Enjoy!", names)
    assertEquals(1, result.calls.size)
    assertEquals("Sure.  Enjoy!", result.text)
  }

  @Test
  fun `a call after a plain bracket still parses`() {
    val result = LfmToolCallText.extract("Rated [PG-13]. [titleFacts(title=\"Up\")]", names)
    assertEquals(listOf(LfmToolCallText.Call("titleFacts", buildJsonObject { put("title", "Up") })), result.calls)
    assertEquals("Rated [PG-13].", result.text)
  }

  @Test
  fun `unknown names, plain brackets and broken calls stay text`() {
    for (text in listOf("[search(q=\"x\")]", "It is rated [PG-13] in the US.", "[playTitle(title=\"Up\"", "playTitle is a tool.")) {
      val result = LfmToolCallText.extract(text, names)
      assertTrue(result.calls.isEmpty(), text)
      assertEquals(text, result.text)
    }
  }

  @Test
  fun `a marker whose body does not parse is dropped from the text`() {
    val result = LfmToolCallText.extract("<|tool_call_start|>[playTitle(title=]<|tool_call_end|>", names)
    assertTrue(result.calls.isEmpty())
    assertEquals("", result.text)
  }

  @Test
  fun `the visible prefix hides a call while it streams`() {
    assertEquals("Here", LfmToolCallText.visiblePrefix("Here <|tool_call_start|>[playTi", names))
    assertEquals("Here", LfmToolCallText.visiblePrefix("Here <|tool_c", names))
    assertEquals("", LfmToolCallText.visiblePrefix("[play", names))
    assertEquals("", LfmToolCallText.visiblePrefix("[playTitle(title=\"Du", names))
    assertEquals("", LfmToolCallText.visiblePrefix("playTitle(title=", names))
    assertEquals("", LfmToolCallText.visiblePrefix("play", names))
    assertEquals("Dune is 155 minutes long.", LfmToolCallText.visiblePrefix("Dune is 155 minutes long.", names))
    assertEquals("Rated [PG-13]", LfmToolCallText.visiblePrefix("Rated [PG-13]", names))
    assertEquals("Playing it.", LfmToolCallText.visiblePrefix("Playing it.", names))
  }
}
