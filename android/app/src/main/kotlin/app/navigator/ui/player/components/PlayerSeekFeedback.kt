package app.navigator.ui.player.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.player.PlayerInsets
import app.navigator.core.player.PlayerLayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import kotlin.math.max
import kotlin.math.roundToInt

/** Placement and timing of the double-tap seek feedback, from `PlayerSeekFeedback.swift`. */
object PlayerSeekFeedbackMetrics {
  /** The circle's center sits at least this share of the width in from the tapped side. */
  const val sideFraction: Double = 0.16

  /** The model clears the feedback 750ms after the last tap. */
  const val holdMillis: Long = 750

  /** Each tap winds the glyph this far in its direction, then springs it back. */
  const val windDegrees: Float = 24f
  const val windMillis: Int = 120
  const val settleSeconds: Float = 0.3f

  /** The total hangs this far under the circle. */
  val totalGap: Dp = 10.dp

  /** The circle's center from the tapped edge, in dp: in the outer third, clear of the safe area. */
  fun edgeCenter(width: Double, horizontalInset: Double, diameter: Double): Double =
    max(horizontalInset + diameter / 2, width * sideFraction)
}

// parity: player.double-tap-seek
/**
 * Double-tap seek feedback, the iOS effect drawn in the Android player's
 * look: a glass circle (the video blurred under a dark veil, as every
 * Android control over video, or a static fill where it cannot) with the transport's own seek glyph, level with the
 * transport in the tapped third, and the running total ("+20s") under it.
 * Each tap winds the glyph in its direction and springs it back.
 *
 * Keep it composed over the video and pass the model's feedback, which it
 * clears 750ms after the last tap; the circle fades out where it was. A tap
 * on the other side starts a new circle there instead of sliding this one
 * across. With reduce motion the glyph does not wind and the circle only
 * fades. It is hidden from TalkBack, whose users seek with the transport
 * buttons and the timeline actions instead of double taps.
 */
@Composable
fun PlayerSeekFeedback(
  feedback: PlayerSeekFeedbackState?,
  layout: PlayerLayoutMetrics,
  modifier: Modifier = Modifier,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  // the last feedback, kept without state so the circle fades out where it was.
  val kept = remember { arrayOfNulls<PlayerSeekFeedbackState>(1) }
  if (feedback != null) kept[0] = feedback
  val visible = feedback != null
  val alpha by animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (visible) 200 else 150),
    label = "seek feedback",
  )

  BoxWithConstraints(modifier.fillMaxSize().clearAndSetSemantics { }) {
    val current = kept[0] ?: return@BoxWithConstraints
    val diameter = layout.seekButtonSize
    val edge = PlayerSeekFeedbackMetrics.edgeCenter(maxWidth.value.toDouble(), layout.horizontalInset, diameter)
    val x = if (current.forward) maxWidth.value - edge else edge
    key(current.forward) {
      val angle = remember { Animatable(0f) }
      // each tap brings a new value (the total grows), which winds the glyph again.
      LaunchedEffect(feedback) {
        if (reduceMotion || feedback == null) return@LaunchedEffect
        val direction = if (current.forward) 1f else -1f
        angle.animateTo(PlayerSeekFeedbackMetrics.windDegrees * direction, PlayerMotion.ease(PlayerSeekFeedbackMetrics.windMillis))
        angle.animateTo(0f, Motion.spring(PlayerSeekFeedbackMetrics.settleSeconds))
      }
      Box(
        Modifier
          .align(Alignment.TopStart)
          // centered on (x, middle of the window), level with the transport.
          .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            layout(placeable.width, placeable.height) {
              placeable.place((x.dp.toPx() - placeable.width / 2f).roundToInt(), (maxHeight.toPx() / 2 - placeable.height / 2f).roundToInt())
            }
          }
          .graphicsLayer {
            this.alpha = alpha
            val scale = if (visible || reduceMotion) 1f else 0.96f
            scaleX = scale
            scaleY = scale
          },
        contentAlignment = Alignment.Center,
      ) {
        Box(
          Modifier
            .size(diameter.dp)
            .clip(CircleShape)
            .videoGlass(veil = PlayerColors.controlGlass, fallback = PlayerColors.controlFill),
          contentAlignment = Alignment.Center,
        ) {
          PlayerSeekIntervalIcon(
            forward = current.forward,
            seconds = current.step,
            modifier = Modifier.graphicsLayer { rotationZ = angle.value },
            size = (diameter * 0.5).roundToInt().dp,
          )
        }
        Text(
          stringResource(
            if (current.forward) R.string.player_seek_feedback_forward else R.string.player_seek_feedback_back,
            current.amount,
          ),
          // hangs under the circle without moving it.
          modifier = Modifier.offset(y = diameter.dp / 2 + PlayerSeekFeedbackMetrics.totalGap + 8.dp),
          // no surface behind the total: a soft shadow keeps it readable over a bright picture.
          style = PlayerType.status.copy(shadow = Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 2f), blurRadius = 6f)),
          color = Color.White,
          maxLines = 1,
          softWrap = false,
        )
      }
    }
  }
}

@Preview(widthDp = 852, heightDp = 393, showBackground = true, backgroundColor = 0xFF2B3A44)
@Composable
private fun PlayerSeekFeedbackPreview() {
  NavigatorTheme(darkTheme = true) {
    PlayerSeekFeedback(
      PlayerSeekFeedbackState(forward = true, amount = 20, step = 10),
      layout = PlayerLayoutMetrics(width = 852.0, height = 393.0, insets = PlayerInsets()),
    )
  }
}
