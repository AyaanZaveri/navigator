package app.navigator.ui.home

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.navigator.core.HapticFeedback
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The hero carousel's motion, ported from `useHeroCarousel` in
 * `mobile/components/home/use-hero-carousel.ts` (the Android branch).
 *
 * One [blend] and one signed [progress] describe everything on screen:
 * a drag writes the progress straight from the finger, and a release, dot
 * tap or scrub release starts a new blend from the composition on screen
 * and animates the progress from 0 to 1 on elapsed time, so a dropped frame
 * never stretches the settle. The rail scrub overrides both while a finger
 * is on the dots. Only discrete state ([selected], [pending], [isScrubbing])
 * is read during composition; per-frame motion is read while drawing.
 *
 * A slide whose artwork has not loaded is never blended in: a drag toward
 * it stays put, and a release, tap or scrub onto it waits (up to 8s) until
 * it is ready.
 */
@Stable
internal class HeroCarouselState(
  private val ids: List<String>,
  initial: Int,
  private val scope: CoroutineScope,
  private val readyIDs: () -> Set<String>,
  private val reduceMotion: () -> Boolean,
  private val haptic: (HapticFeedback) -> Unit,
) {
  val count: Int = ids.size

  /** The committed slide. It changes when a settle lands, not at the swipe midpoint. */
  var selected by mutableIntStateOf(HeroLoop.index(initial, count))
    private set

  private var blend by mutableStateOf(HeroBlend.rest(selected, count))
  private var progress by mutableDoubleStateOf(0.0)
  private var rail by mutableStateOf<Rail?>(null)

  /** A selection waiting for its artwork. */
  var pending by mutableStateOf<Pending?>(null)
    private set

  private var motion: Job? = null
  private var settling: Settle? = null
  private var caught: Settle? = null
  private var expiry: Job? = null
  private var swipeDetent = -1

  /** The composition on screen. */
  val frame: HeroFrame by derivedStateOf {
    val scrub = rail
    if (scrub != null) HeroFrame.rail(count, scrub.position, readySlides(), fallback = selected) else blend.frame(progress)
  }

  /** The dots stay under the finger during a scrub, even over slides that have not loaded. */
  val dotWeights: List<Double> by derivedStateOf {
    val scrub = rail
    if (scrub != null) HeroFrame.rail(count, scrub.position).weights else frame.weights
  }

  /** True while the dot rail is scrubbing or waiting on a cold scrub release. */
  val isScrubbing: Boolean by derivedStateOf { rail != null }

  /** True while a drag, settle or scrub is changing the composition, so a tap only stops it. */
  val isMoving: Boolean
    get() = motion?.isActive == true || rail != null || pending != null || caught != null

  private fun readySlides(): Set<Int> {
    val ready = readyIDs()
    return ids.indices.filterTo(HashSet()) { ids[it] in ready }
  }

  private fun isReady(index: Int): Boolean = ids.getOrNull(index)?.let { it in readyIDs() } == true

  // MARK: swipe

  /**
   * A finger went down on the hero. A moving carousel holds still under it
   * (the settle pauses where it is); [lift] resumes it if no drag follows.
   */
  fun press(): Boolean {
    val moving = isMoving
    if (motion?.isActive == true) {
      caught = settling
      stopMotion()
    }
    return moving
  }

  /** The finger lifted without paging: a caught settle carries on from where it stopped. */
  fun lift() {
    val settle = caught ?: return
    caught = null
    transitionTo(settle.index, settle.mode, sideHint = settle.side)
  }

  /** A horizontal drag began: it blends from the composition on screen, so nothing jumps. */
  fun dragStart() {
    clearPending()
    val fromRail = rail != null
    val visible = frame
    val previous = blend
    stopMotion()
    caught = null
    rail = null
    val next = HeroBlend.drag(visible, previous, count, fromRail)
    blend = next
    swipeDetent = next.anchor
    // unchanged until the first move, so a flick released between frames animates from here.
    progress = 0.0
  }

  /** [translation] is the finger travel from touch-down, positive toward the next slide. */
  fun drag(translation: Float, distance: Float) {
    val current = blend
    val next = HeroMotion.resist(translation.toDouble() / distance)
    // the artwork never blends toward a slide that has not loaded.
    val direct = if (isReady(if (next < 0) current.backward else current.forward)) next else 0.0
    val target = HeroMotion.magnetic(direct)
    progress = target
    val detent = HeroMotion.swipeDetent(target, current.anchor, current.backward, current.forward, swipeDetent)
    if (detent != swipeDetent) {
      swipeDetent = detent
      haptic(HapticFeedback.carousel)
    }
  }

  /** The finger lifted after a drag; [velocity] is in pixels per second toward the next slide. */
  fun dragEnd(translation: Float, velocity: Float, distance: Float, success: Boolean) {
    val span = distance.toDouble()
    val speed = velocity.toDouble()
    // the final touch, not the last presented frame, so a flick with no move event still counts.
    val snap = if (success) HeroMotion.direction(HeroMotion.dragProgress(translation.toDouble(), span), speed / span) else 0
    val current = blend
    val next = if (snap < 0) current.backward else current.forward
    val advances = snap != 0 && isReady(next)
    // a flick that commits before the midpoint ticks once on release.
    if (advances && next != swipeDetent) haptic(HapticFeedback.carousel)
    if (snap != 0 && !advances) queue(Pending(next, Mode.swipe, side = snap.toDouble(), velocity = speed * snap / span))
    // a short pull that interrupted a settle returns its copy from the side it is on.
    val side = if (advances) {
      snap.toDouble()
    } else {
      sign(frame.offsets[current.anchor]).takeIf { it != 0.0 } ?: -sign(progress)
    }
    transitionTo(if (advances) next else current.anchor, Mode.swipe, speed * side / span, sideHint = side)
  }

  // MARK: dots

  /** A dot tap, or TalkBack activating a dot. */
  fun choose(index: Int) {
    if (index !in 0 until count) return
    if (rail != null) {
      // a tap while a cold scrub release waits retargets it instead of exposing the old slide.
      if (pending == null) return
      rail = Rail(index, index.toDouble())
      queue(Pending(index, Mode.release))
      resolvePending()
      return
    }
    if (index == selected && !isMoving) {
      clearPending()
      return
    }
    queue(Pending(index, Mode.tap))
    resolvePending()
  }

  fun scrubStart(position: Double) {
    clearPending()
    stopMotion()
    caught = null
    rail = Rail(detent = selected, position = selected.toDouble())
    scrub(position)
  }

  fun scrub(position: Double) {
    val current = rail ?: return
    val detent = HeroMotion.railDetent(position, current.detent)
    if (detent != current.detent) haptic(HapticFeedback.railDot)
    rail = Rail(detent, position)
  }

  /** The finger left the rail at [position]; [success] is false when the touch was cancelled. */
  fun scrubEnd(position: Double, success: Boolean) {
    val current = rail ?: return
    if (success && HeroMotion.railDetent(position, current.detent) != current.detent) haptic(HapticFeedback.railDot)
    // the magnetic rail rounds the same way the dots draw.
    val lower = kotlin.math.floor(position)
    val target = if (success) (lower + HeroMotion.magnetic(position - lower)).roundToInt().coerceIn(0, count - 1) else selected
    if (target == selected || isReady(target)) {
      transitionTo(target, Mode.release)
    } else {
      // the dots stay on the chosen slide while only its artwork loads; no snap back.
      rail = Rail(target, target.toDouble())
      queue(Pending(target, Mode.release))
    }
  }

  // MARK: pending selections

  /** Runs whenever the ready set changes: a waiting selection settles as soon as its artwork is in. */
  fun resolvePending() {
    val request = pending ?: return
    if (!isReady(request.index)) return
    clearPending()
    if (request.index != selected) haptic(HapticFeedback.carousel)
    transitionTo(request.index, request.mode, request.velocity, sideHint = request.side)
  }

  private fun queue(request: Pending) {
    pending = request
    expiry?.cancel()
    expiry = scope.launch {
      delay(PENDING_MILLIS)
      if (pending !== request) return@launch
      pending = null
      // an expired scrub release returns to the committed slide.
      if (request.mode == Mode.release && rail != null) transitionTo(selected, Mode.release)
    }
  }

  private fun clearPending() {
    pending = null
    expiry?.cancel()
    expiry = null
  }

  // MARK: settling

  /**
   * Settles on [index] from the composition on screen. [velocity] is the
   * release speed in slides per second, and [sideHint] the side the
   * incoming copy arrives from.
   */
  private fun transitionTo(index: Int, mode: Mode, velocity: Double = 0.0, sideHint: Double = 0.0) {
    if (index !in 0 until count) return
    val from = frame
    val side = sideHint.takeIf { it != 0.0 }
      ?: (if (from.weights[index] > 0) sign(from.offsets[index]) else 0.0).takeIf { it != 0.0 }
      ?: if (index < from.dominant) -1.0 else 1.0
    stopMotion()
    rail = null
    if (reduceMotion() || (from.weights[index] == 1.0 && from.offsets[index] == 0.0)) {
      finish(index)
      return
    }
    blend = HeroBlend(from, anchor = index, backward = index, forward = index, settleSide = side)
    progress = 0.0
    val millis = mode.millis
    val start = HeroMotion.settleVelocity(velocity, from.weights[index])
    val settle = Settle(index, mode, side)
    settling = settle
    // elapsed-time timing, so a dropped frame shortens the next step instead of slowing the settle.
    val easing = Easing { fraction ->
      if (mode == Mode.swipe) HeroMotion.swipeSettle(fraction.toDouble() * millis, start).toFloat() else HeroMotion.easeOut(fraction.toDouble()).toFloat()
    }
    motion = scope.launch {
      animate(0f, 1f, animationSpec = tween(millis, easing = easing)) { value, _ ->
        if (settling === settle) progress = value.toDouble()
      }
      if (settling === settle) finish(index)
    }
  }

  private fun finish(index: Int) {
    stopMotion()
    blend = HeroBlend.rest(index, count)
    progress = 0.0
    selected = index
  }

  private fun stopMotion() {
    motion?.cancel()
    motion = null
    settling = null
  }

  /** Stops every animation and timer, for when the carousel leaves the screen. */
  fun dispose() {
    stopMotion()
    expiry?.cancel()
  }

  enum class Mode(val millis: Int) {
    swipe(HeroMotion.swipeSettleMillis),
    tap(HeroMotion.tapSettleMillis),
    release(HeroMotion.scrubSettleMillis),
  }

  /** A selection waiting for its artwork, as `PendingSelection`. */
  class Pending(val index: Int, val mode: Mode, val side: Double = 0.0, val velocity: Double = 0.0)

  private class Settle(val index: Int, val mode: Mode, val side: Double)

  /** The rail position under the finger and the dot it last ticked on. */
  private data class Rail(val detent: Int, val position: Double)

  private companion object {
    const val PENDING_MILLIS = 8_000L
  }
}
