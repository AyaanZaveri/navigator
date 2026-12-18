package app.navigator.ui.library

import androidx.compose.ui.unit.dp
import app.navigator.core.LibraryLayout
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryGridLayoutTest {
  private fun layout(kind: LibraryLayout, width: Int = 411) =
    LibraryGridLayout.of(kind, width.dp, textScale = 1f, titleLine = 20.dp, detailLine = 18.dp)

  @Test
  fun `posters are 2 to 3 and fill the window width`() {
    val grid = layout(LibraryLayout.posters)
    assertEquals(3, grid.columns)
    assertEquals(grid.cellWidth.value * 1.5f, grid.artHeight.value, 1f)
    val used = grid.gutter * 2 + grid.cellWidth * grid.columns + grid.gap * (grid.columns - 1)
    assertEquals(411f, used.value, 1f)
  }

  @Test
  fun `art grids hold one title line and gap their rows like their columns`() {
    for (kind in listOf(LibraryLayout.posters, LibraryLayout.landscape)) {
      val grid = layout(kind)
      // art, the caption gap, one 20dp title line, then the 2dp and 18dp year line.
      assertEquals(grid.artHeight.value + LibraryGridLayout.captionGap.value + 20f + 2f + 18f, grid.cellHeight.value, 0.01f)
      assertEquals(grid.gap, grid.rowSpacing)
    }
  }

  @Test
  fun `collection cells leave out the year line and keep one fixed row height`() {
    for (kind in listOf(LibraryLayout.posters, LibraryLayout.landscape)) {
      val titles = layout(kind)
      val sets = LibraryGridLayout.of(kind, 411.dp, textScale = 1f, titleLine = 20.dp, detailLine = 18.dp, showsDetail = false)
      // the year line (18dp) and the 2dp above it are gone; the art and columns do not change.
      assertEquals(titles.cellHeight.value - 20f, sets.cellHeight.value, 0.01f)
      assertEquals(titles.columns, sets.columns)
      assertEquals(titles.artHeight, sets.artHeight)
      assertEquals(sets.cellHeight + sets.rowSpacing, sets.rowPitch)
    }
  }

  @Test
  fun `landscape is 16 to 9 with two columns on a phone`() {
    val grid = layout(LibraryLayout.landscape)
    assertEquals(2, grid.columns)
    assertEquals(grid.cellWidth.value * 9f / 16f, grid.artHeight.value, 1f)
  }

  @Test
  fun `list has one column on a phone and two on a wide window`() {
    assertEquals(1, layout(LibraryLayout.list).columns)
    assertEquals(2, layout(LibraryLayout.list, width = 1000).columns)
    assertEquals(0.dp, layout(LibraryLayout.list).rowSpacing)
  }

  @Test
  fun `a row starts at a multiple of the column count`() {
    val grid = layout(LibraryLayout.posters)
    assertEquals(0, grid.rowStart(2))
    assertEquals(3, grid.rowStart(3))
    assertEquals(3, grid.rowStart(5))
    assertEquals(0, grid.rowStart(-4))
  }

  @Test
  fun `items between two offsets stay inside the total`() {
    val grid = layout(LibraryLayout.posters)
    val pitch = 100f
    assertEquals(0 until 6, grid.items(top = 0f, bottom = 150f, pitchPx = pitch, total = 100))
    assertEquals(0 until 4, grid.items(top = 0f, bottom = 150f, pitchPx = pitch, total = 4))
    assertTrue(grid.items(top = 0f, bottom = 0f, pitchPx = pitch, total = 10).isEmpty())
  }

  @Test
  fun `the scrubber pitch shrinks on a short window and a touch maps to a letter`() {
    assertEquals(18f, LetterScrubberMath.pitch(heightDp = 900f, count = 27))
    assertEquals(8f, LetterScrubberMath.pitch(heightDp = 100f, count = 27))
    assertEquals(0, LetterScrubberMath.position(y = -5f, pitchPx = 40f, count = 27))
    assertEquals(2, LetterScrubberMath.position(y = 90f, pitchPx = 40f, count = 27))
    assertEquals(26, LetterScrubberMath.position(y = 9000f, pitchPx = 40f, count = 27))
  }

  @Test
  fun `stepping skips letters with no titles and stops at the end`() {
    val letters = listOf("#", "A", "B", "C", "D")
    val has = { letter: String -> letter != "B" && letter != "D" }
    assertEquals("C", LetterScrubberMath.step(letters, "A", 1, has))
    assertEquals("A", LetterScrubberMath.step(letters, "C", -1, has))
    assertNull(LetterScrubberMath.step(letters, "C", 1, has))
    assertNull(LetterScrubberMath.step(letters, "Z", 1, has))
  }

  @Test
  fun `a letter with no titles snaps to the nearest letter that has some`() {
    val letters = listOf("#", "A", "B", "C", "D")
    val has = { letter: String -> letter == "A" || letter == "C" }
    assertEquals(1, LetterScrubberMath.nearestWithTitles(letters, 1, has))
    // B is as near to A as to C, so the earlier letter wins.
    assertEquals(1, LetterScrubberMath.nearestWithTitles(letters, 2, has))
    assertEquals(3, LetterScrubberMath.nearestWithTitles(letters, 4, has))
    assertEquals(1, LetterScrubberMath.nearestWithTitles(letters, 0, has))
    assertNull(LetterScrubberMath.nearestWithTitles(letters, 2) { false })
  }
}
