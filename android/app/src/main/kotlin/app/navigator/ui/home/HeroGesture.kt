package app.navigator.ui.home

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs

/**
 * How a touch on the hero is told apart: a drag to page, a vertical scroll
 * that belongs to Home, a hold, or a tap. The values are the Expo Android
 * recognizers in `mobile/components/home/use-hero-carousel.ts`.
 */
object HeroGesture {
  /** The hero pan starts after 6dp of horizontal travel (`activeOffsetX([-6, 6])` on Android). */
  const val pageSlop: Float = 6f

  /** It gives way to the Home scroll after 12dp of vertical travel (`failOffsetY([-12, 12])`). */
  const val pageFailSlop: Float = 12f

  /** A still hold on the hero becomes a long press after 350ms (`CARD_MENU_HOLD`). */
  const val holdMillis: Long = 350

  /** The dot rail scrubs after 5dp of horizontal travel (`activeOffsetX([-5, 5])`). */
  const val railSlop: Float = 5f

  /** The rail gives way to the Home scroll after 8dp of vertical travel (`failOffsetY([-8, 8])`). */
  const val railFailSlop: Float = 8f

  /** A still hold on the rail starts a scrub after 180ms (`activateAfterLongPress(180)`). */
  const val railHoldMillis: Long = 180

  enum class Claim { none, horizontal, vertical }

  /**
   * Which axis a touch has claimed after moving ([dx], [dy]) from where it
   * went down. A vertical fail wins a tie, because the gesture handler
   * checks failure before activation.
   */
  fun claim(dx: Float, dy: Float, slop: Float, failSlop: Float): Claim = when {
    abs(dy) > failSlop -> Claim.vertical
    abs(dx) > slop -> Claim.horizontal
    else -> Claim.none
  }
}

/**
 * What the hero swipe surface reports. Translations and velocities are in
 * pixels, signed so that positive pages forward (toward the next slide).
 */
internal interface HeroSwipeHandler {
  /** A finger went down; returns true when the carousel was moving, so the touch only stops it. */
  fun press(): Boolean

  /** A still hold passed [HeroGesture.holdMillis]; returns true when it opened something and owns the touch. */
  fun hold(): Boolean

  fun dragStart()

  fun drag(translation: Float, distance: Float)

  /** The drag ended; [success] is false when the system cancelled it. */
  fun dragEnd(translation: Float, velocity: Float, distance: Float, success: Boolean)

  /** The touch ended without a drag; [tap] is true for a short still tap on a resting carousel. */
  fun lift(tap: Boolean)
}

/**
 * The hero swipe, as the Expo Android pan: the drag tracks the finger 1:1
 * from touch-down (no lag at the slop), one pointer only, and Home keeps
 * vertical scrolls. A still hold becomes a long press; a hold that then
 * moves still pages, unless the long press opened something.
 *
 * [forward] is -1 in left-to-right layouts (a leftward drag pages forward)
 * and 1 in right-to-left ones. [canPage] is false for a single slide, which
 * still takes taps and holds.
 */
internal suspend fun PointerInputScope.detectHeroSwipe(
  canPage: Boolean,
  forward: Float,
  handler: HeroSwipeHandler,
) {
  val slop = HeroGesture.pageSlop.dp.toPx()
  val failSlop = HeroGesture.pageFailSlop.dp.toPx()
  awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    val moving = handler.press()
    val tracker = VelocityTracker()
    tracker.addPointerInputChange(down)
    val distance = (size.width * HeroMotion.swipeDistance).coerceAtLeast(1f)
    var dragging = false
    var held = false
    var translation = 0f
    var last = down.uptimeMillis
    try {
      while (true) {
        // a hold only counts on a resting carousel; a touch that caught a moving one just stops it.
        val event: PointerEvent? = if (!dragging && !held && !moving) {
          val remaining = HeroGesture.holdMillis - (last - down.uptimeMillis)
          withTimeoutOrNull(remaining.coerceAtLeast(0)) { awaitPointerEvent() }
        } else {
          awaitPointerEvent()
        }
        if (event == null) {
          held = true
          // a long press that opened a menu owns the rest of the touch, so it cannot page.
          if (handler.hold()) return@awaitEachGesture
          continue
        }
        val change: PointerInputChange? = event.changes.firstOrNull { it.id == down.id }
        if (change == null || !change.pressed) {
          if (change != null) tracker.addPointerInputChange(change)
          if (dragging) {
            change?.consume()
            handler.dragEnd(translation, tracker.calculateVelocity().x * forward, distance, success = change != null)
          } else {
            handler.lift(tap = change != null && !moving && !held)
          }
          return@awaitEachGesture
        }
        last = change.uptimeMillis
        tracker.addPointerInputChange(change)
        val dx = change.position.x - down.position.x
        if (!dragging) {
          // one finger only (`maxPointers(1)`); a second finger or a child that took the touch ends it.
          if (change.isConsumed || event.changes.count { it.pressed } > 1) {
            handler.lift(tap = false)
            return@awaitEachGesture
          }
          when (HeroGesture.claim(dx, change.position.y - down.position.y, slop, failSlop)) {
            HeroGesture.Claim.vertical -> {
              handler.lift(tap = false)
              return@awaitEachGesture
            }
            HeroGesture.Claim.horizontal -> {
              if (!canPage) {
                handler.lift(tap = false)
                return@awaitEachGesture
              }
              dragging = true
              handler.dragStart()
            }
            HeroGesture.Claim.none -> {
              // the Home scroll sees this event after us; when it claims the drag, step aside.
              val final = awaitPointerEvent(PointerEventPass.Final)
              if (final.changes.firstOrNull { it.id == down.id }?.isConsumed == true) {
                handler.lift(tap = false)
                return@awaitEachGesture
              }
              continue
            }
          }
        }
        // the whole travel from touch-down, so the slide sits where the finger is, not 6dp behind it.
        change.consume()
        translation = dx * forward
        handler.drag(translation, distance)
      }
    } catch (cancel: CancellationException) {
      // the surface left the screen mid-touch: settle back instead of freezing between slides.
      if (dragging) handler.dragEnd(translation, 0f, distance, success = false) else handler.lift(tap = false)
      throw cancel
    }
  }
}
