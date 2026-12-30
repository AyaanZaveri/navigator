package app.navigator.core

import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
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
      cache.flush()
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

  @Test
  fun `titles saved close together share one write`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      for (number in 1..20) cache.saveTitle(CatalogTitle(id = "tt$number", kind = CatalogKind.movie, name = "Movie $number"))
      // read at once from memory, with nothing on disk yet.
      assertEquals("Movie 7", cache.title(imdbID = "tt7", kind = CatalogKind.movie)?.name)
      assertFalse(directory.exists())
      cache.flush()
      val reopened = StartupCache(directory = directory)
      assertEquals("Movie 1", reopened.title(imdbID = "tt1", kind = CatalogKind.movie)?.name)
      assertEquals("Movie 20", reopened.title(imdbID = "tt20", kind = CatalogKind.movie)?.name)
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `each library page has its own file`() = runTest {
    val directory = temporaryDirectory()
    try {
      directory.mkdirs()
      // the file older versions kept every page in.
      File(directory, "library-titles-abc-0.json").writeText("[]")
      val cache = StartupCache(directory = directory)
      for (id in listOf("a", "b")) {
        val details = TitleDetails(
          catalog = CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = id),
          item = MediaItem(id = id, kind = MediaKind.movie, name = id),
        )
        cache.saveLibraryTitle(LibraryTitleSnapshot(details = details), id = id, scope = scope("A"))
      }
      assertEquals("a", cache.libraryTitle(id = "a", scope = scope("A"))?.details?.item?.name)
      assertEquals("b", cache.libraryTitle(id = "b", scope = scope("A"))?.details?.item?.name)
      assertEquals(2, directory.listFiles()?.size)
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `the saved home moves out of the caches folder once`() = runTest {
    val root = temporaryDirectory()
    try {
      val old = File(root, "caches/Startup")
      val kept = File(root, "support/Startup")
      val title = CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "Title")
      val saved = LibraryHomeContent(featured = listOf(CatalogEntry(title = title, libraryItemID = "id")))
      StartupCache(directory = old).saveHome(saved, scope = scope("A"))
      StartupCache.move(old, kept)
      assertEquals(saved, StartupCache(directory = kept).home(scope = scope("A")))
      assertFalse(old.exists())
      // a folder left behind by an older version never replaces the newer files.
      StartupCache(directory = old).saveHome(LibraryHomeContent(), scope = scope("A"))
      StartupCache.move(old, kept)
      assertEquals(saved, StartupCache(directory = kept).home(scope = scope("A")))
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun `files too old to use are deleted`() = runTest {
    val directory = temporaryDirectory()
    try {
      directory.mkdirs()
      val old = System.currentTimeMillis() - (StartupCache.maxAge * 1_000).toLong() - 60_000
      for (name in listOf("home-gone-0.json", "titles-gone-0.json", CardArtworkCache.fileName)) {
        File(directory, name).apply { writeText("[]") }.setLastModified(old)
      }
      File(directory, "home-recent-0.json").writeText("[]")
      val details = TitleDetails(
        catalog = CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "a"),
        item = MediaItem(id = "a", kind = MediaKind.movie, name = "a"),
      )
      StartupCache(directory = directory).saveLibraryTitle(LibraryTitleSnapshot(details = details), id = "a", scope = scope("A"))
      val names = directory.listFiles().orEmpty().map { it.name }
      assertEquals(3, names.size)
      assertTrue("home-recent-0.json" in names)
      // it keeps its entries for longer than the others and drops the old ones itself.
      assertTrue(CardArtworkCache.fileName in names)
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `a home too large to save whole keeps its catalog setting`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val movies = (0 until 60_000).associate { "tt$it" to "library-item-$it" }
      val title = CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "Title")
      val content = LibraryHomeContent(
        featured = listOf(CatalogEntry(title = title, libraryItemID = "id")),
        index = JellyfinLibraryIndex(movies = movies, updatedAt = Instant.now()),
      )
      cache.saveHomeRecord(
        StartupCache.HomeRecord(
          scope = StartupCache.Scope.publicDiscovery, revision = 0, updatedAt = Instant.now(), content = content,
          hiddenEpisodeIDs = emptyList(), libraryOnly = false,
        ),
      )
      val saved = assertNotNull(cache.homeRecord(StartupCache.Scope.publicDiscovery, titleRevision = 0))
      assertEquals(content.featured, saved.content.featured)
      assertNull(saved.content.index)
      assertEquals(false, saved.libraryOnly)
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `a cards copy does not pass for a whole page`() {
    val card = CatalogTitle(
      id = "tt1", kind = CatalogKind.movie, name = "Movie", overview = "Overview", backdrop = "https://image.tmdb.org/t/p/original/a.jpg",
    )
    assertFalse(card.fillsPage)
    assertTrue(card.copy(castNames = listOf("Actor")).fillsPage)
    assertFalse(card.copy(kind = CatalogKind.series, castNames = listOf("Actor")).fillsPage)
  }

  @Test
  fun `the library opens with what it showed the last time`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val account = scope("A")
      val views = listOf(LibraryView(id = "lib", name = "Movies", kind = LibraryKind.movies))
      val query = LibraryQuery(libraryID = "lib", filters = LibraryFilters(genres = listOf("Drama"), decades = listOf(1990)))
      val page = LibraryPage(
        items = listOf(
          LibraryGridItem(
            id = "a", kind = CatalogKind.movie, name = "The Movie", sortName = "movie", year = 1999, communityRating = 7.5,
            imdbID = "tt1", image = ImageRef(itemID = "a", kind = ImageRef.Kind.primary, tag = "tag"), progress = 0.5,
            runTimeTicks = 60_000_000_000, positionTicks = 30_000_000_000,
          ),
          LibraryGridItem(id = "b", kind = CatalogKind.movie, name = "Box", isBoxSet = true, titleCount = 3),
        ),
        total = 500,
      )
      cache.saveLibraryViews(views, account)
      cache.saveLibraryPage(page, query, account)
      assertEquals(views, cache.libraryViews(account))
      assertEquals(page, cache.libraryPage(query, account))
      // another sort is another list, and another account never sees it.
      assertNull(cache.libraryPage(query.copy(sort = LibrarySort.dateAdded), account))
      assertNull(cache.libraryPage(query, scope("B")))
      assertNull(cache.libraryPage(query, account, now = Instant.now().plusSeconds(StartupCache.maxAge.toLong() + 60)))
      // signing out clears it with the saved home.
      cache.clearHome(account)
      assertNull(cache.libraryViews(account))
      assertNull(cache.libraryPage(query, account))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `the guide opens with the channels it had the last time`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val account = scope("A")
      val news = LiveChannelGroup.Named("NEWS")
      val program = LiveProgram(
        id = "p", channelID = "1", name = "News", episodeTitle = "Tonight", overview = "The day.",
        start = Instant.ofEpochSecond(1_800_000_000), end = Instant.ofEpochSecond(1_800_003_600),
      )
      val listed = LiveChannel(
        id = "1", name = "CA | News One [HD]", number = "4", logo = ImageRef(itemID = "1", kind = ImageRef.Kind.primary, tag = "t"),
        isFavorite = true, current = program, group = "NEWS",
      )
      val quiet = LiveChannel(id = "2", name = "Quiet")
      cache.saveLiveChannels(listOf(listed.copy(name = "News One"), quiet), news, account)
      // the server's name comes back, since the viewer can choose another source of names.
      assertEquals(listOf(listed, quiet), cache.liveChannels(news, account))
      assertTrue(cache.liveChannels(LiveChannelGroup.All, account).isEmpty())
      cache.clearHome(account)
      assertTrue(cache.liveChannels(news, account).isEmpty())
    } finally {
      directory.deleteRecursively()
    }
  }
}
