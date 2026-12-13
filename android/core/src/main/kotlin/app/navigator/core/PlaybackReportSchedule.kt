package app.navigator.core

import kotlin.math.abs
import kotlin.math.min

/**
 * Decides when the player reports to the server, on the mobile app's
 * cadence: a start report with the first progress, progress every 15
 * seconds while the clock moves, at once on pause, resume and the end, and a
 * stop report when the player closes.
 *
 * A Swift mutating struct, so this is a class with private setters. Use
 * `copy()` where Swift relied on value semantics.
 */
public class PlaybackReportSchedule(resumePosition: Double? = null) {
  public enum class Event(public val rawValue: String) {
    start("start"),
    progress("progress"),
    stop("stop"),
    ;

    public companion object {
      public fun fromRawValue(raw: String): Event? = entries.firstOrNull { it.rawValue == raw }
    }
  }

  public data class Sample(
    val position: Double,
    val duration: Double,
    val ended: Boolean,
    val paused: Boolean,
  )

  /** The reports to send when the player closes, with the last position. */
  public data class Closing(val events: List<Event>, val sample: Sample)

  public val resumePosition: Double? = resumePosition?.takeIf { it > 0 && it.isFinite() }

  public var started: Boolean = false
    private set
  public var lastSample: Sample? = null
    private set
  private var lastReport: Double? = null

  /**
   * Call on every clock tick once the first frame is on screen. `now` is a
   * monotonic time in seconds. Returns the reports to send now.
   */
  public fun update(
    position: Double,
    duration: Double,
    ended: Boolean,
    paused: Boolean,
    firstFrame: Boolean,
    now: Double,
    forceProgress: Boolean = false,
  ): List<Event> {
    if (!firstFrame || !(position > 0) || !position.isFinite() || !(duration > 0) || !duration.isFinite()) return emptyList()
    // A resume seek has not landed yet; reporting now would move the
    // server's resume point back to the start.
    val resume = resumePosition
    if (resume != null && lastSample == null && position < resumeTolerance && abs(position - resume) > resumeTolerance) {
      return emptyList()
    }
    val previous = lastSample
    val sample = Sample(position = min(position, duration), duration = duration, ended = ended, paused = paused)
    lastSample = sample

    val newlyEnded = ended && previous?.ended != true
    val pauseChanged = previous?.let { it.paused != paused } ?: false
    val due = lastReport?.let { now - it >= interval } ?: true
    if (!(due || newlyEnded || ((pauseChanged || forceProgress) && started))) return emptyList()

    lastReport = now
    val reports = events(started = started, ended = ended, closed = false)
    started = !ended
    return reports
  }

  /** The reports to send when the player closes, with the last position. */
  public fun close(): Closing? {
    val sample = lastSample ?: return null
    val reports = events(started = started, ended = sample.ended, closed = true)
    started = false
    return Closing(reports, sample)
  }

  public fun copy(): PlaybackReportSchedule =
    PlaybackReportSchedule(resumePosition).also {
      it.started = started
      it.lastSample = lastSample
      it.lastReport = lastReport
    }

  override fun equals(other: Any?): Boolean =
    other is PlaybackReportSchedule &&
      other.resumePosition == resumePosition &&
      other.started == started &&
      other.lastSample == lastSample &&
      other.lastReport == lastReport

  override fun hashCode(): Int = listOf(resumePosition, started, lastSample, lastReport).hashCode()

  override fun toString(): String =
    "PlaybackReportSchedule(resumePosition=$resumePosition, started=$started, lastSample=$lastSample, lastReport=$lastReport)"

  public companion object {
    /** Seconds between progress reports while playing. */
    public const val interval: Double = 15.0

    /**
     * How far from the resume point the clock may be before it counts as
     * the resume seek still pending.
     */
    public const val resumeTolerance: Double = 5.0

    /** The reports Jellyfin expects for a moment in playback. */
    public fun events(started: Boolean, ended: Boolean, closed: Boolean): List<Event> {
      if (ended || closed) return if (started) listOf(Event.stop) else emptyList()
      return if (started) listOf(Event.progress) else listOf(Event.start, Event.progress)
    }
  }
}
