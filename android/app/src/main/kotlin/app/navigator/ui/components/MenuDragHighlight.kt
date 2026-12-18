package app.navigator.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import app.navigator.core.HapticFeedback
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.Motion
import kotlinx.coroutines.launch

/** Draws one pill behind the rows. Its bounds move together and retarget mid-slide. */
@Composable
internal fun MenuDragHighlight(
  drag: MenuDrag,
  fill: Color,
  reduceMotion: Boolean,
  modifier: Modifier = Modifier,
  radius: Dp = MenuRowRadius,
) {
  val haptics = LocalHaptics.current
  val radiusPx = with(LocalDensity.current) { radius.toPx() }
  val scope = rememberCoroutineScope()
  val position = remember { Animatable(Rect.Zero, Rect.VectorConverter) }
  val opacity = remember { Animatable(0f) }
  val highlighted = drag.highlighted
  val bounds = drag.highlightedLocalBounds?.takeUnless { it.isEmpty }

  LaunchedEffect(highlighted) {
    if (highlighted != null) haptics.play(HapticFeedback.selection)
  }

  LaunchedEffect(bounds, reduceMotion) {
    if (bounds != null) {
      if (reduceMotion || opacity.value <= HIDDEN_ALPHA) {
        position.snapTo(bounds)
      } else {
        // Let Animatable retarget from the in-flight position and velocity.
        scope.launch { position.animateTo(bounds, Motion.segment()) }
      }
    }
    opacity.animateTo(if (bounds == null) 0f else 1f, Motion.easeOut(120))
  }

  Box(
    modifier.drawBehind {
      val alpha = opacity.value
      val rect = position.value
      if (alpha <= HIDDEN_ALPHA || rect.isEmpty) return@drawBehind
      drawRoundRect(
        color = fill.copy(alpha = fill.alpha * alpha),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = CornerRadius(radiusPx),
      )
    },
  )
}

private const val HIDDEN_ALPHA = 0.001f
