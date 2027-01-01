package app.navigator.ui.home

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogSection
import app.navigator.core.CatalogTitle
import app.navigator.core.ContinueWatchingEntry
import app.navigator.core.HomePart
import app.navigator.core.HomeStore
import app.navigator.core.LibraryHomeContent
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.StartupCache
import app.navigator.ui.theme.LayoutMetrics
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class HeroMotionTest {
  private fun assertClose(expected: Double, actual: Double, message: String? = null) =
    assertTrue(kotlin.math.abs(expected - actual) < 1e-9, message ?: "expected $expected, got $actual")

  @Test
  fun `a settled frame shows one slide`() {
    val frame = HeroFrame(count = 3, selected = 1)
    assertEquals(listOf(0.0, 1.0, 0.0), frame.weights)
    assertEquals(listOf(0.0, 0.0, 0.0), frame.offsets)
    assertEquals(frame.weights, frame.copyWeights)
    assertEquals(setOf(1), frame.visibleSlides)
  }

  @Test
  fun `stacked artwork opacities add up to the weighted mix`() {
    val frame = HeroFrame(weights = listOf(0.25, 0.0, 0.75), offsets = listOf(0.0, 0.0, 0.0))
    assertClose(1.0, frame.artworkOpacity(0))
    assertClose(0.0, frame.artworkOpacity(1))
    assertClose(0.75, frame.artworkOpacity(2))
  }

  @Test
  fun `toward blends weights and moves copy from the arriving side`() {
    val half = HeroFrame(count = 3, selected = 0).toward(1, side = 1.0, fraction = 0.5)
    assertEquals(listOf(0.5, 0.5, 0.0), half.weights)
    assertClose(-0.5, half.offsets[0])
    assertClose(0.5, half.offsets[1])
    val done = HeroFrame(count = 3, selected = 0).toward(1, side = 1.0, fraction = 1.0)
    assertEquals(listOf(0.0, 1.0, 0.0), done.weights)
    assertClose(0.0, done.offsets[1])
  }

  @Test
  fun `copy that reverses direction leaves before it re-enters`() {
    // slide 1 is leaving toward the start, then the swipe turns back to it from the end.
    val leaving = HeroFrame(weights = listOf(0.6, 0.4, 0.0), offsets = listOf(0.0, -0.6, 0.0))
    val early = leaving.toward(1, side = 1.0, fraction = 0.1)
    assertClose(0.2, early.copyWeights[1])
    // it keeps leaving toward the start until it is hidden.
    assertClose(-0.8, early.offsets[1])
    // artwork keeps the plain mix.
    assertClose(0.46, early.weights[1])
    val late = leaving.toward(1, side = 1.0, fraction = 0.6)
    assertClose(0.5, late.copyWeights[1])
    assertClose(0.5, late.offsets[1])
  }

  @Test
  fun `magnetic leaves the ends and the midpoint alone`() {
    assertEquals(0.1, HeroMotion.magnetic(0.1))
    assertEquals(0.9, HeroMotion.magnetic(0.9))
    assertClose(0.5, HeroMotion.magnetic(0.5))
    // pulled back toward the start before the midpoint, ahead after it.
    assertTrue(HeroMotion.magnetic(0.35) < 0.35)
    assertTrue(HeroMotion.magnetic(0.65) > 0.65)
    assertClose(-HeroMotion.magnetic(0.35), HeroMotion.magnetic(-0.35))
  }

  @Test
  fun `drag resists past seventy two percent`() {
    assertEquals(HeroMotion.magnetic(0.5), HeroMotion.drag(0.5))
    assertTrue(HeroMotion.drag(1.2) < 1.0)
    assertClose(-HeroMotion.drag(1.2), HeroMotion.drag(-1.2))
  }

  @Test
  fun `ease out starts and ends in place and rises fast`() {
    assertTrue(HeroMotion.easeOut(0.0) < 1e-3)
    assertTrue(kotlin.math.abs(1.0 - HeroMotion.easeOut(1.0)) < 1e-3)
    assertTrue(HeroMotion.easeOut(0.25) > 0.5)
  }

  @Test
  fun `a swipe changes slide past a third or with enough velocity`() {
    assertEquals(1, HeroMotion.direction(distance = 0.4, velocity = 0.0))
    assertEquals(-1, HeroMotion.direction(distance = -0.34, velocity = 0.0))
    assertEquals(0, HeroMotion.direction(distance = 0.2, velocity = 0.0))
    assertEquals(1, HeroMotion.direction(distance = 0.2, velocity = 1.0))
    assertEquals(0, HeroMotion.direction(distance = 0.2, velocity = -1.0))
    // a committed distance wins over a brief opposite release velocity.
    assertEquals(1, HeroMotion.direction(distance = 0.6, velocity = -12.0))
    assertEquals(-1, HeroMotion.direction(distance = -0.6, velocity = 12.0))
  }

  @Test
  fun `the rail blends the two dots around the finger`() {
    val frame = HeroFrame.rail(count = 4, position = 1.5)
    assertClose(0.5, frame.weights[1])
    assertClose(0.5, frame.weights[2])
    assertClose(-0.5, frame.offsets[1])
    assertClose(0.5, frame.offsets[2])
  }

  @Test
  fun `the rail skips slides that have not loaded`() {
    val frame = HeroFrame.rail(count = 4, position = 1.5, ready = setOf(0, 3))
    assertClose(0.0, frame.weights[1])
    assertClose(0.0, frame.weights[2])
    assertClose(1.0, frame.weights[0] + frame.weights[3])
    val nothing = HeroFrame.rail(count = 4, position = 1.5, ready = emptySet(), fallback = 2)
    assertEquals(listOf(0.0, 0.0, 1.0, 0.0), nothing.weights)
  }

  @Test
  fun `slides wrap from the last to the first`() {
    assertEquals(5, HeroLoop.index(-1, 6))
    assertEquals(0, HeroLoop.index(6, 6))
    assertEquals(0, HeroLoop.index(3, 0))
  }

  @Test
  fun `neighbors and prefetch order wrap around`() {
    assertEquals(setOf(5, 0, 1), HeroLoop.neighbors(0, 6))
    assertEquals(setOf(0, 1), HeroLoop.neighbors(0, 2))
    assertEquals(setOf(0), HeroLoop.neighbors(0, 1))
    assertEquals(listOf(4, 5, 0, 1), HeroLoop.order(4, 4 + 2).take(4))
  }
}

class HomeSectionsTest {
  private fun entry(id: String, library: String? = null) =
    CatalogEntry(title = CatalogTitle(id = id, kind = CatalogKind.movie, name = id), libraryItemID = library)

  private fun resume(id: String, state: ContinueWatchingEntry.State = ContinueWatchingEntry.State.resume) =
    ContinueWatchingEntry(
      entry = entry(id, library = "item-$id"),
      playableItem = MediaItem(id = "item-$id", kind = MediaKind.movie, name = id),
      coordinates = null,
      state = state,
      positionSeconds = 60.0,
      durationSeconds = 600.0,
    )

  @Test
  fun `catalog rails drop duplicate sections, duplicate titles and empty rows`() {
    val sections = listOf(
      CatalogSection("a", "A", listOf(entry("tt1"), entry("tt2"), entry("tt1"))),
      CatalogSection("a", "A again", listOf(entry("tt3"))),
      CatalogSection("b", "B", emptyList()),
      CatalogSection("c", "C", listOf(entry("tt4"))),
    )
    val rails = HomeSections.catalogs(sections)
    assertEquals(listOf("a", "c"), rails.map { it.id })
    assertEquals(listOf("movie:tt1", "movie:tt2"), rails.first().items.map { it.id })
  }

  @Test
  fun `continue watching shows titles in progress that are not leaving`() {
    val content = LibraryHomeContent(
      continueWatching = listOf(resume("tt1"), resume("tt2", ContinueWatchingEntry.State.nextUp), resume("tt3")),
    )
    assertEquals(listOf("movie:tt1", "movie:tt3"), HomeSections.resumeEntries(content, emptySet()).map { it.id })
    assertEquals(listOf("movie:tt3"), HomeSections.resumeEntries(content, setOf("movie:tt1")).map { it.id })
    assertEquals(emptyList<ContinueWatchingEntry>(), HomeSections.resumeEntries(null, emptySet()))
  }

  @Test
  fun `library rails keep their short test ids`() {
    assertEquals("movies", HomeSections.railID(CatalogSection("jellyfin:recent-movies", "Movies", emptyList())))
    assertEquals("shows", HomeSections.railID(CatalogSection("jellyfin:recent-shows", "Shows", emptyList())))
    assertEquals("tmdb:trending", HomeSections.railID(CatalogSection("tmdb:trending", "Trending", emptyList())))
  }

  @Test
  fun `only library rows keep server artwork, and only with jellyfin metadata`() {
    val library = CatalogSection("jellyfin:recent-movies", "Movies", emptyList())
    val discovery = CatalogSection("tmdb:trending", "Trending", emptyList())
    assertTrue(HomeSections.showsServerArtwork(library, usesLibraryMetadata = true))
    assertEquals(false, HomeSections.showsServerArtwork(library, usesLibraryMetadata = false))
    assertEquals(false, HomeSections.showsServerArtwork(discovery, usesLibraryMetadata = true))
  }

  @Test
  fun `rail gaps grow on roomy windows`() {
    val phone = LayoutMetrics(DpSize(390.dp, 844.dp))
    val tablet = LayoutMetrics(DpSize(1024.dp, 768.dp))
    assertEquals(8.dp, HomeSections.firstRailGap(phone))
    assertEquals(20.dp, HomeSections.railGap(phone))
    assertEquals(16.dp, HomeSections.firstRailGap(tablet))
    assertEquals(32.dp, HomeSections.railGap(tablet))
  }

  @Test
  fun `the hero shows the carousel, an error, the skeleton or the empty message`() {
    val featured = LibraryHomeContent(featured = listOf(entry("tt1")))
    assertEquals(HomeHeroState.carousel, HomeHeroState.of(featured, error = "stale"))
    assertEquals(HomeHeroState.error, HomeHeroState.of(LibraryHomeContent(), error = "offline"))
    assertEquals(HomeHeroState.error, HomeHeroState.of(null, error = "offline"))
    assertEquals(HomeHeroState.loading, HomeHeroState.of(null, error = null))
    assertEquals(HomeHeroState.empty, HomeHeroState.of(LibraryHomeContent(), error = null))
    // other rows can land before the hero's titles.
    val early = LibraryHomeContent(pending = setOf(HomePart.recent, HomePart.catalogs))
    assertEquals(HomeHeroState.loading, HomeHeroState.of(early, error = null))
    assertEquals(HomeHeroState.error, HomeHeroState.of(early, error = "offline"))
  }

  @Test
  fun `a part still on its way draws its loading shape until something fails`() {
    val early = LibraryHomeContent(pending = setOf(HomePart.catalogs))
    assertTrue(HomeSections.loads(HomePart.catalogs, early, error = null))
    assertFalse(HomeSections.loads(HomePart.continueWatching, early, error = null))
    assertFalse(HomeSections.loads(HomePart.catalogs, early, error = "offline"))
    // before the first part the whole skeleton covers home.
    assertFalse(HomeSections.loads(HomePart.catalogs, null, error = null))
  }

  @Test
  fun `home keeps the old rows until the new store is ready`() {
    val cache = StartupCache(Files.createTempDirectory("home-test").toFile())
    val old = HomeStore(cache = cache)
    val next = HomeStore(cache = cache)
    fun shown(shownHasContent: Boolean = true, nextHasContent: Boolean = false, error: Boolean = false, ready: HomeStore? = null) =
      HomeSections.displayedStore(old, next, shownHasContent, nextHasContent, error, ready)

    // nothing yet: keep the old rows.
    assertSame(old, shown())
    // content, but the first backdrop is not warm yet.
    assertSame(old, shown(nextHasContent = true))
    assertSame(next, shown(nextHasContent = true, ready = next))
    // an error, or nothing on screen to keep, shows the new store at once.
    assertSame(next, shown(error = true))
    assertSame(next, shown(shownHasContent = false))
    assertSame(next, HomeSections.displayedStore(null, next, false, false, false, null))
    assertSame(next, HomeSections.displayedStore(next, next, true, false, false, null))
  }
}
