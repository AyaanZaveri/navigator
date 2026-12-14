package app.navigator.ask.engine

import android.util.Log
import app.navigator.ask.AskEngine
import app.navigator.ask.AskEngineException
import app.navigator.ask.AskEngineKind
import app.navigator.ask.AskGenerationOptions
import app.navigator.ask.AskSession
import app.navigator.core.AskTool
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.BenchmarkInfo
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.tool
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val LOG_TAG = "AskLiteRt"

/**
 * The downloaded open model, run with LiteRT-LM on the CPU (the GPU is
 * opt-in: Mali drivers have corrupted numbers in tool calls, and the
 * emulator has no OpenCL).
 *
 * LiteRT-LM wants one thread to own the engine and its conversations, so
 * one single-thread executor creates, uses, cancels and closes them all;
 * every field below marked "executor" is touched only there. Each
 * session keeps its finished turns, so it can rebuild its native
 * conversation after a cancel, a memory trim or a trimmed history.
 */
class LiteRtAskEngine(
  private val modelFile: File,
  /** The model's spec, for its context size. */
  val spec: AskOpenModelSpec,
  /** Where LiteRT-LM keeps its caches, which speed up the second load. */
  private val cacheDir: File,
  /** Try the GPU first when the device has OpenCL. Off by default. */
  private val preferGpu: Boolean = false,
) : AskEngine, AutoCloseable {
  override val kind: AskEngineKind = AskEngineKind.openModel

  private val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "ask-litertlm").apply { isDaemon = true } }
  internal val dispatcher: ExecutorCoroutineDispatcher = executor.asCoroutineDispatcher()
  internal val scope = CoroutineScope(SupervisorJob() + dispatcher)

  // executor
  private var engine: Engine? = null
  private val sessions = mutableSetOf<LiteRtAskSession>()
  private var closed = false

  /** How long the last load took, for logs and the smoke test. */
  @Volatile var lastLoadMillis: Long = 0
    private set

  override suspend fun prewarm() {
    withContext(dispatcher) { loadedEngine() }
  }

  override fun openSession(instructions: String, tools: List<AskTool>): AskSession =
    LiteRtAskSession(this, instructions, tools).also { session ->
      // prefill the system prompt and tools now, while the person types
      scope.launch { runCatching { session.prepare() } }
    }

  /** The loaded engine, loading it on first use. Executor only. */
  internal fun loadedEngine(): Engine {
    if (closed) throw AskEngineException(AskEngineException.Reason.unavailable, "engine closed")
    engine?.let { return it }
    if (!modelFile.isFile) throw AskEngineException(AskEngineException.Reason.unavailable, "model file missing")
    // litert-lm refuses a cache directory that does not exist yet
    cacheDir.mkdirs()
    // the cpu weight cache holds the packed weights that all of the model's graphs share.
    // never load without it: each graph then packs its own copy, and the 1.2B model grew to
    // 4.5 GB and was killed on a 6 GB emulator. litert-lm aborts in native code when the disk
    // fills while it writes a new cache, so stop first with a storage error.
    if (!weightCacheFits(cacheDir, modelFile, spec.bytes)) {
      throw AskEngineException(AskEngineException.Reason.noSpace, "too little free space for the weight cache")
    }
    val started = System.nanoTime()
    val backends = if (preferGpu && openClPresent()) listOf(Backend.GPU(), Backend.CPU()) else listOf(Backend.CPU())
    var failure: Exception? = null
    for (backend in backends) {
      val candidate =
        Engine(
          EngineConfig(
            modelPath = modelFile.absolutePath,
            backend = backend,
            maxNumTokens = spec.contextTokens,
            cacheDir = cacheDir.absolutePath,
          ),
        )
      try {
        candidate.initialize()
      } catch (error: Exception) {
        // an engine whose initialize threw must not be closed
        failure = error
        Log.w(LOG_TAG, "load on ${backend.name} failed: ${error.message}")
        continue
      }
      lastLoadMillis = (System.nanoTime() - started) / 1_000_000
      Log.i(LOG_TAG, "loaded ${spec.name} on ${backend.name} in $lastLoadMillis ms")
      engine = candidate
      return candidate
    }
    throw AskEngineException(AskEngineException.Reason.unavailable, "model failed to load: ${failure?.message}", failure)
  }

  internal fun register(session: LiteRtAskSession) {
    sessions += session
  }

  internal fun unregister(session: LiteRtAskSession) {
    sessions -= session
  }

  /**
   * Frees the model's memory while no reply is streaming: each session
   * closes its native conversation (it rebuilds from its turns later) and
   * the engine unloads. The next question loads it again.
   */
  fun releaseMemory() {
    scope.launch {
      if (sessions.any { it.isGenerating }) return@launch
      sessions.forEach { it.discardConversation() }
      engine?.let {
        runCatching { it.close() }
        engine = null
        Log.i(LOG_TAG, "released ${spec.name}")
      }
    }
  }

  /** Unloads the model and stops the executor. Sessions fail after this. */
  override fun close() {
    scope.launch {
      if (closed) return@launch
      closed = true
      sessions.toList().forEach { it.closeOnExecutor() }
      sessions.clear()
      engine?.let { runCatching { it.close() } }
      engine = null
    }.invokeOnCompletion {
      scope.cancel()
      executor.shutdown()
    }
  }

  private fun openClPresent(): Boolean =
    listOf("/vendor/lib64/libOpenCL.so", "/system/vendor/lib64/libOpenCL.so", "/system/lib64/libOpenCL.so").any { File(it).exists() }
}

/** One finished exchange: the person's request through the model's answer. */
internal class LiteRtTurn(val messages: List<Message>, val characters: Int)

/**
 * One Ask Navigator conversation on a [LiteRtAskEngine]. LiteRT-LM keeps
 * the history in the native conversation (its KV cache), so a question
 * only prefills its own words; this class keeps a copy of the finished
 * turns to rebuild it.
 */
internal class LiteRtAskSession(
  private val owner: LiteRtAskEngine,
  private val instructions: String,
  private val tools: List<AskTool>,
) : AskSession {
  private val toolNames = tools.map { it.name }.toSet()
  private val respondLock = Mutex()

  // executor
  private var conversation: Conversation? = null
  private var turns: List<LiteRtTurn> = emptyList()
  private var prefaceTokens = 0
  private var closed = false
  internal var isGenerating = false
    private set

  /** Loads the engine and prefills the preface. Executor only. */
  internal fun prepare() {
    if (closed) return
    owner.register(this)
    conversationOrCreate()
  }

  override fun respond(prompt: String, options: AskGenerationOptions): Flow<String> =
    flow {
      respondLock.withLock {
        // busy for the whole turn: a memory trim while a tool runs would drop the call it answers
        withContext(owner.dispatcher) { isGenerating = true }
        var finishedTurn = false
        try {
          val turn = mutableListOf<Message>()
          var message = Message.user(prompt)
          turn += message
          var shown = ""
          var toolRounds = 0
          while (true) {
            val round = round(message, prompt.takeIf { toolRounds == 0 }, options, shown)
            shown = round.shown
            if (round.calls.isEmpty() || toolRounds >= MAX_TOOL_ROUNDS) {
              turn += Message.model(round.text)
              break
            }
            toolRounds++
            val replies =
              round.calls.map { call ->
                // the tools run on the collector's context (the app's main thread)
                Content.ToolResponse(call.name, AskToolCalls.run(tools, call.name, AskToolCalls.jsonArguments(call.arguments)))
              }
            turn += Message.model(Contents.of(listOfNotNull(round.text.takeIf { it.isNotBlank() }?.let { Content.Text(it) })), round.calls)
            message = Message.tool(Contents.of(replies))
            turn += message
          }
          val characters = turn.sumOf { it.toString().length + it.toolCalls.sumOf { call -> call.toString().length } }
          withContext(owner.dispatcher) { turns = turns + LiteRtTurn(turn.toList(), characters) }
          finishedTurn = true
        } finally {
          withContext(NonCancellable + owner.dispatcher) {
            isGenerating = false
            // a turn that ended early (a cancel while a tool ran, an error) left part of itself in the
            // native history; the next question rebuilds it from the finished turns
            if (!finishedTurn) discardConversation()
          }
        }
      }
    }

  private class Round(val text: String, val calls: List<ToolCall>, val shown: String)

  /**
   * Sends one message and streams the reply. [prompt] is set for the
   * person's message, so the budget check can count it.
   */
  private suspend fun FlowCollector<String>.round(message: Message, prompt: String?, options: AskGenerationOptions, shownBefore: String): Round {
    val target = withContext(owner.dispatcher) { ready(prompt, options) }
    val finished = CompletableDeferred<Unit>()
    var text = ""
    var calls = emptyList<ToolCall>()
    var shown = shownBefore
    try {
      stream(target, message, options.maximumResponseTokens, finished).collect { chunk ->
        if (chunk.toolCalls.isNotEmpty()) calls = calls + chunk.toolCalls
        text += chunk.toString()
        val visible = LfmToolCallText.visiblePrefix(text, toolNames)
        if (visible.isNotEmpty() && visible != shown) {
          shown = visible
          emit(visible)
        }
      }
    } catch (cancel: CancellationException) {
      stop(target, finished)
      throw cancel
    } catch (error: Throwable) {
      // the native history holds part of this turn now
      withContext(NonCancellable + owner.dispatcher) { discardConversation() }
      throw liteRtException(error)
    }
    if (calls.isEmpty()) {
      // a call LiteRT-LM did not parse arrives as text
      val parsed = LfmToolCallText.extract(text, toolNames)
      if (parsed.calls.isNotEmpty()) {
        Log.i(LOG_TAG, "read ${parsed.calls.size} tool calls from the reply text")
        return Round(parsed.text, parsed.calls.map { ToolCall(it.name, AskToolCalls.plainArguments(it.arguments)) }, shown)
      }
    }
    val visible = LfmToolCallText.extract(text, toolNames).text
    if (visible.isNotEmpty() && visible != shown) {
      shown = visible
      emit(visible)
    }
    return Round(visible, calls, shown)
  }

  /** Stops a cancelled reply and drops the native conversation, which kept part of it. */
  private suspend fun stop(target: Conversation, finished: CompletableDeferred<Unit>) {
    withContext(NonCancellable + owner.dispatcher) {
      if (!finished.isCompleted && target.isAlive) runCatching { target.cancelProcess() }
    }
    withContext(NonCancellable) { withTimeoutOrNull(CANCEL_WAIT_MILLIS) { finished.await() } }
    withContext(NonCancellable + owner.dispatcher) { discardConversation() }
  }

  /**
   * The conversation to send to, with room for [prompt], tool replies and
   * a full answer. Drops the oldest whole turns when the history is too
   * long, and throws contextOverflow when even an empty history is.
   * Executor only.
   */
  private suspend fun ready(prompt: String?, options: AskGenerationOptions): Conversation {
    if (closed) throw AskEngineException(AskEngineException.Reason.failed, "session closed")
    owner.register(this)
    val current = conversationOrCreate()
    // only the person's message starts a check; tool replies continue the turn
    prompt ?: return current
    val limit = owner.spec.contextTokens
    val reserve = AskContextBudget.estimateTokens(prompt) + options.maximumResponseTokens + TOOL_RESERVE_TOKENS
    val used = current.getTokenCount()
    if (used + reserve <= limit) return current
    // the measured tokens per character of the history so far
    val historyCharacters = turns.sumOf { it.characters }
    val perCharacter = if (historyCharacters > 0) (used - prefaceTokens).coerceAtLeast(0).toDouble() / historyCharacters else 0.0
    val kept =
      AskContextBudget.keepNewest(turns) { candidate ->
        prefaceTokens + candidate.sumOf { it.characters } * perCharacter + reserve <= limit
      } ?: throw AskEngineException(AskEngineException.Reason.contextOverflow)
    Log.i(LOG_TAG, "dropping ${turns.size - kept.size} old turns: $used tokens used of $limit")
    turns = kept
    discardConversation()
    val rebuilt = conversationOrCreate()
    if (rebuilt.getTokenCount() + reserve > limit) throw AskEngineException(AskEngineException.Reason.contextOverflow)
    return rebuilt
  }

  /** The native conversation, created from the finished turns when there is none. Executor only. */
  private fun conversationOrCreate(): Conversation {
    conversation?.let { return it }
    val engine = owner.loadedEngine()
    val created =
      try {
        engine.createConversation(
          ConversationConfig(
            systemInstruction = Contents.of(instructions),
            initialMessages = turns.flatMap { it.messages },
            tools = tools.map { tool(OpenApiDescription(it)) },
            // greedy, as Swift: sampling made a question sometimes act instead.
            // the files store temperature 0.1, so the sampler is always set here.
            samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
            automaticToolCalling = false,
            // prefill the 1,100-token preface now, so each question prefills only its own words
            prefillPrefaceOnInit = true,
          ),
        )
      } catch (error: Exception) {
        throw liteRtException(error)
      }
    if (turns.isEmpty()) prefaceTokens = runCatching { created.getTokenCount() }.getOrDefault(0)
    conversation = created
    return created
  }

  /** Closes the native conversation once; the next use rebuilds it. Executor only. */
  internal fun discardConversation() {
    val current = conversation ?: return
    conversation = null
    if (current.isAlive) runCatching { current.close() }
  }

  /** The last reply's timing, when the engine was created with benchmarks on. For the smoke test. */
  @OptIn(ExperimentalApi::class)
  internal suspend fun benchmarkInfo(): BenchmarkInfo? = withContext(owner.dispatcher) { conversation?.let { runCatching { it.getBenchmarkInfo() }.getOrNull() } }

  /** Tokens in the native conversation now. For the smoke test. */
  internal suspend fun tokenCount(): Int? = withContext(owner.dispatcher) { conversation?.let { runCatching { it.getTokenCount() }.getOrNull() } }

  override fun close() {
    owner.scope.launch { closeOnExecutor() }
  }

  /** Executor only. */
  internal fun closeOnExecutor() {
    if (closed) return
    closed = true
    conversation?.let { if (isGenerating && it.isAlive) runCatching { it.cancelProcess() } }
    discardConversation()
    owner.unregister(this)
  }

  /** LiteRT-LM's streaming callback as a flow; [finished] completes when the native side stops. */
  private fun stream(target: Conversation, message: Message, maxTokens: Int, finished: CompletableDeferred<Unit>): Flow<Message> =
    callbackFlow {
      target.sendMessageAsync(
        message,
        object : MessageCallback {
          override fun onMessage(message: Message) {
            trySend(message)
          }

          override fun onDone() {
            finished.complete(Unit)
            close()
          }

          override fun onError(throwable: Throwable) {
            finished.complete(Unit)
            close(throwable)
          }
        },
        maxOutputToken = maxTokens,
      )
      awaitClose {}
    }
      // the native call starts on the executor; chunks arrive on LiteRT-LM's thread.
      // an unlimited buffer so a slow collector never drops a chunk.
      .buffer(Channel.UNLIMITED)
      .flowOn(owner.dispatcher)

  /** Our tool's description for LiteRT-LM. It never runs it: automatic tool calling is off. */
  private class OpenApiDescription(private val askTool: AskTool) : OpenApiTool {
    private val description = AskToolCalls.openApiDescription(askTool)

    override fun getToolDescriptionJsonString(): String = description

    override fun execute(paramsJsonString: String): String = buildJsonObject { put("error", "not available") }.toString()
  }

  companion object {
    /** Tool rounds per request; Ask Navigator needs one, and a looping model stops here. */
    const val MAX_TOOL_ROUNDS = 4

    /** Room for a tool call and its reply (a fact sheet is about 300 tokens). */
    const val TOOL_RESERVE_TOKENS = 512
    private const val CANCEL_WAIT_MILLIS = 5_000L
  }
}

/**
 * True when [cacheDir] holds a weight cache for [modelFile], or has room
 * for a new one. A cache is 0.9 times the model file or less (measured:
 * 1.18 GB for the 1.25 GB LFM2.5 1.2B file), so the model size is a safe
 * bound.
 */
internal fun weightCacheFits(cacheDir: File, modelFile: File, modelBytes: Long, freeBytes: Long = cacheDir.usableSpace): Boolean {
  // litert-lm names the file <model file name>_<hash>_<size>.xnnpack_cache
  val cached = cacheDir.listFiles()?.any { it.name.startsWith(modelFile.name) && it.name.endsWith(".xnnpack_cache") && it.length() > 0 } == true
  return cached || freeBytes > modelBytes
}

/** Maps a LiteRT-LM failure to the reason the conversation explains. */
internal fun liteRtException(error: Throwable): AskEngineException {
  if (error is AskEngineException) return error
  val message = error.message.orEmpty()
  val overflow =
    listOf("kv-cache size", "too long", "maximum number of tokens").any { message.contains(it, ignoreCase = true) }
  val reason = if (overflow) AskEngineException.Reason.contextOverflow else AskEngineException.Reason.failed
  return AskEngineException(reason, message.ifEmpty { error.javaClass.simpleName }, error)
}
