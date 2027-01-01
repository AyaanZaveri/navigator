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
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import app.navigator.core.MatchupTile
import app.navigator.ui.live.LiveLogoTile
import app.navigator.ui.live.toColor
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

internal fun liveLightColors(tint: LiveLogoTile.Tint?, art: MatchupTile?): List<Color> =
  art?.playerTints?.map { it.toColor() } ?: List(4) { tint?.color ?: PlainColor }

// parity: browse.live-tv
/**
 * One bottom glow while a channel loads. It sits over the last picture on a
 * switch and over dim tile colors when [alone]. Keep the backdrop [flat]
 * while the phone turns, then bring in the glow with the controls.
 */
@Composable
internal fun LiveLight(tint: LiveLogoTile.Tint?, art: MatchupTile?, shown: Boolean, flat: Boolean, alone: Boolean) {
  val targetColors = remember(art, tint) { liveLightColors(tint, art) }
  val stops = targetColors.map { animateColorAsState(it, tween(240, easing = LiveEaseOut), label = "live color") }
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
        val colors = stops.map { it.value }
        fun diagonal(tints: List<Color>) = Brush.linearGradient(
          0.20f to tints[0], 0.43f to tints[1], 0.57f to tints[2], 0.80f to tints[3],
        )
        val backdrop = diagonal(colors.map(::liveLoadingBackdrop))
        val mask = Brush.verticalGradient(
          0.36f to Color.Transparent, 0.62f to Color.Black.copy(alpha = 0.4f),
          0.82f to Color.Black.copy(alpha = 0.8f), 1f to Color.Black.copy(alpha = 0.9f),
        )
        val rising = Brush.composite(diagonal(colors), mask, BlendMode.DstIn)
        onDrawBehind {
          // A snap can arrive a frame late. Reveal a held picture immediately.
          if (needsBackdrop) drawRect(backdrop, alpha = backdropAlpha)
          if (glow > 0f) drawRect(rising, alpha = glow)
        }
      },
  )
}
