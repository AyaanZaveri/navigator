package app.navigator.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.Lucide
import app.navigator.core.PathCommand
import app.navigator.core.SVGPath
import app.navigator.ui.theme.NavigatorTheme
import java.util.concurrent.ConcurrentHashMap

/**
 * A Lucide icon, drawn the way `lucide-react-native` draws it: the 24 x 24
 * grid scaled to [size], a round-capped stroke of [strokeWidth] grid units
 * (so it thickens with the size, as Lucide's default does), tinted [tint].
 *
 *     LucideIcon(Lucide.arrowRight, size = 20.dp, strokeWidth = 2.25f)
 *     LucideIcon(Lucide.play, size = 12.dp, filled = true)
 *
 * [filled] also fills the outline, as mobile's `fill={color}` does for Play
 * and Star. Icons are decorative: they carry no semantics, so label the
 * control that contains them.
 */
@Composable
fun LucideIcon(
  icon: Lucide,
  modifier: Modifier = Modifier,
  size: Dp = 24.dp,
  strokeWidth: Float? = null,
  filled: Boolean = false,
  tint: Color = LocalContentColor.current,
) {
  val path = LucidePaths.path(icon)
  val width = strokeWidth ?: icon.defaultStrokeWidth.toFloat()
  Canvas(modifier.size(size).clearAndSetSemantics { }) {
    val scale = minOf(this.size.width, this.size.height) / 24f
    translate(left = (this.size.width - 24f * scale) / 2f, top = (this.size.height - 24f * scale) / 2f) {
      scale(scale, pivot = Offset.Zero) {
        if (filled) drawPath(path, tint, style = Fill)
        // the stroke is in grid units: the canvas is already scaled to the grid.
        drawPath(path, tint, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
      }
    }
  }
}

/** Icon outlines on the 24 x 24 grid, built once per icon from `:core` geometry. */
internal object LucidePaths {
  private val cache = ConcurrentHashMap<Lucide, Path>()

  fun path(icon: Lucide): Path = cache.getOrPut(icon) { SVGPath.path(icon.elements).toComposePath() }
}

/** Converts `:core` path commands into a Compose path. */
fun List<PathCommand>.toComposePath(fillType: PathFillType = PathFillType.NonZero): Path {
  val path = Path()
  path.fillType = fillType
  for (command in this) {
    when (command) {
      is PathCommand.MoveTo -> path.moveTo(command.point.x.toFloat(), command.point.y.toFloat())
      is PathCommand.LineTo -> path.lineTo(command.point.x.toFloat(), command.point.y.toFloat())
      is PathCommand.QuadTo -> path.quadraticTo(
        command.control.x.toFloat(),
        command.control.y.toFloat(),
        command.end.x.toFloat(),
        command.end.y.toFloat(),
      )
      is PathCommand.CubicTo -> path.cubicTo(
        command.control1.x.toFloat(),
        command.control1.y.toFloat(),
        command.control2.x.toFloat(),
        command.control2.y.toFloat(),
        command.end.x.toFloat(),
        command.end.y.toFloat(),
      )
      PathCommand.Close -> path.close()
    }
  }
  return path
}

@Preview(showBackground = true)
@Composable
private fun LucideIconPreview() {
  NavigatorTheme(darkTheme = false) {
    Row {
      LucideIcon(Lucide.house)
      LucideIcon(Lucide.search)
      LucideIcon(Lucide.settings)
      LucideIcon(Lucide.play, filled = true)
      LucideIcon(Lucide.chevronLeft, size = 20.dp)
    }
  }
}
