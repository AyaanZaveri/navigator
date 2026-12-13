package app.navigator.ui.home

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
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
    copyOffsets[index] = if (fraction < 0.2) {
      offsets[index] * (1 - fraction / 0.2)
    } else {
      side * (1 - (fraction - 0.2) / 0.8)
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

    /**
     * The composition for a looping pager at [position] (page plus offset
     * fraction). The Swift carousel tracks its own pan; on Android the
     * pager owns the drag and fling, and this maps its position onto the
     * same crossfade: the leaving slide's copy drifts out toward the start
     * while the next one drifts in from the end, with the same magnetic
     * pull toward the nearer slide.
     */
    fun pager(count: Int, position: Double): HeroFrame {
      if (count <= 1) return HeroFrame(count, 0)
      val lower = floor(position)
      val fraction = HeroMotion.magnetic(position - lower)
      val from = HeroLoop.index(lower.toInt(), count)
      val to = HeroLoop.index(lower.toInt() + 1, count)
      val weights = List(count) {
        when (it) {
          from -> 1 - fraction
          to -> fraction
          else -> 0.0
        }
      }
      val offsets = List(count) {
        when (it) {
          from -> -fraction
          to -> 1 - fraction
          else -> 0.0
        }
      }
      return HeroFrame(weights, offsets)
    }
  }
}

/** Curves and thresholds from `HeroMotion` in `HeroMotion.swift`. */
object HeroMotion {
  /** Pulls a crossfade toward the nearer slide in its middle stretch, so a slow drag feels detented. */
  fun magnetic(progress: Double): Double {
    val magnitude = abs(progress)
    if (magnitude <= 0.2 || magnitude >= 0.8) return progress
    val position = (magnitude - 0.2) / 0.6
    val envelope = sin(PI * position)
    val nudge = -0.07 * sin(2 * PI * position) * envelope * envelope
    return if (progress < 0) -(magnitude + nudge) else magnitude + nudge
  }

  /** Drag progress with resistance past 72% of the width. */
  fun drag(progress: Double): Double {
    val excess = abs(progress) - 0.72
    if (excess <= 0) return magnetic(progress)
    val resisted = 0.72 + excess / (1 + excess / 0.18)
    return magnetic(if (progress < 0) -resisted else resisted)
  }

  /** The settle curve for taps and scrubs: the app's ease-out, solved for x. */
  fun easeOut(progress: Double): Double {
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
   * The slide a released swipe lands on: one step when the drag passed a
   * third of the width, or would with 150ms more of its velocity.
   */
  fun direction(distance: Double, velocity: Double): Int {
    val projected = if (abs(distance) >= 0.33) distance else distance + velocity * 0.15
    if (projected >= 0.33) return 1
    if (projected <= -0.33) return -1
    return 0
  }

  /** The share of the width a swipe must pass to change slide, for the pager's snap. */
  const val swipeThreshold: Float = 0.33f

  /** A swipe settles over 330ms, a dot tap over 220ms and a scrub release over 150ms. */
  const val swipeSettleMillis: Int = 330
  const val tapSettleMillis: Int = 220
  const val scrubSettleMillis: Int = 150
}

/**
 * Page math for the looping hero pager. Swift wraps the slide index
 * (`wrapped(selected + 1)`); a pager cannot wrap, so it gets many laps of
 * the slides and starts in the middle, where no one swipes to either end.
 */
object HeroLoop {
  /** Laps of the slides the pager holds. */
  const val laps: Int = 2_000

  fun pageCount(count: Int): Int = if (count > 1) count * laps else count

  /** The middle page that shows slide [index]. */
  fun startPage(count: Int, index: Int = 0): Int = if (count > 1) (laps / 2) * count + index.coerceIn(0, count - 1) else 0

  /** The slide a page shows. */
  fun index(page: Int, count: Int): Int = if (count <= 0) 0 else Math.floorMod(page, count)

  /**
   * The page for slide [index] in the lap of [fromPage]. A dot tap moves within
   * the lap, as Swift settles toward the dot's side (`index > selected`).
   */
  fun page(index: Int, fromPage: Int, count: Int): Int = fromPage + (index - index(fromPage, count))

  /** The current slide and its neighbors, which stay composed so a swipe lands on loaded artwork. */
  fun neighbors(index: Int, count: Int): Set<Int> =
    if (count <= 0) emptySet() else setOf(index(index, count), index(index - 1, count), index(index + 1, count))

  /** Every slide in order from [index], so prefetch reaches the current slide first. */
  fun order(index: Int, count: Int): List<Int> = List(count) { index(index + it, count) }
}
