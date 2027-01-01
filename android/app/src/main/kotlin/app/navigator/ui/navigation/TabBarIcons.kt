package app.navigator.ui.navigation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Floating tab bar glyphs on a 24 x 24 geometric grid matching the Swift app's
 * SF Symbols (`house`, `rectangle.stack`, `play.tv`, `arrow.down.circle`,
 * `magnifyingglass`).
 *
 * Every place tab renders as a clean 1.85-unit outline at rest and switches to
 * a solid silhouette with transparent even-odd cutouts when selected, so it
 * reads crisply over both liquid glass and frosted surfaces. Optical bounds are
 * equalized across siblings (the circular Downloads glyph sits slightly inset
 * from rectangular neighbors, and the Live TV play triangle is nudged toward
 * its point).
 */
@Composable
internal fun TabBarIcon(
  tab: AppTab,
  selected: Boolean,
  tint: Color,
  size: Dp = 22.dp,
  modifier: Modifier = Modifier,
) {
  Canvas(modifier.size(size).clearAndSetSemantics { }) {
    val factor = minOf(this.size.width, this.size.height) / 24f
    translate(
      left = (this.size.width - 24f * factor) / 2f,
      top = (this.size.height - 24f * factor) / 2f,
    ) {
      scale(factor, pivot = Offset.Zero) {
        when (tab) {
          AppTab.home -> drawHome(tint, selected)
          AppTab.library -> drawLibrary(tint, selected)
          AppTab.liveTV -> drawLiveTV(tint, selected)
          AppTab.downloads -> drawDownloads(tint, selected)
          AppTab.search -> drawSearch(tint)
        }
      }
    }
  }
}

private val OutlineStroke = Stroke(width = 1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val SearchStroke = Stroke(width = 2.15f, cap = StrokeCap.Round, join = StrokeJoin.Round)

private object TabIconPaths {
  val homeRoof: Path = Path().apply {
    moveTo(3.2f, 10.6f)
    lineTo(11.15f, 4.05f)
    quadraticTo(12f, 3.35f, 12.85f, 4.05f)
    lineTo(20.8f, 10.6f)
  }

  val homeBodyOutline: Path = Path().apply {
    moveTo(5.3f, 9.2f)
    lineTo(5.3f, 18.4f)
    quadraticTo(5.3f, 20.2f, 7.1f, 20.2f)
    lineTo(16.9f, 20.2f)
    quadraticTo(18.7f, 20.2f, 18.7f, 18.4f)
    lineTo(18.7f, 9.2f)
  }

  val homeDoorOutline: Path = Path().apply {
    moveTo(9.8f, 20.2f)
    lineTo(9.8f, 14.4f)
    quadraticTo(9.8f, 13.3f, 10.9f, 13.3f)
    lineTo(13.1f, 13.3f)
    quadraticTo(14.2f, 13.3f, 14.2f, 14.4f)
    lineTo(14.2f, 20.2f)
  }

  // Filled house silhouette with roof overhang and transparent doorway cutout.
  val homeFilled: Path = Path().apply {
    fillType = PathFillType.EvenOdd
    moveTo(12f, 3.1f)
    lineTo(21.1f, 10.55f)
    quadraticTo(21.65f, 11.0f, 21.3f, 11.65f)
    quadraticTo(20.95f, 12.2f, 20.25f, 11.9f)
    lineTo(19.2f, 11.1f)
    lineTo(19.2f, 18.5f)
    quadraticTo(19.2f, 20.5f, 17.2f, 20.5f)
    lineTo(6.8f, 20.5f)
    quadraticTo(4.8f, 20.5f, 4.8f, 18.5f)
    lineTo(4.8f, 11.1f)
    lineTo(3.75f, 11.9f)
    quadraticTo(3.05f, 12.2f, 2.7f, 11.65f)
    quadraticTo(2.35f, 11.0f, 2.9f, 10.55f)
    close()
    // Doorway cutout (extends slightly past bottom so bottom edge stays open).
    addRoundRect(
      RoundRect(
        left = 9.75f,
        top = 13.35f,
        right = 14.25f,
        bottom = 20.9f,
        topLeftCornerRadius = CornerRadius(1.35f, 1.35f),
        topRightCornerRadius = CornerRadius(1.35f, 1.35f),
      ),
    )
  }

  // Play triangle inside Live TV, optically shifted +0.45 right toward its tip.
  val playTriangle: Path = Path().apply {
    moveTo(10.15f, 8.15f)
    quadraticTo(10.15f, 7.65f, 10.6f, 7.88f)
    lineTo(15.35f, 10.42f)
    quadraticTo(15.75f, 10.64f, 15.35f, 10.86f)
    lineTo(10.6f, 13.4f)
    quadraticTo(10.15f, 13.63f, 10.15f, 13.13f)
    close()
  }

  val liveTvFilled: Path = Path().apply {
    fillType = PathFillType.EvenOdd
    addRoundRect(
      RoundRect(
        rect = Rect(2.6f, 4.1f, 21.4f, 17.2f),
        cornerRadius = CornerRadius(2.9f, 2.9f),
      ),
    )
    addPath(playTriangle)
  }

  val downloadArrowStroke: Path = Path().apply {
    moveTo(12f, 7.5f)
    lineTo(12f, 15.6f)
    moveTo(8.55f, 12.45f)
    lineTo(12f, 15.9f)
    lineTo(15.45f, 12.45f)
  }

  // Filled Downloads disc with a crisp transparent downward arrow cutout.
  val downloadFilled: Path = Path().apply {
    fillType = PathFillType.EvenOdd
    addOval(Rect(2.6f, 2.6f, 21.4f, 21.4f))
    // Arrow cutout polygon: clean 2.0-unit stem and 45-degree chevron head.
    moveTo(11.0f, 7.3f)
    quadraticTo(11.0f, 6.65f, 12.0f, 6.65f)
    quadraticTo(13.0f, 6.65f, 13.0f, 7.3f)
    lineTo(13.0f, 13.45f)
    lineTo(14.75f, 11.7f)
    quadraticTo(15.35f, 11.1f, 16.05f, 11.8f)
    quadraticTo(16.75f, 12.5f, 16.15f, 13.1f)
    lineTo(12.68f, 16.58f)
    quadraticTo(12.0f, 17.25f, 11.32f, 16.58f)
    lineTo(7.85f, 13.1f)
    quadraticTo(7.25f, 12.5f, 7.95f, 11.8f)
    quadraticTo(8.65f, 11.1f, 9.25f, 11.7f)
    lineTo(11.0f, 13.45f)
    close()
  }
}

private fun DrawScope.drawHome(tint: Color, selected: Boolean) {
  if (selected) {
    drawPath(TabIconPaths.homeFilled, tint, style = Fill)
  } else {
    drawPath(TabIconPaths.homeRoof, tint, style = OutlineStroke)
    drawPath(TabIconPaths.homeBodyOutline, tint, style = OutlineStroke)
    drawPath(TabIconPaths.homeDoorOutline, tint, style = OutlineStroke)
  }
}

private fun DrawScope.drawLibrary(tint: Color, selected: Boolean) {
  // Two receding stack ridges above the main card (matching SF rectangle.stack).
  drawLine(tint, Offset(7.9f, 4.1f), Offset(16.1f, 4.1f), strokeWidth = 1.75f, cap = StrokeCap.Round)
  drawLine(tint, Offset(5.7f, 6.9f), Offset(18.3f, 6.9f), strokeWidth = 1.8f, cap = StrokeCap.Round)
  if (selected) {
    drawRoundRect(
      color = tint,
      topLeft = Offset(3.1f, 9.7f),
      size = Size(17.8f, 10.9f),
      cornerRadius = CornerRadius(2.7f, 2.7f),
      style = Fill,
    )
  } else {
    drawRoundRect(
      color = tint,
      topLeft = Offset(3.7f, 10.1f),
      size = Size(16.6f, 10.0f),
      cornerRadius = CornerRadius(2.3f, 2.3f),
      style = OutlineStroke,
    )
  }
}

private fun DrawScope.drawLiveTV(tint: Color, selected: Boolean) {
  if (selected) {
    drawPath(TabIconPaths.liveTvFilled, tint, style = Fill)
  } else {
    drawRoundRect(
      color = tint,
      topLeft = Offset(3.1f, 4.6f),
      size = Size(17.8f, 12.1f),
      cornerRadius = CornerRadius(2.4f, 2.4f),
      style = OutlineStroke,
    )
    drawPath(TabIconPaths.playTriangle, tint, style = Fill)
  }
  drawLine(tint, Offset(8.3f, 20.1f), Offset(15.7f, 20.1f), strokeWidth = 1.9f, cap = StrokeCap.Round)
}

private fun DrawScope.drawDownloads(tint: Color, selected: Boolean) {
  if (selected) {
    drawPath(TabIconPaths.downloadFilled, tint, style = Fill)
  } else {
    drawCircle(tint, radius = 8.9f, center = Offset(12f, 12f), style = OutlineStroke)
    drawPath(TabIconPaths.downloadArrowStroke, tint, style = OutlineStroke)
  }
}

private fun DrawScope.drawSearch(tint: Color) {
  drawCircle(tint, radius = 6.7f, center = Offset(10.7f, 10.7f), style = SearchStroke)
  drawLine(tint, Offset(15.65f, 15.65f), Offset(20.4f, 20.4f), strokeWidth = 2.25f, cap = StrokeCap.Round)
}
