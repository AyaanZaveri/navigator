package app.navigator.ui.title

import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogEpisode
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.EpisodeCoordinates
import app.navigator.core.LibraryAvailability
import app.navigator.core.LibraryTitleSnapshot
import app.navigator.core.LibraryUserData
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.Route
import app.navigator.core.SeriesEpisode
import app.navigator.core.SeriesSeason
import app.navigator.core.TitleDetails
import app.navigator.core.TitlePerson
import app.navigator.core.WatchProgress
import app.navigator.ui.navigation.TitleArtwork
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class TitleStateTest {
  // MARK: fixtures

  private fun userData(position: Double = 0.0, played: Boolean = false) = LibraryUserData(
    isPlayed = played,
    isFavorite = false,
    likes = null,
    playCount = null,
    unplayedCount = null,
    positionSeconds = position,
    progress = null,
    lastPlayed = null,
  )

  private fun episode(season: Int, number: Int, position: Double = 0.0, released: String = "2024-03-01T00:00:00Z") = SeriesEpisode(
    item = MediaItem(id = "e$season-$number", kind = MediaKind.episode, name = "Episode $number", seasonNumber = season, episodeNumber = number),
    coordinates = EpisodeCoordinates(season = season, episode = number)!!,
    lastEpisodeNumber = number,
    image = null,
    releaseDate = Instant.parse(released),
    userData = userData(position),
    durationSeconds = 2400.0,
    isPlayable = true,
  )

  private fun season(number: Int, name: String? = null) = SeriesSeason(id = "s$number", number = number, name = name, episodeCount = null)

  private val show = MediaItem(id = "show", kind = MediaKind.series, name = "Show")
  private val movie = MediaItem(id = "movie", kind = MediaKind.movie, name = "Movie", runtimeMinutes = 152, year = 2019, officialRating = "R")

  private fun details(
    item: MediaItem,
    position: Double = 0.0,
    played: Boolean = false,
    duration: Double = 6000.0,
    people: List<TitlePerson> = emptyList(),
    rottenTomatoes: Int? = null,
    metadata: CatalogTitle? = null,
  ) = TitleDetails(
    item = item,
    imdbID = "tt1",
    tmdbID = 7,
    releaseDate = Instant.parse("2019-05-01T00:00:00Z"),
    endDate = null,
    status = null,
    durationSeconds = duration,
    criticRating = null,
    taglines = emptyList(),
    studios = emptyList(),
    people = people,
    chapters = emptyList(),
    userData = userData(position, played),
    isPlayable = true,
    metadata = metadata,
    rottenTomatoesRating = rottenTomatoes,
  )

  private fun series(
    seasons: List<Int> = listOf(1, 2),
    episodes: Map<Int, List<SeriesEpisode>> = mapOf(1 to listOf(episode(1, 1), episode(1, 2)), 2 to listOf(episode(2, 1), episode(2, 2))),
    resume: SeriesEpisode? = null,
  ) = TitleState(summary = show, details = details(show), seasons = seasons.map { season(it) }, episodesBySeason = episodes, resume = resume)

  // MARK: after the player closes

  private fun stopped(id: String, position: Double, duration: Double = 2400.0) =
    assertNotNull(WatchProgress.stopped(id, position = position, duration = duration))

  @Test
  fun `a movie shows where it stopped, and as watched at the end`() {
    val state = TitleState(summary = movie, details = details(movie, position = 600.0))
    val paused = assertNotNull(state.stopping(stopped("movie", position = 3000.0, duration = 6000.0)))
    assertEquals(3000.0, paused.resumeSeconds)
    assertEquals("50m left", paused.resumeProgress?.left?.label)
    val finished = assertNotNull(state.stopping(stopped("movie", position = 5900.0, duration = 6000.0)))
    assertNull(finished.resumeSeconds)
    assertTrue(finished.isWatched)
    assertNull(state.stopping(stopped("other", position = 3000.0, duration = 6000.0)))
  }

  @Test
  fun `play stays on the episode that stopped, wherever next up is`() {
    val state = series(resume = episode(2, 2))
    val paused = assertNotNull(state.stopping(stopped("e1-1", position = 1200.0)))
    assertEquals(EpisodeCoordinates(1, 1), paused.playEpisode?.coordinates)
    assertEquals(1200.0, paused.resumeSeconds)
    assertNull(state.stopping(stopped("e3-1", position = 1200.0)))
  }

  @Test
  fun `a finished episode moves play to the next one, also into the next season`() {
    assertEquals(EpisodeCoordinates(1, 2), series().stopping(stopped("e1-1", position = 2390.0))?.playEpisode?.coordinates)
    assertEquals(EpisodeCoordinates(2, 1), series().stopping(stopped("e1-2", position = 2390.0))?.playEpisode?.coordinates)
    // the next episode is not out yet, so the server decides.
    val waiting = series(episodes = mapOf(1 to listOf(episode(1, 1), episode(1, 2, released = "2999-01-01T00:00:00Z"))))
    assertNull(assertNotNull(waiting.stopping(stopped("e1-1", position = 2390.0))).selectedEpisode)
  }

  // MARK: seasons and episodes

  @Test
  fun `the shown season prefers the choice, then the resume season, then the first numbered season`() {
    assertEquals(1, series(seasons = listOf(0, 1, 2)).season)
    assertEquals(2, series(resume = episode(2, 1)).season)
    assertEquals(2, series(resume = episode(1, 2)).copy(chosenSeason = 2).season)
    // resuming a special leaves the default season alone.
    assertEquals(1, series(seasons = listOf(0, 1), resume = episode(0, 1)).season)
  }

  @Test
  fun `browsing seasons never moves play`() {
    val state = series(resume = episode(1, 2, position = 600.0)).copy(chosenSeason = 2)
    assertEquals(2, state.season)
    assertEquals(1, state.playSeason)
    assertEquals(EpisodeCoordinates(1, 2), state.playEpisode?.coordinates)
  }

  @Test
  fun `an opened episode is what play starts, else the resume episode, else the first`() {
    assertEquals(EpisodeCoordinates(1, 1), series().playEpisode?.coordinates)
    assertEquals(EpisodeCoordinates(2, 1), series(resume = episode(2, 1)).playEpisode?.coordinates)
    val opened = TitleState.initial(show, EpisodeCoordinates(2, 2), catalog = null, liked = false)
      .copy(seasons = listOf(season(1), season(2)), episodesBySeason = series().episodesBySeason, resume = episode(1, 1))
    assertEquals(2, opened.season)
    assertEquals(EpisodeCoordinates(2, 2), opened.playEpisode?.coordinates)
    assertEquals(EpisodeCoordinates(2, 2), opened.railFocus)
  }

  @Test
  fun `play uses the file covering next up and keeps its resume position`() {
    val doubleEpisode = episode(2, 1, position = 150.0).copy(lastEpisodeNumber = 2)
    val state = series(episodes = mapOf(2 to listOf(doubleEpisode)), resume = episode(2, 2))
    assertEquals(doubleEpisode.item, state.playTarget)
    assertEquals(150.0, state.resumeSeconds)
  }

  @Test
  fun `go to series opens the series without selecting the episode`() {
    val item = episode(2, 2).item.copy(seriesID = show.id, seriesName = show.name)
    assertIs<Route.Episode>(Route.title(item))
    assertEquals(show.id, assertIs<Route.Series>(Route.title(item, selectEpisode = false)).item.id)
  }

  @Test
  fun `choosing a season marks its load pending until episodes arrive`() {
    val state = series(episodes = mapOf(1 to listOf(episode(1, 1))))
    assertSame(state, state.choosing(1, loads = true))
    val chosen = state.choosing(2, loads = true)
    assertEquals(2, chosen.season)
    assertEquals(setOf(2), chosen.pendingSeasons)
    assertTrue(chosen.isLoadingEpisodes)
    assertNull(chosen.railFocus)
    val loaded = chosen.copy(episodesBySeason = chosen.episodesBySeason + (2 to listOf(episode(2, 1))))
    assertFalse(loaded.isLoadingEpisodes)
    // a season whose episodes are already here needs no load.
    assertEquals(emptySet(), series().choosing(2, loads = true).pendingSeasons)
  }

  @Test
  fun `season names fall back to the default`() {
    val state = TitleState(summary = show, seasons = listOf(season(0), season(1), season(2, "Book two")))
    assertEquals("Specials", state.seasonName(0))
    assertEquals("Season 1", state.seasonName(1))
    assertEquals("Book two", state.seasonName(2))
    assertNull(state.seasonName(9))
  }

  // MARK: play

  @Test
  fun `a started movie resumes with progress and time left`() {
    val state = TitleState(summary = movie, details = details(movie, position = 1500.0, duration = 6000.0))
    assertEquals(1500.0, state.resumeSeconds)
    val progress = assertNotNull(state.resumeProgress)
    assertEquals(0.25, progress.fraction)
    assertEquals(movie.id, state.playTarget?.id)
    val action = PlayAction.of(state, access = null)
    assertEquals(PlayVerb.resume, action.verb)
    assertNull(action.fromTime)
    assertNull(action.episodeCode)
    assertFalse(action.showsShuffle)
    assertEquals(false, action.watched)
  }

  @Test
  fun `a fresh show plays its first episode with the episode code`() {
    val action = PlayAction.of(series(), access = null)
    assertEquals(PlayVerb.play, action.verb)
    assertEquals("S01E01", action.episodeCode)
    assertNull(action.spokenEpisode)
    assertTrue(action.showsShuffle)
    assertTrue(action.canShuffle)
  }

  @Test
  fun `a started episode swaps the code for a progress bar and a spoken episode`() {
    val resume = episode(1, 2, position = 600.0)
    val state = series(episodes = mapOf(1 to listOf(episode(1, 1), resume)), resume = resume)
    val action = PlayAction.of(state, access = null)
    assertEquals(PlayVerb.resume, action.verb)
    assertNull(action.episodeCode)
    assertEquals("S1 E2", action.spokenEpisode)
    assertEquals(0.25, action.progress?.fraction)
  }

  @Test
  fun `catalog access sets the play row`() {
    val catalog = CatalogEntry(CatalogTitle(id = "tt9", kind = CatalogKind.movie, name = "Catalog"))
    val state = TitleState.initial(catalog.title.let { MediaItem(id = it.id, kind = MediaKind.movie, name = it.name) }, null, catalog, liked = false)
    assertEquals(PlayVerb.tryAgain, PlayAction.of(state, CatalogAccess.unknown).verb)
    assertTrue(PlayAction.of(state, CatalogAccess.checking).isLoading)
    assertTrue(PlayAction.of(state, CatalogAccess.missing).missing)
    assertTrue(PlayAction.of(state, CatalogAccess.signedOut).canPlay)
    // a catalog title can never be marked watched.
    assertNull(PlayAction.of(state, CatalogAccess.missing).watched)
  }

  @Test
  fun `catalog access follows sign in and the library check`() {
    assertEquals(CatalogAccess.signedOut, CatalogAccess.of(signedIn = false, failed = true, availability = null))
    assertEquals(CatalogAccess.unknown, CatalogAccess.of(signedIn = true, failed = true, availability = null))
    assertEquals(CatalogAccess.missing, CatalogAccess.of(signedIn = true, failed = false, availability = LibraryAvailability.Missing))
    assertEquals(CatalogAccess.unknown, CatalogAccess.of(signedIn = true, failed = false, availability = LibraryAvailability.Unknown))
    assertEquals(CatalogAccess.checking, CatalogAccess.of(signedIn = true, failed = false, availability = null))
  }

  // MARK: loading states

  private fun hold(state: TitleState, access: CatalogAccess? = null, signedIn: Boolean = true, usesLibrary: Boolean = false) =
    TitleHold.of(state, access, signedIn = signedIn, usesLibraryMetadata = usesLibrary)

  @Test
  fun `a library page waits for text from the metadata source only`() {
    val opened = TitleState(summary = show)
    assertTrue(hold(opened).text)
    // the server's own text is the final text when jellyfin is the source.
    assertFalse(hold(opened, usesLibrary = true).text)
    assertFalse(hold(series().copy(seriesLoaded = true)).text)
    // a failed load shows what there is.
    assertFalse(hold(opened.copy(loadFailed = true)).text)
    assertEquals(TitleHold(), hold(opened, signedIn = false))
  }

  @Test
  fun `a page checking the library waits when the library has its own text`() {
    val title = CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "Movie")
    val state = TitleState.initial(movie, null, CatalogEntry(title), liked = false)
    assertTrue(hold(state, CatalogAccess.checking, usesLibrary = true).text)
    assertFalse(hold(state, CatalogAccess.checking).text)
    assertFalse(hold(state, CatalogAccess.missing, usesLibrary = true).text)
  }

  @Test
  fun `the buttons keep their places until the page knows what play starts`() {
    val opened = TitleState(summary = show)
    val early = PlayAction.of(opened, access = null, hold = hold(opened))
    assertTrue(early.isLoading && early.canPlay && early.showsShuffle && early.canShuffle)
    assertEquals(false, early.watched)
    assertNull(early.episodeCode)
    val loaded = series().copy(seriesLoaded = true)
    val settled = PlayAction.of(loaded, access = null, hold = hold(loaded))
    assertFalse(settled.isLoading)
    assertEquals("S01E01", settled.episodeCode)
    assertEquals(early.watched, settled.watched)
    // a movie can play before its details arrive.
    val film = TitleState(summary = movie)
    assertFalse(PlayAction.of(film, access = null, hold = hold(film)).isLoading)
    // a show whose episodes could not load says so.
    val failed = opened.copy(seriesLoaded = true, loadFailed = true)
    assertFalse(PlayAction.of(failed, access = null, hold = hold(failed)).canPlay)
  }

  @Test
  fun `the provider's first episode is not offered while the library is checked`() {
    val state = series(resume = episode(2, 1))
    val action = PlayAction.of(state, CatalogAccess.checking, hold(state, CatalogAccess.checking))
    assertEquals(PlayVerb.play, action.verb)
    assertNull(action.episodeCode)
  }

  @Test
  fun `sections wait for the ones above them`() {
    val opened = TitleState(summary = show)
    assertTrue(hold(opened).sections && hold(opened).lowerSections)
    // details first: the episode rail can show, the cast waits for it.
    val detailed = opened.copy(details = details(show))
    assertFalse(hold(detailed).sections)
    assertTrue(hold(detailed).lowerSections)
    assertFalse(hold(detailed.copy(seriesLoaded = true)).lowerSections)
  }

  @Test
  fun `related titles keep their order on screen`() {
    val a = movie.copy(id = "a")
    val b = movie.copy(id = "b")
    val c = movie.copy(id = "c")
    val shown = TitleState(summary = movie).showingRelated(listOf(a, b))
    assertEquals(listOf("a", "b"), shown.showingRelated(listOf(b, a)).related.map { it.id })
    assertEquals(listOf("b", "c"), shown.showingRelated(listOf(b, c)).related.map { it.id })
  }

  @Test
  fun `a saved page counts as loaded when it has the episodes it shows`() {
    val saved = assertNotNull(series().copy(related = listOf(movie)).snapshot())
    val opened = TitleState(summary = show).restoring(saved)
    assertTrue(opened.seriesLoaded)
    assertEquals(listOf(movie), opened.related)
    // an episode route to a season that was not saved.
    val other = TitleState.initial(show, EpisodeCoordinates(2, 1), catalog = null, liked = false)
    assertFalse(other.restoring(saved.copy(episodesBySeason = mapOf(1 to listOf(episode(1, 1))))).seriesLoaded)
  }

  @Test
  fun `a watched change shows before the server copy reloads`() {
    val state = TitleState(summary = movie, details = details(movie, played = false))
    assertFalse(state.isWatched)
    assertTrue(state.copy(watchedOverride = true).isWatched)
    assertFalse(TitleState(summary = movie).canMarkWatched)
  }

  @Test
  fun `shuffle never picks the current episode or an unreleased one`() {
    val episodes = listOf(episode(1, 1), episode(1, 2), episode(1, 3, released = "2999-01-01T00:00:00Z"))
    val state = series(seasons = listOf(1), episodes = mapOf(1 to episodes))
    repeat(4) { index ->
      val pick = assertNotNull(state.shufflePick(now = Instant.parse("2025-01-01T00:00:00Z"), random = { index % it }))
      assertEquals(EpisodeCoordinates(1, 2), pick.coordinates)
    }
  }

  // MARK: badges and facts

  @Test
  fun `a movie lists release, runtime, scores and age rating in order`() {
    val state = TitleState(summary = movie.copy(communityRating = 7.84), details = details(movie.copy(communityRating = 7.84), rottenTomatoes = 93))
    val badges = TitleBadges.of(state, now = Instant.parse("2025-01-01T00:00:00Z"))
    assertEquals(
      listOf(
        TitleBadge.Release("2019"),
        TitleBadge.Runtime("2h 32m", "2 hours 32 minutes"),
        TitleBadge.IMDb("7.8"),
        TitleBadge.RottenTomatoes(93),
        TitleBadge.Certification("R"),
      ),
      badges,
    )
  }

  @Test
  fun `a show counts numbered seasons instead of a runtime, and bad scores are dropped`() {
    val state = series(seasons = listOf(0, 1, 2)).copy(details = details(show, rottenTomatoes = 140))
    val badges = TitleBadges.of(state, now = Instant.parse("2025-01-01T00:00:00Z"))
    assertTrue(TitleBadge.Seasons("2 Seasons") in badges)
    assertTrue(badges.none { it is TitleBadge.Runtime || it is TitleBadge.RottenTomatoes })
  }

  @Test
  fun `an unreleased title shows its full date`() {
    val state = TitleState(summary = movie, details = details(movie))
    val release = TitleBadges.of(state, now = Instant.parse("2019-01-01T00:00:00Z")).first()
    assertIs<TitleBadge.Release>(release)
    assertTrue(release.text.contains("2019") && release.text != "2019")
  }

  @Test
  fun `episode facts show time left, else the runtime, then the rating and date`() {
    val catalog = CatalogEpisode(
      id = "c",
      coordinates = EpisodeCoordinates(1, 1)!!,
      name = "Pilot",
      releaseDate = "2024-03-01",
      runtimeLabel = "45 min",
      rating = 8.04,
      ratingSource = CatalogEpisode.RatingSource.cinemeta,
    )
    val fresh = EpisodeFact.facts(episode(1, 1), catalog)
    assertEquals("45m", fresh[0].text)
    assertEquals(EpisodeFact.Mark.star, fresh[1].mark)
    assertEquals("8.0", fresh[1].text)
    assertEquals("Cinemeta", fresh[1].ratingSource)
    assertEquals(3, fresh.size)

    val started = EpisodeFact.facts(episode(1, 1, position = 600.0), catalog.copy(imdbRating = 9.0))
    assertEquals("30m left", started[0].text)
    assertEquals(EpisodeFact.Mark.imdb, started[1].mark)
  }

  @Test
  fun `credits keep creator, director and writer order with unique names`() {
    val crew = listOf(
      TitlePerson(id = "1", name = "Ana", credit = "Writer"),
      TitlePerson(id = "2", name = "Bo", credit = "Director"),
      TitlePerson(id = "3", name = "ana", credit = "Writer"),
      TitlePerson(id = "4", name = "Cy", credit = "Producer"),
      TitlePerson(id = "5", name = "Di", credit = "Writer"),
    )
    assertEquals(
      listOf(CreditRow(CreditKind.director, listOf("Bo")), CreditRow(CreditKind.writer, listOf("Ana", "Di"))),
      TitleCredits.rows(crew),
    )
  }

  // MARK: artwork, catalog and snapshots

  @Test
  fun `handed artwork wins over the metadata source`() {
    val metadata = CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "Movie", logo = "meta-logo", backdrop = "meta-backdrop")
    val withMetadata = details(movie, metadata = metadata)
    val handed = TitleArtwork(backdrop = "hero-backdrop", logo = "hero-logo", imdbID = null, tmdbID = null)
    assertEquals(listOf("hero-logo", "meta-logo"), TitleArtworkRules.logoSources(handed, withMetadata, movie, service = null))
    assertEquals(listOf("meta-logo"), TitleArtworkRules.logoSources(null, withMetadata, movie, service = null))
    assertEquals("hero-backdrop", TitleArtworkRules.backdropSources(handed, withMetadata, movie, null, 1200.0).first())
    assertEquals("meta-backdrop", TitleArtworkRules.backdropSources(null, withMetadata, movie, null, 1200.0).first())
    assertEquals(emptyList<String>(), TitleArtworkRules.logoSources(null, null, movie, service = null))
    val clean = details(movie, metadata = metadata.copy(textlessBackdrop = "scene", poster = "poster"))
    assertEquals(listOf("scene"), TitleArtworkRules.backdropSources(handed, clean, movie, null, 1200.0))
    val posterOnly = details(movie, metadata = metadata.copy(backdrop = null, poster = "poster"))
    assertEquals(emptyList(), TitleArtworkRules.backdropSources(null, posterOnly, movie, null, 1200.0))
  }

  @Test
  fun `the title text waits until no logo can come`() {
    val opening = TitleState.initial(summary = movie, episode = null, catalog = null, liked = false)
    assertTrue(opening.mayFindLogo)
    assertFalse(opening.copy(details = details(movie)).mayFindLogo)
    assertFalse(opening.copy(loadFailed = true).mayFindLogo)
    // a catalog page draws its card's details at once, and its provider may still know a logo.
    val entry = CatalogEntry(title = CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "Movie"))
    val catalog = TitleState.initial(summary = movie, episode = null, catalog = entry, liked = false)
    assertTrue(catalog.mayFindLogo)
    assertFalse(catalog.copy(awaitsCatalog = false).mayFindLogo)
  }

  @Test
  fun `a catalog show fills seasons that have episodes`() {
    val title = CatalogTitle(
      id = "tt5",
      kind = CatalogKind.series,
      name = "Catalog show",
      seasons = listOf(season(1), season(2), season(3)),
      episodes = listOf(
        CatalogEpisode(id = "a", coordinates = EpisodeCoordinates(1, 2)!!, name = "Two"),
        CatalogEpisode(id = "b", coordinates = EpisodeCoordinates(1, 1)!!, name = "One"),
        CatalogEpisode(id = "c", coordinates = EpisodeCoordinates(3, 1)!!, name = "Three"),
      ),
    )
    val summary = MediaItem(id = title.id, kind = MediaKind.series, name = title.name)
    val state = TitleState.initial(summary, null, CatalogEntry(title), liked = true)
    assertEquals(listOf(1, 3), state.seasons.map { it.number })
    assertEquals(listOf(1, 2), state.seasonEpisodes.map { it.coordinates.episode })
    assertNotNull(state.details)
    assertFalse(state.canMarkWatched)
    assertNull(state.snapshot())
  }

  @Test
  fun `a library page saves and restores its snapshot`() {
    val state = series(resume = episode(2, 1))
    val snapshot = assertNotNull(state.snapshot())
    val restored = TitleState(summary = show).restoring(snapshot)
    assertEquals(state.seasons, restored.seasons)
    assertEquals(state.episodesBySeason, restored.episodesBySeason)
    assertEquals(2, restored.season)

    LibraryTitleMemory.store(snapshot, id = "memory-test", revision = 3)
    assertTrue(LibraryTitleMemory.isSaved("memory-test", revision = 3))
    assertFalse(LibraryTitleMemory.isSaved("memory-test", revision = 4))
    assertEquals(3, LibraryTitleMemory.saved("memory-test")?.first)
  }

  @Test
  fun `an empty synopsis reads as none`() {
    assertNull(TitleState(summary = movie.copy(overview = "")).overview)
    assertEquals("Text", TitleState(summary = movie.copy(overview = "Text")).overview)
  }

  // MARK: launch route

  @Test
  fun `launch values open movies, shows and episodes`() {
    assertIs<Route.Movie>(TitleLaunchRoute.route("movie:abc"))
    assertEquals("abc", (TitleLaunchRoute.route("series:abc") as Route.Series).item.id)
    val episode = assertIs<Route.Episode>(TitleLaunchRoute.route("episode:abc:2:5"))
    assertEquals(2, episode.season)
    assertEquals(5, episode.episode)
    assertNull(TitleLaunchRoute.route("episode:abc:2"))
    assertNull(TitleLaunchRoute.route("episode:abc:x:5"))
    assertNull(TitleLaunchRoute.route("person:abc"))
    assertNull(TitleLaunchRoute.route("movie"))
    assertNull(TitleLaunchRoute.route(null))
  }

  @Test
  fun `the next season follows the one on screen once the page has loaded`() {
    val state = TitleState(summary = show, seasons = listOf(season(0), season(1), season(2)), episodesBySeason = mapOf(1 to listOf(episode(1, 1))))
    assertNull(state.nextSeason)
    val loaded = state.copy(seriesLoaded = true)
    assertEquals(2, loaded.nextSeason)
    assertNull(loaded.choosing(2, loads = true).nextSeason)
  }

  @Test
  fun `picking a season that is loading ahead still shows the spinner`() {
    val state = TitleState(summary = show, seasons = listOf(season(1), season(2)), seriesLoaded = true, loadingSeasons = setOf(2))
    // the pick's own load returns at once and drops its pending mark; the early load goes on.
    val picked = state.choosing(2, loads = true).copy(pendingSeasons = emptySet())
    assertTrue(picked.isLoadingEpisodes)
    assertFalse(picked.copy(loadingSeasons = emptySet(), episodesBySeason = mapOf(2 to listOf(episode(2, 1)))).isLoadingEpisodes)
  }
}
