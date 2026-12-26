package app.navigator.core

import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class StartupCacheTests {
  private fun temporaryDirectory(): File = File(System.getProperty("java.io.tmpdir"), UUID.randomUUID().toString())

  private fun scope(user: String): StartupCache.Scope =
    StartupCache.Scope(
      session = StoredSession(
        server = "https://library.example.test/jellyfin", serverName = null, userID = user, userName = user,
        accessToken = "secret-must-not-be-persisted", deviceID = "device",
      ),
    )

  private fun Instant.plusSeconds(seconds: Double): Instant = plusNanos((seconds * 1_000_000_000).toLong())

  @Test
  fun `home round trip expires and does not cross accounts or provider revisions`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val time = Instant.ofEpochSecond(100_000)
      val title = CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "Title")
      val entry = CatalogEntry(title = title, libraryItemID = "library-id")
      val item = MediaItem(
        id = "library-id", kind = MediaKind.movie, name = "Title", playbackPositionTicks = 1_000_000_000,
        backdrop = ImageRef(itemID = "library-id", kind = ImageRef.Kind.backdrop, tag = "art"),
      )
      val resume = ContinueWatchingEntry(
        entry = entry, playableItem = item, coordinates = null, state = ContinueWatchingEntry.State.resume,
        positionSeconds = 100.0, durationSeconds = 600.0,
      )
      val index = JellyfinLibraryIndex(movies = mapOf("tt1" to "library-id"), updatedAt = time)
      val content = LibraryHomeContent(featured = listOf(entry), continueWatching = listOf(resume), index = index)
      cache.saveHome(content, scope = scope("A"), titleRevision = 2, now = time)
      val reopened = StartupCache(directory = directory)
      assertEquals(content, reopened.home(scope = scope("A"), titleRevision = 2, now = time))
      assertNull(reopened.home(scope = scope("B"), titleRevision = 2, now = time))
      assertNull(reopened.home(scope = StartupCache.Scope.publicDiscovery, titleRevision = 2, now = time))
      assertNull(reopened.home(scope = scope("A"), titleRevision = 1, now = time))
      assertNull(reopened.home(scope = scope("A"), titleRevision = 2, now = time.plusSeconds(StartupCache.maxAge)))
      assertNull(reopened.home(scope = scope("A"), titleRevision = 2, now = time.minusSeconds(61)))
      val file = assertNotNull(directory.listFiles()?.firstOrNull())
      val saved = file.readText(Charsets.UTF_8)
      assertFalse(saved.contains("secret-must-not-be-persisted"))
      file.writeBytes("broken JSON".toByteArray(Charsets.UTF_8))
      assertNull(reopened.home(scope = scope("A"), titleRevision = 2, now = time))
      cache.clearHome(scope = scope("A"))
      assertFalse(file.exists())
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `title round trip merges summary and bounds retention`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val time = Instant.ofEpochSecond(100_000)
      var summary = CatalogTitle(id = "tt0", kind = CatalogKind.movie, name = "Initial")
      summary = summary.copy(logo = metahubArtwork("logo", id = summary.id))
      cache.saveTitle(summary, titleRevision = 5, now = time)
      val detail = CatalogTitle(id = summary.id, kind = CatalogKind.movie, name = "Updated")
      cache.saveTitle(detail, titleRevision = 5, now = time.plusSeconds(1))
      val restored = cache.title(imdbID = "tt0", kind = CatalogKind.movie, titleRevision = 5, now = time.plusSeconds(2))
      assertEquals("Updated", restored?.name)
      assertEquals(summary.logo, restored?.logo)
      assertNull(cache.title(imdbID = "tt0", kind = CatalogKind.movie, titleRevision = 6, now = time.plusSeconds(2)))
      // a fresh instance reads what the first one wrote, not only its memory copy.
      val reopened = StartupCache(directory = directory)
      assertEquals("Updated", reopened.title(imdbID = "tt0", kind = CatalogKind.movie, titleRevision = 5, now = time.plusSeconds(2))?.name)
      for (number in 1..StartupCache.maxTitles) {
        cache.saveTitle(CatalogTitle(id = "tt$number", kind = CatalogKind.movie, name = "Movie"), titleRevision = 5, now = time.plusSeconds(2))
      }
      assertNull(cache.title(imdbID = "tt0", kind = CatalogKind.movie, titleRevision = 5, now = time.plusSeconds(2)))
      assertNotNull(cache.title(imdbID = "tt${StartupCache.maxTitles}", kind = CatalogKind.movie, titleRevision = 5, now = time.plusSeconds(2)))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `library title round trip stays in its account and revision`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val time = Instant.ofEpochSecond(100_000)
      val item = MediaItem(id = "show-id", kind = MediaKind.series, name = "Show")
      val details = TitleDetails(catalog = CatalogTitle(id = "tt1", kind = CatalogKind.series, name = "Show"), item = item)
      val snapshot = LibraryTitleSnapshot(
        details = details,
        related = listOf(MediaItem(id = "other", kind = MediaKind.series, name = "Other")),
        collection = MovieCollection(name = "Set", parts = emptyList()),
      )
      cache.saveLibraryTitle(snapshot, id = "show-id", scope = scope("A"), titleRevision = 3, now = time)
      val reopened = StartupCache(directory = directory)
      assertEquals(snapshot, reopened.libraryTitle(id = "show-id", scope = scope("A"), titleRevision = 3, now = time))
      assertNull(reopened.libraryTitle(id = "other-id", scope = scope("A"), titleRevision = 3, now = time))
      assertNull(reopened.libraryTitle(id = "show-id", scope = scope("B"), titleRevision = 3, now = time))
      assertNull(reopened.libraryTitle(id = "show-id", scope = scope("A"), titleRevision = 2, now = time))
      assertNull(
        reopened.libraryTitle(id = "show-id", scope = scope("A"), titleRevision = 3, now = time.plusSeconds(StartupCache.maxAge)),
      )
      val file = assertNotNull(directory.listFiles()?.firstOrNull())
      assertFalse(file.readText(Charsets.UTF_8).contains("secret-must-not-be-persisted"))
    } finally {
      directory.deleteRecursively()
    }
  }
}
