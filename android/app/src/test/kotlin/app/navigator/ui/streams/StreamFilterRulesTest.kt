package app.navigator.ui.streams

import app.navigator.core.StreamSelection
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class StreamFilterRulesTest {
  private val remux = previewSource("remux", tags = setOf("2160p", "remux", "dolby-vision", "atmos", "hevc"))
  private val web = previewSource("web", resolution = "1080p", source = "WEB-DL", tags = setOf("1080p", "webdl", "sdr", "ddp", "h264"))
  private val hdr = previewSource("hdr", resolution = "2160p", source = "WEB-DL", tags = setOf("2160p", "webdl", "hdr10", "ddp", "hevc"))
  private val selection = StreamSelection(serverName = "Living room", sources = listOf(remux, web, hdr))

  @Test
  fun `a chip toggles its option on and off`() {
    val on = StreamFilterRules.toggled(emptySet(), "2160p")
    assertEquals(setOf("2160p"), on)
    assertEquals(setOf("2160p", "webdl"), StreamFilterRules.toggled(on, "webdl"))
    assertEquals(emptySet(), StreamFilterRules.toggled(on, "2160p"))
  }

  @Test
  fun `no filters keep the server order`() {
    assertEquals(listOf("remux", "web", "hdr"), StreamFilterRules.results(selection, emptySet()).map { it.id })
  }

  @Test
  fun `options in one group match any and groups must all match`() {
    // resolution: 2160p or 1080p matches everything.
    assertEquals(listOf("remux", "web", "hdr"), StreamFilterRules.results(selection, setOf("2160p", "1080p")).map { it.id })
    // 2160p and a web source: only the hdr web file.
    assertEquals(listOf("hdr"), StreamFilterRules.results(selection, setOf("2160p", "webdl")).map { it.id })
    // nothing is both 1080p and a remux.
    assertTrue(StreamFilterRules.results(selection, setOf("1080p", "remux")).isEmpty())
  }

  @Test
  fun `refresh keeps only the options the fresh versions offer`() {
    val fresh = StreamSelection(serverName = "Living room", sources = listOf(web))
    assertEquals(setOf("1080p"), StreamFilterRules.kept(setOf("1080p", "2160p", "remux"), fresh))
    assertEquals(emptySet(), StreamFilterRules.kept(setOf("imax"), fresh))
  }

  @Test
  fun `the page model drops stale filters when refresh replaces the versions`() {
    val model = StreamPageModel(selection, filters = setOf("2160p", "remux"))
    assertEquals(listOf("remux"), model.results.map { it.id })
    model.replace(StreamSelection(serverName = "Living room", sources = listOf(web, hdr)))
    assertEquals(setOf("2160p"), model.filters)
    assertEquals(listOf("hdr"), model.results.map { it.id })
    assertFalse(model.filterPane)
  }

  @Test
  fun `filter groups list only options the versions carry`() {
    val groups = StreamSelection(serverName = "Living room", sources = listOf(web)).filterGroups
    assertEquals(listOf("Resolution", "Source", "Dynamic range", "Audio", "Video codec"), groups.map { it.label })
    assertEquals(listOf("1080p"), groups.first().options.map { it.id })
  }
}
