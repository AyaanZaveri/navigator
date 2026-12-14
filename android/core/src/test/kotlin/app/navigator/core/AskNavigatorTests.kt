package app.navigator.core

import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class AskNavigatorTests {
  private companion object {
    const val poster = "https://example.com/p.jpg"

    fun entry(
      id: String,
      name: String,
      kind: CatalogKind = CatalogKind.movie,
      year: Int?,
      art: Boolean = true,
      library: String? = null,
      rating: Double? = null,
    ): CatalogEntry {
      val title =
        CatalogTitle(id = id, kind = kind, name = name)
          .copy(year = year, imdbRating = rating, poster = if (art) poster else null)
      return CatalogEntry(title = title, libraryItemID = library)
    }

    val december2026: Instant = Instant.ofEpochSecond(1_796_000_000)
  }

  @Test fun `trailing release year becomes the year`() {
    assertEquals(AskTitleQuery(name = "The Batman", year = 2022), AskTitleQuery.parse("The Batman 2022", now = december2026))
    assertEquals(AskTitleQuery(name = "Dune", year = 1984), AskTitleQuery.parse("Dune (1984)", now = december2026))
    assertEquals(AskTitleQuery(name = "Blade Runner 2049"), AskTitleQuery.parse("Blade Runner 2049", now = december2026))
    // a year the model already passed wins over the name's number
    assertEquals(AskTitleQuery(name = "1917", year = 2019), AskTitleQuery.parse("1917", year = 2019, now = december2026))
    assertEquals(AskTitleQuery(name = "2012"), AskTitleQuery.parse("2012", now = december2026))
  }

  @Test fun `exact name beats the engines first result`() {
    val results = listOf(entry("tt15239678", "Dune: Part Two", year = 2024), entry("tt1160419", "Dune", year = 2021))
    assertEquals(results[1], AskTitleMatcher.match(AskTitleQuery(name = "dune"), results))
  }

  @Test fun `shared names pick the best rated real release`() {
    val results =
      listOf(
        entry("tt1", "Severance", year = 2006, rating = 6.4),
        entry("tt11280740", "Severance", CatalogKind.series, year = 2022, rating = 8.7),
        entry("tt2", "Severance", year = 1988, rating = 5.1),
        entry("tt3", "Severance", year = 2013, art = false, rating = 9.9),
      )
    // the stub with no art never wins, however it is rated
    assertEquals(results[1], AskTitleMatcher.match(AskTitleQuery(name = "severance"), results))
    assertEquals(results[2], AskTitleMatcher.match(AskTitleQuery(name = "Severance", year = 1988), results))
  }

  @Test fun `equal ratings keep the engines order`() {
    val results = listOf(entry("tt1160419", "Dune", year = 2021), entry("tt0087182", "Dune", year = 1984))
    assertEquals(results[0], AskTitleMatcher.match(AskTitleQuery(name = "Dune"), results))
  }

  @Test fun `play prefers a copy in the library`() {
    val results =
      listOf(
        entry("tt0386676", "The Office", CatalogKind.series, year = 2005, rating = 9.0),
        entry("tt0290978", "The Office", CatalogKind.series, year = 2001, library = "abc", rating = 8.5),
      )
    assertEquals(results[1], AskTitleMatcher.match(AskTitleQuery(name = "the office"), results, preferLibrary = true))
    assertEquals(results[0], AskTitleMatcher.match(AskTitleQuery(name = "the office"), results))
  }

  @Test fun `typos fall back to the engines ranking`() {
    val results = listOf(entry("tt0816692", "Interstellar", year = 2014), entry("tt1", "Interstella 5555", year = 2003))
    assertEquals(results[0], AskTitleMatcher.match(AskTitleQuery(name = "intersteller"), results))
    assertNull(AskTitleMatcher.match(AskTitleQuery(name = "anything"), emptyList()))
  }

  @Test fun `years may be one off between providers`() {
    val results = listOf(entry("tt1", "Nosferatu", year = 2025), entry("tt2", "Nosferatu", year = 1922))
    assertEquals(results[0], AskTitleMatcher.match(AskTitleQuery(name = "Nosferatu", year = 2024), results))
  }

  @Test fun `names compare like speech`() {
    assertEquals(AskTitleMatcher.normalized("office"), AskTitleMatcher.normalized("The Office"))
    assertEquals(AskTitleMatcher.normalized("shogun"), AskTitleMatcher.normalized("Shōgun"))
    assertEquals(AskTitleMatcher.normalized("law and order"), AskTitleMatcher.normalized("Law & Order"))
    assertEquals("the", AskTitleMatcher.normalized("The"))
  }

  @Test fun `episodes match by name contains or spelling`() {
    val episodes = listOf("Pilot", "Fly", "Ozymandias", "Felina")
    assertEquals("Ozymandias", AskEpisodeMatcher.match("ozymandias", episodes) { it })
    assertEquals("Ozymandias", AskEpisodeMatcher.match("ozymandius", episodes) { it })
    assertEquals("The We We Are", AskEpisodeMatcher.match("the we we are", listOf("Good News About Hell", "The We We Are")) { it })
    assertEquals("Dinner Party", AskEpisodeMatcher.match("dinner", listOf("Dinner Party", "Stress Relief")) { it })
    assertNull(AskEpisodeMatcher.match("finale", episodes) { it })
  }

  @Test fun `pick uses the name then the numbers`() {
    val episodes = listOf(Triple(1, 1, "Pilot"), Triple(3, 10, "Fly"), Triple(5, 14, "Ozymandias"), Triple(6, 1, "Honeymoon"))

    fun pick(season: Int?, episode: Int?, name: String?): String? =
      AskEpisodeMatcher.pick(
        episodes,
        season = season,
        episode = episode,
        name = name,
        title = { it.third },
        at = { EpisodeCoordinates(season = it.first, episode = it.second)!! },
        last = { it.second },
      )?.third
    assertEquals("Fly", pick(null, null, "the fly"))
    assertNull(pick(null, 10, "Third"))
    assertEquals("Fly", pick(3, 10, "tenth"))
    // a season alone starts it; an episode alone is the first season's
    assertEquals("Honeymoon", pick(6, null, null))
    assertEquals("Pilot", pick(null, 1, null))
    // a code in the name field is the episode's id
    assertEquals("Honeymoon", pick(6, null, "s06e01"))
    assertEquals("Fly", pick(null, null, "3x10"))
    // an unknown name does not fall back to episode 1
    assertNull(pick(6, null, "the wedding"))
    assertNull(pick(6, null, "s06e02"))
    assertNull(pick(null, null, null))
  }

  @Test fun `tool replies state plain facts`() {
    assertEquals(
      "episodeNotFound: Severance has no episode called \"Finale\".",
      AskToolReply.episodeNotFound("Severance", season = null, episode = null, name = "Finale"),
    )
    assertEquals(
      "episodeNotFound: Severance has no season 3 episode 2.",
      AskToolReply.episodeNotFound("Severance", season = 3, episode = 2, name = null),
    )
  }

  @Test fun `fact sheet formats runtime and credits`() {
    val title =
      CatalogTitle(id = "tt15398776", kind = CatalogKind.movie, name = "Oppenheimer").copy(
        year = 2023,
        runtimeLabel = "180 min",
        certification = "R",
        people =
          listOf(
            TitlePerson(id = "1", name = "Christopher Nolan", credit = "Director"),
            TitlePerson(id = "2", name = "Cillian Murphy", role = "J. Robert Oppenheimer", credit = "Actor"),
          ),
      )
    val sheet = AskTitleFacts.sheet(title)
    assertTrue(sheet.contains("Runtime: 3h"), sheet)
    assertTrue(sheet.contains("Directors: Christopher Nolan"), sheet)
    assertTrue(sheet.contains("Cast: Cillian Murphy as J. Robert Oppenheimer"), sheet)
    assertEquals("Oppenheimer (2023 movie)", AskTitleFacts.choiceLabel(title))
  }

  @Test fun `show fact sheet says no director is listed for the whole show`() {
    val show =
      CatalogTitle(id = "tt11280740", kind = CatalogKind.series, name = "Severance").copy(
        people = listOf(TitlePerson(id = "1", name = "Dan Erickson", credit = "Creator")),
      )
    val sheet = AskTitleFacts.sheet(show)
    assertTrue(sheet.contains("Creators: Dan Erickson"), sheet)
    assertTrue(sheet.contains("Directors: none for the whole show"), sheet)
    val movie = CatalogTitle(id = "tt0816692", kind = CatalogKind.movie, name = "Interstellar")
    assertTrue(!AskTitleFacts.sheet(movie).contains("Directors:"))
  }

  @Test fun `episode sheet names the episode`() {
    val show = CatalogTitle(id = "tt2467372", kind = CatalogKind.series, name = "Brooklyn Nine-Nine")
    val episode =
      CatalogEpisode(
        id = "tt2467372:6:1",
        coordinates = EpisodeCoordinates(season = 6, episode = 1)!!,
        name = "Honeymoon",
        overview = "Jake and Amy go on their honeymoon.",
        thumbnail = null,
        releaseDate = "2019-01-10T00:00:00.000Z",
        runtimeLabel = "22 min",
        imdbRating = 8.1,
        rating = null,
        ratingSource = null,
      )
    val sheet = AskTitleFacts.episodeSheet(show = show, episode = episode)
    assertTrue(sheet.contains("Episode title: Honeymoon"), sheet)
    assertTrue(sheet.contains("season 6, episode 1"), sheet)
    assertTrue(sheet.contains("First aired: 2019-01-10"), sheet)
  }
}
