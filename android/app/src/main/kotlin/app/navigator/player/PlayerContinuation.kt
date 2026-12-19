package app.navigator.player

import app.navigator.core.MediaItem
import app.navigator.core.PlaybackSession
import app.navigator.core.SkipSegment
import app.navigator.core.StillWatching
import app.navigator.core.StillWatchingPreset
import app.navigator.core.player.PlayerContinuationMath
import kotlin.math.max

// State shared by the skip pill, the Up Next card and the move to the next
// episode. Plan: apple/docs/skip-and-next-episode.md, section 3.

/**
 * One stay in the player, across the episodes it moves through. The
 * screen keeps it while each `PlayerModel` plays one item.
 */
class PlayerRun(preset: StillWatchingPreset) {
  // parity: player.still-watching
  /** Counts automatic advances and the time since the last input. */
  val stillWatching: StillWatching = StillWatching(preset = preset)

  /**
   * The server's "Play next episode automatically" setting, read once per
   * stay: Settings cannot change it while the player is open.
   */
  var autoplay: Boolean? = null
}

/** The next episode, with whatever was loaded for it ahead of time. */
data class PreparedEpisode(
  val item: MediaItem,
  /** The version to play, or null for the server's default. */
  val mediaSourceID: String? = null,
  /** The version that was playing, to match by name or technical line. */
  val match: PlayerContinuationMath.Version? = null,
  /** True once `mediaSourceID` has been matched against `match`. */
  val versionResolved: Boolean = false,
  /** A session asked for with the direct play device profile. */
  val session: PlaybackSession? = null,
  val segments: List<SkipSegment>? = null,
)

/** What the Up Next card shows. */
enum class UpNextPhase {
  hidden,

  /** From the card time: a countdown when autoplay is on. */
  offered,

  /** "Watch credits" or "Cancel". Seeking back before the card time brings it back. */
  dismissed,

  /** The file ended: a 5 s countdown runs once more. */
  ended,

  /** The still watching check: no countdown. */
  stillWatching,

  /** The next episode is opening. */
  advancing,
  ;

  val showsCard: Boolean
    get() = this == offered || this == ended || this == stillWatching
}

/**
 * A countdown that can pause. `remaining` is the time left at `anchor`, a
 * monotonic time in seconds (the model's clock).
 */
data class PlayerCountdown(
  val total: Double,
  val remaining: Double,
  val anchor: Double,
  val running: Boolean,
) {
  fun remaining(at: Double): Double = if (running) remaining - (at - anchor) else remaining

  fun fraction(at: Double): Double = PlayerContinuationMath.countdownFraction(remaining = remaining(at), total = total)

  /** The same countdown, rebased at `at`, running or not. */
  fun setting(running: Boolean, at: Double): PlayerCountdown =
    PlayerCountdown(total = total, remaining = max(0.0, remaining(at)), anchor = at, running = running)
}

/** The skip pill's content: a segment to skip, or one to take back. */
data class SkipPrompt(
  val segment: SkipSegment,
  val undo: Boolean,
)

/** The pill's identifier suffix, shared with the Swift accessibility IDs (`player-skip-intro`). */
val SkipSegment.Kind.identifier: String
  get() = if (this == SkipSegment.Kind.commercial) "ad" else rawValue

/** "S1 E3 · Title", or the name alone. */
val MediaItem.upNextLine: String
  get() = episodeCode?.let { "$it · $name" } ?: name
