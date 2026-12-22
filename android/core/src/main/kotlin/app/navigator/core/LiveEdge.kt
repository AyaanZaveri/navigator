package app.navigator.core

// the distance from live is no use by itself. a stream arrives in segments of
// up to ten seconds, so it rises and falls all the time, and a button that
// follows it blinks. what counts is what the viewer did: a jump back or a
// pause puts them behind, and only a return to live ends that.

/**
 * Decides whether the viewer is behind the broadcast.
 *
 * A Swift mutating struct, so this is a class with private setters. Use
 * `copy()` where Swift relied on value semantics.
 */
public class LiveEdge {
  public var isBehind: Boolean = false
    private set

  /** The farthest from live the stream sits when nobody touched it. */
  private var usual = 0.0
  private var distance = 0.0
  private var paused = 0.0
  private var drifting = 0.0
  private var played = 0.0
  private var lastTime: Double? = null

  /** Call a few times a second with the system uptime. All times are seconds. */
  public fun update(distance: Double, playing: Boolean, buffering: Boolean, at: Double) {
    val elapsed = minOf(1.0, maxOf(0.0, at - (lastTime ?: at)))
    lastTime = at
    val before = this.distance
    this.distance = distance
    if (isBehind) {
      // live moves on and playback follows, so the distance never falls
      // at once unless the engine itself went back to live.
      if (before - distance >= 8 && distance <= usual) returnedToLive()
      return
    }
    if (!playing || buffering) {
      if (!playing) paused += elapsed
      if (paused >= pause) isBehind = true
      return
    }
    played += elapsed
    if (played < settle || distance < usual + drift) {
      usual = maxOf(usual, distance)
      drifting = 0.0
    } else {
      drifting += elapsed
      if (drifting >= driftHold) isBehind = true
    }
  }

  public fun jumpedBack() {
    isBehind = true
  }

  public fun returnedToLive() {
    isBehind = false
    paused = 0.0
    drifting = 0.0
  }

  /** Whether a jump forward reaches live, or lands too near it to matter. */
  public fun reachesLive(by: Double): Boolean = distance - by <= usual + snap

  public fun copy(): LiveEdge = LiveEdge().also {
    it.isBehind = isBehind
    it.usual = usual
    it.distance = distance
    it.paused = paused
    it.drifting = drifting
    it.played = played
    it.lastTime = lastTime
  }

  private fun state(): List<Any?> = listOf(isBehind, usual, distance, paused, drifting, played, lastTime)

  override fun equals(other: Any?): Boolean = other is LiveEdge && other.state() == state()

  override fun hashCode(): Int = state().hashCode()

  public companion object {
    /** A pause shorter than this is not worth a way back. */
    internal const val pause = 5.0

    /** A stream that stalled this far past its usual distance is behind too. */
    internal const val drift = 12.0
    internal const val driftHold = 4.0

    // a provider sends the last 20 seconds or so in one burst when a stream opens,
    // so playback starts that far from the newest byte though nobody went back.
    /** How long a stream plays before its usual distance is known. */
    internal const val settle = 10.0

    /** Landing this close to live counts as live. Nobody wants to stay two seconds behind. */
    internal const val snap = 3.0
  }
}
