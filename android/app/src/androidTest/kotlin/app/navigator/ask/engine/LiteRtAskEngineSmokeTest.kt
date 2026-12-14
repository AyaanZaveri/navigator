package app.navigator.ask.engine

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.navigator.core.AskNavigatorModel
import app.navigator.core.AskToolActions
import app.navigator.core.NavigatorHttp
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the open model end to end on a device or emulator: downloads it
 * into the app's files (or reuses it), loads it with LiteRT-LM, and checks
 * that "play interstellar" calls playTitle and streams a reply. Logs the
 * load time, time to first token, speeds and memory under the tag
 * `AskSmoke`.
 *
 *     ./gradlew :app:connectedDebugAndroidTest \
 *       -Pandroid.testInstrumentationRunnerArguments.class=app.navigator.ask.engine.LiteRtAskEngineSmokeTest \
 *       -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true
 *
 * Add `-Pandroid.testInstrumentationRunnerArguments.contextTokens=2048` to
 * load the model with a smaller context and compare its memory, and
 * `-Pandroid.testInstrumentationRunnerArguments.askModel=lfm2.5-1.2b` to
 * run a model this device would not pick.
 */
@RunWith(AndroidJUnit4::class)
class LiteRtAskEngineSmokeTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  /** Records each call, as the eval's mock library does. */
  private class Actions : AskToolActions {
    val calls = mutableListOf<String>()

    override suspend fun play(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?): String {
      calls += "play|$title|$year|$season|$episode|$episodeTitle"
      return "Started Interstellar (2014 movie)."
    }

    override suspend fun open(title: String?, year: Int?): String {
      calls += "open|$title|$year"
      return "Opened the page for $title."
    }

    override suspend fun facts(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?): String {
      calls += "facts|$title|$year|$season|$episode|$episodeTitle"
      return "Interstellar (2014 movie). Director: Christopher Nolan. Cast: Matthew McConaughey, Anne Hathaway. Runtime: 169 minutes."
    }

    override suspend fun setAppearance(mode: String): String {
      calls += "appearance|$mode"
      return "Changed the appearance to $mode."
    }
  }

  private fun log(message: String) {
    Log.i(TAG, message)
  }

  private val isEmulator: Boolean
    get() = Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish") || Build.FINGERPRINT.contains("generic")

  @OptIn(ExperimentalApi::class)
  @Test
  fun playInterstellarCallsPlayTitleAndStreamsAReply() =
    runBlocking {
      val nano = MlKitAskEngine.check()
      log("gemini nano: $nano")
      if (isEmulator) assertTrue("AICore does not run on the emulator", nano is MlKitAskEngine.Status.NotUsable)

      val device = AskDeviceProfile.current(context)
      // askModel runs one model by name ("lfm2.5-1.2b"). the default 2.4 GiB emulator is
      // offered none, and gemma 4 stops with SIGILL in the emulator on apple silicon.
      val named = InstrumentationRegistry.getArguments().getString("askModel")?.let { AskOpenModels.named(it.lowercase()) }
      val spec = named ?: AskOpenModels.choose(device)
      log("device: abis=${device.abis} totalRam=${device.totalRamBytes} -> ${spec?.name}")
      assertNotNull("this device is offered no open model; pass askModel to pick one", spec)
      spec!!

      val store = AskModelStore(AskModelStore.directory(context.filesDir), NavigatorHttp.default)
      if (!store.isDownloaded(spec)) {
        val started = SystemClock.elapsedRealtime()
        var lastLogged = 0L
        store.download(spec) { done, total ->
          if (done - lastLogged > 50L * 1024 * 1024 || done == total) {
            lastLogged = done
            log("download $done of $total")
          }
        }
        log("downloaded ${spec.bytes} bytes in ${SystemClock.elapsedRealtime() - started} ms")
      }
      assertTrue(store.isDownloaded(spec))

      // speeds come from LiteRT-LM's benchmark, read when the engine is created
      ExperimentalFlags.enableBenchmark = true
      // a smaller context shows how much of the memory the kv cache takes
      val contextTokens = InstrumentationRegistry.getArguments().getString("contextTokens")?.toIntOrNull()
      val loaded = contextTokens?.let { spec.copy(contextTokens = it) } ?: spec
      log("context: ${loaded.contextTokens} tokens")
      val engine = LiteRtAskEngine(store.file(loaded), loaded, File(context.cacheDir, "litertlm"))
      try {
        val loadStarted = SystemClock.elapsedRealtime()
        engine.prewarm()
        log("load: ${SystemClock.elapsedRealtime() - loadStarted} ms (engine reports ${engine.lastLoadMillis} ms); ${memory()}")

        val actions = Actions()
        val tools = AskNavigatorModel.tools(actions)
        val instructions = AskNavigatorModel.instructions(onScreen = null)
        val prefillStarted = SystemClock.elapsedRealtime()
        val session = engine.openSession(instructions, tools) as LiteRtAskSession
        // the session prefills the preface on the engine's thread; an empty task waits for it
        withContext(engine.dispatcher) {}
        log("preface prefill: ${SystemClock.elapsedRealtime() - prefillStarted} ms, ${session.tokenCount()} tokens; ${memory()}")

        val first = ask(session, "play interstellar")
        log("calls: ${actions.calls}")
        log("benchmark: ${session.benchmarkInfo()}; ${memory()}")
        val play = actions.calls.firstOrNull { it.startsWith("play|") }
        assertNotNull("playTitle was not called: ${actions.calls}", play)
        assertEquals("interstellar", play!!.split("|")[1].lowercase())
        assertTrue("no reply streamed", first.snapshots.isNotEmpty() && first.text.isNotBlank())

        // a follow-up in the same session keeps the history
        val followUp = ask(session, "who directed it?")
        log("follow-up calls: ${actions.calls.drop(1)}; tokens now ${session.tokenCount()}")

        // a second conversation on the same engine must start clean: greedy decoding
        // should answer the same request with the same words
        val secondActions = Actions()
        val second = engine.openSession(instructions, AskNavigatorModel.tools(secondActions)) as LiteRtAskSession
        val again = ask(second, "play interstellar")
        log("second session calls: ${secondActions.calls}; same reply: ${again.text == first.text}")
        assertEquals(actions.calls.first(), secondActions.calls.first())
        assertEquals(first.text, again.text)
        session.close()
        second.close()
        log("follow-up reply: ${followUp.text}")
      } finally {
        engine.close()
      }
    }

  private class Answer(val text: String, val snapshots: List<String>)

  private suspend fun ask(session: LiteRtAskSession, prompt: String): Answer {
    val started = SystemClock.elapsedRealtime()
    var firstAt = -1L
    val snapshots = mutableListOf<String>()
    session.respond(prompt).collect { snapshot ->
      if (firstAt < 0) firstAt = SystemClock.elapsedRealtime() - started
      snapshots += snapshot
    }
    val total = SystemClock.elapsedRealtime() - started
    val text = snapshots.lastOrNull().orEmpty()
    log("\"$prompt\": first text after $firstAt ms, done after $total ms, ${snapshots.size} snapshots, reply: $text")
    return Answer(text, snapshots)
  }

  /**
   * The process's current and peak resident memory, its PSS, and the split
   * between anonymous and file-backed pages.
   */
  private fun memory(): String {
    val status = File("/proc/self/status").readLines()
    val rollup = File("/proc/self/smaps_rollup").readLines()
    fun field(lines: List<String>, name: String) =
      lines.firstOrNull { it.startsWith("$name:") }?.substringAfter(":")?.trim()
    val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
    // file-backed pages (the mapped model and the xnnpack cache) can be dropped
    // under pressure; anonymous pages are what really costs ram.
    return "rss=${field(status, "VmRSS")} peak=${field(status, "VmHWM")} pss=${info.totalPss} kB " +
      "anon=${field(rollup, "Anonymous")} pssAnon=${field(rollup, "Pss_Anon")} " +
      "pssFile=${field(rollup, "Pss_File")} swap=${field(rollup, "Swap")}"
  }

  private companion object {
    const val TAG = "AskSmoke"
  }
}
