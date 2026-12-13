package app.navigator.ui.player.components

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.SubtitleColor
import app.navigator.core.SubtitleOutline
import app.navigator.core.SubtitleSize
import app.navigator.core.player.PlayerSubtitleStyle
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.SunghyunSans

/** The subtitle colour as a Compose colour. */
val SubtitleColor.color: Color
  get() = Color(0xFF000000.toInt() or rgb)

/**
 * Host-drawn text subtitles: Sunghyun Sans Medium with a black outline and
 * a faint halo, no box (mobile DESIGN.md, the web default). Size, colour
 * and outline follow the viewer's Subtitles settings.
 *
 * [fontSize] is the window-based size from `PlayerLayoutMetrics.subtitleFontSize`
 * (18 to 30dp), before the viewer's [size] choice. It is sized by the window
 * and not the system font size, as on iOS. Picture subtitles and Media3's
 * own renderer keep their own look.
 */
@Composable
fun PlayerSubtitleText(
  text: String,
  fontSize: Dp,
  modifier: Modifier = Modifier,
  size: SubtitleSize = SubtitleSize.standard,
  color: SubtitleColor = SubtitleColor.white,
  outline: SubtitleOutline = SubtitleOutline.thin,
) {
  val density = LocalDensity.current
  val scaled = fontSize * size.scale.toFloat()
  val base = with(density) {
    TextStyle(
      fontFamily = SunghyunSans,
      fontWeight = NavigatorFace.medium.weight,
      // dp, not sp: the window decides the size, not the system font scale.
      fontSize = scaled.toSp(),
      lineHeight = (scaled * PlayerSubtitleStyle.lineHeight.toFloat()).toSp(),
      textAlign = TextAlign.Center,
    )
  }
  val strokePx = with(density) { outline.strokeWidth.toFloat().dp.toPx() }
  Box(
    modifier.semantics { contentDescription = text },
    contentAlignment = Alignment.Center,
  ) {
    if (outline != SubtitleOutline.none) {
      // a centered stroke under the fill: the fill covers the inner half, so
      // the visible outline is the exterior half, as the web's text stroke.
      Text(
        text,
        modifier = Modifier.clearAndSetSemantics { },
        style = base.copy(
          color = Color.Black,
          drawStyle = Stroke(width = strokePx, join = StrokeJoin.Round),
          shadow = Shadow(Color.Black.copy(alpha = 0.3f), Offset.Zero, blurRadius = with(density) { 1.dp.toPx() }),
        ),
      )
    }
    Text(text, modifier = Modifier.clearAndSetSemantics { }, style = base.copy(color = color.color))
  }
}

@Preview(widthDp = 600, heightDp = 160, showBackground = true, backgroundColor = 0xFF8899AA)
@Composable
private fun PlayerSubtitleTextPreview() {
  Box(contentAlignment = Alignment.Center) {
    PlayerSubtitleText(
      text = "Please try to enjoy each fact equally,\nand not show preference for any over the others.",
      fontSize = 20.dp,
      outline = SubtitleOutline.strong,
      color = SubtitleColor.yellow,
    )
  }
}
