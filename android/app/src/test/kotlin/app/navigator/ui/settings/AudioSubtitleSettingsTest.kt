package app.navigator.ui.settings

import app.navigator.core.TrackLanguage
import app.navigator.core.TrackPreferences
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class AudioSubtitleSettingsTest {
  @Test
  fun `audio shows default while the server plays the default track`() {
    val value = TrackPreferences(audioLanguage = "eng", playDefaultAudio = true, subtitleLanguage = "fre")
    assertEquals("", selectedLanguage(value, audio = true))
    assertEquals("fr", selectedLanguage(value, audio = false))
  }

  @Test
  fun `saved codes are normalized to two letters`() {
    val value = TrackPreferences(audioLanguage = "ger", playDefaultAudio = false)
    assertEquals("de", selectedLanguage(value, audio = true))
  }

  @Test
  fun `loading shows default`() {
    assertEquals("", selectedLanguage(null, audio = true))
  }

  @Test
  fun `original language passes through unchanged`() {
    val value = TrackPreferences(audioLanguage = OriginalLanguage, playDefaultAudio = false)
    assertEquals(OriginalLanguage, selectedLanguage(value, audio = true))
  }

  @Test
  fun `an uncommon selection joins the common languages once`() {
    val options = languageOptions("is")
    assertTrue("is" in options)
    assertEquals(TrackLanguage.commonLanguages.size + 1, options.size)
    assertEquals(TrackLanguage.commonLanguages.size, languageOptions("en").size)
    assertEquals(TrackLanguage.commonLanguages.size, languageOptions("").size)
  }
}
