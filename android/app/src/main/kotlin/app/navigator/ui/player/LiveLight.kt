package app.navigator.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import app.navigator.ui.live.LiveLogoTile
import app.navigator.ui.player.components.PlayerMotion
import kotlin.math.max

/** SwiftUI's `easeOut`. */
internal val LiveEaseOut = CubicBezierEasing(0f, 0f, 0.58f, 1f)

/** The grays of a row in the guide without a color. */
private val PlainColor = Color(0.15f, 0.15f, 0.15f)
private val PlainNear = Color(0.21f, 0.21f, 0.21f)

/** A [value] that holds still once [follows] is false, so what leaves the screen does not change on the way out. */
@Composable
internal fun <T> rememberWhile(follows: Boolean, value: T): T {
  val kept = remember { Kept(value) }
  if (follows) kept.value = value
  return kept.value
}

private class Kept<T>(var value: T)

/**
 * The channel's color while its picture is on the way: the row the viewer
 * chose in the guide, opened up. It comes from the side the logo is on.
 *
 * [shown] is false once the picture is up. It is [flat] while the phone is
 * about to turn, since one color looks the same all the way, and [alone]
 * when there is no last picture behind it.
 */
@Composable
internal fun LiveLight(tint: LiveLogoTile.Tint?, shown: Boolean, flat: Boolean, alone: Boolean) {
  val color = animateColorAsState(tint?.color ?: PlainColor, tween(240, easing = LiveEaseOut), label = "live color")
  val near = animateColorAsState(tint?.aired ?: PlainNear, tween(240, easing = LiveEaseOut), label = "live near color")
  val alpha by animateFloatAsState(if (shown) 1f else 0f, PlayerMotion.ease(240), label = "live light")
  val flatness by animateFloatAsState(if (flat) 1f else 0f, tween(400, easing = LiveEaseOut), label = "live flat")
  // only a last picture that goes away gives its place slowly. one that comes is there at once.
  val solo by animateFloatAsState(if (alone) 1f else 0f, if (alone) tween(400, easing = LiveEaseOut) else snap(), label = "live alone")
  Box(
    Modifier
      .fillMaxSize()
      .graphicsLayer { this.alpha = alpha }
      .drawWithCache {
        val base = color.value
        val lit = near.value
        val rising = Brush.verticalGradient(
          0.36f to base.copy(alpha = 0f), 0.62f to base.copy(alpha = 0.4f),
          0.82f to base.copy(alpha = 0.8f), 1f to base.copy(alpha = 0.9f),
        )
        val beside = Brush.radialGradient(
          0f to lit, 0.36f to base, 0.58f to base.copy(alpha = 0.62f),
          0.8f to base.copy(alpha = 0.22f), 1f to base.copy(alpha = 0f),
          center = Offset(size.width * 0.08f, size.height * 0.94f),
          radius = max(1f, max(size.width, size.height) * 1.05f),
        )
        onDrawBehind {
          if (flatness > 0f) drawRect(base, alpha = flatness)
          // a snapped value lands a frame late. the light beside the logo goes at once.
          val beyond = if (alone) solo else 0f
          if (beyond < 1f) drawRect(rising, alpha = 1f - beyond)
          val radial = beyond * (1f - flatness)
          if (radial > 0f) drawRect(beside, alpha = radial)
        }
      },
  )
}
