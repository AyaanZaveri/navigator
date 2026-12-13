package app.navigator.core.player

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Seek-bar and chapter preview rules, ported from `mobile/lib/playback-preview.ts`,
 * `scrub-preview.ts` and `chapter-previews.ts`.
 */
public object PreviewPlanning {
  /** The seek bar sends at most one target in this many seconds. */
  public const val coalesceSeconds: Double = 0.06

  /** A finger resting this long away from the running read gets its own read. */
  public val rest: Duration = 120.milliseconds

  /** Preview frames are decoded at most this wide. */
  public const val maxFrameWidth: Int = 320

  /** Wider buckets for long titles, so back-and-forth scrubbing hits the cache. */
  public fun scrubStep(duration: Double): Int {
    if (!duration.isFinite() || duration <= 0) return 1
    if (duration >= 4 * 3600) return 10
    if (duration >= 2 * 3600) return 5
    if (duration >= 3600) return 3
    if (duration >= 1800) return 2
    return 1
  }

  /**
   * A scrub time quantized to its bucket, never the end frame. Exact
   * requests (chapters) keep millisecond precision to avoid scene cuts.
   */
  public fun previewTime(time: Double, duration: Double, exact: Boolean = false, step: Int = 1): Double? {
    if (!time.isFinite() || time < 0 || !duration.isFinite() || duration <= 0) return null
    if (exact) {
      val last = max(0.0, floor((duration - 0.1) * 1000))
      return min(swiftRound(time * 1000), last) / 1000
    }
    val bucket = max(1, step).toDouble()
    val last = max(0.0, floor(duration - 0.1))
    return min(swiftRound(time / bucket) * bucket, last)
  }

  /**
   * How far from the finger a cached picture may be and still show while
   * the exact one loads: 10 seconds or three buckets, whichever is larger.
   */
  public fun nearbyDistance(step: Int): Double = max(10.0, step.toDouble() * 3)

  /** A frame and the time it shows. */
  public data class TimedFrame<T>(val time: Double, val frame: T)

  /**
   * Keep the closest eligible frame. A late result must not displace a
   * closer frame or appear after the finger moved far away.
   */
  public fun <T> nearest(current: TimedFrame<T>?, candidate: TimedFrame<T>?, target: Double, maxDistance: Double): TimedFrame<T>? {
    val currentDistance = current?.let { abs(it.time - target) } ?: Double.POSITIVE_INFINITY
    val candidateDistance = candidate?.let { abs(it.time - target) } ?: Double.POSITIVE_INFINITY
    if (currentDistance <= maxDistance && currentDistance <= candidateDistance) return current
    return if (candidateDistance <= maxDistance) candidate else null
  }

  /** A chapter's start and end. Each chapter ends where the next starts. */
  public data class ChapterSpan(val start: Double, val end: Double)

  public fun chapterSpans(starts: List<Double>, duration: Double): List<ChapterSpan> =
    starts.mapIndexed { index, start ->
      val next = starts.getOrNull(index + 1)
      val end = next?.takeIf { it > start } ?: duration
      ChapterSpan(start, max(start, end))
    }

  /**
   * The times web tries for a chapter image, in order: a little after the
   * start, because the first frame is often black or a fade, then the start.
   */
  public fun chapterSampleTimes(span: ChapterSpan): List<Double> {
    val length = span.end - span.start
    return listOf(
      span.start + min(2.0, length / 2),
      span.start + min(4.0, length * 0.75),
      span.start + min(7.0, length * 0.9),
      span.start,
    )
  }

  /**
   * True when at least 98% of a frame is black, so a chapter image skips it.
   * `pixels` are ARGB, row by row, as `Bitmap.getPixels` returns them. The
   * frame is sampled down to 32 by 18, as the Swift version draws it.
   */
  public fun isMostlyBlack(pixels: IntArray, width: Int, height: Int): Boolean {
    if (width <= 0 || height <= 0 || pixels.size < width * height) return false
    val sampleWidth = 32
    val sampleHeight = 18
    var dark = 0
    for (y in 0 until sampleHeight) {
      val sourceY = min(height - 1, ((y + 0.5) * height / sampleHeight).toInt())
      for (x in 0 until sampleWidth) {
        val sourceX = min(width - 1, ((x + 0.5) * width / sampleWidth).toInt())
        val pixel = pixels[sourceY * width + sourceX]
        // premultiplied, like the swift bitmap context: a transparent pixel counts as black.
        val alpha = ((pixel ushr 24) and 0xFF) / 255.0
        val red = ((pixel shr 16) and 0xFF) * alpha
        val green = ((pixel shr 8) and 0xFF) * alpha
        val blue = (pixel and 0xFF) * alpha
        val luma = 0.2126 * red + 0.7152 * green + 0.0722 * blue
        if (luma < 16) dark += 1
      }
    }
    return dark.toDouble() >= (sampleWidth * sampleHeight).toDouble() * 0.98
  }

  // swift's rounded() rounds half away from zero; kotlin's round() rounds half to even.
  private fun swiftRound(value: Double): Double = if (value < 0) -floor(-value + 0.5) else floor(value + 0.5)
}
