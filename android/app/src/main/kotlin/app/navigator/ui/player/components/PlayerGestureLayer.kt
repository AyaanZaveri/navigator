package app.navigator.ui.player.components

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The side of the video a vertical swipe runs on. */
enum class PlayerSwipeZone {
  leading,
  trailing,
}

/** Timing and zone rules for the video's gesture layer, kept apart so they test on the JVM. */
object PlayerGestureRules {
  /** The second tap of a double tap must land within 220ms, as in the mobile app. */
  const val doubleTapWindowMillis: Long = 220

  /** A press held this long plays at 2x (mobile `Gesture.LongPress().minDuration(380)`). */
  const val holdMillis: Long = 380

  /** The release that ends a hold is not a tap. */
  const val holdReleaseGuardMillis: Long = 150

  /** A hold may drift this far before it counts as a drag (mobile `maxDistance(28)`). */
  const val holdSlopDp: Float = 28f

  /** A drag this long decides whether it is a swipe; less stays a tap or a hold (`PlayerGesturePlane.swipeSlop`). */
  const val swipeSlopDp: Float = 12f

  /** Drags that start this close to the top or bottom edge belong to the system (`PlayerGesturePlane.edgeGuard`). */
  const val edgeGuardDp: Float = 44f

  /** Vertical swipes run on the half of the video the finger starts in. */
  fun swipeZone(x: Float, width: Float): PlayerSwipeZone? {
    if (!x.isFinite() || !width.isFinite() || width <= 0f) return null
    return if (x < width / 2f) PlayerSwipeZone.leading else PlayerSwipeZone.trailing
  }

  /** A drag past the slop is a vertical swipe when it moved more up or down than across. */
  fun isVerticalSwipe(dx: Float, dy: Float): Boolean = abs(dy) > abs(dx)

  /** Whether a press at [y] is clear of the system gesture edges, so it may start a swipe. */
  fun clearOfEdges(y: Float, height: Float, guard: Float): Boolean =
    height.isFinite() && y > guard && y < height - guard

  /**
   * What a drag of [dx], [dy] from a press that may swipe has become: null
   * while it is inside [slop], true for a swipe, false for anything else.
   * It is decided once, as on iOS, so a drag that starts across stays a tap
   * or a hold and never turns into a swipe later.
   */
  fun swipeDecision(dx: Float, dy: Float, slop: Float): Boolean? =
    if (hypot(dx, dy) <= slop) null else isVerticalSwipe(dx, dy)

  /** The travel of a swipe since the press, as a share of [height]; up is positive. */
  fun swipeTravel(startY: Float, y: Float, height: Float): Float =
    if (!height.isFinite() || height <= 0f) 0f else (startY - y) / height
}

/**
 * Tells a single tap from a double tap. A tap waits [PlayerGestureRules.doubleTapWindowMillis]
 * for a second one before it counts as single; a hold clears a waiting tap,
 * and the release that ends a hold is ignored.
 */
class PlayerTapSequence {
  sealed interface Result {
    /** Wait the double-tap window, then fire a single tap unless another tap arrives. */
    data object Pending : Result

    /** A double tap at [x]. Cancel the pending single tap. */
    data class Double(val x: Float) : Result

    /** The tap ended a hold. */
    data object Ignored : Result
  }

  private var lastTapAt: Long? = null
  private var holdEndedAt: Long = Long.MIN_VALUE / 2

  fun tap(atMillis: Long, x: Float): Result {
    if (atMillis - holdEndedAt <= PlayerGestureRules.holdReleaseGuardMillis) return Result.Ignored
    val last = lastTapAt
    if (last != null && atMillis - last <= PlayerGestureRules.doubleTapWindowMillis) {
      lastTapAt = null
      return Result.Double(x)
    }
    lastTapAt = atMillis
    return Result.Pending
  }

  /** The waiting single tap fired. */
  fun singleFired() {
    lastTapAt = null
  }

  fun holdBegan() {
    lastTapAt = null
  }

  /** A swipe takes the finger, so a tap before it does not pair with the next one. */
  fun swipeBegan() {
    lastTapAt = null
  }

  fun holdEnded(atMillis: Long) {
    holdEndedAt = atMillis
  }
}

/**
 * The video's gesture layer: a tap toggles the chrome, a double tap reports
 * its x (the model seeks 10 seconds on the outer thirds and toggles play in
 * the middle, `PlayerTimelineMath.doubleTapZone`), and a hold plays at 2x
 * until release. A vertical swipe on either half reports its travel since
 * the press as a fraction of the height (positive is up), for brightness and
 * volume; leave [onSwipe] null to turn swipes off. A swipe starts after
 * [PlayerGestureRules.swipeSlopDp] of mostly vertical travel, never from
 * within [PlayerGestureRules.edgeGuardDp] of the top or bottom edge, and a
 * swipe and the 2x hold never run at once.
 *
 * Put it under the chrome in the same Box: controls above it take their own
 * touches first, and hidden controls let taps through. It has no semantics;
 * TalkBack reaches every action through the chrome's controls.
 */
@Composable
fun PlayerGestureLayer(
  onTap: () -> Unit,
  onDoubleTap: (x: Float, width: Float) -> Unit,
  modifier: Modifier = Modifier,
  holdEnabled: Boolean = true,
  onHoldBegan: () -> Unit = {},
  onHoldEnded: () -> Unit = {},
  onSwipeStart: ((PlayerSwipeZone) -> Unit)? = null,
  onSwipe: ((zone: PlayerSwipeZone, deltaFraction: Float) -> Unit)? = null,
  onSwipeEnd: ((PlayerSwipeZone) -> Unit)? = null,
) {
  val scope = rememberCoroutineScope()
  val sequence = remember { PlayerTapSequence() }
  val density = LocalDensity.current
  val slop = with(density) { PlayerGestureRules.holdSlopDp.dp.toPx() }
  val swipeSlop = with(density) { PlayerGestureRules.swipeSlopDp.dp.toPx() }
  val edgeGuard = with(density) { PlayerGestureRules.edgeGuardDp.dp.toPx() }
  val tap by rememberUpdatedState(onTap)
  val doubleTap by rememberUpdatedState(onDoubleTap)
  val holdOn by rememberUpdatedState(holdEnabled)
  val holdBegan by rememberUpdatedState(onHoldBegan)
  val holdEnded by rememberUpdatedState(onHoldEnded)
  val swipeStart by rememberUpdatedState(onSwipeStart)
  val swipe by rememberUpdatedState(onSwipe)
  val swipeEnd by rememberUpdatedState(onSwipeEnd)
  val pending = remember { arrayOfNulls<Job>(1) }

  Box(
    modifier
      .fillMaxSize()
      .clearAndSetSemantics { }
      .pointerInput(slop, swipeSlop, edgeGuard) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = true)
          val start = down.position
          val height = size.height.toFloat()
          // a swipe needs a handler, a half to run on, and a start clear of the system gesture edges.
          val zone = if (swipe != null && PlayerGestureRules.clearOfEdges(start.y, height, edgeGuard)) {
            PlayerGestureRules.swipeZone(start.x, size.width.toFloat())
          } else {
            null
          }
          val press = PlayerPress(down.id, start, swipeOpen = zone != null, swipeSlop = swipeSlop, holdSlop = slop)
          // wait for a release, a swipe, a drag past the hold slop, or the hold time.
          var outcome = withTimeoutOrNull(PlayerGestureRules.holdMillis) { followPress(press) }
          var tapAllowed = true
          if (outcome == null && !holdOn) {
            // no 2x to start: a slow swipe still counts, but the long press is not a tap.
            outcome = followPress(press)
            tapAllowed = false
          }
          when (outcome) {
            is PressOutcome.Released -> if (tapAllowed) {
              when (val result = sequence.tap(outcome.atMillis, start.x)) {
                is PlayerTapSequence.Result.Double -> {
                  pending[0]?.cancel()
                  doubleTap(result.x, size.width.toFloat())
                }
                PlayerTapSequence.Result.Pending -> {
                  pending[0]?.cancel()
                  pending[0] = scope.launch {
                    delay(PlayerGestureRules.doubleTapWindowMillis)
                    sequence.singleFired()
                    tap()
                  }
                }
                PlayerTapSequence.Result.Ignored -> Unit
              }
            }
            is PressOutcome.Swipe -> {
              val swipeZone = zone ?: return@awaitEachGesture
              val handler = swipe ?: return@awaitEachGesture
              // the swipe owns the finger: no waiting single tap and no 2x on top of it.
              pending[0]?.cancel()
              sequence.swipeBegan()
              swipeStart?.invoke(swipeZone)
              try {
                handler(swipeZone, PlayerGestureRules.swipeTravel(start.y, outcome.y, height))
                trackSwipe(down.id) { y -> handler(swipeZone, PlayerGestureRules.swipeTravel(start.y, y, height)) }
              } finally {
                swipeEnd?.invoke(swipeZone)
              }
            }
            PressOutcome.Drag -> Unit
            null -> {
              // held past the hold time without moving: 2x until release; the hold keeps the finger, so no swipe.
              pending[0]?.cancel()
              sequence.holdBegan()
              holdBegan()
              val ended = waitForRelease(down.id)
              sequence.holdEnded(ended)
              holdEnded()
            }
          }
        }
      },
  )
}

/** What a press became before the hold time. */
private sealed interface PressOutcome {
  /** It lifted at [atMillis] on the pointer clock. */
  data class Released(val atMillis: Long) : PressOutcome

  /** It became a vertical swipe; the finger is at [y]. */
  data class Swipe(val y: Float) : PressOutcome

  /** It moved past the hold slop without becoming a swipe. */
  data object Drag : PressOutcome
}

/** One press being followed; [swipeOpen] drops once the press can no longer become a swipe. */
private class PlayerPress(
  val id: PointerId,
  val start: Offset,
  var swipeOpen: Boolean,
  val swipeSlop: Float,
  val holdSlop: Float,
)

/** Follows [press] until it lifts, becomes a swipe, or drifts past the hold slop. */
private suspend fun AwaitPointerEventScope.followPress(press: PlayerPress): PressOutcome {
  while (true) {
    val event = awaitPointerEvent(PointerEventPass.Main)
    val change = event.changes.firstOrNull { it.id == press.id }
    if (change == null || !change.pressed) {
      return PressOutcome.Released(change?.uptimeMillis ?: SystemClock.uptimeMillis())
    }
    val moved = change.position - press.start
    if (press.swipeOpen) {
      when (PlayerGestureRules.swipeDecision(moved.x, moved.y, press.swipeSlop)) {
        true -> {
          change.consume()
          return PressOutcome.Swipe(change.position.y)
        }
        false -> press.swipeOpen = false
        null -> Unit
      }
    }
    if (moved.getDistance() > press.holdSlop) return PressOutcome.Drag
  }
}

/** Waits for [id] to lift and returns the release time on the pointer clock. */
private suspend fun AwaitPointerEventScope.waitForRelease(id: PointerId): Long {
  while (true) {
    val event = awaitPointerEvent(PointerEventPass.Main)
    val change = event.changes.firstOrNull { it.id == id } ?: return SystemClock.uptimeMillis()
    if (!change.pressed) return change.uptimeMillis
  }
}

/** Reports the y of [id] on each move until it lifts. */
private suspend fun AwaitPointerEventScope.trackSwipe(id: PointerId, onMove: (y: Float) -> Unit) {
  while (true) {
    val event = awaitPointerEvent(PointerEventPass.Main)
    val change = event.changes.firstOrNull { it.id == id } ?: return
    if (!change.pressed) return
    if (change.positionChange().y != 0f) {
      change.consume()
      onMove(change.position.y)
    }
  }
}
