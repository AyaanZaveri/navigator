package app.navigator.ui.ask

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositeShader
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SweepGradientShader
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

// The web's Ask Navigator beam: border-beam's `md` preset (node_modules/border-beam, the `bo` css
// generator) with the teal recolor from lib/navigator-beam.ts. Three layers sit over the content,
// inside the rounded shape:
//  - `::before`: a teal wash and an inset shadow, kept to the outer 28dp, through the window
//  - `::after`: the teal ring, through the same window
//  - `[data-beam-bloom]`: a white (black in light mode) highlight on that ring, ahead of the window
// The window is a conic mask that turns clockwise from 12 o'clock once every `durationMillis`.
// Sizes are css px read as dp, as the web panel and the Android card share a layout.
// The strengths, the ring width and the wash are raised above the web's: at the web's values the
// beam read too dim on a phone, over artwork and in daylight. The web's values are noted beside each.

/** The web's `ease` timing for the beam's fade keyframes. */
private val CssEase = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

private const val FadeInMillis = 600
private const val FadeOutMillis = 500

// the web's --color-1, --color-2 and --color-4. they are the same in both themes; --primary is
// Palette.primary, which matches the web's value in each theme.
private val BeamColor1 = Color(0xFF54E9D2)
private val BeamColor2 = Color(0xFF31D2BE)
private val BeamColor4 = Color(0xFF1B9388)

/** `linear-gradient(135deg, ...)` for both the wash and the ring. */
private const val GradientDegrees = 135f

/** The ring and the bloom are this wide; the `md` preset's `borderWidth` is 1px. */
private const val RingWidthDp = 1.5f

/** The `::before` mask keeps the wash to this far in from each edge, fading linearly. */
private const val EdgeFadeDp = 28f

/** `box-shadow: inset 0 0 9px 1px color-mix(in oklab, var(--primary) 20%, transparent)`, at 35% here. */
private const val ShadowBlurDp = 9f
private const val ShadowSpreadDp = 1f
private const val ShadowAlpha = 0.35f

/** The bloom's `filter: blur(8px)`; css blur lengths are a standard deviation. */
private const val BloomBlurDp = 8f

/** Per-theme layer strengths. The `md` preset (`sizeThemePresets.md`) has 0.42 and 0.26 here. */
private fun innerOpacity(dark: Boolean) = if (dark) 0.8f else 0.5f

/** The ring carries the beam, so it gains the most; the `md` preset has 0.26 and 0.12. */
private fun strokeOpacity(dark: Boolean) = if (dark) 0.9f else 0.55f

/** The `md` preset has 0.24 and 0.34. */
private fun bloomOpacity(dark: Boolean) = if (dark) 0.6f else 0.5f

/** The wash's primary and `--color-2` alphas; the web mixes in 18% and 10%. */
private const val WashPrimaryAlpha = 0.28f
private const val WashColor2Alpha = 0.16f

/** The conic window shared by `::before` and `::after`, as (turn, alpha) stops. */
internal val BeamWindowStops = listOf(
  0f to 0f, 0.30f to 0f, 0.36f to 0.1f, 0.44f to 0.35f, 0.52f to 1f,
  0.80f to 1f, 0.86f to 0.35f, 0.92f to 0.1f, 0.95f to 0f, 1f to 0f,
)

/** The bloom's conic highlight in dark mode (white), as (turn, alpha) stops. */
internal val BeamBloomStopsDark = listOf(
  0f to 0f, 0.58f to 0f, 0.62f to 0.03f, 0.65f to 0.08f, 0.67f to 0.2f, 0.69f to 0.45f, 0.70f to 0.85f,
  0.705f to 0.85f, 0.715f to 0.45f, 0.73f to 0.2f, 0.75f to 0.08f, 0.78f to 0.03f, 0.82f to 0f, 1f to 0f,
)

/** The bloom's conic highlight in light mode (black), as (turn, alpha) stops. */
internal val BeamBloomStopsLight = listOf(
  0f to 0f, 0.58f to 0f, 0.62f to 0.02f, 0.65f to 0.08f, 0.67f to 0.2f, 0.69f to 0.4f, 0.70f to 0.6f,
  0.705f to 0.6f, 0.715f to 0.4f, 0.73f to 0.2f, 0.75f to 0.08f, 0.78f to 0.02f, 0.82f to 0f, 1f to 0f,
)

/**
 * Runs the web's teal border beam around a rounded rectangle with
 * [cornerRadius] while [active]. It fades in over 0.6 s and out over 0.5 s,
 * as on the web, draws above the content, and stays off when animations are
 * removed. Every frame changes only the draw phase.
 */
@Composable
internal fun Modifier.navigatorBeam(active: Boolean, cornerRadius: Dp, durationMillis: Int = 4000): Modifier {
  // "remove animations" is android's reduce motion; the web and iOS turn the beam off for it, so it does not freeze
  val running = active && !NavigatorTheme.reduceMotion
  val palette = NavigatorTheme.palette
  val inspection = LocalInspectionMode.current
  // previews draw one still frame, so the beam shows at full strength there.
  val opacity = remember { Animatable(if (inspection && running) 1f else 0f) }
  LaunchedEffect(running) {
    // the web restarts its fade keyframes from 0 or 1; picking up from the current value avoids a jump
    // when an answer stops and a new one starts within half a second
    opacity.animateTo(if (running) 1f else 0f, tween(if (running) FadeInMillis else FadeOutMillis, easing = CssEase))
  }
  // keeps the layers on screen while they fade out
  val mounted by remember { derivedStateOf { opacity.value > 0f || opacity.targetValue > 0f } }
  if (!mounted && !running) return this
  // the web's linear `beam-spin`: one clockwise turn per duration, from 12 o'clock each time it starts
  val turn = rememberInfiniteTransition(label = "navigator beam")
    .animateFloat(0f, 360f, infiniteRepeatable(tween(durationMillis, easing = LinearEasing)), label = "beam angle")
  val primary = palette.primary
  val dark = palette.isDark
  return drawWithCache {
    // a zero-size pass has no edge to light, and the bloom blur needs a nonzero radius
    if (size.minDimension <= 0f) return@drawWithCache onDrawWithContent { drawContent() }
    val ring = RingWidthDp.dp.toPx()
    val radius = cornerRadius.toPx().coerceAtMost(size.minDimension / 2)
    val outline = Path().apply { addRoundRect(RoundRect(size.toRect(), CornerRadius(radius))) }
    val line = cssGradientLine(size.width, size.height, GradientDegrees)
    val lineStart = Offset(line[0], line[1])
    val lineEnd = Offset(line[2], line[3])
    val wash = Brush.linearGradient(listOf(primary.copy(alpha = WashPrimaryAlpha), BeamColor2.copy(alpha = WashColor2Alpha)), lineStart, lineEnd)
    val ringBrush = Brush.linearGradient(listOf(BeamColor1, BeamColor4, BeamColor2), lineStart, lineEnd)
    val edgeFade = EdgeFadeDp.dp.toPx()
    // `mask-composite: add` of a top-and-bottom fade and a left-and-right fade is a source-over union
    val edgeMask = ShaderBrush(
      CompositeShader(
        dst = edgeFadeShader(size.height, edgeFade, vertical = true),
        src = edgeFadeShader(size.width, edgeFade, vertical = false),
        blendMode = BlendMode.SrcOver,
      ),
    )
    val band = 1.dp.toPx()
    // the inset shadow's gaussian falloff as 1dp bands; it is below 0.2% alpha past the last one
    val shadowBands = generateSequence(0) { it + 1 }
      .map { index -> insetShadowCoverage(depth = index + 0.5f) }
      .takeWhile { it >= 0.01f }
      .map { coverage -> primary.copy(alpha = ShadowAlpha * coverage) }
      .toList()
    val windowShader = conicShader(size.center, BeamWindowStops, Color.White)
    val windowBrush = ShaderBrush(windowShader)
    // the web blurs the bloom before its 1px ring mask, so the blur only softens the highlight along the
    // edge and pulls in transparency from outside the box. blurring the stops around the circle and
    // scaling by that edge loss gives the same hairline without an offscreen blur on any api level.
    // 8dp spans fewer degrees far from the center; the mean half side stands in for the whole edge
    val bloomSigma = BloomBlurDp.dp.toPx() / (2 * PI.toFloat() * (size.width + size.height) / 4)
    val bloomShader = conicShader(size.center, blurConicStops(if (dark) BeamBloomStopsDark else BeamBloomStopsLight, bloomSigma), if (dark) Color.White else Color.Black)
    val bloomBrush = ShaderBrush(bloomShader)
    val bloomEdge = normalCdf(0.5 * RingWidthDp / BloomBlurDp).toFloat()
    val turnMatrix = android.graphics.Matrix()
    val glowLayer = Paint()
    val ringLayer = Paint()
    val ringTopLeft = Offset(ring / 2, ring / 2)
    val ringSize = Size(size.width - ring, size.height - ring)
    val ringCorner = CornerRadius((radius - ring / 2).coerceAtLeast(0f))
    onDrawWithContent {
      drawContent()
      val alpha = opacity.value
      if (alpha <= 0f) return@onDrawWithContent
      // css conic gradients start at 12 o'clock and android's sweep at 3 o'clock, so turn back a quarter.
      // turning the shaders, not the canvas, keeps the shape still
      turnMatrix.setRotate(turn.value - 90f, center.x, center.y)
      windowShader.setLocalMatrix(turnMatrix)
      bloomShader.setLocalMatrix(turnMatrix)
      // `::before`
      inLayer(glowLayer, alpha * innerOpacity(dark)) {
        drawPath(outline, wash)
        shadowBands.forEachIndexed { index, color -> drawRoundBand(index * band, radius, band, color) }
        drawRect(edgeMask, blendMode = BlendMode.DstIn)
        drawRect(windowBrush, blendMode = BlendMode.DstIn)
      }
      // `::after`
      inLayer(ringLayer, alpha * strokeOpacity(dark)) {
        drawRoundRect(ringBrush, ringTopLeft, ringSize, ringCorner, style = Stroke(ring))
        drawRect(windowBrush, blendMode = BlendMode.DstIn)
      }
      // `[data-beam-bloom]`: one draw, so its opacity needs no layer
      drawRoundRect(bloomBrush, ringTopLeft, ringSize, ringCorner, alpha = alpha * bloomOpacity(dark) * bloomEdge, style = Stroke(ring))
    }
  }
}

/** Draws [content] into an offscreen layer that lands at [alpha], so masks inside it stay local. */
private inline fun DrawScope.inLayer(paint: Paint, alpha: Float, content: DrawScope.() -> Unit) {
  paint.alpha = alpha
  val canvas = drawContext.canvas
  canvas.saveLayer(size.toRect(), paint)
  content()
  canvas.restore()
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

/** A sweep of [tone] whose alpha follows (turn, alpha) [stops]. */
private fun conicShader(center: Offset, stops: List<Pair<Float, Float>>, tone: Color): Shader =
  // every stop keeps the same color, so interpolation stays on the tone in any color space
  SweepGradientShader(center, stops.map { tone.copy(alpha = it.second) }, stops.map { it.first })

private val EdgeFadeColors = listOf(Color.White, Color.White.copy(alpha = 0f), Color.White.copy(alpha = 0f), Color.White)

/** `linear-gradient(white, transparent F, transparent calc(100% - F), white)` along one axis. */
private fun edgeFadeShader(length: Float, fade: Float, vertical: Boolean): Shader {
  val stops = edgeFadeStops(length, fade)
  val end = if (vertical) Offset(0f, stops[0]) else Offset(stops[0], 0f)
  return LinearGradientShader(Offset.Zero, end, EdgeFadeColors, stops.drop(1), TileMode.Clamp)
}

/**
 * The end of the gradient line and its four stop positions (0 to 1 along
 * it) for the `::before` edge fade over [length], after css moves a stop
 * that falls before an earlier one up to it. The line runs past [length]
 * only when [fade] is longer than the box.
 */
internal fun edgeFadeStops(length: Float, fade: Float): List<Float> {
  val second = fade
  val third = maxOf(length - fade, second)
  val fourth = maxOf(length, third)
  return listOf(fourth, 0f, second / fourth, third / fourth, 1f)
}

/**
 * The start and end points (x0, y0, x1, y1) of a css `linear-gradient` at
 * [degrees] across a [width] by [height] box: the line runs through the
 * center, and the corners it leaves and reaches sit exactly on its ends.
 */
internal fun cssGradientLine(width: Float, height: Float, degrees: Float): FloatArray {
  val radians = degrees * PI.toFloat() / 180f
  val dx = sin(radians)
  val dy = -cos(radians)
  val half = (abs(width * dx) + abs(height * dy)) / 2
  val cx = width / 2
  val cy = height / 2
  return floatArrayOf(cx - dx * half, cy - dy * half, cx + dx * half, cy + dy * half)
}

/**
 * How much of an inset box-shadow's color shows [depth] in from the edge,
 * for a css [blur] radius (twice the standard deviation) and [spread].
 */
internal fun insetShadowCoverage(depth: Float, blur: Float = ShadowBlurDp, spread: Float = ShadowSpreadDp): Float =
  (1.0 - normalCdf((depth - spread) / (blur / 2.0))).toFloat()

/** The (turn, alpha) [stops] value at [turn], wrapping around the circle. */
internal fun conicValue(stops: List<Pair<Float, Float>>, turn: Float): Float {
  val u = turn - kotlin.math.floor(turn)
  if (u <= stops.first().first) return stops.first().second
  for (index in 1..stops.lastIndex) {
    val (end, to) = stops[index]
    if (u <= end) {
      val (start, from) = stops[index - 1]
      return if (end <= start) to else from + (to - from) * (u - start) / (end - start)
    }
  }
  return stops.last().second
}

/**
 * The (turn, alpha) [stops] blurred around the circle by a gaussian of
 * [sigma] turns, resampled finely enough to keep the softened peak.
 */
internal fun blurConicStops(stops: List<Pair<Float, Float>>, sigma: Float): List<Pair<Float, Float>> {
  val first = stops.indexOfFirst { it.second > 0f }
  if (!sigma.isFinite() || sigma <= 1e-4f || first < 0) return stops
  val last = stops.indexOfLast { it.second > 0f }
  val reach = 4 * sigma
  val low = (stops[(first - 1).coerceAtLeast(0)].first - reach).coerceAtLeast(0f)
  val high = (stops[(last + 1).coerceAtMost(stops.lastIndex)].first + reach).coerceAtMost(1f)
  val taps = 24
  val weights = FloatArray(taps * 2 + 1) { index ->
    val offset = (index - taps) * reach / taps
    exp(-0.5f * (offset / sigma) * (offset / sigma))
  }
  val total = weights.sum()
  fun blurred(turn: Float): Float {
    var value = 0f
    for (index in weights.indices) value += weights[index] * conicValue(stops, turn - (index - taps) * reach / taps)
    return value / total
  }
  // two samples per sigma keep the softened peak within a percent of its true height
  val count = ((high - low) / (sigma / 2)).toInt().coerceIn(24, 240)
  return buildList {
    if (low > 0f) add(0f to blurred(0f))
    for (index in 0..count) {
      val turn = low + (high - low) * index / count
      add(turn to blurred(turn))
    }
    if (high < 1f) add(1f to blurred(1f))
  }
}

/** The standard normal cumulative distribution, within about 1e-7 (Abramowitz and Stegun 7.1.26). */
internal fun normalCdf(x: Double): Double {
  val z = abs(x) / sqrt(2.0)
  val t = 1.0 / (1.0 + 0.3275911 * z)
  val poly = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))))
  val erf = 1.0 - poly * exp(-z * z)
  return if (x >= 0) 0.5 * (1.0 + erf) else 0.5 * (1.0 - erf)
}

@Composable
private fun BeamPreviewCard(dark: Boolean) {
  NavigatorTheme(darkTheme = dark) {
    Box(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.l)) {
      Box(
        Modifier
          .fillMaxWidth()
          .height(160.dp)
          .background(NavigatorTheme.palette.card, RoundedCornerShape(AskMetrics.radius))
          .navigatorBeam(active = true, cornerRadius = AskMetrics.radius),
      )
    }
  }
}

@Preview(name = "Beam, dark")
@Composable
private fun NavigatorBeamDarkPreview() = BeamPreviewCard(dark = true)

@Preview(name = "Beam, light")
@Composable
private fun NavigatorBeamLightPreview() = BeamPreviewCard(dark = false)
