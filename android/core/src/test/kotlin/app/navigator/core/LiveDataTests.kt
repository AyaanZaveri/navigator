package app.navigator.core

import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class LiveDataTests {
  @Test
  fun `reads library details series and versions`() = runBlocking {
    assumeTrue(Live.enabled)
    val session = JellyfinService.signIn(
      address = "demo.jellyfin.org/stable",
      username = "demo",
      password = "",
      deviceID = "navigator-live-data-tests",
      clientInfo = liveClient,
    )
    val service = JellyfinService(session = session, clientInfo = liveClient)
    val index = service.loadLibraryIndex()
    val resume = service.loadContinueWatching(index = index)
    assertTrue(resume.size <= 24)

    val home = service.loadHome()
    val movie = assertNotNull(home.recentMovies.firstOrNull())
    val details = service.loadTitleDetails(id = movie.id)
    assertEquals(MediaKind.movie, details.item.kind)
    val media = service.loadMediaSources(details.item)
    assertTrue(media.sources.isNotEmpty())
    assertTrue(media.sources.all { it.itemID == movie.id })
    service.loadRelatedItems(id = movie.id)

    val series = assertNotNull(home.recentShows.firstOrNull())
    val seasons = service.loadSeasons(seriesID = series.id)
    val season = assertNotNull(seasons.firstOrNull())
    val episodes = service.loadEpisodes(seriesID = series.id, season = season.number)
    assertTrue(episodes.isNotEmpty())
    assertTrue(episodes.all { it.coordinates.season == season.number })
    service.loadNextUpEpisode(seriesID = series.id)
    Unit
  }

  /**
   * The Continue Watching card's Remove action, end to end on the demo
   * server only: it saves a position if the demo user has none, then
   * removes the first resume card and checks the server no longer lists it.
   */
  @Test
  fun `continue watching remove clears the resume card`() = runBlocking {
    assumeTrue(Live.enabled)
    val session = JellyfinService.signIn(
      address = "demo.jellyfin.org/stable",
      username = "demo",
      password = "",
      deviceID = "navigator-live-data-tests",
      clientInfo = liveClient,
    )
    val service = JellyfinService(session = session, clientInfo = liveClient)
    val directory: File = Files.createTempDirectory("navigator-live-").toFile()
    try {
      val store = HomeStore(library = service, cache = StartupCache(directory = directory), includeNextUp = false)
      store.load(force = true)
      var resume = store.content.value?.continueWatching?.filter { it.state == ContinueWatchingEntry.State.resume } ?: emptyList()
      if (resume.isEmpty()) {
        val featured = assertNotNull(
          store.content.value?.featured?.firstOrNull { it.title.kind == CatalogKind.movie && it.libraryItemID != null },
        )
        val item = MediaItem(id = assertNotNull(featured.libraryItemID), kind = MediaKind.movie, name = featured.title.name)
        val playback = service.playbackSession(item, client = PlaybackClient.avPlayer)
        service.reportPlayback(PlaybackReportSchedule.Event.start, session = playback, positionSeconds = 300.0, isPaused = true)
        service.reportPlayback(PlaybackReportSchedule.Event.stop, session = playback, positionSeconds = 300.0, isPaused = true)
        store.refresh()
        resume = store.content.value?.continueWatching?.filter { it.state == ContinueWatchingEntry.State.resume } ?: emptyList()
      }
      val entry = assertNotNull(resume.firstOrNull())
      store.removeFromContinueWatching(entry)
      assertEquals(false, store.content.value?.continueWatching?.any { it.id == entry.id })
      val index = service.loadLibraryIndex()
      val server = service.loadContinueWatching(index = index, includeNextUp = false)
      assertFalse(server.any { it.playableItem.id == entry.playableItem.id })
    } finally {
      directory.deleteRecursively()
    }
  }
}

/**
 * Reads the owner's test server. Set NAVIGATOR_LIVE_OWNER=1 and pass the
 * server in NAVIGATOR_OWNER_ADDRESS, NAVIGATOR_OWNER_USER and
 * NAVIGATOR_OWNER_PASSWORD_FILE. Keep these values out of the repository.
 */
class LiveOwnerDataTests {
  private val enabled: Boolean
    get() {
      val environment = System.getenv()
      return environment["NAVIGATOR_LIVE_OWNER"] == "1" &&
        environment["NAVIGATOR_OWNER_ADDRESS"] != null &&
        environment["NAVIGATOR_OWNER_USER"] != null &&
        environment["NAVIGATOR_OWNER_PASSWORD_FILE"] != null
    }

  @Test
  fun `reads f1 versions and severance episodes`() = runBlocking {
    assumeTrue(enabled)
    val file = assertNotNull(System.getenv("NAVIGATOR_OWNER_PASSWORD_FILE"))
    val password = File(file).readText(Charsets.UTF_8).trim('\n', '\r')
    val environment = System.getenv()
    val address = assertNotNull(environment["NAVIGATOR_OWNER_ADDRESS"])
    val user = assertNotNull(environment["NAVIGATOR_OWNER_USER"])
    val session = JellyfinService.signIn(
      address = address,
      username = user,
      password = password,
      deviceID = "navigator-owner-data-tests",
      clientInfo = liveClient,
    )
    val service = JellyfinService(session = session, clientInfo = liveClient)
    val index = service.loadLibraryIndex()
    val movieID = assertNotNull(service.findLibraryItem(kind = CatalogKind.movie, imdbID = "tt16311594", index = index))
    val movie = service.loadTitleDetails(id = movieID)
    val versions = service.loadMediaSources(movie.item)
    assertTrue(versions.sources.size > 1)
    println("F1 versions: ${versions.sources.size}")
    assertTrue(versions.sources.any { it.resolution != null })
    val seriesID = assertNotNull(service.findLibraryItem(kind = CatalogKind.series, imdbID = "tt11280740", index = index))
    val seasons = service.loadSeasons(seriesID = seriesID)
    val season = assertNotNull(seasons.firstOrNull { it.number > 0 })
    val episodes = service.loadEpisodes(seriesID = seriesID, season = season.number)
    assertTrue(episodes.isNotEmpty())
  }
}

private val liveClient = JellyfinService.ClientInfo(name = "Navigator", version = "0.1.0", deviceName = "Swift data tests")
