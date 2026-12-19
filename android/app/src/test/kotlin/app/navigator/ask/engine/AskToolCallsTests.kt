package app.navigator.ask.engine

import app.navigator.core.AskNavigatorModel
import app.navigator.core.AskToolActions
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

/** Records each tool call, as the on-device eval's mock library does. */
internal class RecordingActions : AskToolActions {
  val calls = mutableListOf<String>()

  override suspend fun play(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?): String {
    calls += "play title=$title year=$year season=$season episode=$episode episodeTitle=$episodeTitle"
    return "Playing $title."
  }

  override suspend fun open(title: String?, year: Int?): String {
    calls += "open title=$title year=$year"
    return "Opened $title."
  }

  override suspend fun facts(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?): String {
    calls += "facts title=$title year=$year season=$season episode=$episode episodeTitle=$episodeTitle"
    return "Facts for $title."
  }

  override suspend fun setAppearance(mode: String): String {
    calls += "appearance $mode"
    return "Set to $mode."
  }
}

class AskToolCallsTests {
  private val actions = RecordingActions()
  private val tools = AskNavigatorModel.tools(actions)

  @Test
  fun `a call runs the named tool with its arguments`() =
    runTest {
      val reply = AskToolCalls.run(tools, "playTitle", buildJsonObject { put("title", "Interstellar") })
      assertEquals("Playing Interstellar.", reply)
      assertEquals(listOf("play title=Interstellar year=null season=null episode=null episodeTitle=null"), actions.calls)
    }

  @Test
  fun `a near-miss name in another case or snake case finds the tool`() =
    runTest {
      AskToolCalls.run(tools, "play_title", buildJsonObject { put("title", "Dune") })
      AskToolCalls.run(tools, "OpenTitlePage", buildJsonObject { put("title", "Up") })
      assertEquals(listOf("play title=Dune year=null season=null episode=null episodeTitle=null", "open title=Up year=null"), actions.calls)
    }

  @Test
  fun `an unknown tool name gets a reply that lists the real tools`() =
    runTest {
      val reply = AskToolCalls.run(tools, "searchCatalog", JsonObject(emptyMap()))
      assertEquals(
        "There is no tool named \"searchCatalog\". The tools are: playTitle, playEpisode, openTitlePage, titleFacts, episodeFacts, setAppearance.",
        reply,
      )
      assertTrue(actions.calls.isEmpty())
    }

  @Test
  fun `a missing required argument gets a reply instead of an exception`() =
    runTest {
      val reply = AskToolCalls.run(tools, "openTitlePage", buildJsonObject { put("year", 2014) })
      assertEquals("The arguments for openTitlePage were not valid. It needs: title.", reply)
      assertTrue(actions.calls.isEmpty())
    }

  @Test
  fun `arguments convert to the declared types`() =
    runTest {
      val raw =
        buildJsonObject {
          put("show", 42)
          put("season", "2")
          put("episode", 5.0)
          put("episodeName", JsonNull)
          put("unknown", "dropped")
        }
      AskToolCalls.run(tools, "playEpisode", raw)
      assertEquals(listOf("play title=42 year=null season=2 episode=5 episodeTitle=null"), actions.calls)
    }

  @Test
  fun `numbers that are not whole and words for integers are dropped`() {
    val tool = tools.first { it.name == "playTitle" }
    val normalized = AskToolCalls.normalizedArguments(tool, buildJsonObject { put("title", "Up"); put("year", "last year") })
    assertEquals(buildJsonObject { put("title", "Up") }, normalized)
    val fractional = AskToolCalls.normalizedArguments(tool, buildJsonObject { put("year", 2009.5) })
    assertEquals(JsonObject(emptyMap()), fractional)
  }

  @Test
  fun `an anyOf value matches without case and other values are dropped`() =
    runTest {
      AskToolCalls.run(tools, "setAppearance", buildJsonObject { put("mode", "Dark") })
      assertEquals(listOf("appearance dark"), actions.calls)
      val tool = tools.first { it.name == "setAppearance" }
      assertNull(AskToolCalls.normalizedArguments(tool, buildJsonObject { put("mode", "sepia") })["mode"])
    }
}
