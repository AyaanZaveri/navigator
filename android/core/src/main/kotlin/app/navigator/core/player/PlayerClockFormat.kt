package app.navigator.core.player

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** Clock labels for the player, ported from `mobile/lib/player-presentation.ts`. */
public object PlayerClockFormat {
  /**
   * A position in the same shape as the video's duration, so a label keeps
   * one length for the whole video: `0:01:38` in a 2-hour film, `01:38` in
   * a 45-minute episode and `1:38` in a 3-minute clip.
   */
  public fun clock(seconds: Double, duration: Double): String {
    val value = if (seconds.isFinite()) max(0, floor(seconds).toInt()) else 0
    val total = if (duration.isFinite()) max(0, floor(duration).toInt()) else 0
    // never drop a field when a position runs past a stale duration.
    val shape = max(value, total)
    val minutes = value / 60
    val rest = pad(value % 60, 2)
    val shapeHours = shape / 3600
    if (shapeHours > 0) {
      val hours = pad(value / 3600, shapeHours.toString().length)
      return "$hours:${pad(minutes % 60, 2)}:$rest"
    }
    return "${pad(minutes, (shape / 60).toString().length)}:$rest"
  }

  /** `-12:04`, the time left in the shape of the duration. */
  public fun remaining(currentTime: Double, duration: Double): String {
    if (!duration.isFinite() || duration <= 0) return "-0:00"
    val current = if (currentTime.isFinite()) max(0.0, currentTime) else 0.0
    return "-" + clock(duration - current, duration)
  }

  /** `1:02:03` or `4:05`, the chapter and drawer time format. */
  public fun playbackTime(seconds: Double): String {
    val value = if (seconds.isFinite()) max(0, floor(seconds).toInt()) else 0
    val hours = value / 3600
    val minutes = (value / 60) % 60
    val rest = pad(value % 60, 2)
    return if (hours > 0) "$hours:${pad(minutes, 2)}:$rest" else "$minutes:$rest"
  }

  /**
   * Spoken form for TalkBack: `1 hour, 2 minutes, 3 seconds`. Matches
   * Foundation's full `DateComponentsFormatter` with leading zero units
   * dropped, as the Swift app speaks it.
   */
  public fun spoken(seconds: Double): String {
    val value = if (seconds.isFinite()) max(0, floor(seconds).toInt()) else 0
    val hours = value / 3600
    val minutes = (value / 60) % 60
    val secs = value % 60
    val parts = mutableListOf<String>()
    // drop leading zero units, keep the rest, as .dropLeading does.
    if (hours > 0) parts += unit(hours, "hour")
    if (hours > 0 || minutes > 0) parts += unit(minutes, "minute")
    parts += unit(secs, "second")
    return parts.joinToString(", ")
  }

  private fun unit(value: Int, name: String): String = if (value == 1) "1 $name" else "$value ${name}s"

  private fun pad(value: Int, width: Int): String = value.toString().padStart(width, '0')

  // advance widths at the 13-point time size, read from Sunghyun Sans
  // SemiBold with tabular figures, so every digit is the same width.
  internal const val digitWidth: Double = 8.34
  internal const val colonWidth: Double = 3.54
  internal const val minusWidth: Double = 5.76

  // absorbs rounding so a label never wraps inside its fixed column.
  internal const val labelAllowance: Double = 2.0

  internal fun labelWidth(label: String, fontScale: Double): Double {
    val width = label.fold(0.0) { sum, character ->
      sum + when (character) {
        ':' -> colonWidth
        '-' -> minusWidth
        else -> digitWidth
      }
    }
    return ceil((width + labelAllowance) * fontScale)
  }

  /** The fixed widths of the two inline time columns. */
  public data class ColumnWidths(val elapsed: Double, val trailing: Double)

  /**
   * Fixed widths for the inline time columns beside the timeline. Each
   * column fits its own label exactly, so neither changes width during
   * playback or when the trailing label switches to the total duration.
   */
  public fun columnWidths(duration: Double, fontScale: Double = 1.0): ColumnWidths =
    ColumnWidths(
      labelWidth(clock(0.0, duration), fontScale),
      labelWidth(remaining(0.0, duration), fontScale),
    )
}
