package app.navigator.ask.eval

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.navigator.appContainer
import app.navigator.ask.AskAvailability
import app.navigator.ask.AskEngine
import app.navigator.ask.AskEngines
import app.navigator.ask.AskGenerationOptions
import app.navigator.ask.engine.AskModelStore
import app.navigator.ask.engine.AskOpenModels
import app.navigator.ask.engine.LiteRtAskEngine
import app.navigator.ask.engine.MlKitAskEngine
import app.navigator.core.AskNavigatorModel
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the 49 Ask Navigator cases against the engine `AskEngines` picks on
 * this device: Gemini Nano on a phone that supports it, else the open
 * model (downloaded first if needed). It measures, it does not gate: the
 * test fails only when no engine can run.
 *
 *     ./gradlew :app:connectedDebugAndroidTest \
 *       -Pandroid.testInstrumentationRunnerArguments.class=app.navigator.ask.eval.AskEvalTest \
 *       -Pandroid.testInstrumentationRunnerArguments.askEvalFilter=episode   # optional
 *       -Pandroid.testInstrumentationRunnerArguments.askModel=gemma-4-e2b   # optional, any AskOpenModels.candidates
 *       -Pandroid.testInstrumentationRunnerArguments.askEngine=gemini-nano  # optional, nano only, no download
 *
 * Each case prints a line under the `AskEval` log tag, and the run writes
 * `ask-eval/results-<engine>.json` in the app's external files folder:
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
    val engines = context.appContainer.askEngines
    // askModel names an open model to compare ("gemma-4-e2b"), even one the device would not pick
    val model = arguments.getString("askModel")?.lowercase()
    // askEngine=gemini-nano runs nano only: no open model download when nano is missing
    val nanoOnly = arguments.getString("askEngine")?.lowercase() == "gemini-nano"
    val engine =
      when {
        model != null -> openModelEngine(context, model) ?: return@runBlocking fail("No open model named $model")
        nanoOnly -> nanoEngine() ?: return@runBlocking fail("Gemini Nano with function calling is not ready on this device")
        else -> readyEngine(engines) ?: return@runBlocking fail("No Ask Navigator engine can run on this device: ${engines.availability.value}")
      }
    val label = (engine as? LiteRtAskEngine)?.spec?.name?.lowercase()?.replace(' ', '-') ?: engine.kind.name
    report("engine: $label, cases: ${evalCases.count { filter == null || it.name.lowercase().contains(filter) }}")
    engine.prewarm()

    val outcomes = mutableListOf<EvalOutcome>()
    for (case in evalCases) {
      if (filter != null && !case.name.lowercase().contains(filter)) continue
      outcomes += run(engine, case)
    }

    val passed = outcomes.count { it.pass }
    val seconds = outcomes.map { it.seconds }.sorted()
    report("== $label: $passed/${outcomes.size} passed, ${outcomes.count { it.wrongAction }} wrong actions")
    for (group in listOf("Tuned", "Held-out")) {
      val inGroup = outcomes.filter { it.group == group }
      report("   $group: ${inGroup.count { it.pass }}/${inGroup.size}")
    }
    if (seconds.isNotEmpty()) {
      report("   median ${"%.1f".format(seconds[seconds.size / 2])} s, p90 ${"%.1f".format(seconds[(seconds.size * 9 / 10).coerceAtMost(seconds.size - 1)])} s")
    }
    write(context, label, outcomes)
  }

  private suspend fun run(engine: AskEngine, case: EvalCase): EvalOutcome {
    val onScreen = case.onScreen?.let { name -> evalCatalog.first { it.name == name } }
    val mock = EvalMock(onScreen)
    var reply = ""
    var error: String? = null
    var firstText: Double? = null
    val start = System.nanoTime()
    val session = engine.openSession(
      instructions = AskNavigatorModel.instructions(onScreen = evalLabel(onScreen)),
      tools = AskNavigatorModel.tools(mock),
    )
    try {
      // a stuck generation must not hang the whole run
      withTimeout(CASE_TIMEOUT_MS) {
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

  /** Loads the named open model, downloading it first when it is not on the device. */
  private suspend fun openModelEngine(context: Context, name: String): AskEngine? {
    val spec = AskOpenModels.named(name)
    if (spec == null) {
      report("models: ${AskOpenModels.candidates.joinToString { it.key }}")
      return null
    }
    val store = AskModelStore(AskModelStore.directory(context.filesDir), OkHttpClient())
    if (!store.isDownloaded(spec)) {
      report("downloading ${spec.name} (${spec.bytes / 1_000_000} MB)")
      withTimeout(DOWNLOAD_TIMEOUT_MS) { store.download(spec) }
    }
    return LiteRtAskEngine(modelFile = store.file(spec), spec = spec, cacheDir = File(context.cacheDir, "litertlm"))
  }

  /** Waits for an engine, downloading the open model when the device needs it. */
  /**
   * Gemini Nano when AICore has a model that calls functions, else null. It
   * starts no download. AICore answers only the foreground app, so keep the
   * phone unlocked with the app open while this runs.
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

  private suspend fun readyEngine(engines: AskEngines): AskEngine? {
    engines.refresh()
    val settled = withTimeout(60_000) { engines.availability.first { it !is AskAvailability.Checking } }
    if (settled is AskAvailability.ModelNeeded) {
      report("downloading ${settled.modelName} (${settled.bytes / 1_000_000} MB)")
      engines.downloadModel()
    }
    if (settled is AskAvailability.Unsupported) return null
    val ready = withTimeout(DOWNLOAD_TIMEOUT_MS) {
      engines.availability.first {
        it is AskAvailability.Available || it is AskAvailability.Unsupported || (it is AskAvailability.ModelNeeded && it.error != null)
      }
    }
    if (ready !is AskAvailability.Available) {
      report("no engine: $ready")
      return null
    }
    return engines.engine()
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
    const val DOWNLOAD_TIMEOUT_MS = 30 * 60_000L
  }
}
