package app.navigator.ui.home

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The hero composition on screen, ported from `HeroFrame` in
 * `HeroMotion.swift`: per slide, the artwork weight, the copy's horizontal
 * offset (in slide widths of copy travel) and the copy weight.
 *
 * Gesture targets and the composition presented on screen have separate
 * clocks. An interrupted settle starts from the last displayed composition.
 */
data class HeroFrame(
  val weights: List<Double>,
  val offsets: List<Double>,
  val copyWeights: List<Double> = weights,
) {
  /** One slide shown whole. */
  constructor(count: Int, selected: Int) : this(
    weights = List(count) { if (it == selected) 1.0 else 0.0 },
    offsets = List(count) { 0.0 },
  )

  /**
   * The opacity for slide [index] when the slides draw in index order, each
   * over the ones before it, so the stack adds up to the weighted mix.
   */
  fun artworkOpacity(index: Int): Double {
    val weight = weights[index]
    if (weight <= 0) return 0.0
    var sum = 0.0
    for (i in 0..index) sum += weights[i]
    return weight / sum
  }

  /** The composition [fraction] of the way from this one to slide [index], arriving from [side]. */
  fun toward(index: Int, side: Double, fraction: Double): HeroFrame {
    val reenters = copyWeights[index] > 0 && offsets[index] * side < 0
    val nextWeights = weights.map { it * (1 - fraction) }.toMutableList()
    nextWeights[index] += fraction
    val nextCopyWeights = copyWeights.map { it * (1 - fraction) }.toMutableList()
    nextCopyWeights[index] += fraction
    val nextOffsets = offsets.indices.map { slide ->
      val start = if (copyWeights[slide] > 0) offsets[slide] else if (slide == index) side else -side
      val end = if (slide == index) 0.0 else -side
      start + (end - start) * fraction
    }
    if (!reenters) return HeroFrame(nextWeights, nextOffsets, nextCopyWeights)
    val copyOffsets = nextOffsets.toMutableList()
    // as `blendCopyOffsets` in mobile/lib/hero-carousel.ts: the copy keeps
    // leaving toward the far side until it is hidden, then enters from [side].
    copyOffsets[index] = when {
      fraction >= 1 -> 0.0
      fraction < 0.2 -> offsets[index] + (-side - offsets[index]) * (fraction / 0.2)
      else -> side * (1 - (fraction - 0.2) / 0.8)
    }
    nextCopyWeights[index] = if (fraction < 0.2) {
      copyWeights[index] * (1 - fraction / 0.2)
    } else {
      (fraction - 0.2) / 0.8
    }
    // only the copy re-enters. artwork and dots keep the original mix.
    return HeroFrame(nextWeights, copyOffsets, nextCopyWeights)
  }

  /** Slides that draw anything in this composition. */
  val visibleSlides: Set<Int>
    get() = weights.indices.filterTo(HashSet()) { weights[it] > 0 || copyWeights[it] > 0 }

  /** The slide with the most artwork weight, the first one on a tie (`dominantSlide`). */
  val dominant: Int
    get() {
      var best = 0
      for (i in weights.indices) if (weights[i] > weights[best]) best = i
      return best
    }

  companion object {
    /**
     * The rail mix under the finger. With [ready], the blend uses only the
     * nearest ready slide on each side, so the artwork never waits for a
     * slide that has not loaded. The dots pass no [ready] and stay under the
     * finger.
     */
    fun rail(count: Int, position: Double, ready: Set<Int>? = null, fallback: Int = 0): HeroFrame {
      val lower = floor(position)
      val biased = lower + HeroMotion.magnetic(position - lower)
      var before = floor(biased).toInt()
      var after = ceil(biased).toInt()
      if (ready != null) {
        while (before >= 0 && before !in ready) before -= 1
        while (after < count && after !in ready) after += 1
      }
      val weights = when {
        before < 0 && after >= count -> HeroFrame(count, fallback).weights
        before < 0 || after >= count || before == after -> HeroFrame(count, if (before < 0) after else before).weights
        else -> {
          val fraction = (biased - before) / (after - before)
          List(count) { if (it == before) 1 - fraction else if (it == after) fraction else 0.0 }
        }
      }
      val offsets = weights.mapIndexed { index, weight -> (if (index < biased) -1.0 else 1.0) * (1 - weight) }
      return HeroFrame(weights, offsets)
    }
  }
}

/**
 * Curves and thresholds for the hero swipe, ported from
 * `mobile/lib/hero-carousel.ts` (the Expo Android app) and `HeroMotion.swift`.
 * Progress is in slides: positive advances, and one swipe moves at most one
 * slide.
 */
object HeroMotion {
  /**
   * The finger travel, as a share of the hero width, that moves one whole
   * slide on Android (`swipeDistance = width * 0.65` in use-hero-carousel.ts).
   */
  const val swipeDistance: Float = 0.65f

  /** Pulls a crossfade toward the nearer slide in its middle stretch, so a slow drag feels detented. */
  fun magnetic(progress: Double): Double {
    val magnitude = abs(progress)
    if (magnitude <= 0.2 || magnitude >= 0.8) return progress
    val position = (magnitude - 0.2) / 0.6
    val envelope = sin(PI * position)
    val nudge = -0.07 * sin(2 * PI * position) * envelope * envelope
    return if (progress < 0) -(magnitude + nudge) else magnitude + nudge
  }

  /** The release progress: finger travel over the swipe distance, capped at one slide (`dragProgress`). */
  fun dragProgress(translation: Double, distance: Double): Double = (translation / max(1.0, distance)).coerceIn(-1.0, 1.0)

  /**
   * The progress under the finger: 1:1 for most of the drag, with resistance
   * past 72% (`visualDragProgress`). Even a huge one-frame flick stops short
   * of the next slide, so the release always has visible motion left.
   */
  fun resist(progress: Double): Double {
    val excess = abs(progress) - 0.72
    if (excess <= 0) return progress
    val resisted = 0.72 + excess / (1 + excess / 0.18)
    return if (progress < 0) -resisted else resisted
  }

  /** The presented drag progress: [resist] and then the [magnetic] notch. */
  fun drag(progress: Double): Double = magnetic(resist(progress))

  /** The settle curve for taps and scrubs: the app's ease-out, solved for x. */
  fun easeOut(progress: Double): Double {
    if (progress <= 0) return 0.0
    if (progress >= 1) return 1.0
    var low = 0.0
    var high = 1.0
    repeat(14) {
      val t = (low + high) / 2
      val inverse = 1 - t
      val x = 3 * inverse * inverse * t * 0.23 + 3 * inverse * t * t * 0.32 + t * t * t
      if (x < progress) low = t else high = t
    }
    return 1 - (1 - (low + high) / 2).pow(3)
  }

  /**
   * The slide a released swipe lands on, from normalized [distance] (finger
   * travel over the swipe distance) and [velocity] (the same, per second).
   * A third of the way commits; otherwise 150ms more of the release velocity
   * must get there (`snapDirection`). A committed distance wins over a brief
   * opposite velocity at the end of a fast flick.
   */
  fun direction(distance: Double, velocity: Double): Int {
    if (distance >= 0.33) return 1
    if (distance <= -0.33) return -1
    val projected = distance + velocity * 0.15
    if (projected >= 0.33) return 1
    if (projected <= -0.33) return -1
    return 0
  }

  /**
   * The slide the presented midpoint points at during a drag. It ticks at
   * half way and keeps a small return margin, so finger jitter around 50%
   * does not tick twice (`swipeDetentIndex`).
   */
  fun swipeDetent(progress: Double, anchor: Int, backward: Int, forward: Int, previous: Int): Int {
    val target = if (progress < 0) backward else forward
    val threshold = if (previous == target) 0.46 else 0.5
    return if (abs(progress) >= threshold) target else anchor
  }

  /** The dot the rail last ticked on: a tick waits for the next dot center, not the midpoint (`railDetentIndex`). */
  fun railDetent(position: Double, previous: Int): Int =
    if (position >= previous) floor(position).toInt() else ceil(position).toInt()

  /** The rail position under [x]: dot centers sit on whole numbers and the ends clamp (`railProgress`). */
  fun railPosition(x: Double, padding: Double, step: Double, count: Int, rtl: Boolean): Double {
    val last = max(0, count - 1).toDouble()
    val position = ((x - padding) / step - 0.5).coerceIn(0.0, last)
    return if (rtl) last - position else position
  }

  /**
   * A released swipe's starting speed for [swipeSettle]: the release velocity
   * in slides per second, scaled up by how little of the destination was
   * already showing, and capped at 2.5.
   */
  fun settleVelocity(velocity: Double, shown: Double): Double = (velocity / max(0.25, 1 - shown)).coerceIn(0.0, 2.5)

  /**
   * The critically damped, velocity-aware swipe settle (omega 22) at
   * [elapsed] milliseconds, normalized so it lands exactly on 1 at
   * [swipeSettleMillis] with no overshoot clamp (`swipeSettleProgress`).
   */
  fun swipeSettle(elapsed: Double, velocity: Double): Double {
    if (elapsed <= 0) return 0.0
    if (elapsed >= swipeSettleMillis) return 1.0
    val start = velocity.coerceIn(0.0, 2.5)
    val omega = 22.0
    val t = elapsed / 1000
    val end = swipeSettleMillis / 1000.0
    val position = 1 - (1 + (omega - start) * t) * exp(-omega * t)
    val final = 1 - (1 + (omega - start) * end) * exp(-omega * end)
    return (position / final).coerceIn(0.0, 1.0)
  }

  /** A swipe settles over 330ms, a dot tap over 220ms and a scrub release over 150ms. */
  const val swipeSettleMillis: Int = 330
  const val tapSettleMillis: Int = 220
  const val scrubSettleMillis: Int = 150
}

/**
 * Where a swipe or settle blends from, as `Blend` in use-hero-carousel.ts:
 * the composition shown when it began, the slide it started on, the slides
 * on either side, and the side a settle arrives from (0 while dragging).
 */
data class HeroBlend(
  val from: HeroFrame,
  val anchor: Int,
  val backward: Int,
  val forward: Int,
  val settleSide: Double = 0.0,
) {
  /** The composition at signed [progress] toward [backward] or [forward]. */
  fun frame(progress: Double): HeroFrame {
    val target = if (progress < 0) backward else forward
    val side = if (settleSide != 0.0) settleSide else if (progress < 0) -1.0 else 1.0
    return from.toward(target, side, min(1.0, abs(progress)))
  }

  companion object {
    /** One slide at rest. */
    fun rest(index: Int, count: Int): HeroBlend = HeroBlend(HeroFrame(count, index), index, index, index)

    /**
     * A drag that starts from the composition on screen. A drag that catches
     * an unfinished settle pages from that settle's destination, so a second
     * quick flick moves on from it instead of from the slide it left.
     */
    fun drag(visible: HeroFrame, previous: HeroBlend, count: Int, fromRail: Boolean = false): HeroBlend {
      val anchor = if (!fromRail && previous.settleSide != 0.0) previous.anchor else visible.dominant
      return HeroBlend(visible, anchor, HeroLoop.index(anchor - 1, count), HeroLoop.index(anchor + 1, count))
    }
  }
}

/** Slide math for the hero, which wraps from the last slide to the first (`carouselIndex`). */
object HeroLoop {
  /** The slide [index] lands on once it wraps. */
  fun index(index: Int, count: Int): Int = if (count <= 0) 0 else Math.floorMod(index, count)

  /** The current slide and its neighbors, which stay composed so a swipe lands on loaded artwork. */
  fun neighbors(index: Int, count: Int): Set<Int> =
    if (count <= 0) emptySet() else setOf(index(index, count), index(index - 1, count), index(index + 1, count))

  /** Every slide in order from [index], so prefetch reaches the current slide first. */
  fun order(index: Int, count: Int): List<Int> = List(count) { index(index + it, count) }
}
