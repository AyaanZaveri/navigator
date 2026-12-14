package app.navigator.ask

import app.navigator.R
import app.navigator.core.AskTool
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.Route
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

private typealias Script = suspend FlowCollector<String>.(prompt: String) -> Unit

/** An engine whose sessions play back scripted replies, one script per session. */
private class ScriptedEngine(vararg scripts: Script) : AskEngine {
  private val scripts = ArrayDeque(scripts.toList())
  val instructions = mutableListOf<String>()
  val toolNames = mutableListOf<List<String>>()
  var closedSessions = 0
  var prewarms = 0

  override val kind: AskEngineKind = AskEngineKind.openModel

  override suspend fun prewarm() {
    prewarms += 1
  }

  override fun openSession(instructions: String, tools: List<AskTool>): AskSession {
    this.instructions += instructions
    toolNames += tools.map { it.name }
    val script = scripts.removeFirstOrNull() ?: { _ -> error("no script left") }
    return object : AskSession {
      override fun respond(prompt: String, options: AskGenerationOptions): Flow<String> = flow { script(prompt) }

      override fun close() {
        closedSessions += 1
      }
    }
  }
}

private class FakeActions(override val context: AskContext = AskContext.none) : AskConversationActions {
  override var onActivity: (String?) -> Unit = {}
  override var onPicked: (CatalogEntry) -> Unit = {}
  override var onDestination: (AskDestination) -> Unit = {}
  val opened = mutableListOf<CatalogEntry>()
  private val picked = mutableListOf<CatalogEntry>()

  fun pick(entry: CatalogEntry) {
    picked += entry
    onPicked(entry)
  }

  override fun takePicked(): List<CatalogEntry> = picked.toList().also { picked.clear() }

  override fun open(entry: CatalogEntry) {
    opened += entry
  }

  override suspend fun play(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?): String = "played"

  override suspend fun open(title: String?, year: Int?): String = "opened"

  override suspend fun facts(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?): String = "facts"

  override suspend fun setAppearance(mode: String): String = "set"
}

private fun entry(name: String, year: Int = 2021): CatalogEntry =
  CatalogEntry(CatalogTitle(id = name.lowercase(), kind = CatalogKind.movie, name = name, year = year))

// a scope on the test scheduler that is not the test's child, so advanceUntilIdle runs its
// work (backgroundScope work does not count) and a reply left open does not hold the test
private fun TestScope.conversation(engine: AskEngine, actions: FakeActions = FakeActions()): AskNavigatorConversation =
  AskNavigatorConversation(engine, actions, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))) { id ->
    "string:$id"
  }

@OptIn(ExperimentalCoroutinesApi::class)
class AskNavigatorConversationTests {
  @Test
  fun streamsTheReplyIntoOneMessage() = runTest {
    val engine = ScriptedEngine({ _ ->
      emit("Playing")
      emit("Playing Dune.")
    })
    val conversation = conversation(engine)

    conversation.send("  play dune ")
    assertTrue(conversation.isResponding.value)
    advanceUntilIdle()

    val messages = conversation.messages.value
    assertEquals(listOf(AskMessage.Role.person, AskMessage.Role.navigator), messages.map { it.role })
    assertEquals("play dune", messages[0].text)
    assertEquals("Playing Dune.", messages[1].text)
    assertFalse(conversation.isResponding.value)
  }

  @Test
  fun ignoresBlankTextAndASecondQuestionWhileResponding() = runTest {
    val engine = ScriptedEngine({ _ -> awaitCancellation() })
    val conversation = conversation(engine)

    conversation.send("   ")
    assertTrue(conversation.messages.value.isEmpty())

    conversation.send("first")
    runCurrent()
    conversation.send("second")
    runCurrent()
    assertEquals(listOf("first", ""), conversation.messages.value.map { it.text })
    conversation.stop()
  }

  @Test
  fun givesTheModelTheTitleOnScreenAndTheSharedTools() = runTest {
    val context = AskContext(title = CatalogTitle(id = "sev", kind = CatalogKind.series, name = "Severance", year = 2022))
    val engine = ScriptedEngine()
    conversation(engine, FakeActions(context))

    assertTrue(engine.instructions.single().contains("Severance"))
    assertTrue("playTitle" in engine.toolNames.single())
    assertTrue("setAppearance" in engine.toolNames.single())
  }

  @Test
  fun attachesPickedTitlesToTheReplyOnce() = runTest {
    val actions = FakeActions()
    val dune = entry("Dune")
    val engine = ScriptedEngine({ _ ->
      actions.pick(dune)
      actions.pick(dune)
      emit("Dune is a 2021 movie.")
    })
    val conversation = conversation(engine, actions)

    conversation.send("what is dune")
    advanceUntilIdle()

    assertEquals(listOf(dune), conversation.messages.value.last().results)
    conversation.open(dune)
    assertEquals(listOf(dune), actions.opened)
  }

  @Test
  fun startsANewSessionOnceWhenTheContextIsFull() = runTest {
    val engine = ScriptedEngine(
      { _ -> throw AskEngineException(AskEngineException.Reason.contextOverflow) },
      { _ -> emit("Here you go.") },
    )
    val conversation = conversation(engine)

    conversation.send("hello")
    advanceUntilIdle()

    assertEquals(2, engine.instructions.size)
    assertEquals(1, engine.closedSessions)
    assertEquals(listOf("hello", "Here you go."), conversation.messages.value.map { it.text })
  }

  @Test
  fun reportsAFailureWhenTheNewSessionIsAlsoFull() = runTest {
    val overflow: Script = { _ -> throw AskEngineException(AskEngineException.Reason.contextOverflow) }
    val engine = ScriptedEngine(overflow, overflow)
    val conversation = conversation(engine)

    conversation.send("hello")
    advanceUntilIdle()

    assertEquals("string:${R.string.ask_error_failed}", conversation.messages.value.last().text)
    assertFalse(conversation.isResponding.value)
  }

  @Test
  fun explainsABusyModel() = runTest {
    val engine = ScriptedEngine({ _ -> throw AskEngineException(AskEngineException.Reason.busy) })
    val conversation = conversation(engine)

    conversation.send("hello")
    advanceUntilIdle()

    assertEquals("string:${R.string.ask_error_busy}", conversation.messages.value.last().text)
  }

  @Test
  fun anUnexpectedErrorShowsTheGeneralFailure() = runTest {
    val engine = ScriptedEngine({ _ -> throw IllegalStateException("native crash") })
    val conversation = conversation(engine)

    conversation.send("hello")
    advanceUntilIdle()

    assertEquals("string:${R.string.ask_error_failed}", conversation.messages.value.last().text)
  }

  @Test
  fun aDestinationEndsTheReplyAndDropsTheEmptyMessage() = runTest {
    val actions = FakeActions()
    val route = Route.CatalogTitle(entry("Dune"))
    val engine = ScriptedEngine({ _ ->
      actions.onDestination(AskDestination(route))
      // the closing sentence never arrives: the destination cancels it
      awaitCancellation()
    })
    val conversation = conversation(engine, actions)

    conversation.send("open dune")
    advanceUntilIdle()

    assertEquals(route, conversation.destination.value?.route)
    assertEquals(listOf("open dune"), conversation.messages.value.map { it.text })
    assertFalse(conversation.isResponding.value)
    assertNull(conversation.activity.value)
  }

  @Test
  fun keepsOnlyTheFirstDestination() = runTest {
    val actions = FakeActions()
    val first = Route.CatalogTitle(entry("Dune"))
    val engine = ScriptedEngine({ _ ->
      actions.onDestination(AskDestination(first))
      actions.onDestination(AskDestination(Route.CatalogTitle(entry("Arrival"))))
      awaitCancellation()
    })
    val conversation = conversation(engine, actions)

    conversation.send("open dune")
    advanceUntilIdle()

    assertEquals(first, conversation.destination.value?.route)
  }

  @Test
  fun stopKeepsTheTextSoFar() = runTest {
    val engine = ScriptedEngine({ _ ->
      emit("Dune is")
      awaitCancellation()
    })
    val conversation = conversation(engine)

    conversation.send("tell me about dune")
    runCurrent()
    conversation.stop()
    advanceUntilIdle()

    assertEquals("Dune is", conversation.messages.value.last().text)
    assertFalse(conversation.isResponding.value)
  }

  @Test
  fun closeEndsTheSession() = runTest {
    val engine = ScriptedEngine({ _ -> awaitCancellation() })
    val conversation = conversation(engine)

    conversation.send("hello")
    runCurrent()
    conversation.close()
    advanceUntilIdle()

    assertEquals(1, engine.closedSessions)
    assertFalse(conversation.isResponding.value)
  }

  @Test
  fun prewarmLoadsTheModel() = runTest {
    val engine = ScriptedEngine()
    val conversation = conversation(engine)

    conversation.prewarm()
    advanceUntilIdle()

    assertEquals(1, engine.prewarms)
  }
}
