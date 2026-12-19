package app.navigator.ui.components

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Pure math for [CardSnapFlingBehavior]: UIScrollView's deceleration, and the
 * card a fling lands on. Distances are scroll deltas in px (positive moves
 * the rail forward), velocities are px/s.
 */
object CardSnapMath {
  /** UIScrollView's normal deceleration rate: velocity keeps 0.998 of itself each millisecond. */
  const val DECELERATION_RATE: Double = 0.998

  /**
   * The time constant of that decay, in seconds (about 0.5 s). A fling
   * travels velocity × [TIME_CONSTANT], so iOS's flings go about twice as
   * far as Android's spline fling and fade out over 2 to 3 seconds.
   */
  val TIME_CONSTANT: Double = -1.0 / (1000.0 * ln(DECELERATION_RATE))

  /** The shortest time constant for a landing, so a fling never stops hard. */
  const val MIN_TIME_CONSTANT: Double = 0.2

  /** The longest; slower landings use [SETTLE_STIFFNESS] instead, so they do not crawl. */
  const val MAX_TIME_CONSTANT: Double = 0.8

  /** The critically damped settle for slow releases (Compose's StiffnessLow). */
  const val SETTLE_STIFFNESS: Float = 200f

  /** Where the rail would stop with no snapping, as on iOS. */
  fun projection(velocity: Float): Float = (velocity * TIME_CONSTANT).toFloat()

  /**
   * The index to land on: the card whose aligned position is nearest to the
   * [projection], at least one card in the fling's direction once the
   * release is faster than [directionVelocity]. [delta] gives a card's
   * aligned scroll delta.
   */
  fun targetIndex(
    velocity: Float,
    directionVelocity: Float,
    count: Int,
    estimate: Int,
    delta: (Int) -> Float,
  ): Int {
    if (count <= 0) return 0
    val projected = projection(velocity)
    var index = estimate.coerceIn(0, count - 1)
    // the estimate uses an average stride, so walk to the true nearest card.
    while (index + 1 < count && abs(delta(index + 1) - projected) < abs(delta(index) - projected)) index++
    while (index - 1 >= 0 && abs(delta(index - 1) - projected) < abs(delta(index) - projected)) index--
    // a real flick always moves on, even when the nearest card is the current one.
    if (abs(velocity) > directionVelocity) {
      if (velocity > 0 && delta(index) <= 0.5f && index + 1 < count) index++
      if (velocity < 0 && delta(index) >= -0.5f && index > 0) index--
    }
    return index
  }

  /**
   * The time constant that keeps the release velocity and still lands
   * exactly [distance] away, or null when the release is too slow or points
   * the other way.
   */
  fun landingTimeConstant(distance: Float, velocity: Float): Double? {
    if (distance == 0f || velocity == 0f || sign(distance) != sign(velocity)) return null
    val tau = distance.toDouble() / velocity
    return tau.takeIf { it in MIN_TIME_CONSTANT..MAX_TIME_CONSTANT }
  }

  /** How far an exponential landing has gone after [seconds]. */
  fun travelled(distance: Float, tau: Double, seconds: Double): Float = (distance * (1.0 - exp(-seconds / tau))).toFloat()

  /** Its velocity after [seconds]. */
  fun velocityAt(distance: Float, tau: Double, seconds: Double): Float = (distance / tau * exp(-seconds / tau)).toFloat()
}

/**
 * How card rails snap, as `.viewAligned(limitBehavior: .never)` does on iOS:
 * a fling keeps all its momentum with UIScrollView's slow deceleration, and
 * the one curve is reshaped to stop with a card at the gutter. There is no
 * second snap animation at the end, so a fast fling glides across many cards.
 * Compose's snap fling instead cuts a short spline fling one card early and
 * springs the rest, which feels stiff and stops fast.
 */
class CardSnapFlingBehavior(
  private val state: LazyListState,
  private val directionVelocity: Float,
) : FlingBehavior {
  override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
    val layout = state.layoutInfo
    val geometry = RailGeometry.of(layout) ?: return initialVelocity
    val estimate = geometry.estimateIndex(CardSnapMath.projection(initialVelocity))
    val index = CardSnapMath.targetIndex(initialVelocity, directionVelocity, layout.totalItemsCount, estimate, geometry::delta)
    val aligned = geometry.delta(index)
    val target = aligned.coerceIn(geometry.minDelta, geometry.maxDelta)
    val tau = CardSnapMath.landingTimeConstant(target, initialVelocity)
    val hitsEnd = target != aligned && sign(target) == sign(initialVelocity) &&
      abs(target) < abs(initialVelocity) * CardSnapMath.MIN_TIME_CONSTANT
    return when {
      tau != null -> glide(target, tau, index.takeIf { target == aligned })
      // the end of the rail is closer than the fling can stop: run into the edge
      // at iOS's own rate and hand the rest to the elastic overscroll, as iOS bounces.
      hitsEnd -> glide(CardSnapMath.projection(initialVelocity), CardSnapMath.TIME_CONSTANT, null)
      else -> settle(target, initialVelocity)
    }
  }

  /** One exponential landing; returns the velocity left when an edge stops it. */
  private suspend fun ScrollScope.glide(distance: Float, tau: Double, index: Int?): Float {
    var total = distance
    var scrolled = 0f
    val start = withFrameNanos { it }
    while (true) {
      val seconds = (withFrameNanos { it } - start) / 1e9
      // the target was an estimate until its card is laid out, so aim at the real card.
      if (index != null) {
        state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.let { total = scrolled + it.offset }
      }
      val wanted = CardSnapMath.travelled(total, tau, seconds)
      val step = wanted - scrolled
      val consumed = scrollBy(step)
      scrolled += consumed
      if (abs(step - consumed) > 0.5f) return CardSnapMath.velocityAt(total, tau, seconds)
      if (abs(total - scrolled) < 0.5f) {
        scrollBy(total - scrolled)
        return 0f
      }
    }
  }

  /** A slow release settles to the nearest card with a soft spring that keeps its velocity. */
  private suspend fun ScrollScope.settle(target: Float, velocity: Float): Float {
    if (abs(target) < 0.5f) {
      scrollBy(target)
      return 0f
    }
    var scrolled = 0f
    var left = 0f
    AnimationState(0f, velocity).animateTo(target, spring(dampingRatio = 1f, stiffness = CardSnapMath.SETTLE_STIFFNESS), sequentialAnimation = true) {
      val step = value - scrolled
      val consumed = scrollBy(step)
      scrolled += consumed
      if (abs(step - consumed) > 0.5f) {
        left = this.velocity
        cancelAnimation()
      }
    }
    return left
  }
}

/**
 * Where each card aligns, from the laid-out cards. Cards past the visible
 * ones are placed by the average stride. Offsets are relative to the start
 * content padding, so 0 means a card sits at the gutter.
 */
private class RailGeometry(
  private val visible: Map<Int, Float>,
  private val firstIndex: Int,
  private val firstOffset: Float,
  private val lastIndex: Int,
  private val lastOffset: Float,
  private val stride: Float,
  val minDelta: Float,
  val maxDelta: Float,
) {
  fun delta(index: Int): Float =
    visible[index] ?: if (index < firstIndex) {
      firstOffset - (firstIndex - index) * stride
    } else {
      lastOffset + (index - lastIndex) * stride
    }

  fun estimateIndex(projected: Float): Int = firstIndex + ((projected - firstOffset) / stride).roundToInt()

  companion object {
    fun of(layout: LazyListLayoutInfo): RailGeometry? {
      val items = layout.visibleItemsInfo
      if (items.isEmpty()) return null
      val first = items.first()
      val last = items.last()
      val stride = if (last.index > first.index) {
        (last.offset - first.offset).toFloat() / (last.index - first.index)
      } else {
        (first.size + layout.mainAxisItemSpacing).toFloat()
      }
      if (stride <= 0f) return null
      val contentEnd = last.offset + last.size + layout.afterContentPadding +
        (layout.totalItemsCount - 1 - last.index) * stride
      return RailGeometry(
        visible = items.associate { it.index to it.offset.toFloat() },
        firstIndex = first.index,
        firstOffset = first.offset.toFloat(),
        lastIndex = last.index,
        lastOffset = last.offset.toFloat(),
        stride = stride,
        minDelta = minOf(0f, first.offset - first.index * stride),
        maxDelta = maxOf(0f, contentEnd - layout.viewportEndOffset),
      )
    }
  }
}

/** Remembers the [CardSnapFlingBehavior] for a rail's [state]. */
@Composable
fun rememberCardSnapFling(state: LazyListState): FlingBehavior {
  val density = LocalDensity.current
  // a quarter of a card per 0.1 s or so: slower than any deliberate flick.
  val directionVelocity = with(density) { 250.dp.toPx() }
  return remember(state, directionVelocity) { CardSnapFlingBehavior(state, directionVelocity) }
}
