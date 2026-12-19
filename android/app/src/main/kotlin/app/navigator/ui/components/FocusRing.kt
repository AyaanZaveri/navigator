package app.navigator.ui.components

import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.NavigatorTheme

/**
 * Draws a 2dp ring in the palette's ring color while [interaction] has
 * keyboard or D-pad focus. Use it on any clickable that passes
 * `indication = null` (cards, tab items, rows), because that also drops
 * the ripple's focus overlay and leaves keyboard users with no visible stop.
 *
 *     Modifier.focusRing(interaction, RoundedCornerShape(Radius.card))
 *       .clickable(interaction, indication = null) { ... }
 *
 * Touch never focuses these controls, so the ring only shows with a keyboard.
 */
@Composable
fun Modifier.focusRing(interaction: InteractionSource, shape: Shape = RoundedCornerShape(0.dp)): Modifier {
  val focused by interaction.collectIsFocusedAsState()
  val color = NavigatorTheme.palette.ring
  return this.drawWithContent {
    drawContent()
    if (focused) {
      val width = 2.dp.toPx()
      drawOutline(shape.createOutline(size, layoutDirection, this), color, style = Stroke(width))
    }
  }
}
