package app.navigator.ui.library

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.ArtworkSize
import app.navigator.core.LibraryLayout
import app.navigator.ui.components.PosterGridMath
import app.navigator.ui.theme.Spacing
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fixed cell sizes for one window width, text size and view, ported from
 * `LibraryGridLayout.swift`. Every row is the same height, so the offset
 * of any title is known before its page arrives, and a letter jump lands
 * exactly.
 *
 * - Posters reuse Search's columns: 2:3 art with a one-line title and the
 *   year. A long title ends in an ellipsis, and TalkBack still reads it whole.
 * - Landscape is 16:9 with fewer columns: two on a phone, about 240dp each
 *   on wider windows.
 * - List is one column (two from 900dp) with a small poster.
 */
@Immutable
internal data class LibraryGridLayout(
  val kind: LibraryLayout,
  val columns: Int,
  val gutter: Dp,
  val gap: Dp,
  val cellWidth: Dp,
  val artWidth: Dp,
  val artHeight: Dp,
  val cellHeight: Dp,
  val rowSpacing: Dp,
  /** Line heights at the current text size, so captions keep their lines whether or not a title wraps. */
  val titleLine: Dp,
  val detailLine: Dp,
  /** False for collections, which have no year: the caption is the title lines only, so no empty band sits under them. */
  val showsDetail: Boolean = true,
) {
  /** From one row's top to the next. */
  val rowPitch: Dp get() = cellHeight + rowSpacing

  /** The rows a screen of [height] shows, for skeletons. */
  fun rows(filling: Dp): Int = max(2, ceil(filling.value / rowPitch.value).toInt() + 1)

  /** The first item of the row that holds [index]. */
  fun rowStart(index: Int): Int = (max(0, index) / columns) * columns

  /** The art width to ask the server for, snapped to a tier. */
  fun artPixelWidth(density: Float): Int = ArtworkSize.tier((artWidth.value * density).toDouble())

  /** The items between two pixel offsets from the first row's top, within [total]. */
  fun items(top: Float, bottom: Float, pitchPx: Float, total: Int): IntRange {
    if (total <= 0 || bottom <= top) return 0 until 0
    val firstRow = max(0, floor(top / pitchPx).toInt())
    val lastRow = max(firstRow, ceil(bottom / pitchPx).toInt())
    val lower = min(total, firstRow * columns)
    val upper = min(total, lastRow * columns)
    return lower until max(lower, upper)
  }

  companion object {
    /** The caption sits this far under the art (posters and landscape). */
    val captionGap: Dp = Spacing.s

    fun of(kind: LibraryLayout, windowWidth: Dp, textScale: Float, titleLine: Dp, detailLine: Dp, showsDetail: Boolean = true): LibraryGridLayout {
      // the year line and the gap above it, when there is a year to show.
      val detail = if (showsDetail) Spacing.xxs + detailLine else 0.dp
      val grid = PosterGridMath(windowWidth, textScale)
      when (kind) {
        LibraryLayout.posters -> {
          val cellWidth = grid.cardWidth
          val artHeight = (cellWidth.value * 1.5f).roundToInt().dp
          return LibraryGridLayout(
            kind = kind,
            columns = grid.columns,
            gutter = grid.gutter,
            gap = grid.gap,
            cellWidth = cellWidth,
            artWidth = cellWidth,
            artHeight = artHeight,
            // one title line and the year.
            cellHeight = artHeight + captionGap + titleLine + detail,
            // as wide as the column gap, so rows and columns read as one rhythm.
            rowSpacing = grid.gap,
            titleLine = titleLine,
            detailLine = detailLine,
            showsDetail = showsDetail,
          )
        }
        LibraryLayout.landscape -> {
          val wide = PosterGridMath(
            windowWidth,
            textScale,
            phoneMinimum = 150f,
            roomyMinimum = 240f,
            wideMinimum = 240f,
            phoneColumnLimit = 2,
          )
          val cellWidth = wide.cardWidth
          val artHeight = (cellWidth.value * 9f / 16f).roundToInt().dp
          return LibraryGridLayout(
            kind = kind,
            columns = wide.columns,
            gutter = wide.gutter,
            gap = wide.gap,
            cellWidth = cellWidth,
            artWidth = cellWidth,
            artHeight = artHeight,
            cellHeight = artHeight + captionGap + titleLine + detail,
            rowSpacing = wide.gap,
            titleLine = titleLine,
            detailLine = detailLine,
            showsDetail = showsDetail,
          )
        }
        LibraryLayout.list -> {
          // one column, two on a wide window, so rows never stretch across a whole tablet.
          val columns = if (windowWidth >= 900.dp) 2 else 1
          val cellWidth = (grid.width - grid.gap * (columns - 1)) / columns
          // the poster is as tall as the title's two lines, the detail and some air.
          val posterHeight = max(84f, (titleLine.value * 2 + detailLine.value + Spacing.l.value)).roundToInt().dp
          return LibraryGridLayout(
            kind = kind,
            columns = columns,
            gutter = grid.gutter,
            gap = grid.gap,
            cellWidth = cellWidth,
            artWidth = (posterHeight.value * 2f / 3f).roundToInt().dp,
            artHeight = posterHeight,
            cellHeight = posterHeight + Spacing.s * 2,
            rowSpacing = 0.dp,
            titleLine = titleLine,
            detailLine = detailLine,
            showsDetail = showsDetail,
          )
        }
      }
    }
  }
}
