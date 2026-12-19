package app.navigator.core

import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * When the player asks "Still watching?". The limits are jellyfin-web's
 * presets: short 2 episodes or 60 minutes, default 3 or 90, long 5 or 150.
 */
@Serializable
public enum class StillWatchingPreset(public val rawValue: String) {
  @SerialName("off")
  off("off"),

  @SerialName("twoEpisodes")
  twoEpisodes("twoEpisodes"),

  @SerialName("threeEpisodes")
  threeEpisodes("threeEpisodes"),

  @SerialName("fiveEpisodes")
  fiveEpisodes("fiveEpisodes"),
  ;

  /** Episodes that may advance on their own in a row. Null when off. */
  public val episodeLimit: Int?
    get() = when (this) {
      off -> null
      twoEpisodes -> 2
      threeEpisodes -> 3
      fiveEpisodes -> 5
    }

  /** Minutes without input before the check. Null when off. */
  public val minuteLimit: Int?
    get() = when (this) {
      off -> null
      twoEpisodes -> 60
      threeEpisodes -> 90
      fiveEpisodes -> 150
    }

  public val title: String
    get() = when (this) {
      off -> "Off"
      twoEpisodes -> "After 2 episodes"
      threeEpisodes -> "After 3 episodes"
      fiveEpisodes -> "After 5 episodes"
    }

  public companion object {
    public val default: StillWatchingPreset = threeEpisodes

    public fun fromRawValue(raw: String): StillWatchingPreset? = entries.firstOrNull { it.rawValue == raw }
  }
}

/**
 * Counts episodes that advanced on their own and the time since the last
 * touch, remote or keyboard input. The player checks `shouldPrompt` before
 * each automatic advance and shows "Still watching?" instead when it is
 * true. Any input resets both counts.
 *
 * A Swift mutating struct, so this is a class with private setters. Use
 * `copy()` where Swift relied on value semantics.
 */
public class StillWatching(
  public var preset: StillWatchingPreset = StillWatchingPreset.default,
  now: Instant = Instant.now(),
) {
  public var autoAdvancedCount: Int = 0
    private set
  public var lastInput: Instant = now
    private set

  /**
   * The viewer touched the screen, used the remote or the keyboard, or
   * chose to continue.
   */
  public fun recordInput(now: Instant = Instant.now()) {
    autoAdvancedCount = 0
    lastInput = now
  }

  /** The player moved to the next episode without input. */
  public fun recordAutoAdvance() {
    autoAdvancedCount += 1
  }

  /** True when the next automatic advance should ask first. */
  public fun shouldPrompt(now: Instant = Instant.now()): Boolean {
    val episodes = preset.episodeLimit ?: return false
    val minutes = preset.minuteLimit ?: return false
    val idleSeconds = java.time.Duration.between(lastInput, now).toNanos() / 1_000_000_000.0
    return autoAdvancedCount >= episodes || idleSeconds >= minutes.toDouble() * 60
  }

  public fun copy(): StillWatching =
    StillWatching(preset, lastInput).also { it.autoAdvancedCount = autoAdvancedCount }

  override fun equals(other: Any?): Boolean =
    other is StillWatching &&
      other.preset == preset &&
      other.autoAdvancedCount == autoAdvancedCount &&
      other.lastInput == lastInput

  override fun hashCode(): Int = listOf(preset, autoAdvancedCount, lastInput).hashCode()

  override fun toString(): String =
    "StillWatching(preset=$preset, autoAdvancedCount=$autoAdvancedCount, lastInput=$lastInput)"
}
