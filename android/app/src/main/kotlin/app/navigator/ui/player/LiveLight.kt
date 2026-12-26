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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import app.navigator.ui.live.LiveLogoTile
import app.navigator.ui.player.components.PlayerMotion

/** SwiftUI's `easeOut`. */
internal val LiveEaseOut = CubicBezierEasing(0f, 0f, 0.58f, 1f)

/** The gray of a row in the guide without a color. */
private val PlainColor = Color(0.15f, 0.15f, 0.15f)

/** Opaque so the first video frame cannot show through before the player fades it in. */
internal fun liveLoadingBackdrop(color: Color): Color =
  color.copy(alpha = 0.4f).compositeOver(Color.Black)

/** A [value] that holds still once [follows] is false, so what leaves the screen does not change on the way out. */
@Composable
internal fun <T> rememberWhile(follows: Boolean, value: T): T {
  val kept = remember { Kept(value) }
  if (follows) kept.value = value
  return kept.value
}

private class Kept<T>(var value: T)

// parity: browse.live-tv
/**
 * One bottom glow while a channel loads. It sits over the last picture on a
 * switch and over a dim channel color when [alone]. Keep that color [flat]
 * while the phone turns, then bring in the glow with the controls.
 */
@Composable
internal fun LiveLight(tint: LiveLogoTile.Tint?, shown: Boolean, flat: Boolean, alone: Boolean) {
  val color = animateColorAsState(tint?.color ?: PlainColor, tween(240, easing = LiveEaseOut), label = "live color")
  val alpha by animateFloatAsState(if (shown) 1f else 0f, PlayerMotion.ease(240), label = "live light")
  val glow by animateFloatAsState(if (flat) 0f else 1f, tween(400, easing = LiveEaseOut), label = "live glow")
  val needsBackdrop = flat || alone
  val backdropAlpha by animateFloatAsState(
    if (needsBackdrop) 1f else 0f,
    if (needsBackdrop) tween(400, easing = LiveEaseOut) else snap(),
    label = "live backdrop",
  )
  Box(
    Modifier
      .fillMaxSize()
      .graphicsLayer { this.alpha = alpha }
      .drawWithCache {
        val base = color.value
        val backdrop = liveLoadingBackdrop(base)
        val rising = Brush.verticalGradient(
          0.36f to base.copy(alpha = 0f), 0.62f to base.copy(alpha = 0.4f),
          0.82f to base.copy(alpha = 0.8f), 1f to base.copy(alpha = 0.9f),
        )
        onDrawBehind {
          // A snap can arrive a frame late. Reveal a held picture immediately.
          if (needsBackdrop) drawRect(backdrop, alpha = backdropAlpha)
          if (glow > 0f) drawRect(rising, alpha = glow)
        }
      },
  )
}
