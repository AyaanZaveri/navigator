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
 * - The gutter is 16dp, 24dp from 640dp and 32dp from 1024dp. The gap is
 *   12dp, or 16dp from 640dp.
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
  val phoneMinimum: Float = 100f,
  val roomyMinimum: Float = 136f,
  val wideMinimum: Float = 144f,
  val phoneColumnLimit: Int = 3,
  val reserved: Dp = 0.dp,
) {
  val gutter: Dp
    get() = when {
      windowWidth >= 1024.dp -> Spacing.xxxl
      windowWidth >= 640.dp -> Spacing.xxl
      else -> Spacing.l
    }

  val gap: Dp get() = if (windowWidth >= 640.dp) Spacing.l else Spacing.m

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
