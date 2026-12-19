package app.navigator.ui.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import app.navigator.ui.theme.NavigatorTheme

/**
 * One line that shows the first of [options] that fits the width it is
 * given, as SwiftUI's `ViewThatFits(in: .horizontal)` with texts. The last
 * option ends in an ellipsis if even it does not fit. List the options
 * from longest to shortest. When [shimmer] is true, the chosen label draws
 * with [ShimmerText] instead of static text.
 */
@Composable
fun FittingText(
  options: List<String>,
  style: TextStyle,
  color: Color,
  modifier: Modifier = Modifier,
  shimmer: Boolean = false,
  highlightColor: Color = NavigatorTheme.palette.foreground,
  announcePolite: Boolean = true,
) {
  val measurer = rememberTextMeasurer()
  BoxWithConstraints(modifier) {
    // measure each option unbounded on one line, so the width is its natural width.
    val text = options.firstOrNull { option ->
      measurer.measure(option, style, softWrap = false, maxLines = 1).size.width <= constraints.maxWidth
    } ?: options.last()
    if (shimmer) {
      ShimmerText(
        text = text,
        style = style,
        color = color,
        highlight = highlightColor,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        announcePolite = announcePolite,
      )
    } else {
      Text(text, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}
