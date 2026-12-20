package app.navigator.core

import app.navigator.core.player.WebVTT
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SecondarySubtitleTests {
  private val defaults: SettingsStore = InMemorySettingsStore()

  @Test fun `second subtitle settings default to top, small and 80 percent`() {
    val settings = AppSettings(defaults = defaults)
    assertEquals(SecondarySubtitlePlacement.top, settings.secondarySubtitlePlacement.value)
    assertEquals(SubtitleSize.small, settings.secondarySubtitleSize.value)
    assertEquals(80, settings.secondarySubtitleOpacity.value)
    assertTrue(settings.subtitleAppearanceIsDefault)
  }

  @Test fun `second subtitle settings persist and reset with the appearance`() {
    val settings = AppSettings(defaults = defaults)
    settings.setSecondarySubtitlePlacement(SecondarySubtitlePlacement.above)
    settings.setSecondarySubtitleSize(SubtitleSize.large)
    settings.setSecondarySubtitleOpacity(50)
    assertFalse(settings.subtitleAppearanceIsDefault)

    val reloaded = AppSettings(defaults = defaults)
    assertEquals(SecondarySubtitlePlacement.above, reloaded.secondarySubtitlePlacement.value)
    assertEquals(SubtitleSize.large, reloaded.secondarySubtitleSize.value)
    assertEquals(50, reloaded.secondarySubtitleOpacity.value)

    reloaded.resetSubtitleAppearance()
    val reset = AppSettings(defaults = defaults)
    assertTrue(reset.subtitleAppearanceIsDefault)
    assertEquals(80, reset.secondarySubtitleOpacity.value)
  }

  @Test fun `second subtitle opacity clamps to 30 through 100 in steps of 10`() {
    assertEquals(30, SecondarySubtitleOpacity.clamp(0))
    assertEquals(30, SecondarySubtitleOpacity.clamp(-40))
    assertEquals(30, SecondarySubtitleOpacity.clamp(30))
    assertEquals(60, SecondarySubtitleOpacity.clamp(63))
    assertEquals(70, SecondarySubtitleOpacity.clamp(65))
    assertEquals(100, SecondarySubtitleOpacity.clamp(100))
    assertEquals(100, SecondarySubtitleOpacity.clamp(250))

    val settings = AppSettings(defaults = defaults)
    settings.setSecondarySubtitleOpacity(5)
    assertEquals(30, settings.secondarySubtitleOpacity.value)
    // a stored value off the grid snaps when read back.
    defaults.setInt(AppSettings.Key.secondarySubtitleOpacity, 77)
    assertEquals(80, AppSettings(defaults = defaults).secondarySubtitleOpacity.value)
  }

  @Test fun `unknown stored second subtitle values fall back to the defaults`() {
    defaults.setString(AppSettings.Key.secondarySubtitlePlacement, "middle")
    defaults.setString(AppSettings.Key.secondarySubtitleSize, "huge")
    val settings = AppSettings(defaults = defaults)
    assertEquals(SecondarySubtitlePlacement.top, settings.secondarySubtitlePlacement.value)
    assertEquals(SubtitleSize.small, settings.secondarySubtitleSize.value)
  }

  @Test fun `second subtitle values match the shared spec`() {
    assertEquals(listOf("top", "above"), SecondarySubtitlePlacement.entries.map { it.rawValue })
    assertEquals(listOf("Top", "Above main"), SecondarySubtitlePlacement.entries.map { it.title })
    assertEquals(0.8f, SecondarySubtitleOpacity.alpha(80))
  }

  private fun stream(index: Int, text: Boolean = true, external: Boolean = false) = PlaybackStream(
    index = index, kind = PlaybackStream.Kind.subtitle, isTextSubtitle = text, isExternal = external,
  )

  private val session = PlaybackSession(
    itemID = "item", mediaSourceID = "source", playSessionID = null, url = "https://jf/x", method = PlaybackMethod.directPlay,
    streams = listOf(
      PlaybackStream(index = 0, kind = PlaybackStream.Kind.video),
      PlaybackStream(index = 1, kind = PlaybackStream.Kind.audio),
      stream(2), stream(3), stream(4, text = false), stream(5, external = true),
    ),
    externalSubtitles = listOf(ExternalSubtitle(5, "https://jf/five.vtt", "en", null)),
    textSubtitleURLs = mapOf(2 to "https://jf/two.vtt", 3 to "https://jf/three.vtt"),
  )

  @Test fun `choices are text tracks without the main one or picture tracks`() {
    assertEquals(listOf(2, 3, 5), SecondarySubtitle.choices(session, mainStreamIndex = null).map { it.index })
    assertEquals(listOf(3, 5), SecondarySubtitle.choices(session, mainStreamIndex = 2).map { it.index })
  }

  @Test fun `a text stream with no file to read is not offered`() {
    val offline = session.copy(textSubtitleURLs = emptyMap(), externalSubtitles = emptyList())
    assertEquals(emptyList(), SecondarySubtitle.choices(offline, mainStreamIndex = null))
    assertEquals("https://jf/five.vtt", SecondarySubtitle.url(session, 5))
    assertNull(SecondarySubtitle.url(session, 4))
  }

  @Test fun `cue lookup follows the clock minus the subtitle delay`() {
    val cues = WebVTT.parse(
      """
      WEBVTT

      00:00:01.000 --> 00:00:03.000
      First

      00:00:03.000 --> 00:00:05.000
      Second
      """.trimIndent(),
    )
    assertEquals("", SecondarySubtitle.activeText(cues, position = 0.5, delay = 0.0))
    assertEquals("First", SecondarySubtitle.activeText(cues, position = 1.0, delay = 0.0))
    assertEquals("Second", SecondarySubtitle.activeText(cues, position = 3.0, delay = 0.0))
    // positive delay shows the cue later: at 3.5 the cue clock reads 2.0.
    assertEquals("First", SecondarySubtitle.activeText(cues, position = 3.5, delay = 1.5))
    // negative delay shows it earlier.
    assertEquals("Second", SecondarySubtitle.activeText(cues, position = 2.5, delay = -1.0))
    assertEquals("", SecondarySubtitle.activeText(cues, position = 5.0, delay = 0.0))
    assertEquals("", SecondarySubtitle.activeText(cues, position = Double.NaN, delay = 0.0))
  }

  @Test fun `overlapping cues show together`() {
    val cues = WebVTT.parse("WEBVTT\n\n00:00:01.000 --> 00:00:04.000\nA\n\n00:00:02.000 --> 00:00:03.000\nB\n")
    assertEquals("A\nB", SecondarySubtitle.activeText(cues, position = 2.5, delay = 0.0))
  }

  @Test fun `every text subtitle gets a vtt url with the key, picture tracks none`() {
    val streams = listOf(stream(2), stream(3, external = true), stream(4, text = false), PlaybackStream(index = 1, kind = PlaybackStream.Kind.audio))
    val urls = JellyfinService.textSubtitleURLs(streams, server = "https://demo.jellyfin.org/stable", itemID = "item", sourceID = "src", apiKey = "token")
    assertEquals(setOf(2, 3), urls.keys)
    assertEquals("https://demo.jellyfin.org/stable/Videos/item/src/Subtitles/2/Stream.vtt?ApiKey=token", urls[2])
  }
}
