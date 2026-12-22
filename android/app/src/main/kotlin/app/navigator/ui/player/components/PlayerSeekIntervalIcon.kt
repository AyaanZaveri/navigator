package app.navigator.ui.player.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.IconElement
import app.navigator.core.SVGPath
import app.navigator.core.SkipInterval
import app.navigator.ui.components.toComposePath
import app.navigator.ui.theme.NavigatorTheme

/**
 * Navigator's seek arrow with the configured interval inside it, from
 * `PlayerSeekIntervalIcon.swift`. 10 seconds keeps the hand-drawn glyph;
 * the other intervals set the number in the app font. Decorative: label
 * the control that holds it.
 */
@Composable
fun PlayerSeekIntervalIcon(
  forward: Boolean,
  seconds: Int,
  modifier: Modifier = Modifier,
  size: Dp = 20.dp,
  color: Color = Color.White,
) {
  if (seconds == 10) {
    PlayerIconView(if (forward) PlayerIcon.seekForward else PlayerIcon.seekBack, modifier, size = size, color = color)
    return
  }
  Box(modifier.size(size).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
    val path = if (forward) SeekArrowPaths.forward else SeekArrowPaths.backward
    Canvas(Modifier.fillMaxSize()) {
      scale(this.size.minDimension / 24f, pivot = Offset.Zero) {
        drawPath(path, color, style = Stroke(PlayerIcon.seekBack.strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round))
      }
    }
    // sized from the glyph, not the system font size, so the number always fits the arc.
    val fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() }
    Text(
      seconds.toString(),
      // the arc is centered on y 13 of 24, one unit under the middle.
      modifier = Modifier.offset(y = size / 24),
      style = PlayerType.seekInterval.copy(fontSize = fontSize, lineHeight = fontSize),
      color = color,
      maxLines = 1,
      softWrap = false,
    )
  }
}

/** The arc and arrowhead of `Lucide.seek10Backward` and `seek10Forward`, without their digits. */
private object SeekArrowPaths {
  val backward: Path by lazy { path("M10 4.5h2a8.5 8.5 0 1 1-7.36 4.25", "M12.5 2 10 4.5 12.5 7") }
  val forward: Path by lazy { path("M14 4.5h-2a8.5 8.5 0 1 0 7.36 4.25", "M11.5 2 14 4.5 11.5 7") }

  private fun path(vararg data: String): Path = SVGPath.path(data.map { IconElement.Path(it) }).toComposePath()
}

@Preview(showBackground = true, backgroundColor = 0xFF2B3A44)
@Composable
private fun PlayerSeekIntervalIconPreview() {
  NavigatorTheme(darkTheme = true) {
    Row {
      for (interval in SkipInterval.entries) {
        PlayerSeekIntervalIcon(forward = false, seconds = interval.rawValue, size = 48.dp)
        PlayerSeekIntervalIcon(forward = true, seconds = interval.rawValue, size = 48.dp)
      }
    }
  }
}
