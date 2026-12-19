package app.navigator.ui.streams

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class StreamCardTextTest {
  @Test
  fun `the heading prefers the resolution, then the source, then the names`() {
    assertEquals("2160p", StreamCardText.heading(previewSource("a")))
    assertEquals("Remux", StreamCardText.heading(previewSource("a", resolution = null)))
    assertEquals("Living room", StreamCardText.heading(previewSource("a", resolution = null, source = null)))
    assertEquals("Director's cut", StreamCardText.heading(previewSource("a", resolution = null, source = null).copy(versionTitle = "Director's cut")))
  }

  @Test
  fun `the source follows only a resolution`() {
    assertEquals("Remux", StreamCardText.sourceLabel(previewSource("a")))
    assertNull(StreamCardText.sourceLabel(previewSource("a", resolution = null)))
  }

  @Test
  fun `the detail drops a summary line that repeats the heading`() {
    val source = previewSource("a").copy(summary = listOf("2160p", "HEVC · 10-bit", "TrueHD 7.1"))
    assertEquals("HEVC · 10-bit\nTrueHD 7.1", StreamCardText.detailText(source))
  }

  @Test
  fun `talkback reads the card in its visual order`() {
    val source = previewSource("a", stars = listOf(true, true, false), lightning = true, badges = listOf("Dolby Vision", "Atmos"))
    assertEquals(2, StreamCardText.filledStars(source))
    assertEquals(
      listOf(
        "2160p", "Remux", "Lightning", "58.2 GB", "2 of 3 stars",
        "HEVC · 10-bit · TrueHD 7.1", "Dune.Part.Two.2024.2160p.Remux.mkv", "Dolby Vision", "Atmos",
      ),
      StreamCardText.spokenParts(source, lightning = "Lightning", stars = "2 of 3 stars"),
    )
  }

  @Test
  fun `a bare version reads only what it has`() {
    val source = previewSource("a", resolution = null, source = null, size = null, badges = emptyList()).copy(summary = emptyList(), filename = null)
    assertEquals(listOf("Living room"), StreamCardText.spokenParts(source, lightning = "Lightning", stars = null))
  }
}
