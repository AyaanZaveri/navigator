package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Runs against Jellyfin's public demo server. Opt in with
 * `NAVIGATOR_LIVE_DEMO=1`. The server resets daily, so the test
 * checks shapes, not titles.
 */
class DemoServerTests {
  private val info = JellyfinService.ClientInfo(name = "Navigator", version = "0.1.0", deviceName = "swift test")

  @Test
  fun `sign in loads home and resolves playback`() = runBlocking {
    assumeTrue(Live.enabled)
    val session = JellyfinService.signIn(
      address = "demo.jellyfin.org/stable",
      username = "demo",
      password = "",
      deviceID = "navigator-swift-test",
      clientInfo = info,
    )
    assertEquals("https://demo.jellyfin.org/stable", session.server)
    val service = JellyfinService(session = session, clientInfo = info)

    val home = service.loadHome()
    assertTrue(home.featured.isNotEmpty())
    assertTrue(home.recentMovies.isNotEmpty())
    println("featured: ${home.featured.map { it.name }}")
    println("continue watching: ${home.continueWatching.map { it.name }}")
    println("movies: ${home.recentMovies.size} shows: ${home.recentShows.size}")

    val movie = assertNotNull(home.recentMovies.firstOrNull())
    val detail = service.loadItem(id = movie.id)
    assertEquals(movie.name, detail.name)
    val source = service.playbackSource(detail)
    println("playback: ${if (source.isDirectPlay) "direct" else "transcode"} ${source.url.toHttpUrl().encodedPath}")

    val show = home.recentShows.firstOrNull()
    if (show != null) {
      val episode = service.playTarget(show)
      assertEquals(MediaKind.episode, episode.kind)
    }
    service.signOut()
  }
}
