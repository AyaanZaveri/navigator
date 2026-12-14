package app.navigator.ui.ask

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import kotlin.math.pow

/**
 * When each piece of a streamed reply arrived: characters before `end`
 * came in at `time` (frame milliseconds). Ported from `StreamArrival` and
 * the bookkeeping in `AskStreamingText.swift`; kept free of compose so jvm
 * tests cover it.
 */
internal class StreamArrivals {
  data class Arrival(val end: Int, val time: Long)

  var arrivals: List<Arrival> = emptyList()
    private set

  private var last: String = ""

  /** Records a new snapshot of the text that arrived at [time]. */
  fun record(text: String, time: Long) {
    // a replaced reply (an error after a partial answer) starts over
    if (!text.startsWith(last)) arrivals = emptyList()
    last = text
    if (text.length > (arrivals.lastOrNull()?.end ?: 0)) arrivals = arrivals + Arrival(text.length, time)
  }

  /**
   * How far character [offset] has faded in, 0 to 1. A character newer than
   * the last recorded snapshot has not arrived yet, so it stays hidden for
   * the frame before the snapshot is recorded.
   */
  fun progress(offset: Int, now: Long): Float {
    val arrival = arrivals.firstOrNull { offset < it.end } ?: return 0f
    return ((now - arrival.time).toFloat() / FADE_MILLIS).coerceIn(0f, 1f)
  }

  /** True once the newest piece has finished fading in. */
  fun settled(now: Long): Boolean = arrivals.lastOrNull()?.let { now - it.time >= FADE_MILLIS } ?: true

  /**
   * The text with each piece at its own opacity. Pieces are whole spans, so
   * a fully shown reply is one plain run.
   */
  fun annotated(text: String, now: Long, color: Color): AnnotatedString = buildAnnotatedString {
    var start = 0
    for (arrival in arrivals) {
      if (start >= text.length) break
      val end = arrival.end.coerceAtMost(text.length)
      if (end <= start) continue
      val progress = ((now - arrival.time).toFloat() / FADE_MILLIS).coerceIn(0f, 1f)
      // ease out: quick to show, slow to settle
      val eased = 1f - (1f - progress).pow(3)
      withStyle(SpanStyle(color = color.copy(alpha = color.alpha * eased))) { append(text, start, end) }
      start = end
    }
    if (start < text.length) withStyle(SpanStyle(color = Color.Transparent)) { append(text, start, text.length) }
  }

  companion object {
    const val FADE_MILLIS: Long = 450
  }
}

/**
 * A reply that writes itself in, ported from `AskStreamingText.swift`: each
 * new piece of streamed text fades up while the words already on screen
 * stay still. iOS also lifts and unblurs each glyph; Compose cannot blur
 * one span, so Android fades only, which is also the Swift reduce motion
 * look.
 */
@Composable
internal fun AskStreamingText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
  if (LocalInspectionMode.current) {
    // previews draw one still frame with the whole reply shown.
    Text(text, modifier, style = style, color = color)
    return
  }
  val arrivals = remember { StreamArrivals() }
  val ticks = LocalAskRevealTicks.current
  // the frame clock drives only the pieces still fading; it stops once they settle.
  val frame = remember { mutableLongStateOf(0L) }
  LaunchedEffect(text) {
    val start = withFrameMillis { it }
    val pieces = arrivals.arrivals.size
    arrivals.record(text, start)
    // each new piece fades in with a tick; a replaced reply that starts over is not a new piece
    if (arrivals.arrivals.size > pieces) ticks?.reveal()
    frame.longValue = start
    while (!arrivals.settled(frame.longValue)) {
      frame.longValue = withFrameMillis { it }
    }
  }
  SelectionContainer(modifier) {
    Text(arrivals.annotated(text, frame.longValue, color), style = style)
  }
}
