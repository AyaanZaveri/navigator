package app.navigator.ui.downloads

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.Lucide
import app.navigator.ui.components.LucidePaths
import app.navigator.ui.components.ShimmerText
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/**
 * The one download control, ported from `DownloadRing` in Swift: a ring
 * that fills with the transfer and holds a glyph for each state (arrow,
 * percent, stop square, retry, check). The same ring appears on the
 * Download pill, episode cards, shelf cards and the offline title page.
 *
 * Rings 32dp and larger show the percent inside; smaller rings stay empty
 * and the label beside them carries the number. A wait of unknown length
 * spins a quarter arc. A new glyph pops in from 25% on a light spring.
 * Reduce motion cross-fades the glyph and fills the arc without easing.
 *
 * The ring is decorative for TalkBack: label the control that holds it
 * and give it [spokenValue] as its state.
 */
// parity: downloads.screen
@Composable
fun DownloadRing(
  phase: DownloadPhase,
  modifier: Modifier = Modifier,
  diameter: Dp = 36.dp,
  /** The arc and glyph color before the file is ready. */
  tint: Color = NavigatorTheme.palette.foreground,
  /** The faint full circle behind the arc. */
  track: Color? = null,
  /** The arc's width. 2.5dp on rings 32dp and larger, 2dp below that. */
  stroke: Dp? = null,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val destructive = NavigatorTheme.palette.destructive
  val lineWidth = stroke ?: if (diameter >= 32.dp) 2.5.dp else 2.dp
  val arcColor = if (phase == DownloadPhase.Failed) destructive else tint
  val trackColor = track ?: tint.copy(alpha = 0.18f)
  val target = phase.fraction

  // progress arrives every half second; a linear fill of the same length keeps the arc moving without steps.
  val arc = remember { Animatable((target ?: 0.0).toFloat()) }
  LaunchedEffect(target, phase == DownloadPhase.Ready) {
    val value = (target ?: return@LaunchedEffect).toFloat()
    when {
      reduceMotion -> arc.snapTo(value)
      phase == DownloadPhase.Ready -> arc.animateTo(value, Motion.removal())
      else -> arc.animateTo(value, tween(500, easing = LinearEasing))
    }
  }

  Box(
    modifier
      .size(diameter)
      .clearAndSetSemantics { },
    contentAlignment = Alignment.Center,
  ) {
    Canvas(Modifier.size(diameter)) {
      val width = lineWidth.toPx()
      val inset = width / 2
      val box = Size(size.width - width, size.height - width)
      drawCircle(trackColor, radius = (size.minDimension - width) / 2, style = Stroke(width))
      // no arc once a download is cancelled or removed; winding it back read as the file un-downloading.
      if (phase != DownloadPhase.None && target != null && arc.value > 0f) {
        drawArc(
          color = arcColor,
          startAngle = -90f,
          sweepAngle = 360f * arc.value.coerceIn(0f, 1f),
          useCenter = false,
          topLeft = Offset(inset, inset),
          size = box,
          style = Stroke(width, cap = StrokeCap.Round),
        )
      }
    }
    if (phase != DownloadPhase.None && target == null) {
      RingSpinner(arcColor, lineWidth, diameter)
    }
    Glyph(phase, diameter, lineWidth, tint, reduceMotion)
  }
}

private enum class GlyphKind { arrow, number, stop, retry, check, empty }

private fun glyphKind(phase: DownloadPhase, showsNumber: Boolean): GlyphKind = when (phase) {
  DownloadPhase.None -> GlyphKind.arrow
  is DownloadPhase.Transferring -> if (phase.progress != null && showsNumber) GlyphKind.number else GlyphKind.empty
  is DownloadPhase.Paused -> GlyphKind.stop
  DownloadPhase.Failed -> GlyphKind.retry
  DownloadPhase.Ready -> GlyphKind.check
  DownloadPhase.Preparing, DownloadPhase.Queued, DownloadPhase.Waiting -> GlyphKind.empty
}

@Composable
private fun Glyph(phase: DownloadPhase, diameter: Dp, lineWidth: Dp, tint: Color, reduceMotion: Boolean) {
  val destructive = NavigatorTheme.palette.destructive
  val density = LocalDensity.current
  val showsNumber = diameter >= 32.dp
  val iconSize = (diameter.value * 0.5f).let { kotlin.math.round(it) }.dp
  // the signs below have 80% of the ring's line, which keeps them at the ring's weight.
  AnimatedContent(
    targetState = glyphKind(phase, showsNumber),
    transitionSpec = {
      if (reduceMotion) {
        ContentTransform(fadeIn(Motion.easeOut(200)), fadeOut(Motion.easeOut(200)))
      } else {
        // a little overshoot, so a new glyph pops into place.
        (scaleIn(Motion.spring(0.4f, bounce = 0.35f), initialScale = 0.25f) + fadeIn(Motion.easeOut(200)))
          .togetherWith(scaleOut(Motion.easeOut(150), targetScale = 0.25f) + fadeOut(Motion.easeOut(150)))
      }
    },
    contentAlignment = Alignment.Center,
    label = "download glyph",
  ) { kind ->
    // every sign fills the ring's own frame. compose moves each box to whole pixels by itself,
    // so a smaller box for a sign put the check beside the ring's middle.
    Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
      when (kind) {
        GlyphKind.arrow -> RingIcon(Lucide.arrowDown, iconSize, lineWidth * 0.8f, tint)
        GlyphKind.number -> {
          // the ring has a fixed size, so the number does too: sized from the ring, not the font scale.
          val size = with(density) { (diameter * 0.3f).toSp() }
          Text(
            phase.percent?.toString().orEmpty(),
            style = TextStyle(
              fontFamily = TypeRole.body.style.fontFamily,
              fontWeight = NavigatorFace.semibold.weight,
              fontSize = size,
              letterSpacing = with(density) { (-0.2).dp.toSp() },
              fontFeatureSettings = "tnum",
            ),
            color = tint,
            maxLines = 1,
            softWrap = false,
          )
        }
        GlyphKind.stop -> {
          // a paused download keeps its arc; the filled square, as on system download rings, marks the stop.
          val side = (diameter.value * 0.32f * 2).let { kotlin.math.round(it) / 2 }.dp
          Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(
              tint,
              topLeft = Offset(center.x - side.toPx() / 2, center.y - side.toPx() / 2),
              size = Size(side.toPx(), side.toPx()),
              cornerRadius = CornerRadius(diameter.toPx() * 0.06f),
            )
          }
        }
        GlyphKind.retry -> RingIcon(Lucide.rotateCcw, iconSize * 0.9f, lineWidth * 0.8f, destructive)
        GlyphKind.check -> RingIcon(Lucide.check, iconSize, lineWidth * 0.8f, tint)
        GlyphKind.empty -> Unit
      }
    }
  }
}

/** A Lucide icon [size] wide in the middle of the ring's own frame, with a [line] as heavy as the ring needs. */
@Composable
private fun RingIcon(icon: Lucide, size: Dp, line: Dp, tint: Color) {
  val path = LucidePaths.path(icon)
  // lucide's check sits half a unit above the middle of its grid. lucide's own circle-check
  // centers it, so this does too.
  val middle = Offset(12f, if (icon == Lucide.check) 11.5f else 12f)
  Canvas(Modifier.fillMaxSize()) {
    val scale = size.toPx() / 24f
    translate(center.x - middle.x * scale, center.y - middle.y * scale) {
      scale(scale, pivot = Offset.Zero) {
        // the canvas is scaled to the grid, so the line is in grid units.
        drawPath(path, tint, style = Stroke(line.toPx() / scale, cap = StrokeCap.Round, join = StrokeJoin.Round))
      }
    }
  }
}

/**
 * A quarter arc that turns once a second while the wait has no length. It
 * is a loading indicator, so it keeps turning under reduce motion, as the
 * system spinner does.
 */
@Composable
private fun RingSpinner(color: Color, lineWidth: Dp, diameter: Dp) {
  val transition = rememberInfiniteTransition(label = "ring spinner")
  val angle = transition.animateFloat(
    initialValue = 0f,
    targetValue = 360f,
    animationSpec = infiniteRepeatable(tween(1_000, easing = LinearEasing), RepeatMode.Restart),
    label = "ring spinner angle",
  )
  Canvas(Modifier.size(diameter)) {
    val width = lineWidth.toPx()
    rotate(angle.value) {
      drawArc(
        color = color,
        startAngle = -90f,
        sweepAngle = 90f,
        useCenter = false,
        topLeft = Offset(width / 2, width / 2),
        size = Size(size.width - width, size.height - width),
        style = Stroke(width, cap = StrokeCap.Round),
      )
    }
  }
}

/**
 * The status text beside a ring, ported from `DownloadStatusText` in
 * `DownloadRing.swift`: shimmer while the wait has no length, plain text
 * with tabular digits once the ring shows real progress.
 */
@Composable
fun DownloadStatusText(
  phase: DownloadPhase,
  modifier: Modifier = Modifier,
  text: String? = null,
  role: TypeRole = TypeRole.footnote,
  color: Color = NavigatorTheme.palette.mutedForeground,
  highlight: Color = NavigatorTheme.palette.foreground,
) {
  val value = text ?: stringResource(phase.label)
  if (phase.shimmers) {
    ShimmerText(text = value, modifier = modifier, role = role, color = color, highlight = highlight)
  } else {
    Text(
      value,
      modifier = modifier,
      style = role.style.copy(fontFeatureSettings = "tnum"),
      color = color,
    )
  }
}

@Preview
@Composable
private fun DownloadRingPreview() {
  NavigatorTheme(darkTheme = false) {
    Row(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.l)) {
      listOf(
        DownloadPhase.None,
        DownloadPhase.Queued,
        DownloadPhase.Transferring(0.42),
        DownloadPhase.Paused(0.7),
        DownloadPhase.Failed,
        DownloadPhase.Ready,
      ).forEach { phase -> DownloadRing(phase, Modifier.padding(end = Spacing.s)) }
    }
  }
}
