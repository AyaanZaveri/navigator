package app.navigator.ui.streams

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.StreamFormat
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/**
 * Bundled format artwork shared by stream badges and quality filter chips
 * (`stream-format-logo.tsx`), ported from `StreamFormatLogo` in
 * `StreamCard.swift`. Dolby Vision and Atmos are the stacked lockups. DD
 * and DD+ draw Dolby's double-D glyph beside the label. Draws nothing for a
 * format without artwork; check [hasStreamFormatLogo] first.
 *
 * The artwork is the same template PNGs the Swift asset catalog bundles,
 * tinted with [color]. AV1 ships black and white artwork instead, picked
 * by [lightInk] (the theme's foreground by default).
 */
@Composable
internal fun StreamFormatLogo(format: String, color: Color, modifier: Modifier = Modifier, lightInk: Boolean? = null, compact: Boolean = false) {
  val key = StreamFormat.logoKey(format) ?: return
  // logos grow with the font scale up to 2x, as the text beside them does, and never shrink.
  val scale = (if (compact) 0.8f else 1f) * LocalDensity.current.fontScale.coerceIn(1f, 2f)
  if (key == "dd" || key == "dd+") {
    Row(
      modifier.clearAndSetSemantics { },
      horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      DoubleDGlyph(color, Modifier.size(width = (20 * scale).dp, height = (14 * scale).dp))
      Text(key.uppercase(), style = TypeRole.control.face(NavigatorFace.semibold).size(if (compact) 12f else 14f).style, color = color, maxLines = 1)
    }
    return
  }
  val size = StreamFormat.logoSize(key) ?: return
  val ink = lightInk ?: NavigatorTheme.palette.isDark
  val resource = formatDrawable(key, ink) ?: return
  Image(
    painterResource(resource),
    contentDescription = null,
    modifier = modifier.size(width = (size.width * scale).dp, height = (size.height * scale).dp),
    contentScale = ContentScale.Fit,
    // av1's two-tone artwork keeps its own colors; the rest are alpha masks tinted with the label color.
    colorFilter = if (key == "av1") null else ColorFilter.tint(color),
  )
}

/** Whether [format] has artwork, so a badge or chip draws the logo instead of its name. */
internal fun hasStreamFormatLogo(format: String): Boolean {
  val key = StreamFormat.logoKey(format) ?: return false
  return key == "dd" || key == "dd+" || StreamFormat.logoSize(key) != null
}

@DrawableRes
private fun formatDrawable(key: String, lightInk: Boolean): Int? =
  when (key) {
    "bluray" -> R.drawable.format_bluray
    "dvd" -> R.drawable.format_dvd
    "dolby-vision" -> R.drawable.format_dolby_vision
    "hdr10plus" -> R.drawable.format_hdr10plus
    "atmos" -> R.drawable.format_atmos
    "truehd" -> R.drawable.format_truehd
    "dts-x" -> R.drawable.format_dts_x
    "imax" -> R.drawable.format_imax
    "av1" -> if (lightInk) R.drawable.format_av1_white else R.drawable.format_av1_black
    else -> null
  }

/** Dolby's double-D mark, from the original `dolby-vision.svg` artwork. */
@Composable
private fun DoubleDGlyph(color: Color, modifier: Modifier) {
  Canvas(modifier) {
    val sx = size.width / glyphWidth
    val sy = size.height / glyphHeight
    fun p(x: Float, y: Float) = Offset(x * sx, y * sy)
    val path = Path().apply {
      // left d.
      p(0f, 12.0119934f).let { moveTo(it.x, it.y) }
      p(1.7720032f, 12.0119934f).let { lineTo(it.x, it.y) }
      cubic(p(5.0809937f, 12.0119934f), p(7.7779999f, 9.3139954f), p(7.7779999f, 6.006012f))
      cubic(p(7.7779999f, 2.6960144f), p(5.0809937f, 0f), p(1.7720032f, 0f))
      p(0f, 0f).let { lineTo(it.x, it.y) }
      close()
      // right d, mirrored.
      p(17.0869904f, 0f).let { moveTo(it.x, it.y) }
      p(15.3150025f, 0f).let { lineTo(it.x, it.y) }
      cubic(p(12.0059968f, 0f), p(9.3079987f, 2.6960144f), p(9.3079987f, 6.006012f))
      cubic(p(9.3079987f, 9.3139954f), p(12.0059968f, 12.0119934f), p(15.3150025f, 12.0119934f))
      p(17.0869904f, 12.0119934f).let { lineTo(it.x, it.y) }
      close()
    }
    drawPath(path, color)
  }
}

private fun Path.cubic(c1: Offset, c2: Offset, end: Offset) = cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)

private const val glyphWidth = 17.0869904f
private const val glyphHeight = 12.0119934f
