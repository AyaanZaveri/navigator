package app.navigator.ask.eval.host

import app.navigator.ask.engine.AskToolCalls
import app.navigator.ask.engine.LfmToolCallText
import app.navigator.ask.eval.EvalCase
import app.navigator.ask.eval.EvalMock
import app.navigator.ask.eval.EvalOutcome
import app.navigator.ask.eval.evalCases
import app.navigator.ask.eval.evalCatalog
import app.navigator.ask.eval.evalLabel
import app.navigator.ask.eval.evalScore
import app.navigator.core.AskNavigatorModel
import app.navigator.core.AskTool
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.tool
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Runs the 49 Ask Navigator cases against an open model on the Mac, with
 * LiteRT-LM's desktop build and the same instructions, tools, greedy
 * sampler, 300-token replies and tool loop as `LiteRtAskEngine`. It exists
 * for models the emulator cannot run (Gemma 4 E2B stops there with an
 * illegal instruction). It measures answers, not phone speed.
 */
class HostAskEvalTest {
  @Test
  fun openModel() {
    val path = System.getProperty("askModelPath")
    assumeTrue(path != null, "pass -PaskModelPath=/path/to/model.litertlm to run the eval")
    val model = File(checkNotNull(path))
    val contextTokens = System.getProperty("askContext")?.toInt() ?: 4096
    val filter = System.getProperty("askEvalFilter")?.lowercase()
    val cache = File(System.getProperty("java.io.tmpdir"), "askeval-litertlm").apply { mkdirs() }

    val loadStart = System.nanoTime()
    val engine = Engine(EngineConfig(modelPath = model.absolutePath, backend = Backend.CPU(), maxNumTokens = contextTokens, cacheDir = cache.absolutePath))
    engine.initialize()
    engine.use {
      println("model: ${model.name}, context $contextTokens, loaded in ${(System.nanoTime() - loadStart) / 1_000_000} ms")
      val outcomes = evalCases.filter { filter == null || it.name.lowercase().contains(filter) }.map { run(engine, it) }
      val passed = outcomes.count { it.pass }
      println("== ${model.name}: $passed/${outcomes.size} passed, ${outcomes.count { it.wrongAction }} wrong actions")
      for (group in listOf("Tuned", "Held-out")) {
        val inGroup = outcomes.filter { it.group == group }
        println("   $group: ${inGroup.count { it.pass }}/${inGroup.size}")
      }
      val seconds = outcomes.map { it.seconds }.sorted()
      if (seconds.isNotEmpty()) println("   median ${"%.1f".format(seconds[seconds.size / 2])} s on the mac cpu")
      write(model, outcomes)
    }
  }

  private fun run(engine: Engine, case: EvalCase): EvalOutcome {
    val onScreen = case.onScreen?.let { name -> evalCatalog.first { it.name == name } }
    val mock = EvalMock(onScreen)
    val tools = AskNavigatorModel.tools(mock)
    val toolNames = tools.map { it.name }.toSet()
    var reply = ""
    var error: String? = null
    val start = System.nanoTime()
    val conversation =
      engine.createConversation(
        ConversationConfig(
          systemInstruction = Contents.of(AskNavigatorModel.instructions(onScreen = evalLabel(onScreen))),
          tools = tools.map { tool(Description(it)) },
          samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
          automaticToolCalling = false,
        ),
      )
    try {
      conversation.use {
        var message = Message.user(case.prompt)
        var rounds = 0
        while (true) {
          val answer = conversation.sendMessage(message, maxOutputToken = MAX_REPLY_TOKENS)
          var text = answer.toString()
          var calls: List<ToolCall> = answer.toolCalls
          if (calls.isEmpty()) {
            // as the app does: a call LiteRT-LM did not parse arrives as text
            val parsed = LfmToolCallText.extract(text, toolNames)
            calls = parsed.calls.map { ToolCall(it.name, AskToolCalls.plainArguments(it.arguments)) }
            text = parsed.text
          }
          if (calls.isEmpty() || rounds >= MAX_TOOL_ROUNDS) {
            reply = text
            break
          }
          rounds++
          val replies = runBlocking {
            calls.map { call -> Content.ToolResponse(call.name, AskToolCalls.run(tools, call.name, AskToolCalls.jsonArguments(call.arguments))) }
          }
          message = Message.tool(Contents.of(replies))
        }
      }
    } catch (failure: Exception) {
      error = failure.message ?: failure.javaClass.simpleName
    }
    val seconds = (System.nanoTime() - start) / 1e9
    val (pass, wrong) = evalScore(case, mock.actions, reply, error)
    println(
      buildString {
        append(if (pass) "PASS" else "FAIL")
        if (wrong) append(" WRONG")
        append(" %-34s %5.1fs  ".format(case.name, seconds))
        append(mock.actions.joinToString(", ") { it.label })
      },
    )
    if (!pass) {
      println("    calls: ${mock.log.joinToString(" -> ")}")
      println("    reply: ${reply.replace("\n", " ").take(200)}${error?.let { "  error: ${it.take(160)}" }.orEmpty()}")
    }
    return EvalOutcome(
      group = case.group,
      name = case.name,
      pass = pass,
      wrongAction = wrong,
      seconds = seconds,
      firstTextSeconds = null,
      toolCalls = mock.log.size,
      actions = mock.actions.map { it.label },
      calls = mock.log.toList(),
      reply = reply,
      error = error,
    )
  }

  private fun write(model: File, outcomes: List<EvalOutcome>) {
    val json = buildJsonObject {
      put("engine", model.name)
      put("passed", outcomes.count { it.pass })
      put("total", outcomes.size)
      put(
        "outcomes",
        buildJsonArray {
          for (o in outcomes) {
            add(
              buildJsonObject {
                put("group", o.group)
                put("name", o.name)
                put("pass", o.pass)
                put("wrongAction", o.wrongAction)
                put("seconds", o.seconds)
                put("actions", buildJsonArray { o.actions.forEach { add(JsonPrimitive(it)) } })
                put("calls", buildJsonArray { o.calls.forEach { add(JsonPrimitive(it)) } })
                put("reply", o.reply)
                o.error?.let { put("error", it) }
              },
            )
          }
        },
      )
    }
    val file = File("build/ask-eval/results-${model.nameWithoutExtension}.json").absoluteFile
    file.parentFile.mkdirs()
    file.writeText(json.toString())
    println("wrote $file")
  }

  /** Our tool's description for LiteRT-LM, as the app sends it. It never runs: automatic calling is off. */
  private class Description(tool: AskTool) : OpenApiTool {
    private val description = AskToolCalls.openApiDescription(tool)

    override fun getToolDescriptionJsonString(): String = description

    override fun execute(paramsJsonString: String): String = """{"error":"not available"}"""
  }

  private companion object {
    // the app's values: LiteRtAskEngine.MAX_TOOL_ROUNDS and AskGenerationOptions.maximumResponseTokens
    const val MAX_TOOL_ROUNDS = 4
    const val MAX_REPLY_TOKENS = 300
  }
}
