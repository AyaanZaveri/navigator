package app.navigator.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import app.navigator.ui.theme.Spacing

/**
 * The column maths every poster grid shares: Search, Downloads and the
 * library browser. A card is the size it is everywhere else.
 *
 * - The gutter is 16dp, 24dp from 640dp, 40dp from 1000dp and 48dp from 1280dp. The gap is
 *   16dp on every width.
 * - A column needs at least [phoneMinimum], [roomyMinimum] or
 *   [wideMinimum] dp by window width, scaled by the font size up to 1.5.
 *   Phones keep at most [phoneColumnLimit] columns.
 * - [reserved] takes room from the trailing side, for a control that sits
 *   over the grid, such as the letter scrubber.
 *
 *     val grid = PosterGridMath(windowWidth = maxWidth, textScale = fontScale)
 *     LazyVerticalGrid(GridCells.Fixed(grid.columns), horizontalArrangement = Arrangement.spacedBy(grid.gap))
 */
@Immutable
internal class PosterGridMath(
  val windowWidth: Dp,
  val textScale: Float = 1f,
  // 96, so a 360dp phone keeps three columns with the 16dp gap.
  val phoneMinimum: Float = 96f,
  val roomyMinimum: Float = 136f,
  val wideMinimum: Float = 144f,
  val phoneColumnLimit: Int = 3,
  val reserved: Dp = 0.dp,
) {
  val gutter: Dp
    get() = when {
      windowWidth >= 1280.dp -> Spacing.huge
      windowWidth >= 1000.dp -> 40.dp
      windowWidth >= 640.dp -> Spacing.xxl
      else -> Spacing.l
    }

  // twice the 8dp gap between a poster and its title, so each title reads as its own poster's and not the next row's.
  val gap: Dp get() = Spacing.l

  /** The room between the gutters. */
  val width: Dp get() = max(1.dp, windowWidth - gutter * 2 - reserved)

  val columns: Int
    get() {
      val minimum = when {
        windowWidth >= 1024.dp -> wideMinimum
        windowWidth >= 640.dp -> roomyMinimum
        else -> phoneMinimum
      }
      val fit = ((width.value + gap.value) / (minimum * textScale.coerceIn(1f, 1.5f) + gap.value)).toInt()
      return maxOf(1, if (windowWidth < 640.dp) minOf(phoneColumnLimit, fit) else fit)
    }

  val cardWidth: Dp get() = (width - gap * (columns - 1)) / columns
}
