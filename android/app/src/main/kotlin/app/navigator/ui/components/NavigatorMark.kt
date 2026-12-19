package app.navigator.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.SVGPath
import app.navigator.ui.theme.NavigatorTheme

/**
 * Spindle S11 from `assets/identity/navigator-mark.svg`, in the brand color.
 * Decorative: the surrounding control or message supplies the accessible
 * name.
 */
@Composable
fun NavigatorMark(size: Dp, modifier: Modifier = Modifier, color: Color = NavigatorTheme.palette.brand) {
  Canvas(modifier.size(size).clearAndSetSemantics { }) {
    val scale = minOf(this.size.width, this.size.height) / MARK_VIEW_BOX
    scale(scale, pivot = Offset.Zero) { drawPath(markPath, color) }
  }
}

private const val MARK_VIEW_BOX = 100f

// the identity svg's single even-odd path on its 100 x 100 view box.
private const val MARK_PATH_DATA =
  "M87.06 8.52A3.2 3.2 0 0 1 91.48 12.94C77.87 33.91 86.5 56.4 67 72C51.85 84.12 33.07 78.41 12.94 91.48" +
    "A3.2 3.2 0 0 1 8.52 87.06C22.13 66.09 13.5 43.6 33 28C48.15 15.88 66.93 21.59 87.06 8.52Z" +
    "M45.66 35.58A3.2 3.2 0 0 0 40.8 38.31L40.8 61.69A3.2 3.2 0 0 0 45.66 64.42L64.9 52.74" +
    "A3.2 3.2 0 0 0 64.9 47.26Z"

private val markPath: Path by lazy { SVGPath.parse(MARK_PATH_DATA).toComposePath(PathFillType.EvenOdd) }

@Preview(showBackground = true)
@Composable
private fun NavigatorMarkPreview() {
  NavigatorTheme(darkTheme = false) { NavigatorMark(size = 64.dp) }
}
