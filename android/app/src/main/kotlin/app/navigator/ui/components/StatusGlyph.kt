package app.navigator.ui.components

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import app.navigator.core.Lucide
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import kotlin.math.ceil
import kotlin.math.exp

/** What a [StatusGlyph] shows. */
sealed interface StatusPhase {
  /** Nothing yet. */
  data object Blank : StatusPhase

  data object Plus : StatusPhase

  data object Waiting : StatusPhase

  data object Clock : StatusPhase

  /** The circle with a slash: not allowed. */
  data object Blocked : StatusPhase

  /** [fraction] from 0 to 1. */
  data class Progress(val fraction: Float) : StatusPhase

  /** Any other icon. It shares no lines with the rest, so it cross-fades. */
  data class Icon(val icon: Lucide) : StatusPhase
}

/**
 * The icon of a control whose work takes a moment, ported from
 * `StatusGlyph.swift`: a plus, a turning arc while it waits, a clock once it
 * is on its way, and a ring that fills. They are all built on one circle, so
 * the circle stays from state to state and only what differs draws in or
 * out. The plus retracts, the arc closes into the clock's face, and the face
 * unwinds into the progress. Swapping whole icons by scale read as a pop.
 *
 * It is drawn on the Lucide grid at the same stroke, so it matches the icons
 * beside it. With animations off the parts change at once.
 */
@Composable
fun StatusGlyph(
  phase: StatusPhase,
  modifier: Modifier = Modifier,
  size: Dp = ControlMetrics.iconSize,
  strokeWidth: Float = Lucide.plus.defaultStrokeWidth.toFloat(),
  tint: Color = LocalContentColor.current,
) {
  val arc by animateFloatAsState(
    when (phase) {
      StatusPhase.Waiting -> 0.25f
      StatusPhase.Clock, StatusPhase.Blocked -> 1f
      is StatusPhase.Progress -> phase.fraction.coerceIn(0f, 1f)
      else -> 0f
    },
    Motion.spring(0.5f),
    label = "status arc",
  )
  val track by animateFloatAsState(if (phase is StatusPhase.Progress) 0.2f else 0f, Motion.spring(0.4f), label = "status track")
  val plus by drawn(phase == StatusPhase.Plus)
  val hands by drawn(phase == StatusPhase.Clock)
  val slash by drawn(phase == StatusPhase.Blocked)
  val other by drawn(phase is StatusPhase.Icon)
  val turn = turning(phase == StatusPhase.Waiting)
  // the icon that is fading out stays the one it was
  var icon by remember { mutableStateOf<Lucide?>(null) }
  if (phase is StatusPhase.Icon) icon = phase.icon

  Box(modifier.size(size).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
    val lines = remember { GlyphLines() }
    Canvas(Modifier.size(size)) {
      scale(this.size.minDimension / 24f, pivot = Offset.Zero) {
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (track > 0f) drawCircle(tint, radius = 10f, center = Offset(12f, 12f), alpha = track.coerceIn(0f, 1f), style = stroke)
        if (arc > 0.001f) {
          drawArc(
            color = tint,
            startAngle = turn.value - 90f,
            sweepAngle = 360f * arc.coerceAtMost(1f),
            useCenter = false,
            topLeft = Offset(2f, 2f),
            size = Size(20f, 20f),
            alpha = (arc * 12f).coerceAtMost(1f),
            style = stroke,
          )
        }
        line(lines.across, plus, tint, stroke, lines, fromCenter = true)
        line(lines.down, plus, tint, stroke, lines, fromCenter = true)
        line(lines.hands, hands, tint, stroke, lines)
        line(lines.slash, slash, tint, stroke, lines)
      }
    }
    icon?.let { LucideIcon(it, Modifier.graphicsLayer { alpha = other.coerceIn(0f, 1f) }, size = size, strokeWidth = strokeWidth, tint = tint) }
  }
}

/** Lines arrive a little slower than they leave, so the eye follows what is new. */
@Composable
private fun drawn(shown: Boolean): State<Float> {
  val spec: AnimationSpec<Float> = Motion.spring(if (shown) 0.5f else 0.28f)
  return animateFloatAsState(if (shown) 1f else 0f, spec, label = "status line")
}

/**
 * Degrees from the top. While it is [active] it goes around once a second;
 * when that ends it runs on to the top and settles there, so a clock or a
 * progress ring starts where people expect it.
 */
@Composable
private fun turning(active: Boolean): State<Float> {
  val angle = remember { mutableFloatStateOf(0f) }
  LaunchedEffect(active) {
    if (!active && angle.floatValue == 0f) return@LaunchedEffect
    val from = angle.floatValue
    val start = withFrameNanos { it }
    val top = ceil(from / 360f) * 360f
    var seconds = 0f
    while (active || seconds < 1f) {
      withFrameNanos { seconds = (it - start) / 1_000_000_000f }
      angle.floatValue = if (active) (from + seconds * 360f) % 360f else top - (top - from) * exp(-7f * seconds)
    }
    angle.floatValue = 0f
  }
  return angle
}

/** The glyph's lines on the 24-unit icon grid, with the scratch path they are cut into. */
private class GlyphLines {
  val across = measured(listOf(Offset(5f, 12f), Offset(19f, 12f)))
  val down = measured(listOf(Offset(12f, 5f), Offset(12f, 19f)))
  val hands = measured(listOf(Offset(12f, 6f), Offset(12f, 12f), Offset(16f, 14f)))
  val slash = measured(listOf(Offset(9f, 15f), Offset(15f, 9f)))
  val part = Path()

  private fun measured(points: List<Offset>): PathMeasure {
    val path = Path().apply {
      moveTo(points[0].x, points[0].y)
      points.drop(1).forEach { lineTo(it.x, it.y) }
    }
    return PathMeasure().apply { setPath(path, forceClosed = false) }
  }
}

/** Draws [drawn] of a line, from its start, or from its middle both ways. */
private fun DrawScope.line(line: PathMeasure, drawn: Float, tint: Color, stroke: Stroke, lines: GlyphLines, fromCenter: Boolean = false) {
  if (drawn <= 0.001f) return
  val share = drawn.coerceAtMost(1f)
  val length = line.length
  lines.part.reset()
  if (fromCenter) {
    line.getSegment(length * (0.5f - share / 2), length * (0.5f + share / 2), lines.part, startWithMoveTo = true)
  } else {
    line.getSegment(0f, length * share, lines.part, startWithMoveTo = true)
  }
  // the round cap of an almost empty line is a dot that lingers, so the last third fades too
  drawPath(lines.part, tint, alpha = (share * 3f).coerceAtMost(1f), style = stroke)
}

@Preview(showBackground = true)
@Composable
private fun StatusGlyphPreview() {
  NavigatorTheme(darkTheme = false) {
    Row {
      StatusGlyph(StatusPhase.Plus)
      StatusGlyph(StatusPhase.Waiting)
      StatusGlyph(StatusPhase.Clock)
      StatusGlyph(StatusPhase.Progress(0.4f))
      StatusGlyph(StatusPhase.Blocked)
      StatusGlyph(StatusPhase.Icon(Lucide.download))
    }
  }
}
