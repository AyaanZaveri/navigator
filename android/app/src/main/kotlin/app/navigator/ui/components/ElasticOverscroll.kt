package app.navigator.ui.components

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Pure elastic overscroll math, ported from `mobile/lib/hero-presentation.ts`
 * and `mobile/components/home/use-hero-edge-zoom.ts`.
 *
 * All distances are in dp and velocities are in dp/s unless a parameter name
 * explicitly specifies `px` or `dpPerMs`.
 */
object ElasticOverscrollMath {
  /** Critically damped spring stiffness when releasing a dragged edge. */
  const val RELEASE_STIFFNESS: Float = 230f

  /** Softer critically damped spring stiffness for a top-edge momentum bounce. */
  const val MOMENTUM_STIFFNESS: Float = 110f

  /** Ease-out rise time to the momentum bounce peak, in milliseconds. */
  const val MOMENTUM_PEAK_MILLIS: Int = 105

  /** Initial drag gain for a hero backdrop top pull. */
  const val HERO_TOP_GAIN: Float = 0.62f

  /** Initial drag gain for a plain scroll container top pull. */
  const val PLAIN_TOP_GAIN: Float = 0.45f

  /** Initial drag gain for a bottom pull. */
  const val BOTTOM_GAIN: Float = 0.32f

  /** Initial drag gain for horizontal rail edge pulls. */
  const val HORIZONTAL_GAIN: Float = 0.32f

  /** Maximum top pull asymptote for plain lists without hero artwork. */
  const val PLAIN_TOP_LIMIT_DP: Float = 80f

  /** Maximum bottom pull asymptote across all scrollables. */
  const val BOTTOM_LIMIT_MAX_DP: Float = 40f

  /** Maximum edge pull asymptote for horizontal rails. */
  const val HORIZONTAL_LIMIT_DP: Float = 40f

  /** Minimum arrival speed (dp/ms) at the top edge to trigger a momentum bounce. */
  const val MOMENTUM_SPEED_THRESHOLD_DP_PER_MS: Float = 0.35f

  /** Largest bounce at the bottom edge, or at the top of a list without artwork, in dp. */
  const val EDGE_MOMENTUM_MAX_DP: Float = 28f

  /** Fraction of finger release velocity passed into the return spring. */
  const val RELEASE_VELOCITY_SCALE: Float = 0.28f

  /** Maximum outward velocity (dp/s) passed into a top-edge release spring. */
  const val RELEASE_TOP_MAX_VELOCITY_DP_PER_SEC: Float = 500f

  /** Result of unwinding an existing stretch before forwarding remaining drag to scrolling. */
  data class UnwindResult(
    val remainingStretchDp: Float,
    val consumedDeltaDp: Float,
  )

  /** Top drag asymptotic limit in dp. */
  fun topLimitDp(artworkHeightDp: Float): Float =
    if (artworkHeightDp > 0f) max(1f, min(160f, artworkHeightDp * 0.33f)) else PLAIN_TOP_LIMIT_DP

  /** Top drag initial gain. */
  fun topGain(artworkHeightDp: Float): Float =
    if (artworkHeightDp > 0f) HERO_TOP_GAIN else PLAIN_TOP_GAIN

  /** Bottom drag asymptotic limit in dp. */
  fun bottomLimitDp(artworkHeightDp: Float): Float =
    if (artworkHeightDp > 0f) max(1f, min(BOTTOM_LIMIT_MAX_DP, artworkHeightDp * 0.085f)) else BOTTOM_LIMIT_MAX_DP

  /** Bottom drag initial gain. */
  fun bottomGain(): Float = BOTTOM_GAIN

  /** Horizontal rail edge drag asymptotic limit in dp. */
  fun horizontalLimitDp(): Float = HORIZONTAL_LIMIT_DP

  /** Horizontal rail edge drag initial gain. */
  fun horizontalGain(): Float = HORIZONTAL_GAIN

  /** Progressive hyperbolic resistance curve: `raw / (1 + raw / limit)`. */
  fun resist(raw: Float, limit: Float): Float {
    if (raw <= 0f || limit <= 0f) return 0f
    return raw / (1f + raw / limit)
  }

  /**
   * Exact inverse of [resist]: `stretch / (1 - stretch / limit)`, clamping
   * [stretch] below `limit * 0.99f` to keep incremental pulls and unwinds finite.
   */
  fun unresist(stretch: Float, limit: Float): Float {
    if (stretch <= 0f || limit <= 0f) return 0f
    val clamped = min(stretch, limit * 0.99f)
    return clamped / (1f - clamped / limit)
  }

  /**
   * Extends a non-negative [currentStretchDp] by a positive [deltaDp] along
   * the resisted curve with [limitDp] and [gain].
   */
  fun pull(currentStretchDp: Float, deltaDp: Float, limitDp: Float, gain: Float): Float {
    if (limitDp <= 0f || gain <= 0f) return 0f
    val base = max(0f, currentStretchDp)
    if (deltaDp <= 0f) return base
    val raw = unresist(base, limitDp) + deltaDp * gain
    return resist(raw, limitDp)
  }

  /**
   * Unwinds a signed [currentStretchDp] using an opposite-sign [deltaDp] along
   * the exact inverse of the resistance curve. Returns the remaining signed
   * stretch and how much of [deltaDp] was consumed.
   */
  fun unwind(currentStretchDp: Float, deltaDp: Float, limitDp: Float, gain: Float): UnwindResult {
    if (currentStretchDp == 0f || deltaDp == 0f || limitDp <= 0f || gain <= 0f) {
      return UnwindResult(currentStretchDp, 0f)
    }
    if ((currentStretchDp > 0f && deltaDp > 0f) || (currentStretchDp < 0f && deltaDp < 0f)) {
      return UnwindResult(currentStretchDp, 0f)
    }
    val currentRaw = unresist(abs(currentStretchDp), limitDp)
    val deltaMag = abs(deltaDp)
    val nextRaw = currentRaw - deltaMag * gain
    if (nextRaw > 1e-4f) {
      val nextMag = resist(nextRaw, limitDp)
      val signedStretch = if (currentStretchDp > 0f) nextMag else -nextMag
      return UnwindResult(remainingStretchDp = signedStretch, consumedDeltaDp = deltaDp)
    }
    val consumedMag = min(deltaMag, currentRaw / gain)
    val signedConsumed = if (deltaDp > 0f) consumedMag else -consumedMag
    return UnwindResult(remainingStretchDp = 0f, consumedDeltaDp = signedConsumed)
  }

  /**
   * Clamped initial spring velocity (dp/s) on drag release.
   *
   * Limits inward velocity to the critical damping threshold so the return
   * spring never crosses zero. At the bottom edge (`stretchDp < 0`), outward
   * velocity is absorbed completely.
   */
  fun releaseVelocity(velocityDpPerSec: Float, stretchDp: Float): Float {
    if (velocityDpPerSec == 0f) return 0f
    val criticalOmega = sqrt(RELEASE_STIFFNESS)
    if (stretchDp < 0f) {
      return min(criticalOmega * -stretchDp, max(0f, velocityDpPerSec * RELEASE_VELOCITY_SCALE))
    }
    return min(
      RELEASE_TOP_MAX_VELOCITY_DP_PER_SEC,
      max(-criticalOmega * abs(stretchDp), velocityDpPerSec * RELEASE_VELOCITY_SCALE),
    )
  }

  /**
   * Clamped initial spring velocity (dp/s) for horizontal rail edges,
   * absorbing outward velocity at both start and end boundaries.
   */
  fun horizontalReleaseVelocity(velocityDpPerSec: Float, stretchDp: Float): Float {
    if (velocityDpPerSec == 0f || stretchDp == 0f) return 0f
    val criticalOmega = sqrt(RELEASE_STIFFNESS)
    return if (stretchDp < 0f) {
      min(criticalOmega * -stretchDp, max(0f, velocityDpPerSec * RELEASE_VELOCITY_SCALE))
    } else {
      max(-criticalOmega * stretchDp, min(0f, velocityDpPerSec * RELEASE_VELOCITY_SCALE))
    }
  }

  /**
   * Peak top-edge bounce distance in dp when a fling reaches the scroll origin.
   * Returns `0f` below `0.35 dp/ms`, without hero artwork, or at the bottom edge.
   */
  fun momentumPeak(speedDpPerMs: Float, artworkHeightDp: Float): Float {
    if (artworkHeightDp <= 0f || speedDpPerMs < MOMENTUM_SPEED_THRESHOLD_DP_PER_MS) return 0f
    return min(52f, min(artworkHeightDp * 0.105f, speedDpPerMs * 18f))
  }

  /**
   * The outward velocity (dp/s) a fling carries past an edge with no hero
   * zoom: the bottom of any list, or the top of a list without artwork.
   *
   * As UIScrollView does, the content keeps the fling's speed past the edge
   * and a critically damped spring ([RELEASE_STIFFNESS]) turns it back, so
   * the bounce is one continuous motion and not a stop, a rise and a fall.
   * Such a spring peaks at `v / (omega * e)`, so the speed is capped where
   * the peak would pass [EDGE_MOMENTUM_MAX_DP] or 70% of [limitDp].
   * Returns `0f` below `0.35 dp/ms`.
   */
  fun edgeBounceVelocity(speedDpPerSec: Float, limitDp: Float): Float {
    if (speedDpPerSec / 1000f < MOMENTUM_SPEED_THRESHOLD_DP_PER_MS) return 0f
    val peak = min(EDGE_MOMENTUM_MAX_DP, limitDp * 0.7f)
    return min(speedDpPerSec, peak * sqrt(RELEASE_STIFFNESS) * E)
  }

  /** The farthest a critically damped spring at [stiffness] travels from rest after starting at [velocity]. */
  fun criticalSpringPeak(velocity: Float, stiffness: Float = RELEASE_STIFFNESS): Float =
    velocity / (sqrt(stiffness) * E)

  private const val E: Float = 2.7182817f

  /**
   * Backdrop zoom scale anchored at the top edge (`TransformOrigin(0.5f, 0f)`),
   * expanding the bottom edge by exact [stretchPx] on positive pulls and
   * staying at `1f` at rest or during bottom pulls.
   */
  fun backdropScale(stretchPx: Float, artworkHeightPx: Float): Float =
    1f + max(0f, stretchPx) / max(1f, artworkHeightPx)
}

/**
 * iOS-style elastic rubber-banding [OverscrollEffect] for Compose scrollables.
 *
 * - In **backdrop mode** ([translateContainer] = `false`), [node] does not
 *   translate the outer clipped scroll container. The screen reads [offsetYPx]
 *   and [backdropScale] inside `graphicsLayer` lambdas so the top backdrop
 *   expands downward from `TransformOrigin(0.5f, 0f)` while content below
 *   travels down in lockstep, with zero per-frame recomposition.
 * - In **plain container mode** ([translateContainer] = `true`), [node] is a
 *   [LayoutModifierNode] that translates the scrollable content via
 *   `placeWithLayer` on both axes with zero per-frame recomposition.
 */
@Stable
class ElasticOverscrollEffect(
  density: Float,
  artworkHeightDp: Float = 0f,
  val translateContainer: Boolean = false,
  enabled: Boolean = true,
  reduceMotion: Boolean = false,
) : OverscrollEffect {

  internal var density: Float = max(0.5f, density)
  internal var artworkHeightDp: Float = max(0f, artworkHeightDp)
  internal var enabled: Boolean = enabled
  internal var reduceMotion: Boolean = reduceMotion

  /** Current live horizontal overscroll offset in pixels. Read in draw/layer lambdas. */
  var offsetXPx: Float by mutableFloatStateOf(0f)
    private set

  /** Current live vertical overscroll offset in pixels. Read in draw/layer lambdas. */
  var offsetYPx: Float by mutableFloatStateOf(0f)
    private set

  private var settling by mutableStateOf(false)
  private var settleJob: Job? = null
  private var generation: Long = 0L

  override val isInProgress: Boolean
    get() = offsetYPx != 0f || offsetXPx != 0f || settling

  override val node: DelegatableNode =
    if (translateContainer) ElasticTranslateNode() else object : Modifier.Node() {}

  /** Scale factor for a top-anchored hero backdrop of height [artworkHeightPx]. */
  fun backdropScale(artworkHeightPx: Float): Float =
    ElasticOverscrollMath.backdropScale(offsetYPx, artworkHeightPx)

  /** Stops any running settle animation and snaps offsets back to zero. */
  fun reset() {
    cancelSettle()
    if (offsetXPx != 0f) offsetXPx = 0f
    if (offsetYPx != 0f) offsetYPx = 0f
  }

  private fun cancelSettle() {
    generation++
    settleJob?.cancel()
    settleJob = null
    if (settling) settling = false
  }

  override fun applyToScroll(
    delta: Offset,
    source: NestedScrollSource,
    performScroll: (Offset) -> Offset,
  ): Offset {
    if (!enabled || reduceMotion) {
      if (offsetXPx != 0f || offsetYPx != 0f || settleJob != null) reset()
      return performScroll(delta)
    }

    if (source != NestedScrollSource.UserInput) {
      return performScroll(delta)
    }

    if (settleJob != null) cancelSettle()

    val d = density
    val artDp = artworkHeightDp
    var preConsumedX = 0f
    var preConsumedY = 0f

    // 1. Unwind existing vertical stretch before scrolling the list.
    if (delta.y != 0f && offsetYPx != 0f && ((offsetYPx > 0f && delta.y < 0f) || (offsetYPx < 0f && delta.y > 0f))) {
      val limit = if (offsetYPx > 0f) ElasticOverscrollMath.topLimitDp(artDp) else ElasticOverscrollMath.bottomLimitDp(artDp)
      val gain = if (offsetYPx > 0f) ElasticOverscrollMath.topGain(artDp) else ElasticOverscrollMath.bottomGain()
      val unwound = ElasticOverscrollMath.unwind(offsetYPx / d, delta.y / d, limit, gain)
      offsetYPx = unwound.remainingStretchDp * d
      preConsumedY = unwound.consumedDeltaDp * d
    }

    // 1b. Unwind existing horizontal stretch on plain containers (horizontal rails).
    if (translateContainer && delta.x != 0f && offsetXPx != 0f && ((offsetXPx > 0f && delta.x < 0f) || (offsetXPx < 0f && delta.x > 0f))) {
      val unwound = ElasticOverscrollMath.unwind(
        currentStretchDp = offsetXPx / d,
        deltaDp = delta.x / d,
        limitDp = ElasticOverscrollMath.horizontalLimitDp(),
        gain = ElasticOverscrollMath.horizontalGain(),
      )
      offsetXPx = unwound.remainingStretchDp * d
      preConsumedX = unwound.consumedDeltaDp * d
    }

    // 2. Forward the remaining drag delta to the scrollable container.
    val remaining = Offset(delta.x - preConsumedX, delta.y - preConsumedY)
    val scrollConsumed = performScroll(remaining)

    // 3. Absorb unconsumed drag past either edge along the resisted curve.
    var postConsumedX = 0f
    var postConsumedY = 0f

    val leftoverY = remaining.y - scrollConsumed.y
    if (abs(leftoverY) > 1e-4f) {
      if (leftoverY > 0f) {
        val nextDp = ElasticOverscrollMath.pull(
          currentStretchDp = max(0f, offsetYPx / d),
          deltaDp = leftoverY / d,
          limitDp = ElasticOverscrollMath.topLimitDp(artDp),
          gain = ElasticOverscrollMath.topGain(artDp),
        )
        offsetYPx = nextDp * d
      } else {
        val nextDp = ElasticOverscrollMath.pull(
          currentStretchDp = max(0f, -offsetYPx / d),
          deltaDp = -leftoverY / d,
          limitDp = ElasticOverscrollMath.bottomLimitDp(artDp),
          gain = ElasticOverscrollMath.bottomGain(),
        )
        offsetYPx = -nextDp * d
      }
      postConsumedY = leftoverY
    }

    if (translateContainer) {
      val leftoverX = remaining.x - scrollConsumed.x
      if (abs(leftoverX) > 1e-4f) {
        val limit = ElasticOverscrollMath.horizontalLimitDp()
        val gain = ElasticOverscrollMath.horizontalGain()
        if (leftoverX > 0f) {
          offsetXPx = ElasticOverscrollMath.pull(max(0f, offsetXPx / d), leftoverX / d, limit, gain) * d
        } else {
          offsetXPx = -ElasticOverscrollMath.pull(max(0f, -offsetXPx / d), -leftoverX / d, limit, gain) * d
        }
        postConsumedX = leftoverX
      }
    }

    return Offset(
      x = preConsumedX + scrollConsumed.x + postConsumedX,
      y = preConsumedY + scrollConsumed.y + postConsumedY,
    )
  }

  override suspend fun applyToFling(
    velocity: Velocity,
    performFling: suspend (Velocity) -> Velocity,
  ) {
    if (!enabled || reduceMotion) {
      if (offsetXPx != 0f || offsetYPx != 0f || settleJob != null) reset()
      performFling(velocity)
      return
    }

    val startX = offsetXPx
    val startY = offsetYPx

    // When already stretched, absorb the fling and settle back to rest.
    if (startX != 0f || startY != 0f) {
      settleRelease(startX = startX, startY = startY, velocity = velocity)
      return
    }

    // Otherwise let the list fling first; a fast arrival at either edge
    // triggers a short ease-out peak followed by a softer critically damped
    // return. ios bounces at both ends, so a fling to the bottom does not
    // stop dead; the top of a hero screen bounces furthest, with the zoom.
    val consumed = performFling(velocity)
    val artDp = artworkHeightDp
    val leftoverY = velocity.y - consumed.y
    if (leftoverY == 0f) return
    val speedDpPerSec = abs(leftoverY) / density
    if (leftoverY > 0f && artDp > 0f) {
      // the hero top keeps mobile's rise and soft return, which carries the backdrop zoom.
      val peakDp = ElasticOverscrollMath.momentumPeak(speedDpPerSec / 1000f, artDp)
      if (peakDp > 0f) animateMomentumBounce(peakPx = peakDp * density)
      return
    }
    // everywhere else the fling's own speed carries past the edge and springs back.
    val limitDp = if (leftoverY > 0f) ElasticOverscrollMath.topLimitDp(artDp) else ElasticOverscrollMath.bottomLimitDp(artDp)
    val outward = ElasticOverscrollMath.edgeBounceVelocity(speedDpPerSec, limitDp)
    if (outward > 0f) animateEdgeBounce(velocityPx = (if (leftoverY > 0f) outward else -outward) * density)
  }

  private suspend fun settleRelease(startX: Float, startY: Float, velocity: Velocity) {
    cancelSettle()
    val myGen = generation
    val d = density
    val spec = spring<Float>(
      dampingRatio = Spring.DampingRatioNoBouncy,
      stiffness = ElasticOverscrollMath.RELEASE_STIFFNESS,
      visibilityThreshold = 0.1f,
    )
    var launched: Job? = null
    try {
      settling = true
      coroutineScope {
        val job = launch {
          if (startY != 0f) {
            launch {
              val initialVelPx = ElasticOverscrollMath.releaseVelocity(velocity.y / d, startY / d) * d
              AnimationState(initialValue = startY, initialVelocity = initialVelPx).animateTo(0f, spec) {
                if (myGen != generation) {
                  cancelAnimation()
                  return@animateTo
                }
                offsetYPx = value
              }
              if (myGen == generation) offsetYPx = 0f
            }
          }
          if (startX != 0f) {
            launch {
              val initialVelPx = ElasticOverscrollMath.horizontalReleaseVelocity(velocity.x / d, startX / d) * d
              AnimationState(initialValue = startX, initialVelocity = initialVelPx).animateTo(0f, spec) {
                if (myGen != generation) {
                  cancelAnimation()
                  return@animateTo
                }
                offsetXPx = value
              }
              if (myGen == generation) offsetXPx = 0f
            }
          }
        }
        launched = job
        settleJob = job
        job.join()
      }
    } catch (cancel: CancellationException) {
      throw cancel
    } finally {
      if (settleJob === launched) {
        settleJob = null
        settling = false
      }
    }
  }

  /** A critically damped spring from rest at the edge, launched at [velocityPx] px/s. */
  private suspend fun animateEdgeBounce(velocityPx: Float) {
    cancelSettle()
    val myGen = generation
    val spec = spring<Float>(
      dampingRatio = Spring.DampingRatioNoBouncy,
      stiffness = ElasticOverscrollMath.RELEASE_STIFFNESS,
      visibilityThreshold = 0.1f,
    )
    var launched: Job? = null
    try {
      settling = true
      coroutineScope {
        val job = launch {
          AnimationState(initialValue = 0f, initialVelocity = velocityPx).animateTo(0f, spec) {
            if (myGen != generation) {
              cancelAnimation()
              return@animateTo
            }
            offsetYPx = value
          }
          if (myGen == generation) offsetYPx = 0f
        }
        launched = job
        settleJob = job
        job.join()
      }
    } catch (cancel: CancellationException) {
      throw cancel
    } finally {
      if (settleJob === launched) {
        settleJob = null
        settling = false
      }
    }
  }

  private suspend fun animateMomentumBounce(peakPx: Float) {
    cancelSettle()
    val myGen = generation
    val riseSpec = tween<Float>(
      durationMillis = ElasticOverscrollMath.MOMENTUM_PEAK_MILLIS,
      easing = Motion.easeOutCurve,
    )
    val returnSpec = spring<Float>(
      dampingRatio = Spring.DampingRatioNoBouncy,
      stiffness = ElasticOverscrollMath.MOMENTUM_STIFFNESS,
      visibilityThreshold = 0.1f,
    )
    var launched: Job? = null
    try {
      settling = true
      coroutineScope {
        val job = launch {
          val anim = AnimationState(initialValue = 0f)
          anim.animateTo(peakPx, riseSpec) {
            if (myGen != generation) {
              cancelAnimation()
              return@animateTo
            }
            offsetYPx = value
          }
          if (myGen != generation) return@launch
          AnimationState(initialValue = offsetYPx).animateTo(0f, returnSpec) {
            if (myGen != generation) {
              cancelAnimation()
              return@animateTo
            }
            offsetYPx = value
          }
          if (myGen == generation) offsetYPx = 0f
        }
        launched = job
        settleJob = job
        job.join()
      }
    } catch (cancel: CancellationException) {
      throw cancel
    } finally {
      if (settleJob === launched) {
        settleJob = null
        settling = false
      }
    }
  }

  private inner class ElasticTranslateNode : Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(
      measurable: Measurable,
      constraints: Constraints,
    ): MeasureResult {
      val placeable = measurable.measure(constraints)
      return layout(placeable.width, placeable.height) {
        placeable.placeWithLayer(0, 0) {
          val x = offsetXPx
          val y = offsetYPx
          if (x != 0f) translationX = x
          if (y != 0f) translationY = y
        }
      }
    }
  }
}

/**
 * Remembers an [ElasticOverscrollEffect] for a scrollable screen.
 *
 * Pass [artworkHeight] > `0.dp` with [translateContainer] = `false` for hero
 * backdrop screens (Home, Title, Downloaded Title, Streams phone), or `0.dp`
 * with [translateContainer] = `true` for plain containers.
 */
@Composable
fun rememberElasticOverscroll(
  artworkHeight: Dp = 0.dp,
  enabled: Boolean = true,
  translateContainer: Boolean = false,
): ElasticOverscrollEffect {
  val density = LocalDensity.current.density
  val reduceMotion = NavigatorTheme.reduceMotion
  val effect = remember(translateContainer) {
    ElasticOverscrollEffect(
      density = density,
      artworkHeightDp = artworkHeight.value,
      translateContainer = translateContainer,
      enabled = enabled,
      reduceMotion = reduceMotion,
    )
  }
  SideEffect {
    effect.density = max(0.5f, density)
    effect.artworkHeightDp = max(0f, artworkHeight.value)
    effect.enabled = enabled
    effect.reduceMotion = reduceMotion
  }
  LaunchedEffect(effect, enabled, reduceMotion) {
    if (!enabled || reduceMotion) effect.reset()
  }
  return effect
}

/**
 * Scales a hero backdrop from `TransformOrigin(0.5f, 0f)` during top pulls
 * (`offsetYPx > 0`) so its top stays locked at `y = 0` while its bottom grows
 * down with the drag, and translates it uniformly during bottom pulls
 * (`offsetYPx < 0`) without zooming.
 *
 * Place this modifier outside any `.clipToBounds()` on the backdrop box.
 */
fun Modifier.elasticBackdrop(overscroll: ElasticOverscrollEffect?): Modifier =
  if (overscroll == null) {
    this
  } else {
    graphicsLayer {
      val offset = overscroll.offsetYPx
      if (offset > 0f) {
        val scale = overscroll.backdropScale(size.height)
        scaleX = scale
        scaleY = scale
        transformOrigin = TransformOrigin(0.5f, 0f)
      } else if (offset < 0f) {
        translationY = offset
      }
    }
  }

/**
 * Translates hero copy, seams and list items below a hero backdrop by the
 * live [ElasticOverscrollEffect.offsetYPx] during draw without recomposing.
 */
fun Modifier.elasticContent(overscroll: ElasticOverscrollEffect?): Modifier =
  if (overscroll == null) {
    this
  } else {
    graphicsLayer {
      val offset = overscroll.offsetYPx
      if (offset != 0f) translationY = offset
    }
  }

/**
 * Remembers an [OverscrollFactory] for `LocalOverscrollFactory`, giving every
 * default Compose scrollable (Search, Downloads, Settings, horizontal rails,
 * tablet stream lists) iOS-style rubber-banding instead of Android's stretch.
 */
@Composable
fun rememberElasticOverscrollFactory(): OverscrollFactory {
  val density = LocalDensity.current.density
  val reduceMotion = NavigatorTheme.reduceMotion
  return remember(density, reduceMotion) {
    ElasticOverscrollFactory(density = density, reduceMotion = reduceMotion)
  }
}

private class ElasticOverscrollFactory(
  private val density: Float,
  private val reduceMotion: Boolean,
) : OverscrollFactory {
  override fun createOverscrollEffect(): OverscrollEffect = ElasticOverscrollEffect(
    density = density,
    artworkHeightDp = 0f,
    translateContainer = true,
    enabled = true,
    reduceMotion = reduceMotion,
  )

  override fun equals(other: Any?): Boolean =
    other is ElasticOverscrollFactory && density == other.density && reduceMotion == other.reduceMotion

  override fun hashCode(): Int = 31 * density.hashCode() + reduceMotion.hashCode()
}
