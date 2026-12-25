package app.navigator.core

import java.time.Instant
import java.time.temporal.ChronoUnit

// many channels have no guide data. an empty space where the program's bar
// goes looks broken, and a made-up program would be a lie, so the bar shows
// what is known for sure: how far back the viewer can go.

/** The part of a channel the viewer can go back over, for a bar when the guide has no program. */
public data class LiveRewind(
  /** The broadcast time of the oldest picture, to the minute. */
  val start: Instant,
  /** Where the picture on screen is, from 0 (the oldest) to 1 (live). */
  val progress: Float,
) {
  public companion object {
    /**
     * [range] and [position] are on the player's clock, in seconds. Null when
     * the channel cannot go back. The distance from live rises and falls with
     * each segment, so the bar is full until the viewer [isBehind].
     */
    public fun of(
      range: ClosedFloatingPointRange<Double>?,
      position: Double,
      secondsBehindLive: Double,
      isBehind: Boolean,
      now: Instant,
    ): LiveRewind? {
      if (range == null || !range.start.isFinite() || !position.isFinite() || !secondsBehindLive.isFinite()) return null
      val watched = maxOf(0.0, position - range.start)
      val behind = maxOf(0.0, secondsBehindLive)
      val start = now.minusMillis(((watched + behind) * 1000).toLong()).truncatedTo(ChronoUnit.MINUTES)
      // a thousandth is less than a pixel of the bar.
      val progress = if (!isBehind || watched + behind <= 0) 1f else Math.round(watched / (watched + behind) * 1000) / 1000f
      return LiveRewind(start, progress)
    }
  }
}
