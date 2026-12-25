package app.navigator.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme

/**
 * A label that dissolves into its next one while the control takes its new
 * width, instead of blinking, as `DissolvingLabel` in Swift. Labels start at
 * the same edge, so words they share, as in "Requesting…" and "Requested",
 * stay in place. [key] names the label; content that changes under one key,
 * such as a percent, updates in place. Reduce motion keeps only the fade.
 */
@Composable
fun <T> DissolvingContent(
  target: T,
  key: (T) -> Any?,
  modifier: Modifier = Modifier,
  alignment: Alignment = Alignment.CenterStart,
  content: @Composable (T) -> Unit,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  AnimatedContent(
    targetState = target,
    modifier = modifier,
    contentKey = key,
    transitionSpec = {
      (fadeIn(Motion.easeOut(240)) togetherWith fadeOut(Motion.easeOut(160))) using
        SizeTransform(clip = false) { _, _ -> Motion.removal() }
    },
    contentAlignment = alignment,
    label = "dissolving label",
  ) { shown ->
    val blur by transition.animateDp({ Motion.easeOut(if (targetState == EnterExitState.Visible) 240 else 160) }, label = "label blur") {
      if (it == EnterExitState.Visible || reduceMotion) 0.dp else 2.dp
    }
    Box(if (blur > 0.dp) Modifier.blur(blur, BlurredEdgeTreatment.Unbounded) else Modifier) { content(shown) }
  }
}
