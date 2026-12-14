package app.navigator.ui.ask

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * A light tick each time a piece of a reply or a result card animates in,
 * so the answer can be felt as it writes itself. Pieces can stream faster
 * than a tick can be told apart, so a reveal within [gapMillis] of the last
 * tick stays quiet. Kept free of compose so jvm tests cover it.
 */
internal class AskRevealTicks(
  private val gapMillis: Long = GAP_MILLIS,
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
  private val play: () -> Unit,
) {
  private var last: Long? = null

  /** Plays a tick for one reveal, unless the last tick was too recent. */
  fun reveal() {
    val now = clock()
    val previous = last
    if (previous != null && now - previous < gapMillis) return
    last = now
    play()
  }

  companion object {
    // about the shortest gap at which two frequent ticks still read as two
    const val GAP_MILLIS: Long = 70
  }
}

/**
 * The live conversation's reveal ticks. Null outside it, so previews and
 * tests of the transcript play nothing.
 */
internal val LocalAskRevealTicks = staticCompositionLocalOf<AskRevealTicks?> { null }
