package app.navigator.core.player

import app.navigator.core.Size
import java.time.Instant
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A chapter start and its title, as engines and the server report them. */
public data class PlayerChapter(
  val title: String,
  /** Start in seconds on the playback clock. */
  val time: Double,
  /** A server-rendered chapter image, when the server has one. */
  val imageURL: String? = null,
)

/** Timeline and transport rules, ported from `mobile/lib/player-presentation.ts`. */
public object PlayerTimelineMath {
  public const val seekStep: Double = 10.0
  public val autoHideDelay: Duration = 5.seconds

  // apple's default avkit speeds; the quarter steps 0.75 and 1.75 added rows without a clear use
  public val speeds: List<Double> = listOf(0.5, 1.0, 1.25, 1.5, 2.0)
  public const val timeGap: Double = 8.0

  public fun clampSeekTime(time: Double, duration: Double): Double? {
    if (!duration.isFinite() || duration <= 0 || !time.isFinite()) return null
    return min(max(0.0, duration - 0.1), max(0.0, time))
  }

  public fun seekByDelta(currentTime: Double, delta: Double, duration: Double): Double? {
    if (!currentTime.isFinite()) return null
    return clampSeekTime(currentTime + delta, duration)
  }

  /** The time at a fraction of the bar. Never the very end, which would end playback. */
  public fun seekTarget(duration: Double, fraction: Double): Double? {
    if (!duration.isFinite() || duration <= 0 || !fraction.isFinite()) return null
    return min(max(0.0, duration - 0.1), duration * max(0.0, min(1.0, fraction)))
  }

  public fun activeChapterIndex(chapters: List<PlayerChapter>, currentTime: Double): Int? {
    if (chapters.isEmpty() || !currentTime.isFinite()) return null
    var active: Int? = null
    for ((index, chapter) in chapters.withIndex()) {
      if (chapter.time <= currentTime + 0.25) active = index else break
    }
    return active
  }

  /**
   * Timeline fractions of the chapter notches. Chapters at the very ends
   * get no notch, so they give no scrub tick either.
   */
  public fun chapterMarks(chapters: List<PlayerChapter>, duration: Double): List<Double> {
    if (duration <= 0 || chapters.size <= 1) return emptyList()
    return chapters
      .map { it.time / duration }
      .filter { it > 0.015 && it < 0.985 }
      .sorted()
  }

  /** How many notches lie at or before the finger. A change is a crossing. */
  public fun chapterSegment(fraction: Double, marks: List<Double>): Int {
    var segment = 0
    for (mark in marks) {
      if (fraction < mark) break
      segment += 1
    }
    return segment
  }

  public data class AutoHideInput(
    val firstFrame: Boolean,
    val isPlaying: Boolean,
    val ended: Boolean,
    val failed: Boolean,
    val isBuffering: Boolean,
    val isScrubbing: Boolean,
    val hasOpenPanel: Boolean,
    val isSpeedBoost: Boolean,
  )

  /** Controls hide after five seconds of uninterrupted playback only. */
  public fun shouldAutoHide(state: AutoHideInput): Boolean =
    state.firstFrame && state.isPlaying && !state.ended && !state.failed &&
      !state.isBuffering && !state.isScrubbing && !state.hasOpenPanel && !state.isSpeedBoost

  public enum class TapZone {
    backward,
    center,
    forward,
  }

  /** Double taps on the outer thirds seek; the middle toggles playback. */
  public fun doubleTapZone(x: Double, width: Double): TapZone {
    if (!x.isFinite() || !width.isFinite() || width <= 0) return TapZone.center
    val ratio = x / width
    if (ratio <= 0.32) return TapZone.backward
    if (ratio >= 0.68) return TapZone.forward
    return TapZone.center
  }

  /**
   * Fit the extracted frame inside a responsive preview envelope: up to
   * 320 points wide and a third of the window high.
   */
  public fun scrubPreviewSize(trackWidth: Double, windowHeight: Double, frameWidth: Double, frameHeight: Double): Size {
    val ratio = if (frameWidth > 0 && frameHeight > 0) frameWidth / frameHeight else 16.0 / 9.0
    val maxWidth = max(0.0, min(trackWidth, max(208.0, min(320.0, trackWidth * 0.4))))
    val maxHeight = max(0.0, windowHeight / 3)
    val width = min(maxWidth, maxHeight * ratio)
    return Size(width, width / ratio)
  }

  /** Leading offset of the preview, clamped inside the timeline edges by [inset]. */
  public fun scrubTooltipOffset(
    fraction: Double,
    trackWidth: Double,
    tooltipWidth: Double,
    inset: Double = 0.0,
  ): Double {
    if (!trackWidth.isFinite() || trackWidth <= 0) return 0.0
    val clamped = max(0.0, min(1.0, if (fraction.isFinite()) fraction else 0.0))
    val width = max(0.0, tooltipWidth)
    val edge = min(max(0.0, inset), max(0.0, (trackWidth - width) / 2))
    val half = width / 2
    val center = clamped * trackWidth
    val minCenter = edge + half
    val maxCenter = max(minCenter, trackWidth - edge - half)
    return max(minCenter, min(maxCenter, center)) - half
  }

  /** The `Ends at 9:41 PM` line, at the current speed. */
  public fun endTime(currentTime: Double, duration: Double, now: Instant = Instant.now(), rate: Double = 1.0): Instant? {
    if (!duration.isFinite() || duration <= 0 || !currentTime.isFinite() || currentTime < 0) return null
    val speed = if (rate.isFinite() && rate > 0) rate else 1.0
    val seconds = max(0.0, (duration - currentTime) / speed)
    return now.plusMillis((seconds * 1000).roundToLong())
  }

  /** `1×`, `1.25×`, the speed menu's labels. */
  public fun speedLabel(rate: Double): String {
    val text = if (rate == Math.rint(rate)) rate.toLong().toString() else rate.toString()
    return "$text×"
  }
}
