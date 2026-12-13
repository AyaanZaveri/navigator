package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class StreamDataTests {
  @Test
  fun `multiline names supply facts and server order survives filtering`() {
    val selection = streamSelection(
      """
      [
        {"Id":"1080","Name":"1080p WEB-DL\nAAC 2.0","Path":"C:\\Movies\\Example.1080p.WEB-DL.mkv"},
        {"Id":"remux","Name":"4K DV / HDR\nBluRay Remux 69 GB\nTrueHD Atmos\n[TB] StremThru","Size":74088185856,"Path":"https://example.test/folder/Example%20Remux.mkv?token=ignored","MediaStreams":[{"Type":"Video","Codec":"hevc","Width":3840,"Height":1600,"BitDepth":10,"VideoRangeType":"DOVIWithHDR10"},{"Type":"Audio","Codec":"truehd","Profile":"Atmos","Channels":8}]},
        {"Id":"dv","Name":"⚡ 4K BluRay ★☆\nFile: Example.2160p.DV.DTS-X.mkv\n12.5 GB"},
        {"Name":"Missing ID"}
      ]
      """.trimIndent(),
    )
    assertEquals("Mock Jellyfin", selection.serverName)
    assertEquals(listOf("1080", "remux", "dv"), selection.sources.map { it.id })
    val remux = assertNotNull(selection.sources.getOrNull(1))
    assertEquals("2160p DV HDR10 HEVC 10bit TrueHD Atmos 7.1", remux.technicalLine)
    assertEquals("2160p", remux.resolution)
    assertEquals("DV HDR10", remux.dynamicRange)
    assertEquals("HEVC", remux.videoCodec)
    assertEquals("TrueHD Atmos 7.1", remux.audioFormat)
    assertEquals(10, remux.bitDepth)
    assertEquals("Remux", remux.source)
    assertEquals("Example Remux.mkv", remux.filename)
    assertEquals("69 GB", remux.sizeLabel)
    assertTrue(remux.summary.contains("[TB] StremThru"))
    assertEquals(listOf("Dolby Vision", "HDR10", "HEVC", "Dolby Atmos", "TrueHD", "7.1"), remux.badges)
    val third = assertNotNull(selection.sources.lastOrNull())
    assertEquals(listOf(true, false), third.stars)
    assertTrue(third.hasLightning)
    assertEquals("12.5 GB", third.sizeLabel)
    assertEquals("Example.2160p.DV.DTS-X.mkv", third.filename)
    assertTrue(third.badges.contains("DTS:X"))
    assertEquals(listOf("remux", "dv"), selection.filtered(query = "uhd").map { it.id })
    assertEquals(listOf("remux"), selection.filtered(options = setOf("1080p", "2160p", "truehd")).map { it.id })
    assertEquals(listOf("Resolution", "Source", "Dynamic range", "Audio", "Video codec"), selection.filterGroups.map { it.label })
    assertEquals(listOf("2160p", "1080p"), selection.filterGroups.firstOrNull()?.options?.map { it.id })
  }

  @Test
  fun `filename hints win and single file hides its version title`() {
    val selection = streamSelection(
      """
      [
        {"Id":"one","Name":"2160p HDR10+","Path":"/Movies/IMAX Adventures.1080p.SDR.WEBRip.AVC.DDP.mkv","MediaStreams":[{"Type":"Video","Codec":"h264","Height":1080},{"Type":"Audio","Codec":"dts","Profile":"DTS-HD MA","Channels":6}]}
      ]
      """.trimIndent(),
    )
    val source = assertNotNull(selection.sources.firstOrNull())
    assertEquals("2160p HDR10+", source.name)
    assertNull(source.versionTitle)
    assertEquals("1080p", source.resolution)
    assertEquals("WEBRip", source.source)
    assertEquals(listOf("SDR", "H.264", "DD+", "5.1"), source.badges)
    assertFalse(source.filterTags.contains("imax"))
    assertFalse(source.filterTags.contains("dd"))
    assertEquals("1080p H.264 DTS-HD 5.1", source.technicalLine)
  }

  @Test
  fun `fifty versions are preserved without reordering`() {
    val ids = (1..50).map { "version-$it" }.reversed()
    val rows = ids.mapIndexed { index, id ->
      if (index % 2 == 0) """{"Id":"$id","Name":"4K HDR10+ WEB-DL"}""" else """{"Id":"$id","Name":"1080p BluRay DTS-HD"}"""
    }
    val selection = streamSelection("[" + rows.joinToString(",") + "]")
    assertEquals(ids, selection.sources.map { it.id })
    assertEquals(25, selection.filtered(options = setOf("hdr10plus", "webdl")).size)
  }

  private fun streamSelection(json: String): StreamSelection {
    val values = mediaSourceFixtures(json)
    return JellyfinService.streamSelection(values, itemID = jf("title"), itemName = "Movie", serverName = "Mock Jellyfin")
  }
}
