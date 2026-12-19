package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class ServerAddressTests {
  @Test
  fun `bare host tries https then http then default port`() {
    assertEquals(
      listOf(
        "https://jellyfin.local",
        "http://jellyfin.local",
        "http://jellyfin.local:8096",
      ),
      ServerAddress.candidates(" jellyfin.local/ "),
    )
  }

  @Test
  fun `path is kept for the default port`() {
    assertEquals(
      listOf(
        "https://demo.jellyfin.org/stable",
        "http://demo.jellyfin.org/stable",
        "http://demo.jellyfin.org:8096/stable",
      ),
      ServerAddress.candidates("demo.jellyfin.org/stable"),
    )
  }

  @Test
  fun `typed port skips the default port`() {
    assertEquals(
      listOf(
        "https://192.168.1.4:8920",
        "http://192.168.1.4:8920",
      ),
      ServerAddress.candidates("192.168.1.4:8920"),
    )
  }

  @Test
  fun `typed scheme is used as given`() {
    assertEquals(listOf("http://nas:8096"), ServerAddress.candidates("http://nas:8096/"))
    assertTrue(ServerAddress.candidates("   ").isEmpty())
  }

  @Test
  fun `browser address drops the web client route`() {
    assertEquals(
      listOf("http://192.168.1.4:8096", "http://192.168.1.4:8096/web"),
      ServerAddress.candidates("http://192.168.1.4:8096/web/#/home.html"),
    )
    assertEquals(
      listOf("https://media.example.com/jellyfin", "https://media.example.com/jellyfin/web/index.html"),
      ServerAddress.candidates("https://media.example.com/jellyfin/web/index.html#!/details?id=1"),
    )
    assertEquals(
      listOf(
        "https://nas:8096",
        "http://nas:8096",
        "https://nas:8096/web/index.html",
        "http://nas:8096/web/index.html",
      ),
      ServerAddress.candidates("nas:8096/web/index.html"),
    )
  }
}

class HomeLayoutTests {
  private fun item(id: String, kind: MediaKind, backdrop: Boolean = true): MediaItem =
    MediaItem(id = id, kind = kind, name = id, backdrop = if (backdrop) ImageRef(itemID = id, kind = ImageRef.Kind.backdrop, tag = "t") else null)

  @Test
  fun `movies and shows take turns`() {
    val movies = (1..5).map { item("m$it", MediaKind.movie) }
    val shows = (1..2).map { item("s$it", MediaKind.series) }
    assertEquals(listOf("m1", "s1", "m2", "s2", "m3", "m4"), HomeLayout.featured(movies = movies, shows = shows).map { it.id })
  }

  @Test
  fun `titles without backdrops are left out`() {
    val movies = listOf(item("m1", MediaKind.movie, backdrop = false), item("m2", MediaKind.movie))
    assertEquals(listOf("m2"), HomeLayout.featured(movies = movies, shows = emptyList()).map { it.id })
  }
}

class MediaItemTests {
  @Test
  fun `episode code and time left`() {
    val episode = MediaItem(
      id = "e",
      kind = MediaKind.episode,
      name = "Pilot",
      runtimeMinutes = 40,
      seriesID = "s",
      seasonNumber = 1,
      episodeNumber = 2,
      progress = 0.25,
    )
    assertEquals("S1 E2", episode.episodeCode)
    assertEquals(30, episode.minutesLeft)
    assertEquals("s", episode.titleID)
  }
}
