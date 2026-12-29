package app.navigator.core

import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class WatchProgressTests {
  @Test
  fun `a stop in the middle keeps its position`() {
    val stop = assertNotNull(WatchProgress.stopped("movie", position = 3000.0, duration = 6000.0))
    assertEquals(WatchProgress("movie", positionSeconds = 3000.0, durationSeconds = 6000.0, played = false), stop)
  }

  @Test
  fun `a stop near the end, an ended title and a marked one count as watched`() {
    assertTrue(assertNotNull(WatchProgress.stopped("movie", position = 5400.0, duration = 6000.0)).played)
    assertTrue(assertNotNull(WatchProgress.stopped("movie", position = 10.0, duration = 6000.0, ended = true)).played)
    val marked = assertNotNull(WatchProgress.stopped("movie", position = 5000.0, duration = 6000.0, markedPlayed = true))
    assertTrue(marked.played)
    assertEquals(0.0, marked.positionSeconds)
  }

  // servers differ about the first minutes, so those wait for the server.
  @Test
  fun `the first minutes wait for the server`() {
    assertNull(WatchProgress.stopped("movie", position = 200.0, duration = 6000.0))
    assertNull(WatchProgress.stopped("movie", position = 0.0, duration = 6000.0))
    assertNull(WatchProgress.stopped("movie", position = 100.0, duration = 0.0))
    assertNull(WatchProgress.stopped("movie", position = Double.NaN, duration = 6000.0))
  }

  @Test
  fun `play stays on the episode that stopped`() {
    val change = assertNotNull(stop("e1-1", 1200.0).applyingTo(episodes, seasons))
    assertEquals("e1-1", change.next?.id)
    assertEquals(1200.0, change.next?.userData?.positionSeconds)
    assertEquals(0.5, change.episodesBySeason[1]?.first()?.userData?.progress)
    assertNull(stop("e3-1", 1200.0).applyingTo(episodes, seasons))
  }

  @Test
  fun `a finished episode moves play to the next one, also into the next season`() {
    val first = assertNotNull(stop("e1-1", 2390.0).applyingTo(episodes, seasons))
    assertEquals("e1-2", first.next?.id)
    assertEquals(true, first.episodesBySeason[1]?.first()?.userData?.isPlayed)
    assertEquals("e2-1", stop("e1-2", 2390.0).applyingTo(episodes, seasons)?.next?.id)
    // the next episode is not out yet, so the server decides.
    val waiting = mapOf(1 to listOf(episode(1, 1), episode(1, 2, released = Instant.parse("2999-01-01T00:00:00Z"))))
    assertNull(assertNotNull(stop("e1-1", 2390.0).applyingTo(waiting, seasons)).next)
  }

  @Test
  fun `the saved page follows the stop`() {
    val movie = TitleDetails(
      catalog = CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "Movie"),
      item = MediaItem(id = "movie", kind = MediaKind.movie, name = "Movie"),
    )
    val saved = LibraryTitleSnapshot(details = movie)
    assertEquals(1200.0, saved.applying(stop("movie", 1200.0))?.details?.userData?.positionSeconds)
    assertNull(saved.applying(stop("other", 1200.0)))
  }

  private val seasons = listOf(
    SeriesSeason(id = "s1", number = 1, name = null, episodeCount = 2),
    SeriesSeason(id = "s2", number = 2, name = null, episodeCount = 1),
  )
  private val episodes = mapOf(1 to listOf(episode(1, 1), episode(1, 2)), 2 to listOf(episode(2, 1)))

  private fun stop(id: String, position: Double) = assertNotNull(WatchProgress.stopped(id, position = position, duration = 2400.0))

  private fun episode(season: Int, number: Int, released: Instant = Instant.EPOCH) = SeriesEpisode(
    item = MediaItem(id = "e$season-$number", kind = MediaKind.episode, name = "Episode", seasonNumber = season, episodeNumber = number),
    coordinates = EpisodeCoordinates(season = season, episode = number)!!,
    lastEpisodeNumber = number,
    image = null,
    releaseDate = released,
    userData = LibraryUserData(isPlayed = false, positionSeconds = 0.0, progress = null),
    durationSeconds = 2400.0,
    isPlayable = true,
  )
}
