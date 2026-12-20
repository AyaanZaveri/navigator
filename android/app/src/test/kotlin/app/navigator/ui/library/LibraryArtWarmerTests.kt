package app.navigator.ui.library

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class LibraryArtWarmerTests {
  @Test
  fun `decodes three screens below and downloads past them and above`() {
    val (memory, disk) = LibraryArtWarmer.ranges(first = 30, screen = 10, total = 1000)
    assertEquals(30 until 60, memory)
    assertEquals(listOf(60 until 90, 10 until 30), disk)
  }

  @Test
  fun `stops at the ends of the library`() {
    val (memory, disk) = LibraryArtWarmer.ranges(first = 0, screen = 10, total = 25)
    assertEquals(0 until 25, memory)
    assertEquals(listOf(25 until 25, 0 until 0), disk)
  }

  @Test
  fun `treats an empty screen as one title`() {
    val (memory, _) = LibraryArtWarmer.ranges(first = 5, screen = 0, total = 100)
    assertEquals(5 until 8, memory)
  }
}
