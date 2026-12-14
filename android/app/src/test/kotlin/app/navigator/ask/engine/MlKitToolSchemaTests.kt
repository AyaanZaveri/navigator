package app.navigator.ask.engine

import app.navigator.ask.AskEngineException
import app.navigator.core.AskNavigatorModel
import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.schema.tools.FunctionType
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

class MlKitToolSchemaTests {
  private val tools = AskNavigatorModel.tools(RecordingActions())

  @Test
  fun `each tool becomes an object declaration with its properties and required names`() {
    val declarations = tools.map { MlKitToolSchema.declaration(it) }
    assertEquals(listOf("playTitle", "playEpisode", "openTitlePage", "titleFacts", "episodeFacts", "setAppearance"), declarations.map { it.name })

    val open = declarations.first { it.name == "openTitlePage" }
    assertEquals(tools.first { it.name == "openTitlePage" }.description, open.description)
    val parameters = open.parameters!!
    assertEquals(FunctionType.OBJECT, parameters.type)
    assertEquals(listOf("title", "year"), parameters.properties!!.keys.toList())
    assertEquals(listOf("title"), parameters.required)
    assertEquals(FunctionType.STRING, parameters.properties!!.getValue("title").type)
    assertEquals(FunctionType.INTEGER, parameters.properties!!.getValue("year").type)
    assertEquals("The release year, only if the person gave one", parameters.properties!!.getValue("year").description)
  }

  @Test
  fun `optional arguments are not required`() {
    val episode = MlKitToolSchema.declaration(tools.first { it.name == "playEpisode" })
    assertEquals(listOf("show", "season", "episode", "episodeName"), episode.parameters!!.properties!!.keys.toList())
    assertEquals(emptyList(), episode.parameters!!.required)
  }

  @Test
  fun `the appearance mode lists its values as an enum and in words`() {
    val mode = MlKitToolSchema.declaration(tools.first { it.name == "setAppearance" }).parameters!!.properties!!.getValue("mode")
    assertEquals(listOf("light", "dark", "system"), mode.enum)
    assertEquals("One of: light, dark, system.", mode.description)
  }

  @Test
  fun `function argument values become json`() {
    val json =
      MlKitToolSchema.arguments(
        mapOf(
          "title" to FunctionArgValue.StringValue("Interstellar"),
          "year" to FunctionArgValue.IntValue(2014),
          "big" to FunctionArgValue.LongValue(5_000_000_000L),
          "score" to FunctionArgValue.DoubleValue(8.6),
          "live" to FunctionArgValue.BoolValue(false),
          "list" to FunctionArgValue.ListValue(listOf(FunctionArgValue.IntValue(1))),
          "map" to FunctionArgValue.MapValue(mapOf("a" to FunctionArgValue.StringValue("b"))),
        ),
      )
    val expected =
      buildJsonObject {
        put("title", "Interstellar")
        put("year", 2014)
        put("big", 5_000_000_000L)
        put("score", 8.6)
        put("live", false)
        put("list", JsonArray(listOf(JsonPrimitive(1))))
        put("map", buildJsonObject { put("a", "b") })
      }
    assertEquals(expected, json)
  }

  @Test
  fun `ml kit error codes map to the reasons the conversation explains`() {
    fun reason(code: Int): AskEngineException.Reason = assertIs<AskEngineException>(mlKitException(GenAiException("x", null, code))).reason

    assertEquals(AskEngineException.Reason.busy, reason(GenAiException.ErrorCode.BUSY))
    assertEquals(AskEngineException.Reason.quotaExceeded, reason(GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED))
    assertEquals(AskEngineException.Reason.backgroundBlocked, reason(GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED))
    assertEquals(AskEngineException.Reason.contextOverflow, reason(GenAiException.ErrorCode.REQUEST_TOO_LARGE))
    assertEquals(AskEngineException.Reason.refused, reason(GenAiException.ErrorCode.RESPONSE_GENERATION_ERROR))
    assertEquals(AskEngineException.Reason.refused, reason(GenAiException.ErrorCode.REQUEST_PROCESSING_ERROR))
    assertEquals(AskEngineException.Reason.unavailable, reason(GenAiException.ErrorCode.NOT_AVAILABLE))
    assertEquals(AskEngineException.Reason.unavailable, reason(GenAiException.ErrorCode.AICORE_INCOMPATIBLE))
    assertEquals(AskEngineException.Reason.failed, reason(GenAiException.ErrorCode.UNKNOWN))
    assertIs<CancellationException>(mlKitException(GenAiException("stop", null, GenAiException.ErrorCode.CANCELLED)))
  }

  @Test
  fun `litert-lm overflow messages map to context overflow`() {
    assertEquals(AskEngineException.Reason.contextOverflow, liteRtException(RuntimeException("Status Code: 13. Message: Maximum kv-cache size reached.")).reason)
    assertEquals(
      AskEngineException.Reason.contextOverflow,
      liteRtException(RuntimeException("Input token ids are too long. Exceeding the maximum number of tokens allowed: 4100 >= 4096")).reason,
    )
    assertEquals(AskEngineException.Reason.failed, liteRtException(RuntimeException("Status Code: 13. Message: boom")).reason)
    val own = AskEngineException(AskEngineException.Reason.unavailable)
    assertEquals(own, liteRtException(own))
    assertNull(liteRtException(IllegalStateException()).cause?.message)
  }
}
