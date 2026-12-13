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

  /** Vertical swipes run on the half of the video the finger starts in. */
  fun swipeZone(x: Float, width: Float): PlayerSwipeZone? {
    if (!x.isFinite() || !width.isFinite() || width <= 0f) return null
    return if (x < width / 2f) PlayerSwipeZone.leading else PlayerSwipeZone.trailing
  }

  /** A drag past the slop is a vertical swipe when it moved more up or down than across. */
  fun isVerticalSwipe(dx: Float, dy: Float): Boolean = abs(dy) > abs(dx)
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

  fun holdEnded(atMillis: Long) {
    holdEndedAt = atMillis
  }
}

/**
 * The video's gesture layer: a tap toggles the chrome, a double tap reports
 * its x (the model seeks 10 seconds on the outer thirds and toggles play in
 * the middle, `PlayerTimelineMath.doubleTapZone`), and a hold plays at 2x
 * until release. Vertical swipes on either half report their travel as a
 * fraction of the height (positive is up), for brightness and volume; leave
 * [onSwipe] null to turn swipes off.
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
  val slop = with(LocalDensity.current) { PlayerGestureRules.holdSlopDp.dp.toPx() }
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
      .pointerInput(slop) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = true)
          val start = down.position
          var moved = Offset.Zero
          // wait for a release, a drag past the slop, or the hold time.
          var releasedAt: Long? = null
          var dragging = false
          withTimeoutOrNull(PlayerGestureRules.holdMillis) {
            while (releasedAt == null && !dragging) {
              val event = awaitPointerEvent(PointerEventPass.Main)
              val change = event.changes.firstOrNull { it.id == down.id }
              if (change == null || !change.pressed) {
                releasedAt = change?.uptimeMillis ?: SystemClock.uptimeMillis()
              } else {
                moved += change.positionChange()
                if (moved.getDistance() > slop) dragging = true
              }
            }
          }
          val release = releasedAt
          when {
            release != null -> {
              when (val result = sequence.tap(release, start.x)) {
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
            dragging -> {
              val zone = PlayerGestureRules.swipeZone(start.x, size.width.toFloat())
              val handler = swipe
              if (handler != null && zone != null && PlayerGestureRules.isVerticalSwipe(moved.x, moved.y)) {
                val height = size.height.toFloat().coerceAtLeast(1f)
                swipeStart?.invoke(zone)
                handler(zone, -moved.y / height)
                trackSwipe(down.id, height) { delta -> handler(zone, delta) }
                swipeEnd?.invoke(zone)
              }
            }
            holdOn -> {
              // held past the hold time without moving: 2x until release.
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

/** Waits for [id] to lift and returns the release time on the pointer clock. */
private suspend fun AwaitPointerEventScope.waitForRelease(id: PointerId): Long {
  while (true) {
    val event = awaitPointerEvent(PointerEventPass.Main)
    val change = event.changes.firstOrNull { it.id == id } ?: return SystemClock.uptimeMillis()
    if (!change.pressed) return change.uptimeMillis
  }
}

private suspend fun AwaitPointerEventScope.trackSwipe(id: PointerId, height: Float, onDelta: (Float) -> Unit) {
  while (true) {
    val event = awaitPointerEvent(PointerEventPass.Main)
    val change = event.changes.firstOrNull { it.id == id } ?: return
    if (!change.pressed) return
    val dy = change.positionChange().y
    if (dy != 0f) {
      change.consume()
      onDelta(-dy / height)
    }
  }
}
