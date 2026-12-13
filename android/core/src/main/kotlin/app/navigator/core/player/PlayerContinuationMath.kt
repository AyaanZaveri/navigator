package app.navigator.core.player

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pure rules for the skip pill, the Up Next card and the move to the next
 * episode. Plan: apple/docs/skip-and-next-episode.md, section 3.
 */
public object PlayerContinuationMath {
  /** With the chrome hidden, the skip pill stays this long, then fades. */
  public const val skipPillHold: Double = 8.0

  /** After an auto-skip, the pill offers Undo this long. */
  public const val undoWindow: Double = 5.0

  /**
   * The next episode loads its session, segments and artwork when the
   * Up Next card is this close (desktop `NEXT_EPISODE_PREFETCH_WINDOW`).
   */
  public const val preloadWindow: Double = 5.0 * 60

  /** ...or within this share of the runtime, whichever is shorter. */
  public const val preloadShare: Double = 0.25

  /**
   * Whether to prepare the next episode now: within 5 minutes, or 25 % of
   * the runtime, of the Up Next card, and before it.
   */
  public fun shouldPreloadNext(position: Double, duration: Double, cardTime: Double): Boolean {
    if (!position.isFinite() || !duration.isFinite() || !cardTime.isFinite() || duration <= 0 || position <= 0 || position >= duration) return false
    val end = if (cardTime > 0 && cardTime <= duration) cardTime else duration
    return end - position <= min(preloadWindow, duration * preloadShare)
  }

  /** The share of a countdown left, from 1 down to 0. */
  public fun countdownFraction(remaining: Double, total: Double): Double {
    if (total <= 0 || !remaining.isFinite()) return 0.0
    return min(1.0, max(0.0, remaining / total))
  }

  /** Whole seconds to show for a countdown: 10, 9, ... 1. */
  public fun countdownSeconds(remaining: Double): Int {
    if (!remaining.isFinite() || remaining <= 0) return 0
    return ceil(remaining).toInt()
  }

  // MARK: Versions

  /** One file version, by the fields the viewer sees. */
  public data class Version(
    val id: String,
    val title: String?,
    val technicalLine: String?,
  )

  /**
   * The next item's version that matches the one playing: the same
   * name first, then the same technical line. Null keeps the server's
   * default, also when the next item has only one version.
   */
  public fun matchingVersion(current: Version, candidates: List<Version>): String? {
    if (candidates.size <= 1) return null
    fun normalized(text: String?): String? = text?.trim()?.lowercase()?.ifEmpty { null }
    normalized(current.title)?.let { title ->
      candidates.firstOrNull { normalized(it.title) == title }?.let { return it.id }
    }
    normalized(current.technicalLine)?.let { line ->
      candidates.firstOrNull { normalized(it.technicalLine) == line }?.let { return it.id }
    }
    return null
  }

  // MARK: Test segments

  /** One range from the Debug `-NavigatorFakeSegments` launch argument. */
  public data class FakeSegment(
    val kind: String,
    val start: Double,
    val end: Double,
  )

  /**
   * Parses `intro:5-40,credits:-60`. A negative number counts from the
   * end, and a range with one number runs to the end: `credits:-60` is
   * the last minute. Entries that do not parse are left out.
   */
  public fun fakeSegments(spec: String, duration: Double): List<FakeSegment> {
    if (!duration.isFinite() || duration <= 0) return emptyList()
    fun time(text: String): Double? {
      val value = text.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
      return if (value < 0) max(0.0, duration + value) else min(duration, value)
    }
    return spec.split(",").filter { it.isNotEmpty() }.mapNotNull { entry ->
      val parts = entry.split(":", limit = 2)
      if (parts.size != 2) return@mapNotNull null
      val kind = parts[0].trim().lowercase()
      val range = parts[1].trim()
      // The separator is the first "-" that is not a number's sign.
      val dash = if (range.isEmpty()) -1 else range.indexOf('-', startIndex = 1)
      val start: Double?
      val end: Double?
      if (dash >= 0) {
        start = time(range.substring(0, dash))
        end = time(range.substring(dash + 1))
      } else {
        start = time(range)
        end = duration
      }
      if (kind.isEmpty() || start == null || end == null || end <= start) return@mapNotNull null
      FakeSegment(kind, start, end)
    }
  }
}
