package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The space between the bar and the text after it. */
internal val ProgressCapsuleGap = 6.dp

private val CAPSULE_WIDTH = 36.dp
internal val ProgressCapsuleHeight = 4.dp

/**
 * The one progress bar: a 36 by 4 dp capsule that fills from the start.
 * The episode facts line, the Continue Watching status row and the library
 * cells all use it, so a started title reads the same everywhere. It sits
 * before the time left with a [ProgressCapsuleGap]. The text beside it carries the
 * meaning, so the bar is hidden from TalkBack by its parent's label.
 *
 *     ProgressCapsule(0.4f, fill = Color(0xFFDEDEDE), track = Color.White.copy(alpha = 0.25f))
 */
@Composable
internal fun ProgressCapsule(
  progress: Float,
  fill: Color,
  track: Color,
  modifier: Modifier = Modifier,
  // larger only in a tablet's player drawer, to stay with its text.
  width: Dp = CAPSULE_WIDTH,
  height: Dp = ProgressCapsuleHeight,
) {
  Box(
    modifier
      .size(width = width, height = height)
      .clip(CircleShape)
      .background(track),
  ) {
    Box(
      Modifier
        // a title that just started shows a dot, not a thin square line.
        .size(width = (width * progress.coerceIn(0f, 1f)).coerceAtLeast(height), height = height)
        .background(fill, CircleShape),
    )
  }
}
