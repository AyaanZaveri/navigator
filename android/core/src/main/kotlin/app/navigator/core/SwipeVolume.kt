package app.navigator.core

import kotlin.math.abs

/**
 * Where a volume swipe in the player goes: to the system volume, or to the
 * player's own when the audio output does not follow the system volume.
 *
 * Most outputs follow it. Some Bluetooth speakers, car systems and TVs keep
 * a volume of their own, and the system then drops the change without an
 * error, so the bar moved and the sound did not. The player can still play
 * quieter by itself, so the swipe turns that down instead.
 */
data class SwipeVolume(
  /** The player's own volume, 0 to 1. Always 1 while the output follows the system. */
  val gain: Double = 1.0,
  /** Whether the output keeps its own volume, so only the player's can change. */
  val usesPlayer: Boolean = false,
) {
  /** What the viewer hears, 0 to 1, for a system volume of [system]. */
  fun heard(system: Double): Double = system * gain

  /** Takes the volume the swipe asks for. While [usesPlayer] is false it goes to the system and nothing changes here. */
  fun ask(wanted: Double, system: Double): SwipeVolume {
    if (!usesPlayer) return this
    // the player can only play quieter than the output, never louder.
    return copy(gain = if (system > 0) (wanted / system).coerceIn(0.0, 1.0) else 1.0)
  }

  /**
   * Checks a change once the system had time to follow it. [before] is the
   * system volume when it was asked, [system] is now. When the output did
   * not follow, the player's own volume takes over.
   */
  fun settle(wanted: Double, before: Double, system: Double): SwipeVolume {
    if (usesPlayer || abs(system - before) >= MOVED) return this
    // a refused raise is a safety limit, and the player cannot add sound to pass it.
    if (system - wanted <= TOLERANCE) return this
    return useThePlayer(wanted, system)
  }

  /** The output says itself that it has no volume to set. */
  fun useThePlayer(wanted: Double, system: Double): SwipeVolume = copy(usesPlayer = true).ask(wanted, system)

  /** Another output may follow the system, so the swipe tries it first again. */
  fun outputChanged(): SwipeVolume = SwipeVolume()

  companion object {
    /** How long the system gets to follow a change before its silence counts as a no. */
    const val SETTLE_MILLIS: Long = 600

    /** A gap this small can be one step of a coarse output, which is no refusal. */
    private const val TOLERANCE = 0.1

    /** A smaller change than this is noise, not the system following. */
    private const val MOVED = 0.005
  }
}
