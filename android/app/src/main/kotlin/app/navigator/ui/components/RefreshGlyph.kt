package app.navigator.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.Lucide
import app.navigator.ui.theme.NavigatorTheme

/**
 * The Refresh arrows turn while a list loads, instead of giving way to a
 * spinner, so the control keeps its shape. A turn takes 0.8 seconds on a
 * linear clock. When the load ends, the arrows finish the turn they are on
 * and stop upright, so even a fast refresh shows one full turn. Under
 * reduce motion the arrows dim instead.
 */
@Composable
fun RefreshGlyph(spinning: Boolean, tint: Color, size: Dp = 18.dp) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val rotation = remember { Animatable(0f) }
  LaunchedEffect(spinning, reduceMotion) {
    if (reduceMotion) {
      rotation.snapTo(0f)
      return@LaunchedEffect
    }
    if (spinning) {
      while (true) {
        val left = 1f - rotation.value / 360f
        rotation.animateTo(360f, tween((turnMillis * left).toInt().coerceAtLeast(1), easing = LinearEasing))
        rotation.snapTo(0f)
      }
    } else if (rotation.value > 0f) {
      val left = 1f - rotation.value / 360f
      rotation.animateTo(360f, tween((turnMillis * left).toInt().coerceAtLeast(1), easing = LinearEasing))
      rotation.snapTo(0f)
    }
  }
  LucideIcon(
    Lucide.refreshCw,
    size = size,
    tint = tint,
    modifier = Modifier
      .graphicsLayer { rotationZ = rotation.value }
      .alpha(if (reduceMotion && spinning) 0.45f else 1f),
  )
}

private const val turnMillis = 800f
