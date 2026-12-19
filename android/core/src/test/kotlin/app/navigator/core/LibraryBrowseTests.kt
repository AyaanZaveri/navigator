package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.junit.jupiter.api.Test

/** Mirrors `LibraryBrowseTests.swift` test for test; the Swift suites map onto one class. */
class LibraryBrowseTests {
  private fun row(id: String?, name: String, type: String?) = LibraryView.Row(id, name, type)

  private fun value(items: List<Pair<String, String>>, name: String): String? = items.firstOrNull { it.first == name }?.second

  // MARK: Views

  @Test
  fun `keeps movie show and mixed libraries in server order`() {
    val views = LibraryView.browsable(
      listOf(
        row("m", "Movies", "movies"),
        row("music", "Music", "music"),
        row("t", "Shows", "tvshows"),
        row("mixed", "Everything", null),
        row("mixed2", "Mixed", "mixed"),
        row("books", "Books", "books"),
        row("photos", "Photos", "photos"),
        row("live", "Live TV", "livetv"),
        row("lists", "Playlists", "playlists"),
        row("sets", "Collections", "boxsets"),
        row("home", "Home videos", "homevideos"),
      ),
    )
    assertEquals(listOf("m", "t", "mixed", "mixed2"), views.map { it.id })
    assertEquals(listOf(LibraryKind.movies, LibraryKind.tvshows, LibraryKind.mixed, LibraryKind.mixed), views.map { it.kind })
  }

  @Test
  fun `drops views without an id or name and repeats`() {
    val views = LibraryView.browsable(
      listOf(
        row(null, "Movies", "movies"),
        row("a", "  ", "movies"),
        row("b", "Films", "MOVIES"),
        row("b", "Films again", "movies"),
      ),
    )
    assertEquals(listOf(LibraryView(id = "b", name = "Films", kind = LibraryKind.movies)), views)
  }

  // MARK: Chips

  private fun chipRows(vararg rows: Triple<String, String, String?>) = rows.map { LibraryView.Row(it.first, it.second, it.third) }

  @Test
  fun `the Movies chip shows with two movie libraries and not with one`() {
    val two = LibraryView.chips(chipRows(Triple("a", "Films", "movies"), Triple("b", "Kids", "movies"), Triple("c", "Shows", "tvshows")))
    assertEquals(listOf("all-movies", "a", "b", "c"), two.map { it.id })
    assertEquals("Movies", two.first().name)
    assertEquals(LibraryKind.movies, two.first().kind)
    val one = LibraryView.chips(chipRows(Triple("a", "Films", "movies"), Triple("c", "Shows", "tvshows")))
    assertEquals(listOf("a", "c"), one.map { it.id })
  }

  @Test
  fun `the TV shows chip shows with two show libraries and not with one`() {
    val two = LibraryView.chips(chipRows(Triple("t1", "Series", "tvshows"), Triple("t2", "Anime", "tvshows"), Triple("m", "Films", "movies")))
    assertEquals(listOf("all-shows", "t1", "t2", "m"), two.map { it.id })
    assertEquals("TV shows", two.first().name)
    // both merged chips come first, movies before shows.
    val both = LibraryView.chips(
      chipRows(Triple("t1", "Series", "tvshows"), Triple("m1", "Films", "movies"), Triple("t2", "Anime", "tvshows"), Triple("m2", "Kids", "movies")),
    )
    assertEquals(listOf("all-movies", "all-shows", "t1", "m1", "t2", "m2"), both.map { it.id })
  }

  @Test
  fun `mixed libraries do not count toward a merged chip`() {
    val views = LibraryView.chips(chipRows(Triple("a", "Films", "movies"), Triple("b", "Everything", null), Triple("c", "Mixed", "mixed")))
    assertEquals(listOf("a", "b", "c"), views.map { it.id })
  }

  @Test
  fun `box set libraries become chips after the libraries under the server names`() {
    val views = LibraryView.chips(
      chipRows(
        Triple("sets1", "Streaming Services", "boxsets"),
        Triple("m", "Films", "movies"),
        Triple("music", "Music", "music"),
        Triple("sets2", "Movie Collections", "boxsets"),
        Triple("t", "Shows", "tvshows"),
        Triple("sets1", "Again", "boxsets"),
        Triple(" ", "No id", "boxsets"),
      ),
    )
    assertEquals(listOf("m", "t", "sets1", "sets2"), views.map { it.id })
    assertEquals(listOf("Films", "Shows", "Streaming Services", "Movie Collections"), views.map { it.name })
    assertEquals(listOf(LibraryKind.boxsets, LibraryKind.boxsets), views.takeLast(2).map { it.kind })
    // box set libraries stay out of the plain library list, so Search and others are unchanged.
    assertEquals(listOf("m", "t"), LibraryView.browsable(chipRows(Triple("sets1", "Streaming Services", "boxsets"), Triple("m", "Films", "movies"), Triple("t", "Shows", "tvshows"))).map { it.id })
  }

  @Test
  fun `the merged chips have stable synthetic ids`() {
    assertEquals("all-movies", LibraryView.allMoviesID)
    assertEquals("all-shows", LibraryView.allShowsID)
    assertTrue(LibraryView.isMergedID("all-movies"))
    assertTrue(LibraryView.isMergedID("all-shows"))
    assertFalse(LibraryView.isMergedID("a-real-library-id"))
    val views = LibraryView.chips(chipRows(Triple("a", "Films", "movies"), Triple("b", "Kids", "movies"), Triple("c", "A", "tvshows"), Triple("d", "B", "tvshows")))
    assertEquals(listOf(true, true, false, false, false, false), views.map { it.isMerged })
    // each chip saves its own choices under its id.
    val store = LibraryPreferencesStore(InMemorySettingsStore())
    store.save(LibraryPreferences(sort = LibrarySort.dateAdded), userID = "u", libraryID = LibraryView.allMoviesID)
    assertEquals(LibrarySort.dateAdded, store.preferences("u", LibraryView.allMoviesID).sort)
    assertEquals(LibraryPreferences.defaults, store.preferences("u", LibraryView.allShowsID))
    assertEquals("library.prefs.v1.u.all-movies", LibraryPreferencesStore.key("u", LibraryView.allMoviesID))
  }

  @Test
  fun `each chip lists its own content`() {
    val views = LibraryView.chips(chipRows(Triple("a", "Films", "movies"), Triple("b", "Kids", "movies"), Triple("c", "Shows", "tvshows"), Triple("s", "Sets", "boxsets")))
    assertEquals(
      listOf(LibraryContent.movies, LibraryContent.titles, LibraryContent.titles, LibraryContent.titles, LibraryContent.boxSets),
      views.map { it.content },
    )
    assertEquals(LibraryContent.shows, LibraryView(LibraryView.allShowsID, "TV shows", LibraryKind.tvshows).content)
  }

  // MARK: Queries

  @Test
  fun `a merged chip asks for every movie or show with no parent`() {
    val movies = LibraryQuery(LibraryView(LibraryView.allMoviesID, "Movies", LibraryKind.movies), LibraryPreferences(sort = LibrarySort.dateAdded, filters = LibraryFilters(favoritesOnly = true)))
    val items = movies.pageQuery(userID = "u", startIndex = 60)
    assertNull(value(items, "parentId"))
    assertEquals("true", value(items, "recursive"))
    assertEquals("Movie", value(items, "includeItemTypes"))
    assertEquals("DateCreated,SortName", value(items, "sortBy"))
    assertEquals("IsFavorite", value(items, "filters"))
    assertEquals("60", value(items, "startIndex"))
    val shows = LibraryQuery(LibraryView(LibraryView.allShowsID, "TV shows", LibraryKind.tvshows), LibraryPreferences.defaults)
    assertEquals("Series", value(shows.pageQuery(userID = "u", startIndex = 0), "includeItemTypes"))
    assertNull(value(shows.pageQuery(userID = "u", startIndex = 0), "parentId"))
    // the letter counts use the same scope.
    val count = movies.countQuery(userID = "u", nameLessThan = "m")
    assertNull(value(count, "parentId"))
    assertEquals("Movie", value(count, "includeItemTypes"))
    assertEquals("m", value(count, "nameLessThan"))
    // the id alone is enough to know the scope, as for a saved selection.
    assertEquals(LibraryContent.movies, LibraryQuery(libraryID = LibraryView.allMoviesID).content)
  }

  @Test
  fun `a box set library asks for its box sets and ignores filters`() {
    val view = LibraryView("sets", "Collections", LibraryKind.boxsets)
    val filters = LibraryFilters(watch = LibraryWatchFilter.watched, favoritesOnly = true, genres = listOf("Drama"), decades = listOf(1990), officialRatings = listOf("R"))
    val items = LibraryQuery(view, LibraryPreferences(sort = LibrarySort.dateAdded, filters = filters)).pageQuery(userID = "u", startIndex = 0)
    assertEquals("sets", value(items, "parentId"))
    assertEquals("BoxSet", value(items, "includeItemTypes"))
    assertEquals("true", value(items, "recursive"))
    assertEquals("DateCreated,SortName", value(items, "sortBy"))
    // box sets ask for their title count; movies and shows do not, as the server counts row by row.
    assertEquals("SortName,PrimaryImageAspectRatio,ProviderIds,ChildCount", value(items, "fields"))
    assertEquals(LibraryQuery.fields, value(LibraryQuery(libraryID = "lib").pageQuery(userID = "u", startIndex = 0), "fields"))
    // a saved filter cannot reach the server, so it cannot empty the grid.
    assertNull(value(items, "filters"))
    assertNull(value(items, "genres"))
    assertNull(value(items, "years"))
    assertNull(value(items, "officialRatings"))
  }

  @Test
  fun `a box set page asks for the movies and shows under it`() {
    val filters = LibraryFilters(watch = LibraryWatchFilter.unwatched, genres = listOf("Drama"))
    val query = LibraryQuery(libraryID = "box", sort = LibrarySort.releaseDate, order = LibrarySortOrder.ascending, filters = filters)
    val items = query.pageQuery(userID = "u", startIndex = 0)
    assertEquals("box", value(items, "parentId"))
    assertEquals("Movie,Series", value(items, "includeItemTypes"))
    assertEquals("true", value(items, "recursive"))
    assertEquals("PremiereDate,ProductionYear,SortName", value(items, "sortBy"))
    assertEquals("IsUnplayed", value(items, "filters"))
    assertEquals("Drama", value(items, "genres"))
    assertEquals("box", query.parentID)
  }

  @Test
  fun `box sets sort by title and date added only`() {
    assertEquals(listOf(LibrarySort.title, LibrarySort.dateAdded), LibraryContent.boxSets.sorts)
    assertEquals(LibrarySort.entries, LibraryContent.titles.sorts)
    assertEquals(LibrarySort.entries, LibraryContent.movies.sorts)
    assertFalse(LibraryContent.boxSets.offersFilters)
    assertTrue(LibraryContent.shows.offersFilters)
  }

  @Test
  fun `page query asks for one page of movies and shows with the layouts art`() {
    val query = LibraryQuery(libraryID = "lib", sort = LibrarySort.title, order = LibrarySortOrder.ascending, layout = LibraryLayout.landscape)
    val items = query.pageQuery(userID = "user", startIndex = 120)
    assertEquals("user", value(items, "userId"))
    assertEquals("lib", value(items, "parentId"))
    assertEquals("true", value(items, "recursive"))
    assertEquals("Movie,Series", value(items, "includeItemTypes"))
    assertEquals("SortName", value(items, "sortBy"))
    assertEquals("Ascending", value(items, "sortOrder"))
    assertEquals("120", value(items, "startIndex"))
    assertEquals("60", value(items, "limit"))
    assertEquals("true", value(items, "enableTotalRecordCount"))
    assertEquals("true", value(items, "enableUserData"))
    assertEquals("1", value(items, "imageTypeLimit"))
    assertEquals("Thumb,Backdrop,Primary", value(items, "enableImageTypes"))
    assertEquals("SortName,PrimaryImageAspectRatio,ProviderIds", value(items, "fields"))
    assertNull(value(items, "filters"))
    assertNull(value(items, "genres"))
    assertEquals("Primary", value(LibraryQuery(libraryID = "lib", layout = LibraryLayout.posters).pageQuery(userID = "u", startIndex = 0), "enableImageTypes"))
  }

  @Test
  fun `each sort maps to server values with a title tiebreak`() {
    assertEquals(listOf("SortName"), LibrarySort.title.serverValues)
    assertEquals(listOf("DateCreated", "SortName"), LibrarySort.dateAdded.serverValues)
    assertEquals(listOf("PremiereDate", "ProductionYear", "SortName"), LibrarySort.releaseDate.serverValues)
    assertEquals(listOf("CommunityRating", "SortName"), LibrarySort.rating.serverValues)
    assertEquals(listOf("Runtime", "SortName"), LibrarySort.runtime.serverValues)
    assertEquals(listOf("DatePlayed", "SortName"), LibrarySort.lastPlayed.serverValues)
    val items = LibraryQuery(libraryID = "lib", sort = LibrarySort.releaseDate, order = LibrarySortOrder.descending).pageQuery(userID = "u", startIndex = 0)
    assertEquals("PremiereDate,ProductionYear,SortName", value(items, "sortBy"))
    assertEquals("Descending", value(items, "sortOrder"))
  }

  @Test
  fun `filters map to server parameters`() {
    val filters = LibraryFilters(
      watch = LibraryWatchFilter.inProgress,
      favoritesOnly = true,
      genres = listOf("Drama", "Action, Adventure"),
      decades = listOf(1995, 1980),
      officialRatings = listOf("R", "PG-13"),
    )
    val items = LibraryQuery(libraryID = "lib", filters = filters).pageQuery(userID = "u", startIndex = 0)
    assertEquals("IsResumable,IsFavorite", value(items, "filters"))
    assertEquals("Action, Adventure|Drama", value(items, "genres"))
    assertEquals((1980..1999).joinToString(","), value(items, "years"))
    assertEquals("PG-13|R", value(items, "officialRatings"))
    fun watch(filter: LibraryWatchFilter) =
      value(LibraryQuery(libraryID = "l", filters = LibraryFilters(watch = filter)).pageQuery(userID = "u", startIndex = 0), "filters")
    assertEquals("IsPlayed", watch(LibraryWatchFilter.watched))
    assertEquals("IsUnplayed", watch(LibraryWatchFilter.unwatched))
  }

  @Test
  fun `count query asks for no items and adds the name bound`() {
    val query = LibraryQuery(libraryID = "lib", filters = LibraryFilters(watch = LibraryWatchFilter.unwatched))
    val items = query.countQuery(userID = "u", nameLessThan = "m")
    assertEquals("0", value(items, "limit"))
    assertEquals("true", value(items, "enableTotalRecordCount"))
    assertEquals("m", value(items, "nameLessThan"))
    assertEquals("IsUnplayed", value(items, "filters"))
    assertEquals("SortName", value(items, "sortBy"))
    assertNull(value(query.countQuery(userID = "u"), "nameLessThan"))
  }

  @Test
  fun `changing only the layout keeps the result key`() {
    val posters = LibraryQuery(libraryID = "lib", layout = LibraryLayout.posters)
    val list = LibraryQuery(libraryID = "lib", layout = LibraryLayout.list)
    assertTrue(posters != list)
    assertEquals(posters.resultKey, list.resultKey)
    assertTrue(posters.resultKey != LibraryQuery(libraryID = "lib", sort = LibrarySort.rating).resultKey)
  }

  // MARK: Filters

  @Test
  fun `filters stay sorted and count what is on`() {
    var filters = LibraryFilters.none
    assertFalse(filters.isActive)
    filters = filters.toggleGenre("Drama").toggleGenre("Comedy").toggleDecade(1994).toggleOfficialRating("R").copy(favoritesOnly = true)
    assertEquals(listOf("Comedy", "Drama"), filters.genres)
    assertEquals(listOf(1990), filters.decades)
    assertTrue(filters.isActive)
    assertEquals(5, filters.activeCount)
    filters = filters.toggleGenre("Drama").toggleDecade(1990)
    assertEquals(listOf("Comedy"), filters.genres)
    assertTrue(filters.decades.isEmpty())
  }

  @Test
  fun `filter options group years into decades newest first`() {
    val options = LibraryFilterOptions(
      genres = listOf("Drama", " ", "Action", "Drama"),
      years = listOf(1999, 2003, 1991, 0, 2010),
      officialRatings = listOf("R", "PG-13", "PG"),
    )
    assertEquals(listOf("Action", "Drama"), options.genres)
    assertEquals(listOf(2010, 2000, 1990), options.decades)
    assertEquals("1990s", LibraryFilterOptions.decadeLabel(1990))
    assertEquals(listOf("PG", "PG-13", "R"), options.officialRatings)
  }

  @Test
  fun `saved filters drop choices the library no longer offers`() {
    val filters = LibraryFilters(
      watch = LibraryWatchFilter.watched,
      genres = listOf("Drama", "Western"),
      decades = listOf(1950, 1990),
      officialRatings = listOf("R", "X"),
    )
    val options = LibraryFilterOptions(genres = listOf("Drama"), years = listOf(1994), officialRatings = listOf("R"))
    assertEquals(
      LibraryFilters(watch = LibraryWatchFilter.watched, genres = listOf("Drama"), decades = listOf(1990), officialRatings = listOf("R")),
      filters.keeping(options),
    )
  }

  @Test
  fun `order labels fit the sort`() {
    assertEquals("A to Z", LibrarySort.title.orderLabel(LibrarySortOrder.ascending))
    assertEquals("Z to A", LibrarySort.title.orderLabel(LibrarySortOrder.descending))
    assertEquals("Newest first", LibrarySort.dateAdded.orderLabel(LibrarySortOrder.descending))
    assertEquals("Oldest first", LibrarySort.releaseDate.orderLabel(LibrarySortOrder.ascending))
    assertEquals("Highest first", LibrarySort.rating.orderLabel(LibrarySortOrder.descending))
    assertEquals("Shortest first", LibrarySort.runtime.orderLabel(LibrarySortOrder.ascending))
    assertEquals(listOf(LibrarySortOrder.descending, LibrarySortOrder.ascending), LibrarySort.lastPlayed.orders)
    assertEquals(listOf(LibrarySortOrder.ascending, LibrarySortOrder.descending), LibrarySort.title.orders)
  }

  // MARK: Preferences

  @Test
  fun `preferences round trip per user and library`() {
    val store = LibraryPreferencesStore(InMemorySettingsStore())
    val preferences = LibraryPreferences(sort = LibrarySort.rating, filters = LibraryFilters(genres = listOf("Drama")), layout = LibraryLayout.list)
      .copy(order = LibrarySortOrder.ascending)
    store.save(preferences, userID = "u1", libraryID = "movies")
    assertEquals(preferences, store.preferences(userID = "u1", libraryID = "movies"))
    assertEquals(LibraryPreferences.defaults, store.preferences(userID = "u2", libraryID = "movies"))
    assertEquals(LibraryPreferences.defaults, store.preferences(userID = "u1", libraryID = "shows"))
    assertEquals("library.prefs.v1.u1.movies", LibraryPreferencesStore.key(userID = "u1", libraryID = "movies"))
    store.setSelectedLibraryID("shows", userID = "u1")
    assertEquals("shows", store.selectedLibraryID(userID = "u1"))
    assertNull(store.selectedLibraryID(userID = "u2"))
  }

  @Test
  fun `unreadable preferences fall back to the defaults`() {
    val settings = InMemorySettingsStore()
    val store = LibraryPreferencesStore(settings)
    val key = LibraryPreferencesStore.key(userID = "u", libraryID = "l")
    settings.setBytes(key, "not json".encodeToByteArray())
    assertEquals(LibraryPreferences.defaults, store.preferences(userID = "u", libraryID = "l"))
    settings.setBytes(key, """{"sort":"shuffle","order":"ascending"}""".encodeToByteArray())
    assertEquals(LibraryPreferences.defaults, store.preferences(userID = "u", libraryID = "l"))
    settings.setString(key, "a string")
    assertEquals(LibraryPreferences.defaults, store.preferences(userID = "u", libraryID = "l"))
  }

  @Test
  fun `choosing a sort starts in its default order`() {
    var preferences = LibraryPreferences.defaults
    assertEquals(LibrarySortOrder.ascending, preferences.order)
    preferences = preferences.select(LibrarySort.dateAdded)
    assertEquals(LibrarySortOrder.descending, preferences.order)
    preferences = preferences.copy(order = LibrarySortOrder.ascending).select(LibrarySort.dateAdded)
    assertEquals(LibrarySortOrder.ascending, preferences.order)
    preferences = preferences.select(LibrarySort.title)
    assertEquals(LibrarySortOrder.ascending, preferences.order)
  }

  // MARK: Letter index

  // 3 titles under #, 2 under A, none under B, 5 under C, the rest (90) from D on.
  private val index = LibraryLetterIndex(total = 100, before = listOf(3, 5, 5) + List(23) { 10 })

  @Test
  fun `a started title shows the time left rounded up`() {
    val minute = 600_000_000L
    val started = LibraryGridItem(
      id = "a", kind = CatalogKind.movie, name = "A", progress = 0.5,
      runTimeTicks = 120 * minute, positionTicks = 86 * minute + minute / 2,
    )
    assertEquals("34m left", started.timeLeft?.label)
    assertEquals("34 minutes left", started.timeLeft?.spoken)
    assertNull(LibraryGridItem(id = "a", kind = CatalogKind.movie, name = "A", runTimeTicks = 120 * minute, positionTicks = 0).timeLeft)
    assertNull(LibraryGridItem(id = "a", kind = CatalogKind.movie, name = "A", progress = 0.5, positionTicks = minute).timeLeft)
  }

  @Test
  fun `ascending offsets count the titles before each letter`() {
    assertEquals(0, index.offset(of = "#", order = LibrarySortOrder.ascending))
    assertEquals(3, index.offset(of = "A", order = LibrarySortOrder.ascending))
    assertEquals(5, index.offset(of = "B", order = LibrarySortOrder.ascending))
    assertEquals(5, index.offset(of = "C", order = LibrarySortOrder.ascending))
    assertEquals(10, index.offset(of = "D", order = LibrarySortOrder.ascending))
  }

  @Test
  fun `descending offsets count from the end`() {
    assertEquals(0, index.offset(of = "Z", order = LibrarySortOrder.descending))
    // C's five titles end 10 from the start, so they start 90 from the end.
    assertEquals(90, index.offset(of = "C", order = LibrarySortOrder.descending))
    assertEquals(95, index.offset(of = "A", order = LibrarySortOrder.descending))
    assertEquals(97, index.offset(of = "#", order = LibrarySortOrder.descending))
  }

  @Test
  fun `letters with no titles are marked`() {
    assertTrue(index.hasTitles("#"))
    assertTrue(index.hasTitles("A"))
    assertFalse(index.hasTitles("B"))
    assertTrue(index.hasTitles("C"))
    assertFalse(index.hasTitles("D"))
    assertTrue(index.hasTitles("Z"))
  }

  @Test
  fun `the letter at an index follows the order`() {
    assertEquals("#", index.letter(at = 0, order = LibrarySortOrder.ascending))
    assertEquals("A", index.letter(at = 4, order = LibrarySortOrder.ascending))
    assertEquals("C", index.letter(at = 7, order = LibrarySortOrder.ascending))
    assertEquals("Z", index.letter(at = 50, order = LibrarySortOrder.ascending))
    assertEquals("Z", index.letter(at = 0, order = LibrarySortOrder.descending))
    assertEquals("C", index.letter(at = 92, order = LibrarySortOrder.descending))
    assertEquals("#", index.letter(at = 99, order = LibrarySortOrder.descending))
  }

  @Test
  fun `counts are clamped and never go backwards`() {
    val clamped = LibraryLetterIndex(total = 10, before = listOf(4, 2, 50))
    assertEquals(listOf(4, 4, 10), clamped.before.take(3))
    assertEquals(26, clamped.before.size)
    assertEquals(9, clamped.offset(of = "Z", order = LibrarySortOrder.ascending))
    assertEquals(0, LibraryLetterIndex(total = 0, before = emptyList()).offset(of = "M", order = LibrarySortOrder.descending))
    assertEquals("a", LibraryLetterIndex.bounds.first())
    assertEquals(26, LibraryLetterIndex.bounds.size)
    assertEquals(27, LibraryLetterIndex.letters.size)
  }

  @Test
  fun `name bounds are off on jellyfin 10 11 0 to 10 11 2`() {
    assertFalse(LibraryLetterIndex.supportsNameBounds("10.11.0"))
    assertFalse(LibraryLetterIndex.supportsNameBounds("10.11.1"))
    assertFalse(LibraryLetterIndex.supportsNameBounds("10.11.2.0"))
    assertTrue(LibraryLetterIndex.supportsNameBounds("10.11.3"))
    assertTrue(LibraryLetterIndex.supportsNameBounds("10.10.7"))
    assertTrue(LibraryLetterIndex.supportsNameBounds("10.12.0"))
    assertTrue(LibraryLetterIndex.supportsNameBounds(null))
    assertTrue(LibraryLetterIndex.supportsNameBounds("unstable"))
  }

  @Test
  fun `a server that ignores name bounds is not trusted`() {
    // AIOMetadata answers every bound with the whole library.
    assertFalse(LibraryLetterIndex(total = 94, before = List(26) { 94 }).honorsNameBounds)
    // or with nothing at all.
    assertFalse(LibraryLetterIndex(total = 94, before = List(26) { 0 }).honorsNameBounds)
    // a real library splits somewhere.
    assertTrue(LibraryLetterIndex(total = 94, before = listOf(3, 9) + List(24) { 60 }).honorsNameBounds)
    // one title, or none, says nothing about the server.
    assertTrue(LibraryLetterIndex(total = 1, before = List(26) { 1 }).honorsNameBounds)
    assertTrue(LibraryLetterIndex(total = 0, before = emptyList()).honorsNameBounds)
    // one count for every letter that is neither 0 nor the total still splits the titles.
    assertTrue(LibraryLetterIndex(total = 5, before = List(26) { 3 }).honorsNameBounds)
  }

  @Test
  fun `a page in title order passes the sort check`() {
    val names = ('a'..'x').map { "$it title" }
    assertTrue(LibraryLetterIndex.sortsByName(names))
    assertTrue(LibraryLetterIndex.sortsByName(names.reversed(), order = LibrarySortOrder.descending))
    // capitals and small letters compare as one.
    assertTrue(LibraryLetterIndex.sortsByName(listOf("Alpha", "beta", "Charlie", "delta", "Echo", "foxtrot", "Golf", "hotel")))
  }

  @Test
  fun `a page out of title order fails the sort check`() {
    val names = ('a'..'x').map { "$it title" }
    // a server that ignores the sort returns its own order.
    assertFalse(LibraryLetterIndex.sortsByName(names.shuffled(java.util.Random(7))))
    assertFalse(LibraryLetterIndex.sortsByName(names.reversed()))
    assertFalse(LibraryLetterIndex.sortsByName(names, order = LibrarySortOrder.descending))
  }

  @Test
  fun `a page with a couple of swapped neighbors still passes the sort check`() {
    val names = ('a'..'x').map { "$it title" }.toMutableList()
    for (index in listOf(3, 12)) names[index] = names[index + 1].also { names[index + 1] = names[index] }
    assertTrue(LibraryLetterIndex.sortsByName(names))
    // a short page is not judged.
    assertTrue(LibraryLetterIndex.sortsByName(listOf("b", "a", "c")))
  }

  @Test
  fun `the letter check is saved per server address`() {
    val store = LibraryPreferencesStore(InMemorySettingsStore())
    assertNull(store.honorsLetters("https://jf.example"))
    store.setHonorsLetters(false, server = "https://jf.example/")
    assertEquals(false, store.honorsLetters("https://JF.example"))
    assertNull(store.honorsLetters("https://other.example"))
    store.setHonorsLetters(true, server = "https://jf.example")
    assertEquals(true, store.honorsLetters("https://jf.example/"))
  }

  // MARK: Grid items

  @Test
  fun `page rows map to small grid items`() {
    val result = JellyfinSdkFixtures.decode(
      """
      {"Items":[
        {"Id":"${jf("m1")}","Type":"Movie","Name":"The Matrix","SortName":"matrix","ProductionYear":1999,"RunTimeTicks":81600000000,
         "OfficialRating":"R","CommunityRating":8.2,"ProviderIds":{"Imdb":"tt0133093"},"ImageTags":{"Primary":"p1","Thumb":"t1"},
         "BackdropImageTags":["b1"],"UserData":{"Key":"k1","Played":false,"PlaybackPositionTicks":4080000000,"PlayedPercentage":50}},
        {"Id":"${jf("s1")}","Type":"Series","Name":"Show","BackdropImageTags":["b2"],"UserData":{"Key":"k2","Played":true,"PlayedPercentage":40}},
        {"Id":"${jf("e1")}","Type":"Episode","Name":"Episode"},
        {"Id":"${jf("x")}","Type":"Movie","Name":"  "}
      ],"TotalRecordCount":4}
      """.trimIndent(),
      BaseItemDtoQueryResult.serializer(),
    )
    val rows = result.items
    val posters = rows.mapNotNull { JellyfinService.gridItem(it, LibraryLayout.posters) }
    assertEquals(listOf(jf("m1"), jf("s1")), posters.map { it.id })
    val movie = posters.first()
    assertEquals("matrix", movie.sortName)
    assertEquals(1999, movie.year)
    assertEquals(136, movie.runtimeMinutes)
    assertEquals("tt0133093", movie.imdbID)
    assertEquals(ImageRef(jf("m1"), ImageRef.Kind.primary, "p1"), movie.image)
    assertEquals(0.5, movie.progress)
    assertFalse(movie.isPlayed)
    assertEquals("1999 · 2h 16m", movie.listDetail)
    val show = posters[1]
    assertEquals("Show", show.sortName)
    assertNull(show.image)
    assertTrue(show.isPlayed)
    assertNull(show.progress)
    val landscape = rows.mapNotNull { JellyfinService.gridItem(it, LibraryLayout.landscape) }
    assertEquals(
      listOf(ImageRef(jf("m1"), ImageRef.Kind.thumb, "t1"), ImageRef(jf("s1"), ImageRef.Kind.backdrop, "b2")),
      landscape.map { it.image },
    )
  }

  @Test
  fun `list detail shows the year and runtime or rating`() {
    assertEquals("2020 · TV-MA", LibraryGridItem(id = "a", kind = CatalogKind.series, name = "A", year = 2020, officialRating = "TV-MA").listDetail)
    assertEquals("45m", LibraryGridItem(id = "a", kind = CatalogKind.movie, name = "A", runtimeMinutes = 45).listDetail)
    assertEquals("2001 · 2h", LibraryGridItem(id = "a", kind = CatalogKind.movie, name = "A", year = 2001, runtimeMinutes = 120).listDetail)
    assertEquals("", LibraryGridItem(id = "a", kind = CatalogKind.movie, name = "A").listDetail)
    assertNull(LibraryGridItem(id = "a", kind = CatalogKind.movie, name = "A", progress = 1.0).progress)
  }

  // MARK: Account profile

  @Test
  fun `the initial is the first letter or digit`() {
    assertEquals("A", AccountProfile.initial(of = "ayaan"))
    assertEquals("Z", AccountProfile.initial(of = "  _zoe"))
    assertEquals("4", AccountProfile.initial(of = "42"))
    assertEquals("?", AccountProfile.initial(of = ""))
  }

  @Test
  fun `the profile picture URL needs a tag`() {
    val session = StoredSession(
      server = "https://jf.example/base",
      serverName = null,
      userID = "u1",
      userName = "demo",
      accessToken = "token",
      deviceID = "d",
    )
    val service = JellyfinService(
      session = session,
      clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "1", deviceName = "test"),
    )
    assertNull(service.userImageURL(tag = null, maxWidth = 120))
    assertNull(service.userImageURL(tag = " ", maxWidth = 120))
    assertEquals(
      "https://jf.example/base/Users/u1/Images/Primary?tag=abc&maxWidth=120&quality=90",
      assertNotNull(service.userImageURL(tag = "abc", maxWidth = 120)),
    )
    assertEquals(
      "https://jf.example/base/Items/i/Images/Primary?tag=t&maxWidth=240&quality=75",
      service.imageURL(ImageRef("i", ImageRef.Kind.primary, "t"), maxWidth = 240, quality = 75),
    )
  }
}
