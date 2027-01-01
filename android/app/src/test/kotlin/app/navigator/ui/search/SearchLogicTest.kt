package app.navigator.ui.search

import androidx.compose.ui.unit.dp
import app.navigator.core.LiveLeagueGames
import app.navigator.core.LiveSearchResults
import app.navigator.core.LiveSearchHit
import app.navigator.core.LiveChannel
import app.navigator.core.LiveProgram
import app.navigator.R
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogSection
import app.navigator.core.CatalogTitle
import app.navigator.core.SearchFilter
import app.navigator.core.SearchResults
import app.navigator.core.SearchStore.Phase
import app.navigator.core.SportsLeague
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SearchLogicTest {
  private fun entry(id: String, kind: CatalogKind, name: String = id) = CatalogEntry(CatalogTitle(id = id, kind = kind, name = name))

  private fun request(term: String, attempt: Int = 0) = SearchRequest(term = term, discoveryRevision = 0, service = null, attempt = attempt)

  @Test
  fun `switching to TV shows hides the previous movie heading cards and completion`() {
    val movies = DiscoveryRequest(1, 0, SearchFilter.movie.discoveryKind)
    val shows = DiscoveryRequest(1, 0, SearchFilter.series.discoveryKind)
    val old = CatalogSection("movie", "movies", listOf(entry("a", CatalogKind.movie)))
    val new = CatalogSection("series", "shows", listOf(entry("b", CatalogKind.series)))
    assertEquals(CatalogKind.movie, SearchFilter.all.discoveryKind)
    assertFalse(shows.isReady(movies))
    assertFalse(shows.isReady(shows.copy(revision = 0)))
    assertTrue(shows.isReady(shows.copy(attempt = 1)))
    assertEquals(null, shows.visibleSection(old))
    assertEquals(null, movies.visibleSection(new))
    assertEquals(new, shows.visibleSection(new))
  }

  @Test
  fun `the term drops surrounding spaces`() {
    assertEquals("dune", SearchQuery.term("  dune \n"))
    assertEquals("", SearchQuery.term("   "))
    assertEquals("dune part two", SearchQuery.term("dune part two"))
  }

  @Test
  fun `a term the store has not reached shows as loading`() {
    val dune = request("dune")
    assertEquals(Phase.idle, SearchQuery.phase(request(""), resultsTerm = "dune", lastSearch = null, storePhase = Phase.results))
    // the old term's results stay in the store until the debounced search starts.
    assertEquals(Phase.loading, SearchQuery.phase(dune, resultsTerm = "dun", lastSearch = request("dun"), storePhase = Phase.results))
    // a cancelled debounce leaves the store idle with the right term.
    assertEquals(Phase.loading, SearchQuery.phase(dune, resultsTerm = "dune", lastSearch = null, storePhase = Phase.idle))
    assertEquals(Phase.results, SearchQuery.phase(dune, resultsTerm = "dune", lastSearch = dune, storePhase = Phase.results))
    assertEquals(Phase.failed, SearchQuery.phase(dune, resultsTerm = "dune", lastSearch = null, storePhase = Phase.failed))
  }

  @Test
  fun `the filter shows while a search runs and has its counts once the results arrive`() {
    assertEquals(FilterSlot.filter, SearchQuery.filterSlot("dune", "dune", Phase.results, Phase.results))
    assertEquals(FilterSlot.filter, SearchQuery.filterSlot("dune", "dune", Phase.empty, Phase.empty))
    assertEquals(FilterSlot.filter, SearchQuery.filterSlot("dune", "dune", Phase.filteredEmpty, Phase.filteredEmpty))
    assertEquals(FilterSlot.loading, SearchQuery.filterSlot("dune", "dun", Phase.results, Phase.loading))
    assertEquals(FilterSlot.none, SearchQuery.filterSlot("dune", "dune", Phase.failed, Phase.failed))
    assertEquals(FilterSlot.none, SearchQuery.filterSlot("", "", Phase.idle, Phase.idle))
  }

  @Test
  fun `sports shares the fourth segment before typing and after a title failure`() {
    assertEquals(FilterSlot.loading, SearchQuery.filterSlot("", "", Phase.idle, Phase.idle, hasLiveTV = true))
    assertEquals(FilterSlot.loading, SearchQuery.filterSlot("nba", "nba", Phase.failed, Phase.failed, hasLiveTV = true))
    val labels = FilterLabel.all(SearchResults(term = ""), LiveShown(sports = SportsShown(schedule = null)))
    assertEquals(listOf(SearchFilter.all, SearchFilter.movie, SearchFilter.series, SearchFilter.live), labels.map { it.filter })
    assertEquals(R.string.search_filter_sports, labels.last().label)
    val inactive = LiveShown(prefersSports = true)
    assertEquals(R.string.search_filter_sports, FilterLabel.all(SearchResults(term = ""), inactive).last().label)
    assertFalse(inactive.isAlone("nba", SearchFilter.all))
    assertEquals(null, inactive.sports)
    assertEquals(R.string.search_sports_guide_hint, SearchEmptyState.sports(browsing = true).hint)
    assertEquals(R.string.search_sports_empty_hint, SearchEmptyState.sports(browsing = false).hint)
  }

  @Test
  fun `placeholders finish the last row and add one more while searching`() {
    assertEquals(0, SearchQuery.trailingPlaceholders(count = 4, columns = 3, searching = false))
    assertEquals(5, SearchQuery.trailingPlaceholders(count = 4, columns = 3, searching = true))
    assertEquals(3, SearchQuery.trailingPlaceholders(count = 6, columns = 3, searching = true))
    assertEquals(3, SearchQuery.trailingPlaceholders(count = 0, columns = 3, searching = true))
  }

  @Test
  fun `filters map to their labels and counts`() {
    val results = SearchResults(
      term = "dune",
      movies = listOf(entry("tt1", CatalogKind.movie), entry("tt2", CatalogKind.movie)),
      series = listOf(entry("tt3", CatalogKind.series)),
    )
    assertEquals(
      listOf(
        FilterLabel(SearchFilter.all, R.string.search_filter_all, 3),
        FilterLabel(SearchFilter.movie, R.string.search_filter_movies, 2),
        FilterLabel(SearchFilter.series, R.string.search_filter_series, 1),
      ),
      FilterLabel.all(results),
    )
  }

  @Test
  fun `each empty phase has its own copy and actions`() {
    assertEquals(SearchEmptyState(R.string.search_failed_title, R.string.search_failed_hint, retry = true, showAll = false), SearchEmptyState.of(Phase.failed))
    assertEquals(SearchEmptyState(R.string.search_filtered_title, R.string.search_filtered_hint, retry = false, showAll = true), SearchEmptyState.of(Phase.filteredEmpty))
    assertEquals(SearchEmptyState(R.string.search_empty_title, R.string.search_empty_hint, retry = false, showAll = false), SearchEmptyState.of(Phase.empty))
  }

  @Test
  fun `live TV adds its type and its words`() {
    val results = SearchResults(term = "vorn")
    assertEquals(listOf(SearchFilter.all, SearchFilter.movie, SearchFilter.series), FilterLabel.all(results).map { it.filter })
    val hit = LiveSearchHit(LiveChannel(id = "1", name = "VORN"))
    assertEquals(
      FilterLabel(SearchFilter.live, R.string.search_filter_live, 1),
      FilterLabel.all(results, LiveShown(LiveSearchResults(term = "vorn", channels = listOf(hit)))).last(),
    )
    assertEquals(R.string.search_nothing_title, SearchEmptyState.of(Phase.empty, hasLiveTV = true).title)
  }

  @Test
  fun `live rows are there from the first letter and late ones go under the titles`() {
    val hit = LiveSearchHit(LiveChannel(id = "1", name = "VORN"))
    val found = LiveSearchResults(term = "vorn", channels = listOf(hit))
    fun place(live: LiveShown, phase: Phase = Phase.results, filter: SearchFilter = SearchFilter.all) =
      live.place("vorn", filter, SearchResults(term = "vorn"), phase)
    assertEquals(LivePlace.first, place(LiveShown(isWaiting = true)))
    assertEquals(LivePlace.first, place(LiveShown(found)))
    assertEquals(LivePlace.first, place(LiveShown(found), Phase.loading))
    assertEquals(LivePlace.none, place(LiveShown(found), filter = SearchFilter.movie))
    assertEquals(LivePlace.last, place(LiveShown(found, isLate = true)))
    assertEquals(LivePlace.none, place(LiveShown(found, isLate = true), Phase.loading))
    assertEquals(LivePlace.first, place(LiveShown(found, isLate = true), Phase.failed))
    assertEquals(LivePlace.first, place(LiveShown(found, isLate = true), Phase.empty))
    assertEquals(LivePlace.none, place(LiveShown()))
    assertTrue(LiveShown().isAlone("vorn", SearchFilter.live))
    assertFalse(LiveShown().isAlone("", SearchFilter.live))
  }

  @Test
  fun `a film of that name comes before a program that is only on later`() {
    val golf = LiveProgram(id = "1", channelID = "1", name = "Dunes and Debuts", start = Instant.ofEpochSecond(1_000), end = Instant.ofEpochSecond(2_000))
    val later = LiveShown(LiveSearchResults(term = "dune", later = listOf(LiveSearchHit(LiveChannel(id = "1", name = "Golf"), golf, isLater = true))))
    fun place(titles: SearchResults, phase: Phase = Phase.results) = later.place("dune", SearchFilter.all, titles, phase)
    val dune = SearchResults(term = "dune", movies = listOf(CatalogEntry(CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "Dune", poster = "https://example.com/p.jpg", year = 2021))))
    assertEquals(LivePlace.last, place(dune))
    assertEquals(LivePlace.first, place(SearchResults(term = "dune", movies = listOf(entry("tt1", CatalogKind.movie, "Sand")))))
    // it waits for the titles, so that nothing moves when they come.
    assertEquals(LivePlace.none, place(SearchResults(term = "dune"), Phase.loading))
    assertEquals(LivePlace.none, place(SearchResults(term = "dun")))
    assertEquals(LivePlace.first, place(SearchResults(term = "dune"), Phase.empty))
    // a team's whole name is no film's.
    val team = later.copy(results = later.results.copy(hasTeamGame = true))
    assertEquals(LivePlace.first, team.place("dune", SearchFilter.all, SearchResults(term = "dun"), Phase.loading))
  }

  @Test
  fun `a league's games keep live TV over the titles`() {
    val league = checkNotNull(SportsLeague.named("nba"))
    val game = LiveSearchHit(LiveChannel(id = "1", name = "VORN"))
    val shown = LiveShown(isLate = true, games = LiveLeagueGames(league, listOf(game, game)))
    val titles = SearchResults(term = "nba")
    assertEquals(league, shown.gamesBesideTitles("nba", SearchFilter.all)?.league)
    assertEquals(null, shown.gamesBesideTitles("nba", SearchFilter.movie))
    // the channels come late or only have the word in a description, and still stay with the games.
    val rest = shown.copy(results = LiveSearchResults(term = "nba", later = listOf(game)))
    assertEquals(LivePlace.first, rest.place("nba", SearchFilter.all, titles, Phase.results))
    assertEquals(LivePlace.none, shown.place("nba", SearchFilter.all, titles, Phase.results))
    assertEquals(3, FilterLabel.all(titles, rest).last().count)
  }

  @Test
  fun `live TV is one list on a phone and has columns on a wide window`() {
    val phone = SearchLayout(390.dp, 844.dp)
    assertEquals(1 to 3, phone.liveColumns to phone.liveRows)
    assertEquals(6, phone.gameRows)
    val tablet = SearchLayout(1194.dp, 834.dp)
    assertEquals(3 to 6, tablet.liveColumns to tablet.liveRows)
  }

  @Test
  fun `grid entries keep one card per id`() {
    val dune = entry("tt1", CatalogKind.movie)
    assertEquals(listOf(dune, entry("tt1", CatalogKind.series)), SearchQuery.gridEntries(listOf(dune, entry("tt1", CatalogKind.series), dune)))
  }

  @Test
  fun `phones get three columns and wide windows put the filter beside the field`() {
    val phone = SearchLayout(390.dp, 844.dp)
    assertEquals(16.dp, phone.gutter)
    assertEquals(3, phone.columns)
    assertEquals((358f - 32f) / 3f, phone.cardWidth.value, 0.01f)
    assertFalse(phone.horizontalToolbar)
    assertEquals(358.dp, phone.fieldWidth)

    val tablet = SearchLayout(1194.dp, 834.dp)
    assertEquals(40.dp, tablet.gutter)
    assertEquals(7, tablet.columns)
    assertTrue(tablet.horizontalToolbar)
    assertEquals(560.dp, tablet.fieldWidth)
  }

  @Test
  fun `large text widens cards and stacks the toolbar`() {
    val normal = SearchLayout(1194.dp, 834.dp)
    val large = SearchLayout(1194.dp, 834.dp, textScale = 1.5f)
    assertTrue(large.columns < normal.columns)
    assertFalse(large.horizontalToolbar)
    // a small phone still fits at least one column.
    assertEquals(1, SearchLayout(320.dp, 640.dp, textScale = 2f).columns)
  }

  @Test
  fun `skeletons fill at least three rows`() {
    assertEquals(3, SearchLayout(390.dp, 300.dp).skeletonRows)
    assertTrue(SearchLayout(390.dp, 1400.dp).skeletonRows > 3)
  }
}
