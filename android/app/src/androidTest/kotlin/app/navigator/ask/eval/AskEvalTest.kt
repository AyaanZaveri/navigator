package app.navigator.ask.eval

import android.content.Context
import android.os.Bundle
import android.util.Log
import java.io.File
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.navigator.MainActivity
import app.navigator.ask.AskEngine
import app.navigator.ask.AskGenerationOptions
import app.navigator.ask.engine.MlKitAskEngine
import app.navigator.core.AskNavigatorModel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the 49 Ask Navigator cases against Gemini Nano on a physical phone
 * (the emulator has no AICore). It measures, it does not gate: the test
 * fails only when Nano with function calling is not ready. It starts no
 * download. AICore answers only the app in the foreground, so the test
 * opens the main screen; keep the phone unlocked.
 *
 * `connectedDebugAndroidTest` uninstalls the app after the run, which
 * deletes its data. On a phone with data to keep, install the APKs with
 * `adb install -r` and start the test with `am instrument`:
 *
 *     ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
 *     adb install -r app/build/outputs/apk/debug/app-debug.apk
 *     adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
 *     adb shell "am instrument -w -e class app.navigator.ask.eval.AskEvalTest \
 *       app.navigator.android.debug.test/androidx.test.runner.AndroidJUnitRunner"
 *
 * Add `-e askEvalFilter episode` to run only the cases whose names contain
 * a word. Each case prints a line under the `AskEval` log tag, and the run
 * writes `ask-eval/results-geminiNano.json` in the app's external files folder:
 *
 *     adb pull /sdcard/Android/data/app.navigator.android.debug/files/ask-eval/
 */
@RunWith(AndroidJUnit4::class)
class AskEvalTest {
  @Test
  fun shippedTools() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val arguments = InstrumentationRegistry.getArguments()
    val filter = arguments.getString("askEvalFilter")?.lowercase()
    val engine = nanoEngine() ?: return@runBlocking fail("Gemini Nano with function calling is not ready on this device")
    val label = "geminiNano"
    report("engine: $label, cases: ${evalCases.count { filter == null || it.name.lowercase().contains(filter) }}")
    // aicore answers only the app in the foreground, so the run keeps the main screen open
    val screen = ActivityScenario.launch(MainActivity::class.java)
    engine.prewarm()

    val outcomes = mutableListOf<EvalOutcome>()
    for (case in evalCases) {
      if (filter != null && !case.name.lowercase().contains(filter)) continue
      outcomes += run(engine, case)
    }

    val passed = outcomes.count { it.pass }
    val seconds = outcomes.map { it.seconds }.sorted()
    report("== $label: $passed/${outcomes.size} passed, ${outcomes.count { it.wrongAction }} wrong actions")
    for (group in listOf("Tuned", "Held-out", "Follow-up")) {
      val inGroup = outcomes.filter { it.group == group }
      report("   $group: ${inGroup.count { it.pass }}/${inGroup.size}")
    }
    if (seconds.isNotEmpty()) {
      report("   median ${"%.1f".format(seconds[seconds.size / 2])} s, p90 ${"%.1f".format(seconds[(seconds.size * 9 / 10).coerceAtMost(seconds.size - 1)])} s")
    }
    write(context, label, outcomes)
    screen.close()
  }

  private suspend fun run(engine: AskEngine, case: EvalCase): EvalOutcome {
    val onScreen = case.onScreen?.let { name -> evalCatalog.first { it.name == name } }
    val mock = EvalMock(onScreen)
    var reply = ""
    var error: String? = null
    var firstText: Double? = null
    var start = System.nanoTime()
    val session = engine.openSession(
      instructions = AskNavigatorModel.instructions(onScreen = evalLabel(onScreen)),
      tools = AskNavigatorModel.tools(mock),
    )
    try {
      // a stuck generation must not hang the whole run
      withTimeout(CASE_TIMEOUT_MS) {
        // earlier turns set up the conversation; only the last one is scored
        for (earlier in case.before) {
          session.respond(earlier, AskGenerationOptions(maximumResponseTokens = 300, greedy = true)).collect {}
        }
        mock.actions.clear()
        mock.log.clear()
        start = System.nanoTime()
        session.respond(case.prompt, AskGenerationOptions(maximumResponseTokens = 300, greedy = true)).collect { snapshot ->
          if (firstText == null && snapshot.isNotEmpty()) firstText = (System.nanoTime() - start) / 1e9
          reply = snapshot
        }
      }
    } catch (failure: Exception) {
      error = "${failure::class.simpleName}: ${failure.message}"
    } finally {
      session.close()
    }
    val seconds = (System.nanoTime() - start) / 1e9
    val (pass, wrong) = evalScore(case, mock.actions, reply, error)
    val line = buildString {
      append(if (pass) "PASS" else "FAIL")
      if (wrong) append(" WRONG")
      append(" %-34s %5.1fs  ".format(case.name, seconds))
      append(mock.actions.joinToString(", ") { it.label })
    }
    report(line)
    if (!pass) {
      report("    calls: ${mock.log.joinToString(" -> ")}")
      report("    reply: ${reply.replace("\n", " ").take(200)}${error?.let { "  error: ${it.take(160)}" }.orEmpty()}")
    }
    return EvalOutcome(
      group = case.group,
      name = case.name,
      pass = pass,
      wrongAction = wrong,
      seconds = seconds,
      firstTextSeconds = firstText,
      toolCalls = mock.log.size,
      actions = mock.actions.map { it.label },
      calls = mock.log.toList(),
      reply = reply,
      error = error,
    )
  }

  /**
   * Gemini Nano when AICore has a model that calls functions, else null. It
   * starts no download.
   */
  private suspend fun nanoEngine(): AskEngine? =
    when (val status = MlKitAskEngine.check()) {
      is MlKitAskEngine.Status.Usable -> status.engine.also { report("gemini nano: ${it.baseModelName}") }
      is MlKitAskEngine.Status.Preparing -> {
        status.model.close()
        report("gemini nano is not downloaded yet; this run starts no download")
        null
      }
      MlKitAskEngine.Status.NotUsable -> {
        report("gemini nano is missing or cannot call functions here")
        null
      }
    }

  private fun write(context: Context, label: String, outcomes: List<EvalOutcome>) {
    val json = buildJsonObject {
      put("engine", label)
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
                o.firstTextSeconds?.let { put("firstTextSeconds", it) }
                put("toolCalls", o.toolCalls)
                put("actions", buildJsonArray { o.actions.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                put("calls", buildJsonArray { o.calls.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                put("reply", o.reply)
                o.error?.let { put("error", it) }
              },
            )
          }
        },
      )
    }
    val folder = File(context.getExternalFilesDir(null), "ask-eval").apply { mkdirs() }
    val file = File(folder, "results-$label.json")
    file.writeText(json.toString())
    report("wrote ${file.absolutePath}")
  }

  private fun report(line: String) {
    Log.i(TAG, line)
    // also shows in the gradle and `am instrument` output
    InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
  }

  private companion object {
    const val TAG = "AskEval"
    const val CASE_TIMEOUT_MS = 180_000L
  }
}
