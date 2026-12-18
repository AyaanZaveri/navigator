package app.navigator.ui.components

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import app.navigator.ui.theme.ControlMetrics
import androidx.compose.ui.unit.dp

/**
 * Where a tab root (Home, Library, Downloads) puts its header: one 48dp row
 * [top] under the status bar, with the large title at the gutter and the
 * account pill at the trailing end. Home has no title, so it puts its pill
 * on the same row, and the pill stays still when the tab changes.
 */
object TabRootHeader {
  /**
   * The row's gap under the status bar: the 6dp title pages leave above
   * Back and the pill, so the pill does not jump when a title opens. At 16dp
   * it sat low, 10dp under where every title page puts it.
   */
  val top: Dp = 6.dp
}

/**
 * Centers a tab root's large title on the header row's 48dp line. With large
 * text the title grows downward, so the buttons beside it keep their place.
 */
fun Modifier.tabRootTitleLine(): Modifier = heightIn(min = ControlMetrics.minHeight).wrapContentHeight(Alignment.CenterVertically)
