package app.navigator.ui.player.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.ui.theme.NavigatorTheme
import kotlin.math.hypot
import kotlinx.coroutines.launch

/** Placement and timing of the double-tap seek feedback, from the mobile overlay. */
object PlayerSeekFeedbackMetrics {
  /** The pill's top sits 28% down the window. */
  const val topFraction: Float = 0.28f

  /** And 14% in from the tapped side. */
  const val sideFraction: Float = 0.14f

  /** The model clears the feedback 750ms after the last tap. */
  const val holdMillis: Long = 750

  /** The ripple grows and fades over 450ms. */
  const val rippleMillis: Int = 450
  const val rippleAlpha: Float = 0.16f
}

/**
 * Double-tap seek feedback, as the Android mobile player: a status pill
 * with chevrons and the running total ("-10s", "+20s") 28% down and 14% in
 * from the tapped side, and a soft white ripple that grows from the tap on
 * that side of the picture. With reduce motion the ripple is skipped and
 * the pill only fades.
 *
 * Keep it composed over the video and pass the model's feedback, which it
 * clears 750ms after the last tap; the pill fades out where it was. It is
 * hidden from TalkBack, whose users seek with the transport buttons and
 * the timeline actions instead of double taps.
 */
@Composable
fun PlayerSeekFeedback(
  feedback: PlayerSeekFeedbackState?,
  modifier: Modifier = Modifier,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  // the last feedback, kept without state so the pill fades out where it was.
  val kept = remember { arrayOfNulls<PlayerSeekFeedbackState>(1) }
  if (feedback != null) kept[0] = feedback
  val visible = feedback != null
  val alpha by animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (visible) 200 else 150),
    label = "seek feedback",
  )
  val ripple = remember { Animatable(1f) }
  LaunchedEffect(feedback) {
    if (feedback == null || reduceMotion || feedback.tapX == null) return@LaunchedEffect
    launch {
      ripple.snapTo(0f)
      ripple.animateTo(1f, PlayerMotion.ease(PlayerSeekFeedbackMetrics.rippleMillis))
    }
  }

  BoxWithConstraints(modifier.fillMaxSize().clearAndSetSemantics { }) {
    val current = kept[0] ?: return@BoxWithConstraints
    val tapX = current.tapX
    val tapY = current.tapY
    if (!reduceMotion && tapX != null && tapY != null) {
      Canvas(Modifier.fillMaxSize()) {
        val progress = ripple.value
        if (progress >= 1f) return@Canvas
        // the ripple stays on the tapped side, like the zone that seeks.
        val side = size.width * 0.4f
        val maxRadius = hypot(side, size.height) * 0.6f
        val left = if (current.forward) size.width - side else 0f
        clipRect(left = left, right = left + side) {
          drawCircle(
            Color.White.copy(alpha = PlayerSeekFeedbackMetrics.rippleAlpha * (1f - progress)),
            radius = maxRadius * (0.2f + 0.8f * progress),
            center = Offset(tapX, tapY),
          )
        }
      }
    }
    val width = maxWidth
    Box(
      Modifier
        .align(if (current.forward) Alignment.TopEnd else Alignment.TopStart)
        .offset(
          x = if (current.forward) -width * PlayerSeekFeedbackMetrics.sideFraction else width * PlayerSeekFeedbackMetrics.sideFraction,
          y = maxHeight * PlayerSeekFeedbackMetrics.topFraction,
        )
        .graphicsLayer { this.alpha = alpha },
    ) {
      PlayerStatusPill {
        PlayerIconView(if (current.forward) PlayerIcon.chevronsRight else PlayerIcon.chevronsLeft, size = 16.dp)
        PlayerStatusText(
          stringResource(
            if (current.forward) R.string.player_seek_feedback_forward else R.string.player_seek_feedback_back,
            current.amount,
          ),
        )
      }
    }
  }
}

@Preview(widthDp = 852, heightDp = 393, showBackground = true, backgroundColor = 0xFF2B3A44)
@Composable
private fun PlayerSeekFeedbackPreview() {
  NavigatorTheme(darkTheme = true) {
    PlayerSeekFeedback(PlayerSeekFeedbackState(forward = true, amount = 20))
  }
}
