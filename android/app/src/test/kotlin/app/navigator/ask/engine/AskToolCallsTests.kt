package app.navigator.ask.engine

import app.navigator.core.AskNavigatorModel
import app.navigator.core.AskToolActions
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

  @Test
  fun `litert-lm arguments become json with whole numbers kept whole`() {
    val gsonNumber = com.google.gson.internal.LazilyParsedNumber("2021")
    val json =
      AskToolCalls.jsonArguments(
        mapOf("title" to "Dune", "year" to gsonNumber, "rating" to 8.5, "flags" to listOf(true, null), "nested" to mapOf("a" to 1)),
      )
    assertEquals(JsonPrimitive(2021L), json["year"])
    assertEquals("Dune", json["title"]!!.jsonPrimitive.content)
    assertEquals(JsonPrimitive(8.5), json["rating"])
    assertEquals(listOf(JsonPrimitive(true), JsonNull), json["flags"]!!.jsonArray.toList())
    assertEquals(JsonPrimitive(1L), json["nested"]!!.jsonObject["a"])
  }

  @Test
  fun `parsed arguments become plain values for a rebuilt history`() {
    val plain = AskToolCalls.plainArguments(buildJsonObject { put("title", "Dune"); put("year", 2021); put("live", true) })
    assertEquals(mapOf("title" to "Dune", "year" to 2021L, "live" to true), plain)
  }

  @Test
  fun `the openapi description carries the name, description and schema`() {
    val tool = tools.first { it.name == "setAppearance" }
    val json = Json.parseToJsonElement(AskToolCalls.openApiDescription(tool)).jsonObject
    assertEquals("setAppearance", json["name"]!!.jsonPrimitive.content)
    assertEquals(tool.description, json["description"]!!.jsonPrimitive.content)
    val parameters = json["parameters"]!!.jsonObject
    assertEquals("object", parameters["type"]!!.jsonPrimitive.content)
    assertEquals(listOf("light", "dark", "system"), parameters["properties"]!!.jsonObject["mode"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
    assertEquals(listOf("mode"), parameters["required"]!!.jsonArray.map { it.jsonPrimitive.content })
  }
}
