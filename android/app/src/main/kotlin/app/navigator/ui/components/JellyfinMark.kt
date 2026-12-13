package app.navigator.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.NavigatorTheme

/**
 * The official Jellyfin icon from github.com/jellyfin/jellyfin-ux
 * (CC BY-SA 4.0), drawn in one [color] so it sits with Navigator's type, as
 * `JellyfinMark.swift` and `mobile/components/details/jellyfin-mark.tsx` do.
 * Decorative: the heading or row beside it names Jellyfin.
 */
@Composable
fun JellyfinMark(size: Dp, modifier: Modifier = Modifier, color: Color = NavigatorTheme.palette.foreground) {
  Canvas(modifier.size(size).clearAndSetSemantics { }) {
    val scale = minOf(this.size.width, this.size.height) / JELLYFIN_VIEW_BOX
    // centered in the frame, as the swift shape centers on rect.mid.
    translate(left = this.size.width / 2f - JELLYFIN_VIEW_BOX / 2f * scale, top = this.size.height / 2f - JELLYFIN_VIEW_BOX / 2f * scale) {
      scale(scale, pivot = Offset.Zero) { drawPath(jellyfinPath, color) }
    }
  }
}

private const val JELLYFIN_VIEW_BOX = 512f

// the icon's two svg paths on a 512 canvas, with relative and smooth curves written out as
// absolute control points. even-odd filling cuts the ring's hole and keeps the triangle solid.
private val jellyfinPath: Path by lazy {
  Path().apply {
    fillType = PathFillType.EvenOdd
    // inner triangle.
    moveTo(256f, 201.6f)
    cubicTo(235.6f, 201.6f, 169.8f, 320.9f, 179.8f, 341.0f)
    cubicTo(189.8f, 361.1f, 322.3f, 360.9f, 332.2f, 341.0f)
    cubicTo(342.1f, 321.1f, 276.5f, 201.6f, 256f, 201.6f)
    close()
    // outer ring.
    moveTo(256f, 23.3f)
    cubicTo(194.4f, 23.3f, -3.8f, 382.7f, 26.4f, 443.4f)
    cubicTo(56.6f, 504.1f, 455.7f, 503.4f, 485.6f, 443.4f)
    cubicTo(515.5f, 383.4f, 317.6f, 23.3f, 256f, 23.3f)
    close()
    // the ring's hole.
    moveTo(406.5f, 390.8f)
    cubicTo(386.9f, 430.1f, 125.4f, 430.6f, 105.6f, 390.8f)
    cubicTo(85.8f, 351.0f, 215.7f, 115.5f, 256f, 115.5f)
    cubicTo(296.3f, 115.5f, 426.1f, 351.4f, 406.5f, 390.8f)
    close()
  }
}

@Preview(showBackground = true)
@Composable
private fun JellyfinMarkPreview() {
  NavigatorTheme(darkTheme = false) {
    Row {
      JellyfinMark(size = 44.dp)
      JellyfinMark(size = 20.dp, color = NavigatorTheme.palette.mutedForeground)
    }
  }
}
