package app.navigator.player

import android.content.Context
import android.util.Log
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.navigator.MainActivity
import app.navigator.ask.engine.MlKitAskEngine
import app.navigator.core.NavigatorJson
import app.navigator.core.player.AutoChapters
import app.navigator.core.player.PlayerTextCue
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Names chapters for real titles with Gemini Nano on a physical phone, and
 * prints them under the `ChapterEval` log tag. Push the subtitles first; the
 * repo holds none. Each title is `{title, duration, episode, skips, cues}`,
 * where a skip or a cue is `[start, end, text]`.
 *
 *     adb push input.json /sdcard/Android/data/app.navigator.android.debug/files/chapter-eval.json
 *     adb shell "am instrument -w -e class app.navigator.player.ChapterNamerEvalTest \
 *       app.navigator.android.debug.test/androidx.test.runner.AndroidJUnitRunner"
 *
 * See AskEvalTest for how to install without deleting the app's data.
 */
@RunWith(AndroidJUnit4::class)
class ChapterNamerEvalTest {
  @Test
  fun namesRealTitles() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val file = File(context.getExternalFilesDir(null), "chapter-eval.json")
    assumeTrue("no subtitles at $file", file.exists())
    val engine = (MlKitAskEngine.check() as? MlKitAskEngine.Status.Usable)?.engine
    assumeTrue("Gemini Nano with function calling is not ready", engine != null)
    // aicore answers only the app in the foreground, so the phone must not lock itself midway.
    val screen = ActivityScenario.launch(MainActivity::class.java)
    screen.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    for (entry in NavigatorJson.parseToJsonElement(file.readText()).jsonArray) {
      val title = entry.jsonObject.getValue("title").jsonPrimitive.content
      val duration = entry.jsonObject.getValue("duration").jsonPrimitive.double
      val plan = AutoChapters(emptyList(), cues(entry.jsonObject.getValue("cues")), cues(entry.jsonObject.getValue("skips")),
        duration, entry.jsonObject.getValue("episode").jsonPrimitive.boolean)
      val began = System.nanoTime()
      val marks = ChapterNamer.name(engine!!, plan, title)
      report("== $title: ${plan.openings.size} openings, ${marks.size} chapters, ${(System.nanoTime() - began) / 1_000_000} ms")
      marks.forEach { report("%d:%02d  %s".format(it.time.toInt() / 60, it.time.toInt() % 60, it.title)) }
      assertTrue("no chapters for $title", marks.isNotEmpty())
    }
    screen.close()
  }

  private fun cues(list: JsonElement) = list.jsonArray.map {
    val (start, end, text) = it.jsonArray
    PlayerTextCue(start.jsonPrimitive.double, end.jsonPrimitive.double, text.jsonPrimitive.content)
  }

  private fun report(line: String) {
    Log.i("ChapterEval", line)
  }
}
