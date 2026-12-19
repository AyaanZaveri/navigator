package app.navigator.core

import java.io.File
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * A cold launch must draw the selected provider's artwork on the first
 * frame: the home snapshot carries the provider copies and card artwork,
 * and the store puts them in the memory caches before it publishes rows.
 */
class HomeStartupDetailsTests {
  private fun temporaryDirectory(): File = File(System.getProperty("java.io.tmpdir"), UUID.randomUUID().toString())

  private val tmdb = MetadataClient(preferences = MetadataPreferences(provider = MetadataProvider.tmdb, tmdbToken = "token"))

  // a library summary as loadLibraryHome builds it with a provider selected: metahub art only.
  private fun summary(id: String, kind: CatalogKind = CatalogKind.movie): CatalogTitle =
    CatalogTitle(
      id = id,
      kind = kind,
      name = "Summary $id",
      poster = metahubArtwork("poster", size = "small", id = id),
      backdrop = metahubArtwork("background", id = id),
    )

  private fun provider(id: String, kind: CatalogKind = CatalogKind.movie): CatalogTitle =
    CatalogTitle(
      id = id,
      kind = kind,
      name = "Provider $id",
      backdrop = "https://image.tmdb.org/t/p/original/$id-backdrop.jpg",
      textlessBackdrop = "https://image.tmdb.org/t/p/original/$id-textless.jpg",
      logo = "https://image.tmdb.org/t/p/original/$id-logo.png",
      castNames = listOf("Someone"),
      episodes = emptyList(),
    )

  private fun content(): LibraryHomeContent {
    val hero = CatalogEntry(title = summary("tt1"), libraryItemID = "item-1")
    val show = CatalogEntry(title = summary("tt2", CatalogKind.series), libraryItemID = "item-2")
    val resume = ContinueWatchingEntry(
      entry = show,
      playableItem = MediaItem(id = "episode-2", kind = MediaKind.episode, name = "Pilot"),
      coordinates = EpisodeCoordinates(season = 1, episode = 1),
      state = ContinueWatchingEntry.State.resume,
      positionSeconds = 60.0,
      durationSeconds = 1_800.0,
    )
    val rail = CatalogSection(
      id = "jellyfin:recent-movies",
      name = "Recently added movies",
      items = listOf(hero, CatalogEntry(title = summary("tt3"), libraryItemID = "item-3")),
    )
    return LibraryHomeContent(featured = listOf(hero), sections = listOf(rail), continueWatching = listOf(resume))
  }

  @Test
  fun `restore seeds provider copies and card artwork before the rows publish`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val home = content()
      val artwork = CardArtwork(textlessPoster = "https://image.tmdb.org/t/p/w500/tt3-textless.jpg", logo = "https://logo")
      cache.saveHomeRecord(
        StartupCache.HomeRecord(
          scope = StartupCache.Scope.publicDiscovery,
          revision = 4,
          updatedAt = Instant.now(),
          content = home,
          hiddenEpisodeIDs = emptyList(),
          details = listOf(provider("tt1"), provider("tt2", CatalogKind.series)),
          cardArtwork = mapOf(CardArtworkCache.key(CatalogKind.movie, "tt3", 1) to artwork),
        ),
      )
      val details = HomeDetailCache()
      val cards = CardArtworkCache()
      val store = HomeStore(metadata = tmdb, titleRevision = 4, cache = cache, details = details, cardArtwork = cards)

      // reads the caches the moment the rows publish, as the first composition does.
      var heroAtPublish: CatalogTitle? = null
      var resumeAtPublish: CatalogTitle? = null
      var cardAtPublish: CardArtwork? = null
      val watcher = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        store.content.first { it != null }
        heroAtPublish = details.cached(CatalogKind.movie, "tt1", 4)
        resumeAtPublish = details.cached(CatalogKind.series, "tt2", 4)
        cardAtPublish = cards.cached(CardArtworkCache.key(CatalogKind.movie, "tt3", 1))
      }
      store.restore()
      watcher.join()

      assertEquals(home, store.content.value)
      assertEquals("https://image.tmdb.org/t/p/original/tt1-backdrop.jpg", heroAtPublish?.backdrop)
      assertEquals("https://image.tmdb.org/t/p/original/tt2-logo.png", resumeAtPublish?.logo)
      assertEquals(artwork, cardAtPublish)
      // another revision (another provider) never sees these copies.
      assertNull(details.cached(CatalogKind.movie, "tt1", 5))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `saved details round trip to the next launch and an unchanged snapshot is not rewritten`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      cache.saveHomeRecord(
        StartupCache.HomeRecord(
          scope = StartupCache.Scope.publicDiscovery,
          revision = 2,
          updatedAt = Instant.now(),
          content = content(),
          hiddenEpisodeIDs = emptyList(),
        ),
      )
      val details = HomeDetailCache()
      val cards = CardArtworkCache()
      val store = HomeStore(metadata = tmdb, titleRevision = 2, cache = cache, details = details, cardArtwork = cards)
      store.restore()

      // the cards load the provider's copies and artwork after the rows show.
      details.put(provider("tt1"), revision = 2)
      details.put(provider("tt2", CatalogKind.series), revision = 2)
      // a title Home does not show stays out of the record.
      details.put(provider("tt99"), revision = 2)
      val artwork = CardArtwork(textlessPoster = "https://poster")
      val key = CardArtworkCache.key(CatalogKind.movie, "tt3", 0)
      cards.artwork(key) { artwork }
      cards.artwork(CardArtworkCache.key(CatalogKind.movie, "tt98", 0)) { CardArtwork(logo = "https://elsewhere") }
      store.saveDetails()

      val record = assertNotNull(cache.homeRecord(StartupCache.Scope.publicDiscovery, titleRevision = 2))
      val saved = assertNotNull(record.details)
      assertEquals(listOf("tt1", "tt2"), saved.map { it.id })
      // the record keeps what a home card draws, not episode or cast lists.
      assertNull(saved.first().castNames)
      assertNull(saved.first().episodes)
      assertEquals(provider("tt1").textlessBackdrop, saved.first().textlessBackdrop)
      assertEquals(mapOf(key to artwork), record.cardArtwork)

      // a fresh launch with empty memory caches draws them at once.
      val nextDetails = HomeDetailCache()
      val nextCards = CardArtworkCache()
      val next = HomeStore(metadata = tmdb, titleRevision = 2, cache = cache, details = nextDetails, cardArtwork = nextCards)
      next.restore()
      assertEquals(provider("tt1").logo, nextDetails.cached(CatalogKind.movie, "tt1", 2)?.logo)
      assertEquals(artwork, nextCards.cached(key))

      // nothing new: saving again does not write the file.
      directory.listFiles()?.forEach { it.delete() }
      next.saveDetails()
      assertTrue(directory.listFiles().isNullOrEmpty())
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `a record without copies falls back to the title cache`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      cache.saveTitle(provider("tt1").copy(id = "tt0000001"), titleRevision = 3)
      // the title cache keeps imdb ids only, so the hero uses one here.
      val home = content().let { it.copy(featured = listOf(it.featured.first().copy(title = summary("tt0000001")))) }
      cache.saveHomeRecord(
        StartupCache.HomeRecord(
          scope = StartupCache.Scope.publicDiscovery,
          revision = 3,
          updatedAt = Instant.now(),
          content = home,
          hiddenEpisodeIDs = emptyList(),
        ),
      )
      val details = HomeDetailCache()
      val store = HomeStore(metadata = tmdb, titleRevision = 3, cache = cache, details = details, cardArtwork = CardArtworkCache())
      store.restore()
      assertEquals(provider("tt1").textlessBackdrop, details.cached(CatalogKind.movie, "tt0000001", 3)?.textlessBackdrop)
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `with jellyfin as the source library titles keep the server copy`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val home = content()
      cache.saveHomeRecord(
        StartupCache.HomeRecord(
          scope = StartupCache.Scope.publicDiscovery,
          revision = 0,
          updatedAt = Instant.now(),
          content = home,
          hiddenEpisodeIDs = emptyList(),
          // a stale record must not paint provider art over library titles.
          details = listOf(provider("tt1")),
        ),
      )
      val details = HomeDetailCache()
      val jellyfin = MetadataClient()
      assertTrue(jellyfin.usesLibraryMetadata)
      val store = HomeStore(metadata = jellyfin, titleRevision = 0, cache = cache, details = details, cardArtwork = CardArtworkCache())
      store.restore()
      assertNull(details.cached(CatalogKind.movie, "tt1", 0))

      details.put(provider("tt1"), revision = 0)
      store.saveDetails()
      val record = assertNotNull(cache.homeRecord(StartupCache.Scope.publicDiscovery, titleRevision = 0))
      assertNull(record.details)
      assertFalse(store.snapshot(home).first.any { it.id == "tt1" })
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `the detail cache counts only real changes and keeps copies loaded this launch over seeds`() {
    val details = HomeDetailCache()
    details.put(provider("tt1"), revision = 1)
    assertEquals(1, details.changes.value)
    details.put(provider("tt1"), revision = 1)
    assertEquals(1, details.changes.value)
    details.seed(listOf(provider("tt1").copy(logo = "https://old")), revision = 1)
    assertEquals(provider("tt1").logo, details.cached(CatalogKind.movie, "tt1", 1)?.logo)
  }
}
