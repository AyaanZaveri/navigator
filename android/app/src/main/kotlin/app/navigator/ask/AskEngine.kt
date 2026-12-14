package app.navigator.ask

import app.navigator.core.AskTool
import kotlinx.coroutines.flow.Flow

/**
 * A model that can run Ask Navigator: it reads the instructions, calls the
 * shared tools from `AskNavigatorModel.tools` and writes a short reply. The
 * Swift app has one (Apple's `LanguageModelSession`); Android has Gemini
 * Nano through ML Kit and a downloaded open model through LiteRT-LM.
 */
interface AskEngine {
  val kind: AskEngineKind

  /**
   * Loads the model before the first question, so the first reply does not
   * also pay for the load. Safe to call more than once and from any thread.
   */
  suspend fun prewarm()

  /**
   * A new multi-turn session with these instructions and tools. The caller
   * closes it. Opening must be cheap; any loading happens in [prewarm] or on
   * the first [AskSession.respond].
   */
  fun openSession(instructions: String, tools: List<AskTool>): AskSession
}

/** One conversation's history inside an engine. */
interface AskSession : AutoCloseable {
  /**
   * Answers one person turn. Runs each tool the model calls through
   * `AskTool.call` (on the caller's coroutine context), sends the tool's
   * reply back to the model, and emits the reply text so far, as cumulative
   * snapshots, while it streams. Completes when the reply ends.
   *
   * Throws [AskEngineException] for model failures. Cancelling the
   * collector stops generation; the session stays usable.
   */
  fun respond(prompt: String, options: AskGenerationOptions = AskGenerationOptions()): Flow<String>
}

/** Generation settings, as the Swift app's `GenerationOptions`. */
data class AskGenerationOptions(
  /** The longest reply. Swift uses 300 tokens. */
  val maximumResponseTokens: Int = 300,
  /** Greedy decoding keeps tool choices repeatable; sampling made a question sometimes act instead. */
  val greedy: Boolean = true,
)

/** A model failure the conversation can explain to the person. */
class AskEngineException(
  val reason: Reason,
  message: String? = null,
  cause: Throwable? = null,
) : Exception(message ?: reason.name, cause) {
  enum class Reason {
    /** The history no longer fits the model's context. The conversation starts a new session and retries once. */
    contextOverflow,

    /** The system is busy or the app sent requests too fast. Try again in a moment. */
    busy,

    /** The app used up its long-term quota (AICore's battery quota). */
    quotaExceeded,

    /** The model is missing, still downloading, or failed to load. */
    unavailable,

    /** Too little free storage to load the model (its weight cache does not fit). */
    noSpace,

    /** AICore blocks requests while the app is in the background. */
    backgroundBlocked,

    /** The model refused or a safety filter stopped it. */
    refused,

    /** Anything else. */
    failed,
  }
}
