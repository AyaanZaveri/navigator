package app.navigator.ui.ask

import androidx.compose.runtime.staticCompositionLocalOf
import app.navigator.core.HapticThrottle
import kotlin.time.ComparableTimeMark
import kotlin.time.TimeSource

/**
 * A light tick each time a piece of a reply or a result card animates in,
 * so the answer can be felt as it writes itself. The throttle keeps a fast
 * stream from buzzing. Kept free of compose so jvm tests cover it.
 */
internal class AskRevealTicks(
  private val clock: () -> ComparableTimeMark = { TimeSource.Monotonic.markNow() },
  private val play: () -> Unit,
) {
  private val throttle = HapticThrottle()

  /** Plays a tick for one reveal, unless the last tick was too recent. */
  fun reveal() {
    if (throttle.allows(clock())) play()
  }
}

/**
 * The live conversation's reveal ticks. Null outside it, so previews and
 * tests of the transcript play nothing.
 */
internal val LocalAskRevealTicks = staticCompositionLocalOf<AskRevealTicks?> { null }
