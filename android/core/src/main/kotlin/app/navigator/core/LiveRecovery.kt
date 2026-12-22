package app.navigator.core

/**
 * How often a broken channel is opened again before the player gives up.
 * Without a limit, a channel that is off the air would load forever.
 *
 * A Swift mutating struct, so this is a class with private state. Use
 * `copy()` where Swift relied on value semantics.
 */
public class LiveRecovery {
  private var tries = 0
  private var healthySince: Double? = null

  /** Call while the channel plays, with the system uptime in seconds. */
  public fun played(at: Double) {
    val since = healthySince
    if (since == null) {
      healthySince = at
      return
    }
    if (at - since >= healthyAfter) tries = 0
  }

  /** The wait in seconds before the next try, or null when there are none left. */
  public fun next(at: Double): Double? {
    healthySince = null
    if (tries >= delays.size) return null
    return delays[tries++]
  }

  public fun copy(): LiveRecovery = LiveRecovery().also {
    it.tries = tries
    it.healthySince = healthySince
  }

  override fun equals(other: Any?): Boolean = other is LiveRecovery && other.tries == tries && other.healthySince == healthySince

  override fun hashCode(): Int = 31 * tries + healthySince.hashCode()

  public companion object {
    // a provider that allows one connection refuses the next one until it has
    // noticed that the last one ended, and that can take over ten seconds.
    /** Tries in a row, each after a longer wait. In seconds. */
    public val delays: List<Double> = listOf(0.5, 2.0, 5.0, 10.0, 15.0)

    // some providers end every connection after 40 seconds or so. that channel works.
    /** A channel that plays this long has recovered, and gets all its tries back. In seconds. */
    public const val healthyAfter: Double = 30.0
  }
}
