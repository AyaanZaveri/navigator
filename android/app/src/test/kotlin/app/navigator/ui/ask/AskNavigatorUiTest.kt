package app.navigator.ui.ask

import app.navigator.ask.AskAvailability
import app.navigator.ask.AskContext
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.LibraryUserData
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.SeriesSeason
import app.navigator.core.TitleDetails
import app.navigator.ui.title.TitleBadge
import app.navigator.ui.title.TitleState
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import org.junit.jupiter.api.Test

class AskContextTrackerTest {
  private fun context(name: String) = AskContext(title = CatalogTitle(id = name, kind = CatalogKind.movie, name = name))

  @Test
  fun `the newest page is the current context`() {
    val tracker = AskContextTracker()
    assertSame(AskContext.none, tracker.current)
    tracker.report(context("A"), id = "a")
    tracker.report(context("B"), id = "b")
    assertEquals("B", tracker.current.name)
  }

  @Test
  fun `a page that reports again keeps its place`() {
    val tracker = AskContextTracker()
    tracker.report(context("A"), id = "a")
    tracker.report(context("B"), id = "b")
    // details load after the page opens; the hidden page must not put itself back on top
    tracker.report(context("A, loaded"), id = "a")
    assertEquals("B", tracker.current.name)
    tracker.remove("b")
    assertEquals("A, loaded", tracker.current.name)
  }

  @Test
  fun `removing every page leaves no context`() {
    val tracker = AskContextTracker()
    tracker.report(context("A"), id = "a")
    tracker.remove("a")
    assertSame(AskContext.none, tracker.current)
  }
}

class AskPageContextTest {
  private val movie = MediaItem(id = "movie", kind = MediaKind.movie, name = "Heat", year = 1995, genres = listOf("Crime"))

  private fun details(metadata: CatalogTitle? = null) = TitleDetails(
    item = movie,
    imdbID = "tt0113277",
    tmdbID = null,
    releaseDate = null,
    endDate = null,
    status = null,
    durationSeconds = 10200.0,
    criticRating = null,
    taglines = emptyList(),
    studios = emptyList(),
    people = emptyList(),
    chapters = emptyList(),
    userData = LibraryUserData(isPlayed = false, isFavorite = false, likes = null, playCount = null, unplayedCount = null, positionSeconds = 0.0, progress = null, lastPlayed = null),
    isPlayable = true,
    metadata = metadata,
  )

  @Test
  fun `a library page can play its item and uses the provider title`() {
    val provider = CatalogTitle(id = "tt0113277", kind = CatalogKind.movie, name = "Heat")
    val context = AskContext.page(TitleState(summary = movie, details = details(provider)))
    assertSame(provider, context.title)
    assertEquals("movie", context.libraryItem?.id)
  }

  @Test
  fun `a library title with no provider match still has facts`() {
    val context = AskContext.page(TitleState(summary = movie, details = details()))
    assertEquals("tt0113277", context.title?.id)
    assertEquals(CatalogKind.movie, context.title?.kind)
    assertEquals(1995, context.title?.year)
  }

  @Test
  fun `a catalog page only answers and opens titles`() {
    val entry = CatalogEntry(CatalogTitle(id = "tt1", kind = CatalogKind.series, name = "Severance"))
    val context = AskContext.page(TitleState(summary = MediaItem(id = "tt1", kind = MediaKind.series, name = "Severance"), catalog = entry))
    assertNull(context.libraryItem)
    assertEquals("Severance", context.name)
  }
}

class StreamArrivalsTest {
  @Test
  fun `each piece fades in from its own arrival`() {
    val arrivals = StreamArrivals()
    arrivals.record("Hello", time = 0)
    arrivals.record("Hello there", time = 200)
    assertEquals(0f, arrivals.progress(0, now = 0))
    assertEquals(1f, arrivals.progress(0, now = 450))
    // the second piece is still on its way at the first one's end
    assertEquals(0.5f, arrivals.progress(6, now = 425), absoluteTolerance = 0.001f)
    assertFalse(arrivals.settled(now = 600))
    assertTrue(arrivals.settled(now = 650))
  }

  @Test
  fun `text that is not recorded yet stays hidden`() {
    val arrivals = StreamArrivals()
    arrivals.record("Hi", time = 0)
    assertEquals(0f, arrivals.progress(5, now = 1000))
  }

  @Test
  fun `a replaced reply starts over`() {
    val arrivals = StreamArrivals()
    arrivals.record("Partial answer", time = 0)
    arrivals.record("Ask Navigator could not answer.", time = 1000)
    assertEquals(1, arrivals.arrivals.size)
    assertEquals(0f, arrivals.progress(0, now = 1000))
  }

  @Test
  fun `a settled reply is drawn as plain text`() {
    val arrivals = StreamArrivals()
    arrivals.record("Done", time = 0)
    assertEquals("Done", arrivals.annotated("Done", now = 1000, color = androidx.compose.ui.graphics.Color.White).text)
  }
}

class AskPixelLoaderMathTest {
  @Test
  fun `cells rest at the base before their delay and with reduce motion`() {
    assertEquals(AskPixelLoaderMath.BASE, AskPixelLoaderMath.opacity(row = 1, column = 2, elapsed = 0.1))
    assertEquals(AskPixelLoaderMath.BASE, AskPixelLoaderMath.opacity(row = 0, column = 0, elapsed = -1.0))
  }

  @Test
  fun `the middle row leads the wave`() {
    // 30% into the first cycle the middle row is fully lit while the corner still rests
    val elapsed = 0.3 * AskPixelLoaderMath.PERIOD
    assertEquals(1.0, AskPixelLoaderMath.opacity(row = 1, column = 0, elapsed = elapsed))
    assertEquals(AskPixelLoaderMath.BASE, AskPixelLoaderMath.opacity(row = 0, column = 2, elapsed = elapsed))
  }
}

class AskResultRowTest {
  private val now = Instant.parse("2026-12-13T00:00:00Z")

  @Test
  fun `a show lists its release, seasons, rating and age rating`() {
    val title = CatalogTitle(
      id = "tt1",
      kind = CatalogKind.series,
      name = "Severance",
      year = 2022,
      releaseDate = "2022-02-18",
      certification = "TV-MA",
      imdbRating = 8.7,
      seasons = listOf(SeriesSeason(id = "1", number = 1, name = null, episodeCount = null), SeriesSeason(id = "2", number = 2, name = null, episodeCount = null)),
    )
    val badges = askResultBadges(title, now)
    assertEquals(TitleBadge.Release("2022"), badges[0])
    assertTrue(badges[1] is TitleBadge.Seasons)
    assertEquals(TitleBadge.IMDb("8.7"), badges[2])
    assertEquals(TitleBadge.Certification("TV-MA"), badges[3])
  }

  @Test
  fun `a movie shows its runtime instead of seasons`() {
    val title = CatalogTitle(id = "tt2", kind = CatalogKind.movie, name = "Heat", year = 1995, runtimeLabel = "170")
    val badges = askResultBadges(title, now)
    assertEquals(TitleBadge.Release("1995"), badges[0])
    assertTrue(badges[1] is TitleBadge.Runtime)
    assertEquals(2, badges.size)
  }

  @Test
  fun `the identity line names the type and genres`() {
    val title = CatalogTitle(id = "tt2", kind = CatalogKind.movie, name = "Heat", genres = listOf("Crime", "Drama"))
    assertTrue(askResultIdentity(title).containsAll(listOf("Crime", "Drama")))
  }
}

class AskSettingsTest {
  @Test
  fun `the launcher and the setting show only when gemini nano can run`() {
    assertTrue(AskAvailability.Available.showsLauncher)
    assertTrue(AskAvailability.Preparing.showsLauncher)
    assertFalse(AskAvailability.Unsupported.showsLauncher)
    assertFalse(AskAvailability.Checking.showsLauncher)
  }
}

class AskRevealTicksTest {
  @Test
  fun `a reveal ticks unless the last tick was under the gap ago`() {
    val time = TestTimeSource()
    var played = 0
    val ticks = AskRevealTicks(clock = { time.markNow() }) { played++ }

    ticks.reveal()
    time += 30.milliseconds
    ticks.reveal()
    time += 40.milliseconds
    ticks.reveal()
    time += 69.milliseconds
    ticks.reveal()
    time += 1.milliseconds
    ticks.reveal()

    // ticks at 0, 70 and 140; the reveals at 30 and 139 stay quiet
    assertEquals(3, played)
  }
}
