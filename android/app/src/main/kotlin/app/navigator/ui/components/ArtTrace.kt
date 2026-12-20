package app.navigator.ui.components

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind

/**
 * Says whether a card had its final art on the first frame it drew, for the
 * Android FPS workflow (`.github/workflows/android-fps.yml`). It logs only
 * when the tag is turned on before launch:
 *
 *     adb shell setprop log.tag.NavigatorArt DEBUG
 *
 * Otherwise it costs one boolean check per card.
 */
object ArtTrace {
  const val TAG: String = "NavigatorArt"

  val enabled: Boolean by lazy { runCatching { Log.isLoggable(TAG, Log.DEBUG) }.getOrDefault(false) }

  fun record(kind: String, ready: Boolean) {
    if (enabled) Log.d(TAG, "$kind ${if (ready) "ready" else "late"}")
  }
}

/**
 * Records once, on the card's first drawn frame, whether [ready] was true
 * then. A card composed ahead by a cache window draws only when it scrolls
 * in, so this measures what the person saw.
 */
@Composable
fun Modifier.traceFirstFrame(kind: String, ready: () -> Boolean): Modifier {
  if (!ArtTrace.enabled) return this
  val recorded = remember { BooleanArray(1) }
  return drawBehind {
    if (!recorded[0]) {
      recorded[0] = true
      ArtTrace.record(kind, ready())
    }
  }
}
