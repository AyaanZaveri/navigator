@file:OptIn(ExperimentalGenAiApi::class)

package app.navigator.ask.engine

import android.util.Log
import app.navigator.ask.AskEngine
import app.navigator.ask.AskEngineException
import app.navigator.ask.AskEngineKind
import app.navigator.ask.AskGenerationOptions
import app.navigator.ask.AskSession
import app.navigator.core.AskTool
import app.navigator.core.AskToolArgument
import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.common.FunctionCall
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Content
import com.google.mlkit.genai.prompt.Feature
import com.google.mlkit.genai.prompt.FunctionCallPart
import com.google.mlkit.genai.prompt.FunctionResponsePart
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.ModelPreference
import com.google.mlkit.genai.prompt.ModelReleaseStage
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.content
import com.google.mlkit.genai.prompt.generationConfig
import com.google.mlkit.genai.prompt.modelConfig
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val LOG_TAG = "AskMlKit"

/**
 * Gemini Nano through ML Kit's Prompt API and the AICore system service:
 * the Android match for Apple's `SystemLanguageModel`. The system ships
 * the model, so the app downloads nothing.
 *
 * Tools go to the model as run-time function declarations, and this
 * class runs the tool loop itself (ML Kit's direct function calling
 * returns the calls and leaves the loop to the app).
 */
class MlKitAskEngine internal constructor(
  private val model: GenerativeModel,
  /** The Nano build AICore reports, for logs; versions answer differently. */
  val baseModelName: String?,
) : AskEngine, AutoCloseable {
  override val kind: AskEngineKind = AskEngineKind.geminiNano

  override suspend fun prewarm() {
    mlKitCall { model.warmup() }
  }

  override fun openSession(instructions: String, tools: List<AskTool>): AskSession = MlKitAskSession(model, instructions, tools)

  override fun close() {
    model.close()
  }

  /** What AICore offers this app now. */
  sealed interface Status {
    /** Gemini Nano is on the device and calls functions. */
    data class Usable(val engine: MlKitAskEngine) : Status

    /**
     * Gemini Nano is downloading or can download. Collect `model.download()`
     * to follow it, then close [model] and check again.
     */
    data class Preparing(val model: GenerativeModel) : Status

    /** No Gemini Nano, or one without function calling. */
    data object NotUsable : Status
  }

  companion object {
    private const val CHECK_TIMEOUT_MILLIS = 10_000L

    /**
     * Checks AICore. The stable model comes first; a preview model counts
     * only when it is already on the device and calls functions, which
     * happens when the person joined the AICore Developer Preview, so the
     * app never starts a preview download. Closes every client it does
     * not return.
     */
    suspend fun check(): Status {
      val stable = client(ModelReleaseStage.STABLE, preference = null)
      val stableStatus = status(stable, allowPreparing = true)
      if (stableStatus is Status.Usable) return stableStatus
      val preview = client(ModelReleaseStage.PREVIEW, ModelPreference.FAST)
      val previewStatus = status(preview, allowPreparing = false)
      if (previewStatus is Status.Usable) {
        stable?.let { runCatching { it.close() } }
        return previewStatus
      }
      preview?.let { runCatching { it.close() } }
      if (stableStatus is Status.NotUsable) stable?.let { runCatching { it.close() } }
      return stableStatus
    }

    private fun client(releaseStage: Int, preference: Int?): GenerativeModel? =
      try {
        Generation.getClient(
          generationConfig {
            modelConfig =
              modelConfig {
                this.releaseStage = releaseStage
                preference?.let { this.preference = it }
              }
          },
        )
      } catch (error: Exception) {
        // no AICore (an emulator, an old phone): nothing to offer
        Log.i(LOG_TAG, "no ML Kit client: ${error.javaClass.simpleName}: ${error.message}")
        null
      }

    private suspend fun status(model: GenerativeModel?, allowPreparing: Boolean): Status {
      model ?: return Status.NotUsable
      return try {
        withTimeoutOrNull(CHECK_TIMEOUT_MILLIS) {
          when (model.checkStatus()) {
            FeatureStatus.AVAILABLE -> {
              val features = model.getAvailableFeatures()
              val name = runCatching { model.getBaseModelName() }.getOrNull()
              Log.i(LOG_TAG, "gemini nano $name available, features $features")
              if (Feature.FUNCTION_CALLING in features) Status.Usable(MlKitAskEngine(model, name)) else Status.NotUsable
            }
            FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> if (allowPreparing) Status.Preparing(model) else Status.NotUsable
            else -> Status.NotUsable
          }
        } ?: Status.NotUsable
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Exception) {
        Log.i(LOG_TAG, "gemini nano not usable: ${error.javaClass.simpleName}: ${error.message}")
        Status.NotUsable
      }
    }
  }
}

/** One conversation with Gemini Nano. ML Kit keeps no history, so this class holds it. */
internal class MlKitAskSession(
  private val model: GenerativeModel,
  instructions: String,
  private val tools: List<AskTool>,
) : AskSession {
  private val system = SystemInstruction(instructions)
  private val declarations = tools.map { MlKitToolSchema.declaration(it) }

  /** Finished turns, oldest first. Each starts with the person's request. */
  private var turns: List<List<Content>> = emptyList()
  private val lock = Mutex()
  private var tokenLimit: Int? = null

  @Volatile private var closed = false

  override fun respond(prompt: String, options: AskGenerationOptions): Flow<String> =
    flow {
      lock.withLock {
        if (closed) throw AskEngineException(AskEngineException.Reason.failed, "session closed")
        val turn = mutableListOf(content(Content.Role.USER) { addPart(TextPart(prompt)) })
        var shown = ""
        var toolRounds = 0
        while (true) {
          val history = fit(turn, options)
          val round = generate(request(history, options), shown)
          shown = round.shown
          if (round.calls.isEmpty() || toolRounds >= MAX_TOOL_ROUNDS) {
            if (round.text.isNotBlank()) turn += content(Content.Role.MODEL) { addPart(TextPart(round.text)) }
            break
          }
          toolRounds++
          val replies =
            round.calls.map { call ->
              val reply = AskToolCalls.run(tools, call.name, MlKitToolSchema.arguments(call.arguments))
              FunctionResponsePart(id = call.id, name = call.name, response = mapOf("result" to reply))
            }
          turn +=
            content(Content.Role.MODEL) {
              if (round.text.isNotBlank()) addPart(TextPart(round.text))
              round.calls.forEach { addPart(FunctionCallPart(it)) }
            }
          turn += content(Content.Role.USER) { replies.forEach { addPart(it) } }
        }
        // a cancelled turn never gets here, so the history holds only whole turns
        turns = turns + listOf(turn.toList())
      }
    }

  private class Round(val text: String, val calls: List<FunctionCall>, val shown: String)

  /** Streams one model reply, emitting the text so far. Retries a busy service a few times. */
  private suspend fun FlowCollector<String>.generate(request: GenerateContentRequest, shownBefore: String): Round {
    var attempt = 0
    while (true) {
      var text = ""
      var calls: List<FunctionCall> = emptyList()
      var shown = shownBefore
      var received = false
      try {
        model.generateContentStream(request).collect { chunk ->
          val candidate = chunk.candidates.firstOrNull() ?: return@collect
          received = true
          text += candidate.text.orEmpty()
          // tool calls arrive whole, in the last chunk
          if (candidate.functionCalls.isNotEmpty()) calls = candidate.functionCalls
          val visible = text.trim()
          if (visible.isNotEmpty() && visible != shown) {
            shown = visible
            emit(visible)
          }
        }
        return Round(text.trim(), calls, shown)
      } catch (error: GenAiException) {
        val busy = error.errorCode == GenAiException.ErrorCode.BUSY
        if (busy && !received && attempt < BUSY_RETRIES) {
          attempt++
          delay(retryDelayMillis(error, attempt))
          continue
        }
        throw mlKitException(error)
      }
    }
  }

  /**
   * The history to send: the finished turns that still fit with [turn]
   * and a full reply, dropping the oldest whole turns first.
   */
  private suspend fun fit(turn: List<Content>, options: AskGenerationOptions): List<Content> {
    val limit = tokenLimit ?: mlKitCall { model.getTokenLimit() }.also { tokenLimit = it }
    val kept =
      AskContextBudget.keepNewest(turns) { candidate ->
        val count =
          try {
            mlKitCall { model.countTokens(request(candidate.flatten() + turn, options)).totalTokens }
          } catch (error: AskEngineException) {
            // a count failure is not an overflow; send and let the model answer or refuse
            if (error.reason == AskEngineException.Reason.contextOverflow) throw error
            return@keepNewest true
          }
        count + options.maximumResponseTokens <= limit
      } ?: throw AskEngineException(AskEngineException.Reason.contextOverflow)
    if (kept.size != turns.size) {
      Log.i(LOG_TAG, "dropped ${turns.size - kept.size} old turns to fit $limit tokens")
      turns = kept
    }
    return kept.flatten() + turn
  }

  private fun request(history: List<Content>, options: AskGenerationOptions): GenerateContentRequest =
    GenerateContentRequest.Builder(history)
      .apply {
        systemInstruction = system
        setTools(declarations)
        maxOutputTokens = options.maximumResponseTokens
        if (options.greedy) {
          temperature = 0f
          topK = 1
        }
      }.build()

  override fun close() {
    // the model client belongs to the engine; a session only holds history
    closed = true
  }

  companion object {
    /** Tool rounds per request; Ask Navigator needs one, and a looping model stops here. */
    const val MAX_TOOL_ROUNDS = 4
    private const val BUSY_RETRIES = 3

    private fun retryDelayMillis(error: GenAiException, attempt: Int): Long =
      (error.retryDelay?.toMillis() ?: (500L * attempt)).coerceIn(200L, 5_000L)
  }
}

/** Runs an ML Kit call and maps its failures to [AskEngineException]. */
private suspend fun <T> mlKitCall(block: suspend () -> T): T =
  try {
    block()
  } catch (cancel: CancellationException) {
    throw cancel
  } catch (error: GenAiException) {
    throw mlKitException(error)
  }

/** The failure the conversation explains for an ML Kit error code. */
internal fun mlKitException(error: GenAiException): Exception {
  val reason =
    when (error.errorCode) {
      // the caller stopped the request: let the coroutine machinery see a cancellation
      GenAiException.ErrorCode.CANCELLED -> return CancellationException(error.message).apply { initCause(error) }
      GenAiException.ErrorCode.BUSY -> AskEngineException.Reason.busy
      GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> AskEngineException.Reason.quotaExceeded
      GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> AskEngineException.Reason.backgroundBlocked
      GenAiException.ErrorCode.REQUEST_TOO_LARGE -> AskEngineException.Reason.contextOverflow
      // the request or the reply did not pass a policy check
      GenAiException.ErrorCode.REQUEST_PROCESSING_ERROR,
      GenAiException.ErrorCode.RESPONSE_PROCESSING_ERROR,
      GenAiException.ErrorCode.RESPONSE_GENERATION_ERROR,
      -> AskEngineException.Reason.refused
      GenAiException.ErrorCode.NOT_AVAILABLE,
      GenAiException.ErrorCode.NOT_SUPPORTED,
      GenAiException.ErrorCode.FEATURE_NOT_FOUND,
      GenAiException.ErrorCode.AICORE_INCOMPATIBLE,
      GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE,
      GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE,
      -> AskEngineException.Reason.unavailable
      else -> AskEngineException.Reason.failed
    }
  return AskEngineException(reason, "ML Kit error ${error.errorCode}: ${error.message}", error)
}

/** Converts the shared tools and the model's arguments to and from ML Kit's types. */
internal object MlKitToolSchema {
  fun declaration(tool: AskTool): FunctionDeclaration =
    FunctionDeclaration(
      name = tool.name,
      description = tool.description,
      parameters =
        FunctionSchema(
          type = FunctionType.OBJECT,
          properties = tool.arguments.associate { it.name to schema(it) },
          required = tool.arguments.filter { it.required }.map { it.name },
        ),
    )

  fun schema(argument: AskToolArgument): FunctionSchema {
    // the schema has enum values, but Nano does not constrain decoding: say the values in words too
    val values = argument.anyOf?.let { "One of: ${it.joinToString(", ")}." }
    val description = listOfNotNull(argument.description, values).joinToString(" ").ifEmpty { null }
    return FunctionSchema(
      type =
        when (argument.type) {
          AskToolArgument.Type.string -> FunctionType.STRING
          AskToolArgument.Type.integer -> FunctionType.INTEGER
        },
      description = description,
      enum = argument.anyOf,
    )
  }

  fun arguments(arguments: Map<String, FunctionArgValue>): JsonObject = JsonObject(arguments.mapValues { (_, v) -> json(v) })

  fun json(value: FunctionArgValue): JsonElement =
    when (value) {
      is FunctionArgValue.StringValue -> JsonPrimitive(value.value)
      is FunctionArgValue.IntValue -> JsonPrimitive(value.value)
      is FunctionArgValue.LongValue -> JsonPrimitive(value.value)
      is FunctionArgValue.DoubleValue -> JsonPrimitive(value.value)
      is FunctionArgValue.BoolValue -> JsonPrimitive(value.value)
      is FunctionArgValue.ListValue -> JsonArray(value.values.map { json(it) })
      is FunctionArgValue.MapValue -> JsonObject(value.map.mapValues { (_, v) -> json(v) })
      else -> JsonNull
    }
}
