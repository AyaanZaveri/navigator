package app.navigator.core.player

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Rules for the viewer's subtitle timing and audio delay, shared by both
 * engines and the drawer. Ported from the web player's
 * `lib/media/subtitle-timing.ts` and `components/subtitle-timing-popover.tsx`.
 *
 * Positive values are later: subtitles appear after their line, or audio
 * plays after the picture. Negative values are earlier.
 */
public object PlayerSyncMath {
  /** The largest offset either way, in seconds, as on the web. */
  public const val limit: Double = 30.0

  /** One press of minus or plus. */
  public const val step: Double = 0.1

  /** A press held past `fastAfter` moves in these steps instead. */
  public const val largeStep: Double = 1.0

  /** How long a held press repeats small steps before it speeds up. */
  public val fastAfter: Duration = 1500.milliseconds

  /**
   * Clamps to the limit and rounds to a tenth, so repeated steps never
   * collect floating point error, and folds -0 into 0.
   */
  public fun normalize(seconds: Double): Double {
    if (!seconds.isFinite()) return 0.0
    val clamped = min(limit, max(-limit, seconds))
    val rounded = swiftRound(clamped * 10) / 10
    return if (rounded == 0.0) 0.0 else rounded
  }

  /** The offset after one step in `direction` (-1 earlier, 1 later). */
  public fun stepped(seconds: Double, direction: Int, large: Boolean = false): Double {
    val size = if (large) largeStep else step
    val next = normalize(seconds) + direction.sign * size
    // a large step lands on whole seconds, so holding from +0.3 reads +1, +2, not +1.3, +2.3
    return normalize(if (large) (if (direction > 0) floor(next) else ceil(next)) else next)
  }

  /** Whether a step in `direction` would change anything. */
  public fun canStep(seconds: Double, direction: Int): Boolean =
    if (direction < 0) normalize(seconds) > -limit else normalize(seconds) < limit

  /**
   * The value as the drawer shows it, with tabular figures in mind:
   * `+0.5 s`, `0.0 s`, `−1.2 s`. The minus is the typographic one.
   */
  public fun label(seconds: Double): String {
    val value = normalize(seconds)
    val digits = String.format(Locale.US, "%.1f", abs(value))
    if (value > 0) return "+$digits s"
    if (value < 0) return "−$digits s"
    return "$digits s"
  }

  /** The spoken value, for TalkBack. */
  public fun spokenValue(seconds: Double, audio: Boolean): String {
    val value = normalize(seconds)
    if (value == 0.0) return "Original timing"
    val amount = String.format(Locale.US, "%.1f", abs(value))
    val subject = if (audio) "Audio plays" else "Subtitles appear"
    return "$subject $amount seconds ${if (value < 0) "earlier" else "later"}"
  }

  /**
   * How far behind and ahead of the playhead an engine must keep subtitle
   * cues for this offset. Zero both ways when there is no offset: a forward
   * reach starts a second reader that downloads a remote file again, so it
   * is asked for only when the viewer shows subtitles earlier. One extra
   * second covers the drain tick. Returns the delay and the advance.
   */
  public fun cueReach(seconds: Double): Pair<Double, Double> {
    val value = normalize(seconds)
    if (value > 0) return (value + 1) to 0.0
    if (value < 0) return 0.0 to (-value + 1)
    return 0.0 to 0.0
  }

  // swift's rounded() rounds half away from zero; kotlin's round() rounds half to even.
  private fun swiftRound(value: Double): Double = if (value < 0) -floor(-value + 0.5) else floor(value + 0.5)
}
