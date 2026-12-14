package app.navigator.ask

import android.content.res.Resources
import app.navigator.R
import app.navigator.core.AskNavigatorModel
import app.navigator.core.AskToolActions
import app.navigator.core.CatalogEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the conversation needs from the app side of the tools.
 * [AskNavigatorActions] is the real one; tests use a fake.
 */
interface AskConversationActions : AskToolActions {
  /** The title on screen when Ask Navigator opened. */
  val context: AskContext

  /** Shows a status line, such as "Finding “Dune”", while a tool works. */
  var onActivity: (String?) -> Unit

  /** Shows a title as soon as a tool picks it. */
  var onPicked: (CatalogEntry) -> Unit

  /** Closes the overlay and goes to the destination. */
  var onDestination: (AskDestination) -> Unit

  /** The titles the tools picked since the last call, which it clears. */
  fun takePicked(): List<CatalogEntry>

  /** Opens a title's page, as a result row's tap does. */
  fun open(entry: CatalogEntry)
}

/**
 * One Ask Navigator conversation with an on-device model, ported from
 * `AskNavigatorConversation.swift`. The overlay owns it, so each opening
 * starts fresh with the screen it opened over:
 *
 *     val scope = rememberCoroutineScope()
 *     val conversation = remember { AskNavigatorConversation(engine, actions, scope, resources) }
 *     DisposableEffect(conversation) { onDispose { conversation.close() } }
 *
 * [scope] should run on the main thread: the tools navigate and update UI
 * state from it.
 */
class AskNavigatorConversation(
  private val engine: AskEngine,
  val actions: AskConversationActions,
  private val scope: CoroutineScope,
  /** Reads a string resource; a seam so JVM tests run without Android resources. */
  private val text: (Int) -> String,
) : AutoCloseable {
  constructor(
    engine: AskEngine,
    actions: AskConversationActions,
    scope: CoroutineScope,
    resources: Resources,
  ) : this(engine, actions, scope, resources::getString)

  private val _messages = MutableStateFlow<List<AskMessage>>(emptyList())

  /** The transcript, oldest first. */
  val messages: StateFlow<List<AskMessage>> = _messages.asStateFlow()

  private val _isResponding = MutableStateFlow(false)
  val isResponding: StateFlow<Boolean> = _isResponding.asStateFlow()

  private val _activity = MutableStateFlow<String?>(null)

  /** What a tool is doing right now, such as "Finding “Dune”". */
  val activity: StateFlow<String?> = _activity.asStateFlow()

  private val _failures = MutableStateFlow(0)

  /** Counts replies that ended in an error, so the panel can play a failure haptic for each. */
  val failures: StateFlow<Int> = _failures.asStateFlow()

  private val _destination = MutableStateFlow<AskDestination?>(null)

  /**
   * Set once a request plays or opens something. The overlay closes and
   * the presenter goes there.
   */
  val destination: StateFlow<AskDestination?> = _destination.asStateFlow()

  /**
   * True when [destination] came from a tool while a reply was being
   * written, and false when the person tapped a result row. Only the tool
   * path plays the success haptic, as on iOS.
   */
  var destinationFromReply: Boolean = false
    private set

  private var session: AskSession = makeSession()
  private var task: Job? = null

  /** The reply being written, which picked titles attach to. */
  private var replyID: String? = null

  init {
    actions.onActivity = { _activity.value = it }
    actions.onPicked = { entry ->
      replyID?.let { id ->
        update(id) { reply -> if (reply.results.any { it.id == entry.id }) reply else reply.copy(results = reply.results + entry) }
      }
    }
    actions.onDestination = { destination ->
      if (_destination.value == null) {
        destinationFromReply = _isResponding.value
        _destination.value = destination
        // the overlay is closing; the model's closing sentence would go unseen
        task?.cancel()
      }
    }
  }

  /**
   * Loads the model before the first question, so the first reply is not
   * also paying for the load.
   */
  fun prewarm() {
    scope.launch {
      try {
        engine.prewarm()
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Exception) {
        // the first question reports a load failure itself
      }
    }
  }

  fun send(text: String) {
    val prompt = text.trim()
    if (prompt.isEmpty() || _isResponding.value) return
    _messages.update { it + AskMessage(role = AskMessage.Role.person, text = prompt) }
    respond(prompt, retryOnOverflow = true)
  }

  fun stop() {
    task?.cancel()
  }

  /** Opens a result row's title page, as its tap on the web does. */
  fun open(entry: CatalogEntry) {
    actions.open(entry)
  }

  override fun close() {
    task?.cancel()
    session.close()
  }

  // MARK: responding

  private fun respond(prompt: String, retryOnOverflow: Boolean) {
    _isResponding.value = true
    task = scope.launch {
      try {
        stream(prompt, retryOnOverflow)
      } finally {
        finish()
      }
    }
  }

  private suspend fun stream(prompt: String, retryOnOverflow: Boolean) {
    val reply = AskMessage(role = AskMessage.Role.navigator, text = "")
    _messages.update { it + reply }
    replyID = reply.id
    try {
      // a cancelled reply may have left titles behind
      actions.takePicked()
      session.respond(prompt).collect { snapshot -> update(reply.id) { it.copy(text = snapshot) } }
      // the titles attached as the tools picked them
      actions.takePicked()
    } catch (cancel: CancellationException) {
      removeIfEmpty(reply.id)
      throw cancel
    } catch (error: AskEngineException) {
      if (error.reason == AskEngineException.Reason.contextOverflow && retryOnOverflow) {
        // the on-device models hold a few thousand tokens; start over with
        // the same screen rather than fail the question
        _messages.update { messages -> messages.filterNot { it.id == reply.id } }
        session.close()
        session = makeSession()
        replyID = null
        stream(prompt, retryOnOverflow = false)
        return
      }
      update(reply.id) { it.copy(text = message(error.reason)) }
      _failures.update { it + 1 }
    } catch (_: Exception) {
      update(reply.id) { it.copy(text = text(R.string.ask_error_failed)) }
      _failures.update { it + 1 }
    } finally {
      if (replyID == reply.id) replyID = null
    }
  }

  private fun finish() {
    _isResponding.value = false
    _activity.value = null
  }

  private fun update(id: String, change: (AskMessage) -> AskMessage) {
    _messages.update { messages -> messages.map { if (it.id == id) change(it) else it } }
  }

  private fun removeIfEmpty(id: String) {
    _messages.update { messages -> messages.filterNot { it.id == id && it.text.isEmpty() && it.results.isEmpty() } }
  }

  private fun message(reason: AskEngineException.Reason): String =
    text(
      when (reason) {
        AskEngineException.Reason.refused -> R.string.ask_error_refused
        AskEngineException.Reason.busy -> R.string.ask_error_busy
        AskEngineException.Reason.quotaExceeded -> R.string.ask_error_quota
        AskEngineException.Reason.unavailable -> R.string.ask_error_unavailable
        AskEngineException.Reason.backgroundBlocked -> R.string.ask_error_background
        AskEngineException.Reason.contextOverflow, AskEngineException.Reason.failed -> R.string.ask_error_failed
      },
    )

  // MARK: session

  private fun makeSession(): AskSession =
    // the tools and rules live in :core, so the on-device eval measures the
    // same prompt the app ships
    engine.openSession(
      instructions = AskNavigatorModel.instructions(onScreen = actions.context.label),
      tools = AskNavigatorModel.tools(actions),
    )
}
