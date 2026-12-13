package app.navigator.core.player

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

/** Ported from `PlayerMetadataTests` in `PlayerPresentationTests.swift`. */
class PlayerMetadataTests {
  @Test
  fun `movie shows its year`() {
    val movie = PlayerMetadata(title = "Dune: Part Two", releaseYear = 2024)
    assertEquals("Dune: Part Two", movie.title)
    assertEquals("2024", movie.metadataLine)
  }

  @Test
  fun `episode names the show and puts the episode above`() {
    val episode = PlayerMetadata.build(title = "Severance", episodeTitle = "Good News About Hell", episodeCode = "S1 E1")
    assertEquals("Severance", episode.title)
    assertEquals("S1 E1 · Good News About Hell", episode.metadataLine)
    assertEquals("S1 E2", PlayerMetadata.build(title = "Severance", episodeTitle = null, episodeCode = "S1 E2").metadataLine)
    assertEquals("S1 E2", PlayerMetadata.build(title = "Severance", episodeTitle = "Severance", episodeCode = "S1 E2").metadataLine)
    assertEquals("Playback", PlayerMetadata.build(title = null, episodeTitle = null).title)
  }
}
