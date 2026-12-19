package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.Lucide
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing

/**
 * Lays children out in rows and wraps to a new row when one is full, like a
 * wrapping flex row on mobile, ported from `FlowLayout.swift` onto
 * [FlowRow]. Each row aligns by [alignment] (start, center or end, mirrored
 * for right-to-left), and children center vertically in their row.
 *
 *     FlowLayout(spacing = Spacing.s, alignment = Alignment.CenterHorizontally) {
 *       DetailChip(text = "2024")
 *       DetailChip(text = "2h 10m")
 *     }
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlowLayout(
  modifier: Modifier = Modifier,
  spacing: Dp = Spacing.s,
  lineSpacing: Dp? = null,
  alignment: Alignment.Horizontal = Alignment.Start,
  content: @Composable FlowRowScope.() -> Unit,
) {
  FlowRow(
    modifier = modifier,
    horizontalArrangement = Arrangement.spacedBy(spacing, alignment),
    verticalArrangement = Arrangement.spacedBy(lineSpacing ?: spacing),
    itemVerticalAlignment = Alignment.CenterVertically,
    content = content,
  )
}

@Preview
@Composable
private fun FlowLayoutPreview() {
  NavigatorTheme(darkTheme = true) {
    Column(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
    ) {
      FlowLayout(Modifier.width(240.dp), alignment = Alignment.CenterHorizontally) {
        DetailChip(text = "2024")
        DetailChip(text = "3 seasons")
        DetailChip(text = "52m")
        DetailChip(text = "8.4", icon = Lucide.star, filledIcon = true)
        DetailChip(text = "TV-MA")
      }
    }
  }
}
