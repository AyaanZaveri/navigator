package app.navigator.ui.ask

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import kotlin.math.hypot

// The web's Ask Navigator beam (border-beam `md`, recolored by
// lib/navigator-beam.ts), ported from `NavigatorBeam.swift`: an inner glow,
// a 1dp ring and a soft bloom, each shown through a conic window that turns
// once every `durationMillis`. Compose has no cheap blur for a path below
// Android 12, so the glow and the bloom stack a few strokes instead.

/** The web's `ease` timing for the beam's fade keyframes. */
private val CssEase = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

// the web's --color-1, --color-2 and --color-4. they are the same in both themes.
private val BeamColor1 = Color(0xFF54E9D2)
private val BeamColor2 = Color(0xFF31D2BE)
private val BeamColor4 = Color(0xFF1B9388)

/**
 * Runs the web's teal border beam around a rounded rectangle with
 * [cornerRadius] while [active]. It fades in over 0.6 s and out over 0.5 s,
 * as on the web, draws above the content, and stays off with reduce motion.
 */
@Composable
internal fun Modifier.navigatorBeam(active: Boolean, cornerRadius: Dp, durationMillis: Int = 4000): Modifier {
  val reduceMotion = NavigatorTheme.reduceMotion
  val palette = NavigatorTheme.palette
  val running = active && !reduceMotion
  val inspection = LocalInspectionMode.current
  // previews draw one still frame, so the beam shows at full strength there.
  val opacity = remember { Animatable(if (inspection && running) 1f else 0f) }
  LaunchedEffect(running) {
    opacity.animateTo(if (running) 1f else 0f, tween(if (running) 600 else 500, easing = CssEase))
  }
  // keeps the layers on screen while they fade out
  val mounted by remember { derivedStateOf { opacity.value > 0f || opacity.targetValue > 0f } }
  if (!mounted && !running) return this
  val turn = rememberInfiniteTransition(label = "navigator beam")
    // the web's linear `beam-spin`: one turn per duration
    .animateFloat(0f, 360f, infiniteRepeatable(tween(durationMillis, easing = LinearEasing)), label = "beam angle")
  val primary = palette.primary
  val dark = palette.isDark
  return drawWithCache {
    val radius = cornerRadius.toPx()
    val outline = Path().apply { addRoundRect(RoundRect(size.toRect(), CornerRadius(radius))) }
    val glowFill = Brush.linearGradient(listOf(primary.copy(alpha = 0.18f), BeamColor2.copy(alpha = 0.1f)), Offset.Zero, Offset(size.width, size.height))
    val ringBrush = Brush.linearGradient(listOf(BeamColor1, BeamColor4, BeamColor2), Offset.Zero, Offset(size.width, size.height))
    val bloomTone = if (dark) Color.White else Color.Black
    val hairline = 1.dp.toPx()
    onDrawWithContent {
      drawContent()
      val alpha = opacity.value
      if (alpha <= 0f) return@onDrawWithContent
      val angle = turn.value
      // `::before`: a faint teal wash with an inner shadow, shown through a wide window
      beamLayer(outline, alpha * (if (dark) 0.42f else 0.26f), angle, GlowWindow) {
        drawPath(outline, glowFill)
        // inset 0 0 9px 1px: bands that fade inward from the edge
        for (step in 0 until 4) {
          val inset = step * 1.5f.dp.toPx()
          drawRoundBand(inset, radius, 2.dp.toPx(), primary.copy(alpha = 0.2f * (1f - step / 4f)))
        }
      }
      // `::after`: the 1dp teal ring, shown through a narrower window
      beamLayer(outline, alpha * (if (dark) 0.26f else 0.12f), angle, RingWindow) {
        drawRoundRect(ringBrush, Offset(hairline / 2, hairline / 2), Size(size.width - hairline, size.height - hairline), CornerRadius(radius - hairline / 2), style = Stroke(hairline))
      }
      // `[data-beam-bloom]`: a white (black in light mode) highlight at the head of the beam
      beamLayer(outline, alpha * (if (dark) 0.24f else 0.34f), angle, if (dark) BloomWindowDark else BloomWindowLight) {
        drawRoundBand(0f, radius, hairline, bloomTone)
        drawRoundBand(0f, radius, 6.dp.toPx(), bloomTone.copy(alpha = 0.35f))
        drawRoundBand(0f, radius, 14.dp.toPx(), bloomTone.copy(alpha = 0.15f))
      }
    }
  }
}

/** A stroke of [width] whose outer edge sits [inset] in from the bounds. */
private fun DrawScope.drawRoundBand(inset: Float, radius: Float, width: Float, color: Color) {
  val edge = inset + width / 2
  if (size.width <= edge * 2 || size.height <= edge * 2) return
  drawRoundRect(
    color = color,
    topLeft = Offset(edge, edge),
    size = Size(size.width - edge * 2, size.height - edge * 2),
    cornerRadius = CornerRadius((radius - edge).coerceAtLeast(0f)),
    style = Stroke(width),
  )
}

/**
 * Draws [content] clipped to [outline] in its own layer at [alpha], then
 * keeps only what the conic [window] lets through at [angle].
 */
private inline fun DrawScope.beamLayer(outline: Path, alpha: Float, angle: Float, window: Array<Pair<Float, Color>>, content: DrawScope.() -> Unit) {
  drawIntoCanvas { canvas ->
    canvas.saveLayer(size.toRect(), Paint().apply { this.alpha = alpha })
    clipPath(outline) {
      content()
      // css conic gradients start at the top; compose's sweep starts at 3 o'clock, so turn back a quarter
      val reach = hypot(size.width, size.height)
      rotate(angle - 90f, pivot = center) {
        drawRect(
          brush = Brush.sweepGradient(colorStops = window, center = center),
          topLeft = Offset(center.x - reach, center.y - reach),
          size = Size(reach * 2, reach * 2),
          blendMode = BlendMode.DstIn,
        )
      }
    }
    canvas.restore()
  }
}

private fun window(vararg points: Pair<Float, Float>): Array<Pair<Float, Color>> =
  points.map { (location, alpha) -> location to Color.White.copy(alpha = alpha) }.toTypedArray()

private val GlowWindow = window(
  0f to 0f, 0.22f to 0f, 0.28f to 0.12f, 0.36f to 0.4f, 0.46f to 1f, 0.82f to 1f, 0.88f to 0.4f, 0.94f to 0.12f, 0.97f to 0f, 1f to 0f,
)

private val RingWindow = window(
  0f to 0f, 0.3f to 0f, 0.36f to 0.1f, 0.44f to 0.35f, 0.52f to 1f, 0.8f to 1f, 0.86f to 0.35f, 0.92f to 0.1f, 0.95f to 0f, 1f to 0f,
)

private val BloomPlaces = floatArrayOf(0.62f, 0.65f, 0.67f, 0.69f, 0.70f, 0.705f, 0.715f, 0.73f, 0.75f, 0.78f)

private fun bloomWindow(peaks: FloatArray): Array<Pair<Float, Color>> {
  val stops = mutableListOf(0f to Color.Transparent, 0.58f to Color.Transparent)
  BloomPlaces.forEachIndexed { index, place -> stops += place to Color.White.copy(alpha = peaks[index]) }
  stops += 0.82f to Color.Transparent
  stops += 1f to Color.Transparent
  return stops.toTypedArray()
}

private val BloomWindowDark = bloomWindow(floatArrayOf(0.03f, 0.08f, 0.2f, 0.45f, 0.85f, 0.85f, 0.45f, 0.2f, 0.08f, 0.03f))
private val BloomWindowLight = bloomWindow(floatArrayOf(0.02f, 0.08f, 0.2f, 0.4f, 0.6f, 0.6f, 0.4f, 0.2f, 0.08f, 0.02f))

@Preview
@Composable
private fun NavigatorBeamPreview() {
  NavigatorTheme(darkTheme = true) {
    Box(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.l)) {
      Box(
        Modifier
          .fillMaxWidth()
          .height(120.dp)
          .background(NavigatorTheme.palette.card, RoundedCornerShape(26.dp))
          .navigatorBeam(active = true, cornerRadius = 26.dp),
      )
    }
  }
}
