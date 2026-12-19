package app.navigator.player

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class ExoPlayerEngineTracksTests {
  @Test
  fun videoNoRendererTakesIsUnplayable() {
    // dolby vision profile 5 on a phone without a dolby vision decoder: the audio still plays.
    assertTrue(ExoPlayerEngine.unplayableVideo(listOf(false)))
    assertTrue(ExoPlayerEngine.unplayableVideo(listOf(false, false)))
  }

  @Test
  fun anyPlayableVideoTrackIsEnough() {
    assertFalse(ExoPlayerEngine.unplayableVideo(listOf(false, true)))
  }

  @Test
  fun noVideoTracksIsFine() {
    // audio-only files, and the empty tracks before the extractor reads the header.
    assertFalse(ExoPlayerEngine.unplayableVideo(emptyList()))
  }
}
