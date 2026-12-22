package app.navigator.player

import app.navigator.ask.AskEngine
import app.navigator.ask.AskEngineException
import app.navigator.ask.AskGenerationOptions
import app.navigator.ask.AskSession
import app.navigator.core.AskTool
import app.navigator.core.InMemorySettingsStore
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.PlaybackChapter
import app.navigator.core.PlaybackMethod
import app.navigator.core.PlaybackSession
import app.navigator.core.PlaybackStream
import app.navigator.core.player.AutoChapters
import app.navigator.core.player.AutoChapters.Mark
import app.navigator.core.player.PlayerTextCue
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerAutoChaptersTests {
  @Test fun `a refused scene costs only its own name`() = runTest {
    val cues = List(30) { PlayerTextCue(it * 10.0, it * 10.0 + 2, if (it in 10..19) "Rough Words" else "Blue Bookcase $it") }
    val plan = AutoChapters(listOf(Mark(0.0, "1"), Mark(100.0, "2"), Mark(200.0, "3")), cues, emptyList(), 300.0, true)
    val engine = object : AskEngine {
      override suspend fun prewarm() = Unit
      override fun openSession(instructions: String, tools: List<AskTool>) = object : AskSession {
        override fun respond(prompt: String, options: AskGenerationOptions) = flow {
          if ("Rough" in prompt) throw AskEngineException(AskEngineException.Reason.refused)
          emit("1. Unknown")
          emit("1. Unknown Location\n2. " + if ("Bookcase 0" in prompt) "\"Blue Bookcase 0\"" else "Blue Bookcase 20")
        }
        override fun close() = Unit
      }
    }
    assertEquals(listOf(Mark(0.0, "Blue Bookcase 0"), Mark(200.0, "Blue Bookcase 20")), ChapterNamer.name(engine, plan, "Film"))
  }

  @Test fun `a busy model is asked again and its second look decides`() = runTest {
    val cues = List(10) { PlayerTextCue(it * 10.0, it * 10.0 + 2, listOf("Bring the green umbrella.", "Meet me at the harbor.")[it % 2]) }
    val plan = AutoChapters(listOf(Mark(0.0, "1")), cues, emptyList(), 100.0, true)
    var asked = 0
    val engine = object : AskEngine {
      override suspend fun prewarm() = Unit
      override fun openSession(instructions: String, tools: List<AskTool>) = object : AskSession {
        override fun respond(prompt: String, options: AskGenerationOptions) = flow {
          if (asked++ % 3 != 2) throw AskEngineException(AskEngineException.Reason.busy)
          emit(if ("Phrases:" in prompt) "at the harbor\n" else "The green umbrella\nAt the harbor")
        }
        override fun close() = Unit
      }
    }
    assertEquals(listOf(Mark(0.0, "At The Harbor")), ChapterNamer.name(engine, plan, "Film"))
    assertEquals(6, asked)
  }

  @Test fun `only English openings reach the model and the same cut is cached`() = runTest {
    var sessions = 0
    val engine = object : AskEngine {
      override suspend fun prewarm() = Unit
      override fun openSession(instructions: String, tools: List<AskTool>): AskSession {
        sessions++
        // subtitles must never reach the actions ask navigator can take.
        assertTrue(tools.isEmpty())
        return object : AskSession {
          override fun respond(prompt: String, options: AskGenerationOptions) = flow {
            assertFalse(prompt.contains("private"))
            assertTrue(prompt.contains("Bookcase"))
            emit("Unknown Location, The Bookcase")
          }
          override fun close() = Unit
        }
      }
    }
    val item = MediaItem(id = "film", kind = MediaKind.movie, name = "Film")
    val session = PlaybackSession("film", "cut", null, "private", method = PlaybackMethod.directPlay,
      streams = listOf(
        PlaybackStream(0, PlaybackStream.Kind.subtitle, language = "en", isForced = true),
        PlaybackStream(1, PlaybackStream.Kind.subtitle, language = "fr"),
        PlaybackStream(2, PlaybackStream.Kind.subtitle, language = "eng"),
      ), textSubtitleURLs = mapOf(0 to "forced", 1 to "french", 2 to "private"))
    val original = listOf(PlaybackChapter("Intro", 0.0), PlaybackChapter("Chapter 02", 60.5), PlaybackChapter("Credits", 120.0))
    val store = InMemorySettingsStore()
    var reads = 0
    val player = PlayerAutoChapters({ engine }, store) { url ->
      reads++
      assertEquals("private", url)
      List(10) { i -> PlayerTextCue(i * 10.0, i * 10.0 + 2, if (i < 7) "private" else "The Bookcase") }
    }
    repeat(2) {
      assertEquals(listOf(Mark(60.5, "The Bookcase")), player.load(session, "user", item, original, emptyList(), 150.0))
    }
    assertEquals(1, reads)
    assertEquals(1, sessions)
    val unsupported = PlayerAutoChapters({ null }, store) { error("No subtitle fetch without a model") }
    assertTrue(unsupported.load(session, "other", item, original, emptyList(), 150.0).isEmpty())
    assertTrue(unsupported.load(session, "user", item, emptyList(), emptyList(), 150.0).isEmpty())
    assertTrue(unsupported.load(session.copy(mediaSourceID = "other"), "user", item, original, emptyList(), 150.0).isEmpty())
  }
}
