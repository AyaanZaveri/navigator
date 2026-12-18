package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * The one progress bar: a 36 by 4 dp capsule that fills from the start.
 * The episode facts line, the Continue Watching status row and the library
 * cells all use it, so a started title reads the same everywhere. It sits
 * before the time left with a 6dp gap. The text beside it carries the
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
) {
  Box(
    modifier
      .size(width = 36.dp, height = 4.dp)
      .clip(CircleShape)
      .background(track),
  ) {
    Box(
      Modifier
        .fillMaxHeight()
        .fillMaxWidth(progress.coerceIn(0f, 1f))
        .background(fill, CircleShape),
    )
  }
}
