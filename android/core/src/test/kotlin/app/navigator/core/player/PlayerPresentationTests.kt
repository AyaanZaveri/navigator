package app.navigator.core.player

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

// Track names, subtitles and previews from PlayerPresentationTests.swift. The
// layout, metadata, subtitle style and bitmap layout suites belong to the
// chrome's files (PlayerLayoutMetrics, PlayerMetadata, SubtitleBitmapLayout).

class PlayerTrackLanguageTests {
  private fun display(name: String?, language: String?, codec: String? = null, index: Int = 0): List<String?> {
    val result = PlayerTrackLanguage.display(name = name, language = language, codec = codec, index = index)
    return listOf(result.label, result.detail, result.language)
  }

  @Test fun `labels put the language first`() {
    assertEquals(listOf("English", "DTS-HD MA 5.1", "en"), display("DTS-HD MA 5.1", "eng"))
    assertEquals(listOf("English", "SDH", "en"), display("English SDH", "en"))
    assertEquals(listOf("English", "AAC", "en"), display("en", "en", "aac"))
    assertEquals(listOf("Commentary", null, null), display("Commentary", null))
    // a channel's captions seldom say their language.
    assertEquals(listOf("Closed captions", null, null), display("Closed Captions", null, "eia_608"))
    assertEquals(listOf("English", "Closed Captions", "en"), display("Closed Captions", "eng", "eia_608"))
    assertEquals(listOf("Track 3", null, null), display(null, null, index = 2))
    assertEquals(listOf("Track 1", "Dolby Digital", null), display(null, "und", "ac3"))
    assertEquals(listOf("Track 1", "Dolby Digital", null), display("UND (ac3)", "und", "ac3"))
    assertEquals(listOf("Commentary", null, null), display("Commentary", "und"))
  }

  @Test fun `engine names do not repeat the language or codec`() {
    assertEquals(listOf("English", "Dolby Digital Plus", "en"), display("ENG (eac3)", "ENG", "eac3"))
    assertEquals(listOf("English", "SRT", "en"), display("ENG (srt)", "eng", "srt"))
    assertEquals(listOf("English", "SDH · SRT", "en"), display("SDH", "eng", "srt"))
    assertEquals(listOf("Arabic", "SRT", "ar"), display("ARA (srt)", "ara", "srt"))
    assertEquals(listOf("English", "Commentary · Dolby Digital", "en"), display("Commentary (ac3)", "eng", "ac3"))
    assertEquals(listOf("Track (pgs)", "PGS", null), display("Track (pgs)", null, "hdmv_pgs_subtitle", index = 1))
  }

  @Test fun `audio formats get the filter logos`() {
    fun format(name: String?, codec: String?): List<String?> {
      val result = PlayerTrackLanguage.display(name = name, language = "eng", codec = codec, index = 0)
      return listOf(result.format, result.formatDetail)
    }
    assertEquals(listOf("dd+", null), format("ENG (eac3)", "eac3"))
    assertEquals(listOf("dd", "Commentary"), format("Commentary (ac3)", "ac3"))
    assertEquals(listOf("dd+", "5.1"), format("Dolby Digital Plus 5.1", "eac3"))
    assertEquals(listOf("atmos", "TrueHD 7.1 · Dolby TrueHD"), format("TrueHD Atmos 7.1", "truehd"))
    assertEquals(listOf("atmos", "DD+ · Dolby Digital Plus"), format("DD+ Atmos", "eac3"))
    assertEquals(listOf("dts-x", "7.1"), format("DTS:X 7.1", "dts"))
    assertEquals(listOf(null, null), format("DTS-HD MA 5.1", "dts"))
    assertEquals(listOf(null, null), format(null, "aac"))
    assertEquals(listOf(null, null), format("SDH", "srt"))
  }

  @Test fun `languages canonicalize and get flags`() {
    assertEquals("en-US", PlayerTrackLanguage.canonical(" EN_us "))
    assertEquals("pt-BR", PlayerTrackLanguage.canonical("pob"))
    assertEquals("en", PlayerTrackLanguage.canonical("ENG"))
    assertEquals("es", PlayerTrackLanguage.canonical("spa"))
    assertEquals("GB", PlayerTrackLanguage.display(name = null, language = "en", codec = null, index = 0).flag)
    for (code in listOf(null, "", "unknown", "und", "mul", "zxx")) {
      assertNull(PlayerTrackLanguage.display(name = null, language = code, codec = null, index = 0).flag)
    }
  }

  @Test fun `tracks sort like web`() {
    data class Track(val id: String, val name: String, val language: String?)
    val tracks = listOf(
      Track("0", "Arabic", "ar"), Track("1", "Commentary", null), Track("2", "English", "eng"), Track("3", "Danish", "da"), Track("4", "English", "en"),
    )
    val sorted = PlayerTrackLanguage.sorted(tracks) { PlayerTrackLanguage.display(name = it.name, language = it.language, codec = null, index = 0) }
    assertEquals(listOf("2", "4", "0", "3", "1"), sorted.map { it.id })
  }
}

class PlayerSubtitleTests {
  @Test fun `web vtt parses cues and strips tags`() {
    val text = """
      WEBVTT

      1
      00:00:01.000 --> 00:00:03.500 align:start
      <i>Hello</i> &amp; welcome

      00:01:02.250 --> 00:01:04.000
      Two
      lines

      00:00:05.000 --> 00:00:04.000
      Backwards
    """.trimIndent()
    val cues = WebVTT.parse(text)
    assertEquals(
      listOf(
        PlayerTextCue(start = 1.0, end = 3.5, text = "Hello & welcome"),
        PlayerTextCue(start = 62.25, end = 64.0, text = "Two\nlines"),
      ),
      cues,
    )
    assertEquals("Hello & welcome", WebVTT.activeText(cues, 2.0))
    assertEquals("", WebVTT.activeText(cues, 3.5))
    assertEquals("", WebVTT.activeText(cues, Double.NaN))
    assertEquals(3723.456, WebVTT.timestamp("01:02:03.456"))
    assertEquals(123.5, WebVTT.timestamp("02:03,5"))
    assertNull(WebVTT.timestamp("bad"))
  }
}

class PlayerVideoFitTests {
  @Test fun `video framing cycles through fit fill and stretch`() {
    assertEquals(PlayerVideoFit.fill, PlayerVideoFit.fit.next)
    assertEquals(PlayerVideoFit.stretch, PlayerVideoFit.fill.next)
    assertEquals(PlayerVideoFit.fit, PlayerVideoFit.stretch.next)
    assertEquals(listOf("Fit", "Fill", "Stretch"), PlayerVideoFit.entries.map { it.label })
  }
}

class PreviewPlanningTests {
  @Test fun `long titles use wider buckets`() {
    assertEquals(1, PreviewPlanning.scrubStep(600.0))
    assertEquals(2, PreviewPlanning.scrubStep(1800.0))
    assertEquals(3, PreviewPlanning.scrubStep(3600.0))
    assertEquals(5, PreviewPlanning.scrubStep(7200.0))
    assertEquals(10, PreviewPlanning.scrubStep(4.0 * 3600))
    assertEquals(1, PreviewPlanning.scrubStep(Double.NaN))
  }

  @Test fun `preview times quantize and avoid the end frame`() {
    assertEquals(10.0, PreviewPlanning.previewTime(12.4, duration = 100.0, step = 5))
    assertEquals(99.0, PreviewPlanning.previewTime(99.95, duration = 100.0))
    assertEquals(12.346, PreviewPlanning.previewTime(12.3456, duration = 100.0, exact = true))
    assertNull(PreviewPlanning.previewTime(-1.0, duration = 100.0))
    assertNull(PreviewPlanning.previewTime(5.0, duration = 0.0))
    assertEquals(10.0, PreviewPlanning.nearbyDistance(step = 1))
    assertEquals(15.0, PreviewPlanning.nearbyDistance(step = 5))
  }

  @Test fun `nearest frame wins`() {
    val near = PreviewPlanning.TimedFrame(10.0, "near")
    val far = PreviewPlanning.TimedFrame(30.0, "far")
    assertEquals("near", PreviewPlanning.nearest(current = near, candidate = far, target = 11.0, maxDistance = 10.0)?.frame)
    assertEquals("near", PreviewPlanning.nearest(current = far, candidate = near, target = 11.0, maxDistance = 10.0)?.frame)
    assertNull(PreviewPlanning.nearest(current = far, candidate = null, target = 11.0, maxDistance = 10.0))
  }

  @Test fun `chapter spans and samples`() {
    val spans = PreviewPlanning.chapterSpans(listOf(0.0, 60.0, 60.0, 300.0), duration = 600.0)
    assertEquals(
      listOf(
        PreviewPlanning.ChapterSpan(0.0, 60.0), PreviewPlanning.ChapterSpan(60.0, 600.0),
        PreviewPlanning.ChapterSpan(60.0, 300.0), PreviewPlanning.ChapterSpan(300.0, 600.0),
      ),
      spans,
    )
    assertEquals(listOf(102.0, 104.0, 107.0, 100.0), PreviewPlanning.chapterSampleTimes(PreviewPlanning.ChapterSpan(100.0, 200.0)))
    assertEquals(listOf(2.0, 3.0, 3.6, 0.0), PreviewPlanning.chapterSampleTimes(PreviewPlanning.ChapterSpan(0.0, 4.0)))
  }

  @Test fun `black frames are detected`() {
    fun image(gray: Int): IntArray {
      val pixel = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
      return IntArray(64 * 36) { pixel }
    }
    assertTrue(PreviewPlanning.isMostlyBlack(image(0), 64, 36))
    assertFalse(PreviewPlanning.isMostlyBlack(image(128), 64, 36))
  }
}

class PlayerDrawerSizesTests {
  @Test
  fun titleButtonStaysClearOfTheDrawerCorner() {
    // a plain corner: the circle ends where the checkmarks do.
    assertEquals(18.0, PlayerDrawerSizes.compact.titleButtonInset(24.0))
    assertEquals(20.0, PlayerDrawerSizes.roomy.titleButtonInset(24.0))
    // a large display corner: the circle keeps about 10dp from the curve.
    for (radius in listOf(31.0, 39.0, 45.0, 47.0, 54.0)) {
      val sizes = PlayerDrawerSizes.compact
      val circle = sizes.stepCircleSize / 2
      // zero once the circle's center is past the curve.
      val x = maxOf(0.0, radius - sizes.titleButtonInset(radius) - circle)
      val y = maxOf(0.0, radius - 8 - sizes.titleHeight / 2)
      assertTrue(radius - kotlin.math.hypot(x, y) - circle >= 10)
    }
  }

  @Test
  fun `tablet drawer contents are larger`() {
    val tablet = PlayerLayoutMetrics(1376.0, 1032.0, PlayerInsets(bottom = 20.0))
    assertEquals(PlayerDrawerSizes.roomy, tablet.drawerSizes)
    assertEquals(560.0, tablet.drawerWidth)
    assertTrue(tablet.drawerSizes.rowFont > PlayerDrawerSizes.compact.rowFont)
    assertEquals(140.0, tablet.drawerSizes.chapterWidth(tablet.drawerWidth))
    // a phone keeps its sizes in both orientations.
    assertEquals(PlayerDrawerSizes.compact, PlayerLayoutMetrics(956.0, 440.0, PlayerInsets(bottom = 21.0, leading = 62.0, trailing = 62.0)).drawerSizes)
    assertEquals(PlayerDrawerSizes.compact, PlayerLayoutMetrics(440.0, 956.0, PlayerInsets(top = 62.0, bottom = 34.0)).drawerSizes)
    assertEquals(96.0, PlayerDrawerSizes.compact.chapterWidth(400.0))
    // half of a split screen and a narrow window stay compact.
    val split = PlayerLayoutMetrics(683.0, 1032.0, PlayerInsets(bottom = 20.0))
    assertEquals(PlayerDrawerSizes.compact, split.drawerSizes)
    assertEquals(460.0, split.drawerWidth)
    assertEquals(PlayerDrawerSizes.compact, PlayerLayoutMetrics(375.0, 1032.0, PlayerInsets(bottom = 20.0)).drawerSizes)
    // a tablet with a 744dp short side is wide enough.
    assertEquals(PlayerDrawerSizes.roomy, PlayerLayoutMetrics(744.0, 1133.0, PlayerInsets(top = 24.0, bottom = 20.0)).drawerSizes)
  }
}
