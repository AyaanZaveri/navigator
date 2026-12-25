package app.navigator.ui.player.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.SubtitleBackground
import app.navigator.core.SubtitleColor
import app.navigator.core.SubtitleOutline
import app.navigator.core.player.PlayerSubtitleStyle
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.SunghyunSans

// parity: player.subtitle-text
/** The subtitle colour as a Compose colour. */
val SubtitleColor.color: Color
  get() = Color(0xFF000000.toInt() or rgb)

/**
 * Host-drawn text subtitles: Sunghyun Sans Medium with a black outline and
 * a faint halo. Size, colour, outline and the optional box behind the text
 * follow the viewer's Subtitles settings.
 *
 * [fontSize] does not follow the Android interface text scale.
 */
@Composable
fun PlayerSubtitleText(
  text: String,
  fontSize: Dp,
  modifier: Modifier = Modifier,
  color: SubtitleColor = SubtitleColor.white,
  outline: SubtitleOutline = SubtitleOutline.thin,
  background: SubtitleBackground = SubtitleBackground.none,
) {
  val density = LocalDensity.current
  val base = with(density) {
    TextStyle(
      fontFamily = SunghyunSans,
      fontWeight = NavigatorFace.medium.weight,
      fontSize = fontSize.toSp(),
      lineHeight = (fontSize * PlayerSubtitleStyle.lineHeight.toFloat()).toSp(),
      // the extra line height goes between lines only, as in swift, so the text and its box sit alike.
      lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
      textAlign = TextAlign.Center,
    )
  }
  val strokePx = with(density) { outline.strokeWidth.toFloat().dp.toPx() }
  val box = if (background == SubtitleBackground.none) {
    Modifier
  } else {
    Modifier
      .background(Color.Black.copy(alpha = background.opacity.toFloat()), RoundedCornerShape(fontSize * PlayerSubtitleStyle.boxRadius.toFloat()))
      .padding(horizontal = fontSize * PlayerSubtitleStyle.boxPaddingX.toFloat(), vertical = fontSize * PlayerSubtitleStyle.boxPaddingY.toFloat())
  }
  Box(modifier.semantics { contentDescription = text }.then(box), contentAlignment = Alignment.Center) {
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
