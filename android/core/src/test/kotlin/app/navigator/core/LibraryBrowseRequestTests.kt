package app.navigator.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.junit.jupiter.api.Test

class LibraryBrowseRequestTests {
  @Test
  fun `browsable libraries keep movie show and mixed video libraries`() {
    val views = LibraryView.browsable(
      listOf(
        LibraryView.Row("a", "Movies", "movies"),
        LibraryView.Row("b", "Shows", "tvshows"),
        LibraryView.Row("c", "Mixed", null),
        LibraryView.Row("d", "Music", "music"),
        LibraryView.Row("e", "Books", "books"),
        LibraryView.Row("f", "Photos", "photos"),
        LibraryView.Row("g", "Live TV", "livetv"),
        LibraryView.Row("h", "Playlists", "playlists"),
        LibraryView.Row("i", "Collections", "boxsets"),
        LibraryView.Row("a", "Movies again", "movies"),
        LibraryView.Row(null, "No id", "movies"),
        LibraryView.Row("j", "  ", "movies"),
        LibraryView.Row("k", "Folders", "folders"),
      ),
    )
    assertEquals(listOf("a", "b", "c", "k"), views.map { it.id })
    assertEquals(listOf(LibraryKind.movies, LibraryKind.tvshows, LibraryKind.mixed, LibraryKind.mixed), views.map { it.kind })
    assertEquals("Movies", views[0].name)
  }

  @Test
  fun `each sort starts in its default order with labels that fit it`() {
    assertEquals(LibrarySortOrder.ascending, LibrarySort.title.defaultOrder)
    assertEquals(
      listOf(LibrarySortOrder.descending),
      LibrarySort.entries.filter { it != LibrarySort.title }.map { it.defaultOrder }.distinct(),
    )
    assertEquals(listOf("A to Z", "Z to A"), LibrarySort.title.orders.map(LibrarySort.title::orderLabel))
    assertEquals(listOf("Newest first", "Oldest first"), LibrarySort.dateAdded.orders.map(LibrarySort.dateAdded::orderLabel))
    assertEquals(listOf("Newest first", "Oldest first"), LibrarySort.releaseDate.orders.map(LibrarySort.releaseDate::orderLabel))
    assertEquals(listOf("Highest first", "Lowest first"), LibrarySort.rating.orders.map(LibrarySort.rating::orderLabel))
    assertEquals(listOf("Longest first", "Shortest first"), LibrarySort.runtime.orders.map(LibrarySort.runtime::orderLabel))
    assertEquals(listOf("Newest first", "Oldest first"), LibrarySort.lastPlayed.orders.map(LibrarySort.lastPlayed::orderLabel))
    // every sort ends on the sort name, so a page boundary never repeats a title.
    assertTrue(LibrarySort.entries.all { it.serverValues.last() == "SortName" })
    assertEquals(
      listOf("Title", "Date added", "Release date", "Rating", "Runtime", "Last played"),
      LibrarySort.entries.map { it.label },
    )
  }

  @Test
  fun `picking a sort resets the order to its default`() {
    var preferences = LibraryPreferences.defaults
    assertEquals(LibrarySortOrder.ascending, preferences.order)
    preferences = preferences.select(LibrarySort.dateAdded)
    assertEquals(LibrarySortOrder.descending, preferences.order)
    preferences = preferences.copy(order = LibrarySortOrder.ascending)
    // picking the same sort again keeps the order the person chose.
    assertEquals(LibrarySortOrder.ascending, preferences.select(LibrarySort.dateAdded).order)
    assertEquals(LibrarySortOrder.ascending, preferences.select(LibrarySort.title).order)
  }

  @Test
  fun `filters keep sorted unique lists and count what is on`() {
    val filters = LibraryFilters(
      watch = LibraryWatchFilter.unwatched,
      favoritesOnly = true,
      genres = listOf("Drama", "Action", "Drama"),
      decades = listOf(1994, 1990, 2005),
      officialRatings = listOf("R", "PG-13"),
    )
    assertEquals(listOf("Action", "Drama"), filters.genres)
    assertEquals(listOf(1990, 2000), filters.decades)
    assertEquals((1990..1999).toList() + (2000..2009).toList(), filters.years)
    assertEquals(8, filters.activeCount)
    assertTrue(filters.isActive)
    assertFalse(LibraryFilters.none.isActive)
    assertEquals(0, LibraryFilters.none.activeCount)
    // two equal selections compare equal, whatever order they were made in.
    assertEquals(LibraryFilters(genres = listOf("B", "A")), LibraryFilters(genres = listOf("A", "B")))
    assertEquals(1980, LibraryFilters.decade(of = 1989))
    assertEquals(1990, LibraryFilters.decade(of = 1990))
  }

  @Test
  fun `toggling a filter value adds it and removes it`() {
    var filters = LibraryFilters.none.toggleGenre("Drama").toggleGenre("Action")
    assertEquals(listOf("Action", "Drama"), filters.genres)
    filters = filters.toggleGenre("Drama")
    assertEquals(listOf("Action"), filters.genres)
    filters = filters.toggleDecade(1994).toggleOfficialRating("PG")
    assertEquals(listOf(1990), filters.decades)
    assertEquals(listOf("PG"), filters.officialRatings)
    assertEquals(LibraryFilters.none, filters.toggleGenre("Action").toggleDecade(1990).toggleOfficialRating("PG"))
  }

  @Test
  fun `filters drop selections a library no longer offers`() {
    val options = LibraryFilterOptions(genres = listOf("Drama"), years = listOf(1994), officialRatings = listOf("R"))
    val kept = LibraryFilters(
      watch = LibraryWatchFilter.watched,
      genres = listOf("Drama", "Removed"),
      decades = listOf(1990, 1980),
      officialRatings = listOf("R", "NC-17"),
    ).keeping(options)
    assertEquals(LibraryFilters(watch = LibraryWatchFilter.watched, genres = listOf("Drama"), decades = listOf(1990), officialRatings = listOf("R")), kept)
  }

  @Test
  fun `filter options list decades newest first and sort names the way people read them`() {
    val options = LibraryFilterOptions(
      genres = listOf("Sci-Fi", " ", "action", "Drama"),
      years = listOf(1985, 0, 1994, 2005, 1999),
      officialRatings = listOf("PG-13", "R", "PG", "TV-14", "TV-MA", "", "G"),
    )
    assertEquals(listOf("action", "Drama", "Sci-Fi"), options.genres)
    assertEquals(listOf(1985, 1994, 1999, 2005), options.years)
    assertEquals(listOf(2000, 1990, 1980), options.decades)
    assertEquals(listOf("G", "PG", "PG-13", "R", "TV-14", "TV-MA"), options.officialRatings)
    assertEquals("1990s", LibraryFilterOptions.decadeLabel(1990))
  }

  @Test
  fun `a page query carries the sort filters and only the images the layout draws`() {
    val query = LibraryQuery(
      libraryID = "lib",
      sort = LibrarySort.releaseDate,
      order = LibrarySortOrder.descending,
      filters = LibraryFilters(
        watch = LibraryWatchFilter.inProgress,
        favoritesOnly = true,
        genres = listOf("Science Fiction", "Drama, Comedy"),
        decades = listOf(1990),
        officialRatings = listOf("PG-13"),
      ),
      layout = LibraryLayout.landscape,
    )
    val items = query.pageQuery(userID = "user", startIndex = 120).toMap()
    assertEquals("user", items["userId"])
    assertEquals("lib", items["parentId"])
    assertEquals("true", items["recursive"])
    assertEquals("Movie,Series", items["includeItemTypes"])
    assertEquals("false", items["collapseBoxSetItems"])
    assertEquals("PremiereDate,ProductionYear,SortName", items["sortBy"])
    assertEquals("Descending", items["sortOrder"])
    assertEquals("IsResumable,IsFavorite", items["filters"])
    // a genre with a comma stays whole, because the list splits on the bar.
    assertEquals("Drama, Comedy|Science Fiction", items["genres"])
    assertEquals((1990..1999).joinToString(","), items["years"])
    assertEquals("PG-13", items["officialRatings"])
    assertEquals("120", items["startIndex"])
    assertEquals("60", items["limit"])
    assertEquals("true", items["enableTotalRecordCount"])
    assertEquals("true", items["enableUserData"])
    assertEquals("1", items["imageTypeLimit"])
    assertEquals("Thumb,Backdrop,Primary", items["enableImageTypes"])
    val posters = query.copy(layout = LibraryLayout.posters).pageQuery(userID = "user", startIndex = -5, limit = 10).toMap()
    assertEquals("Primary", posters["enableImageTypes"])
    assertEquals("0", posters["startIndex"])
    assertEquals("10", posters["limit"])
    // no filters, no filter keys.
    val plain = LibraryQuery(libraryID = "lib").pageQuery(userID = "user", startIndex = 0).toMap()
    assertTrue(listOf("filters", "genres", "years", "officialRatings").none(plain::containsKey))
  }

  @Test
  fun `a count query asks for no rows and adds the name bound`() {
    val query = LibraryQuery(libraryID = "lib", filters = LibraryFilters(favoritesOnly = true))
    val total = query.countQuery(userID = "user").toMap()
    assertEquals("0", total["limit"])
    assertEquals("true", total["enableTotalRecordCount"])
    assertEquals("false", total["enableImages"])
    assertEquals("IsFavorite", total["filters"])
    assertNull(total["nameLessThan"])
    assertEquals("m", query.countQuery(userID = "user", nameLessThan = "m").toMap()["nameLessThan"])
  }

  @Test
  fun `the layout leaves the result key alone`() {
    val query = LibraryQuery(libraryID = "lib", sort = LibrarySort.rating, order = LibrarySortOrder.ascending)
    assertEquals(query.copy(layout = LibraryLayout.list).resultKey, query.copy(layout = LibraryLayout.landscape).resultKey)
    assertTrue(query.copy(sort = LibrarySort.title).resultKey != query.resultKey)
  }

  @Test
  fun `preferences save per user and library and bad data falls back to the defaults`() {
    val store = LibraryPreferencesStore(InMemorySettingsStore())
    assertEquals(LibraryPreferences.defaults, store.preferences(userID = "u", libraryID = "l"))
    val saved = LibraryPreferences(
      sort = LibrarySort.runtime,
      order = LibrarySortOrder.ascending,
      filters = LibraryFilters(watch = LibraryWatchFilter.unwatched, genres = listOf("Drama")),
      layout = LibraryLayout.list,
    )
    store.save(saved, userID = "u", libraryID = "l")
    assertEquals(saved, store.preferences(userID = "u", libraryID = "l"))
    assertEquals(LibraryPreferences.defaults, store.preferences(userID = "other", libraryID = "l"))
    assertEquals(LibraryPreferences.defaults, store.preferences(userID = "u", libraryID = "other"))
    assertEquals("library.prefs.v1.u.l", LibraryPreferencesStore.key(userID = "u", libraryID = "l"))

    val settings = InMemorySettingsStore()
    val broken = LibraryPreferencesStore(settings)
    settings.setBytes(LibraryPreferencesStore.key("u", "l"), "not json".encodeToByteArray())
    assertEquals(LibraryPreferences.defaults, broken.preferences("u", "l"))
    settings.setBytes(LibraryPreferencesStore.key("u", "l"), """{"sort":"sideways"}""".encodeToByteArray())
    assertEquals(LibraryPreferences.defaults, broken.preferences("u", "l"))
    // a missing order follows the sort, as the memberwise defaults do.
    settings.setBytes(LibraryPreferencesStore.key("u", "l"), """{"sort":"rating"}""".encodeToByteArray())
    assertEquals(LibraryPreferences(sort = LibrarySort.rating), broken.preferences("u", "l"))
    assertNull(broken.selectedLibraryID("u"))
    broken.setSelectedLibraryID("l", userID = "u")
    assertEquals("l", broken.selectedLibraryID("u"))
    assertNull(broken.selectedLibraryID("other"))
  }

  @Test
  fun `saved filters are read back sorted`() {
    val settings = InMemorySettingsStore()
    val store = LibraryPreferencesStore(settings)
    settings.setBytes(
      LibraryPreferencesStore.key("u", "l"),
      """{"sort":"title","order":"ascending","layout":"posters","filters":{"watch":"all","favoritesOnly":false,"genres":["B","A","B"],"decades":[1994],"officialRatings":[]}}"""
        .encodeToByteArray(),
    )
    val filters = store.preferences("u", "l").filters
    assertEquals(listOf("A", "B"), filters.genres)
    assertEquals(listOf(1990), filters.decades)
  }

  @Test
  fun `a grid item keeps what a cell draws`() {
    val item = LibraryGridItem(
      id = "1", kind = CatalogKind.movie, name = "Heat", sortName = " ", year = 1995, runtimeMinutes = 170,
      officialRating = " R ", progress = 1.0,
    )
    assertEquals("Heat", item.sortName)
    assertEquals("R", item.officialRating)
    // a finished title shows no bar, and neither does one that never started.
    assertNull(item.progress)
    assertNull(LibraryGridItem(id = "1", kind = CatalogKind.movie, name = "x", progress = 0.0).progress)
    assertEquals(0.4, LibraryGridItem(id = "1", kind = CatalogKind.movie, name = "x", progress = 0.4).progress)
    assertEquals("1995 · 2h 50m", item.listDetail)
    val show = LibraryGridItem(id = "2", kind = CatalogKind.series, name = "Show", year = 2020, runtimeMinutes = 45, officialRating = "TV-MA")
    assertEquals("2020 · TV-MA", show.listDetail)
    // a movie with no runtime falls back to its rating.
    assertEquals("1995 · R", LibraryGridItem(id = "3", kind = CatalogKind.movie, name = "x", year = 1995, officialRating = "R").listDetail)
    assertEquals("", LibraryGridItem(id = "4", kind = CatalogKind.movie, name = "x").listDetail)
    assertEquals("45m", LibraryGridItem.runtime(45))
    assertEquals("2h", LibraryGridItem.runtime(120))
    assertEquals("2h 39m", LibraryGridItem.runtime(159))
  }

  @Test
  fun `a letter index starts each letter where the counts say`() {
    // 2 titles under #, 3 under A, none under B, 5 under C, then 10 more up to the end.
    val before = MutableList(26) { 20 }
    before[0] = 2 // before A
    before[1] = 5 // before B
    before[2] = 5 // before C
    before[3] = 10 // before D
    val index = LibraryLetterIndex(total = 20, before = before)
    assertEquals(0, index.offset(of = "#", order = LibrarySortOrder.ascending))
    assertEquals(2, index.offset(of = "A", order = LibrarySortOrder.ascending))
    assertEquals(5, index.offset(of = "C", order = LibrarySortOrder.ascending))
    assertEquals(10, index.offset(of = "D", order = LibrarySortOrder.ascending))
    // descending runs backwards: Z first, # last.
    assertEquals(0, index.offset(of = "Z", order = LibrarySortOrder.descending))
    assertEquals(10, index.offset(of = "C", order = LibrarySortOrder.descending))
    assertEquals(15, index.offset(of = "A", order = LibrarySortOrder.descending))
    assertEquals(18, index.offset(of = "#", order = LibrarySortOrder.descending))
    assertTrue(index.hasTitles("A"))
    assertFalse(index.hasTitles("B"))
    assertTrue(index.hasTitles("C"))
    assertTrue(index.hasTitles("#"))
    assertEquals("#", index.letter(at = 0, order = LibrarySortOrder.ascending))
    assertEquals("A", index.letter(at = 2, order = LibrarySortOrder.ascending))
    assertEquals("C", index.letter(at = 7, order = LibrarySortOrder.ascending))
    assertEquals("#", index.letter(at = 19, order = LibrarySortOrder.descending))
  }

  @Test
  fun `a letter index clamps counts that moved between requests`() {
    // 10 titles; the second count came back lower than the first, and one is past the total.
    val index = LibraryLetterIndex(total = 10, before = listOf(4, 3, 99) + List(23) { 0 })
    assertEquals(listOf(4, 4, 10), index.before.take(3))
    assertTrue(index.before.zipWithNext().all { (a, b) -> a <= b })
    assertEquals(26, index.before.size)
    // an empty library has nowhere to jump.
    val empty = LibraryLetterIndex(total = 0, before = emptyList())
    assertEquals(0, empty.offset(of = "M", order = LibrarySortOrder.ascending))
    assertFalse(empty.hasTitles("M"))
    // a short list is padded with the last count.
    assertEquals(List(26) { 3 }, LibraryLetterIndex(total = 5, before = listOf(3)).before)
  }

  @Test
  fun `name bounds work on every server except jellyfin 10 11 0 to 10 11 2`() {
    assertFalse(LibraryLetterIndex.supportsNameBounds("10.11.0"))
    assertFalse(LibraryLetterIndex.supportsNameBounds("10.11.2"))
    assertTrue(LibraryLetterIndex.supportsNameBounds("10.11.3"))
    assertTrue(LibraryLetterIndex.supportsNameBounds("10.10.7"))
    assertTrue(LibraryLetterIndex.supportsNameBounds("10.12.0"))
    assertTrue(LibraryLetterIndex.supportsNameBounds("11.0.0"))
    assertTrue(LibraryLetterIndex.supportsNameBounds(null))
    assertTrue(LibraryLetterIndex.supportsNameBounds("unstable"))
    assertEquals(27, LibraryLetterIndex.letters.size)
    assertEquals(listOf("a", "b"), LibraryLetterIndex.bounds.take(2))
    assertEquals("z", LibraryLetterIndex.bounds.last())
  }

  // MARK: Server requests

  @Test
  fun `a page request asks the server for one page of grid items`() = runTest {
    val http = StubHttp { request ->
      when (request.path) {
        "/Items" -> StubResponse(
          200,
          JellyfinSdkFixtures.complete(
            """
            {"TotalRecordCount":1284,"StartIndex":60,"Items":[
              {"Id":"${jf("movie")}","Type":"Movie","Name":"Heat","SortName":"heat","ProductionYear":1995,"RunTimeTicks":102000000000,
               "OfficialRating":"R","CommunityRating":8.2,"ProviderIds":{"Imdb":"tt0113277"},
               "ImageTags":{"Primary":"p1","Thumb":"t1"},"BackdropImageTags":["b1"],
               "UserData":{"Key":"k","Played":false,"PlaybackPositionTicks":3000000000,"PlayedPercentage":25.0}},
              {"Id":"${jf("show")}","Type":"Series","Name":"Severance","ProductionYear":2022,"ImageTags":{},"BackdropImageTags":["b2"],
               "UserData":{"Key":"k","Played":true,"PlayedPercentage":100.0}},
              {"Id":"${jf("episode")}","Type":"Episode","Name":"Not a title"}
            ]}
            """,
            BaseItemDtoQueryResult.serializer(),
          ),
        )
        else -> null
      }
    }
    val service = service(http)
    val query = LibraryQuery(libraryID = jf("lib"), sort = LibrarySort.rating, order = LibrarySortOrder.descending)
    val page = service.libraryPage(query, startIndex = 60, limit = 60)

    assertEquals(1284, page.total)
    // an episode is not a library title.
    assertEquals(listOf("Heat", "Severance"), page.items.map { it.name })
    val heat = page.items[0]
    assertEquals(jf("movie"), heat.id)
    assertEquals(CatalogKind.movie, heat.kind)
    assertEquals(1995, heat.year)
    assertEquals(170, heat.runtimeMinutes)
    assertEquals("R", heat.officialRating)
    assertEquals("tt0113277", heat.imdbID)
    assertEquals(ImageRef(jf("movie"), ImageRef.Kind.primary, "p1"), heat.image)
    assertEquals(0.25, heat.progress)
    assertFalse(heat.isPlayed)
    val severance = page.items[1]
    assertTrue(severance.isPlayed)
    // a show with no poster has no image in the poster layout, and a started show draws no bar.
    assertNull(severance.image)
    assertNull(severance.progress)

    val sent = http.requests.single()
    assertEquals(jf("lib"), sent.query("parentId")?.replace("-", ""))
    assertEquals("60", sent.query("startIndex"))
    assertEquals("CommunityRating,SortName", sent.query("sortBy"))
    assertEquals("Descending", sent.query("sortOrder"))
    assertEquals("Primary", sent.query("enableImageTypes"))
    assertEquals("true", sent.query("enableTotalRecordCount"))
  }

  @Test
  fun `landscape art prefers a thumb then a backdrop then the poster`() = runTest {
    val http = StubHttp { request ->
      if (request.path != "/Items") return@StubHttp null
      StubResponse(
        200,
        JellyfinSdkFixtures.complete(
          """
          {"TotalRecordCount":3,"Items":[
            {"Id":"${jf("a")}","Type":"Movie","Name":"A","ImageTags":{"Primary":"p","Thumb":"t"},"BackdropImageTags":["b"]},
            {"Id":"${jf("b")}","Type":"Movie","Name":"B","ImageTags":{"Primary":"p"},"BackdropImageTags":["b"]},
            {"Id":"${jf("c")}","Type":"Movie","Name":"C","ImageTags":{"Primary":"p"}}
          ]}
          """,
          BaseItemDtoQueryResult.serializer(),
        ),
      )
    }
    val page = service(http).libraryPage(LibraryQuery(libraryID = jf("lib"), layout = LibraryLayout.landscape), startIndex = 0, limit = 60)
    assertEquals(
      listOf(ImageRef.Kind.thumb, ImageRef.Kind.backdrop, ImageRef.Kind.primary),
      page.items.map { assertNotNull(it.image).kind },
    )
    assertEquals("Thumb,Backdrop,Primary", http.requests.single().query("enableImageTypes"))
  }

  @Test
  fun `libraries come from the user views and unknown types are skipped`() = runTest {
    val http = StubHttp { request ->
      if (request.path != "/UserViews") return@StubHttp null
      StubResponse(
        200,
        """{"Items":[
          {"Id":"m","Name":"Movies","CollectionType":"movies"},
          {"Id":"x","Name":"Future","CollectionType":"somethingnew"},
          {"Id":"s","Name":"Shows","CollectionType":"tvshows"},
          {"Id":"u","Name":"Music","CollectionType":"music"}
        ]}""",
      )
    }
    val views = service(http).libraryViews()
    assertEquals(listOf("Movies", "Shows"), views.map { it.name })
    assertEquals(listOf(LibraryKind.movies, LibraryKind.tvshows), views.map { it.kind })
    assertEquals(jf("user"), http.requests.single().query("userId")?.replace("-", ""))
  }

  @Test
  fun `a letter index asks for a total and one count per letter`() = runTest {
    val http = StubHttp { request ->
      if (request.path != "/Items") return@StubHttp null
      val bound = request.query("nameLessThan")
      // 100 titles, 10 for each of A to J, so "c" has 20 before it.
      val count = if (bound == null) 100 else ((bound[0] - 'a') * 10).coerceAtMost(100)
      StubResponse(200, """{"TotalRecordCount":$count,"Items":[],"StartIndex":0}""")
    }
    val index = service(http).libraryLetterIndex(LibraryQuery(libraryID = jf("lib"), filters = LibraryFilters(favoritesOnly = true)))
    assertEquals(100, index.total)
    assertEquals(0, index.before[0])
    assertEquals(20, index.before[2])
    assertEquals(100, index.before[25])
    assertEquals(27, http.requests.size)
    assertEquals(LibraryLetterIndex.bounds.toSet(), http.requests.mapNotNull { it.query("nameLessThan") }.toSet())
    // every count asks for the same filters and no rows.
    assertTrue(http.requests.all { it.query("filters") == "IsFavorite" && it.query("limit") == "0" })
  }

  @Test
  fun `a letter index asks for the touched letter first`() = runTest {
    // no answer before the first three are in: a fast one lets a later request pass a slow thread on a busy machine.
    val leaders = CountDownLatch(3)
    val http = StubHttp { request ->
      if (request.path != "/Items") return@StubHttp null
      val bound = request.query("nameLessThan")
      if (bound == null || bound == "m" || bound == "n") leaders.countDown()
      leaders.await(5, TimeUnit.SECONDS)
      val count = if (bound == null) 100 else ((bound[0] - 'a') * 10).coerceAtMost(100)
      StubResponse(200, """{"TotalRecordCount":$count,"Items":[],"StartIndex":0}""")
    }
    val index = service(http).libraryLetterIndex(LibraryQuery(libraryID = jf("lib")), first = "M")
    // M needs the count before it ("m") and its own ("n"); with the total, those lead the six that go out at once.
    val opening = http.requests.take(6).map { it.query("nameLessThan") }
    assertTrue(opening.containsAll(listOf(null, "m", "n")))
    assertEquals(27, http.requests.size)
    // the order of asking never changes the answer.
    assertEquals(service(StubHttp { r -> StubResponse(200, """{"TotalRecordCount":${r.query("nameLessThan")?.let { ((it[0] - 'a') * 10).coerceAtMost(100) } ?: 100},"Items":[],"StartIndex":0}""") }).libraryLetterIndex(LibraryQuery(libraryID = jf("lib"))), index)
  }

  private fun rows(names: List<String>): String =
    names.joinToString(",", prefix = "[", postfix = "]") { """{"Id":"${jf(it)}","Type":"Movie","Name":"$it","SortName":"${it.lowercase()}"}""" }

  @Test
  fun `the letter source refuses a server that ignores name bounds`() = runTest {
    val names = ('a'..'x').map { "$it title" }
    val http = StubHttp { request ->
      if (request.path != "/Items") return@StubHttp null
      // every count is the whole library, as a server that drops nameLessThan answers.
      val items = if (request.query("limit") == "0") "[]" else rows(names)
      StubResponse(200, """{"TotalRecordCount":${names.size},"Items":$items,"StartIndex":0}""")
    }
    val source = JellyfinLibraryBrowseSource(service(http))
    val error = runCatching { source.libraryLetterIndex(LibraryQuery(libraryID = jf("lib"))) }.exceptionOrNull()
    assertTrue(error is LibraryLettersUnavailable)
    assertEquals(names.size, error.total)
  }

  @Test
  fun `the letter source refuses a server that ignores the title sort`() = runTest {
    val names = ('a'..'x').map { "$it title" }.shuffled(java.util.Random(3))
    val http = StubHttp { request ->
      if (request.path != "/Items") return@StubHttp null
      val bound = request.query("nameLessThan")
      val count = if (bound == null) names.size else names.count { it < bound }
      val items = if (request.query("limit") == "0") "[]" else rows(names)
      StubResponse(200, """{"TotalRecordCount":$count,"Items":$items,"StartIndex":0}""")
    }
    val source = JellyfinLibraryBrowseSource(service(http))
    assertTrue(runCatching { source.libraryLetterIndex(LibraryQuery(libraryID = jf("lib"))) }.exceptionOrNull() is LibraryLettersUnavailable)
  }

  @Test
  fun `a page out of title order settles the letters before the counts answer`() = runTest {
    val names = ('a'..'x').map { "$it title" }.shuffled(java.util.Random(3))
    val hold = CountDownLatch(1)
    val counted = AtomicBoolean(false)
    val http = StubHttp { request ->
      if (request.path != "/Items") return@StubHttp null
      if (request.query("limit") == "0") {
        // a slow server: no count answers until the test is over.
        hold.await(10, TimeUnit.SECONDS)
        counted.set(true)
        return@StubHttp StubResponse(200, """{"TotalRecordCount":${names.size},"Items":[],"StartIndex":0}""")
      }
      StubResponse(200, """{"TotalRecordCount":${names.size},"Items":${rows(names)},"StartIndex":0}""")
    }
    try {
      val source = JellyfinLibraryBrowseSource(service(http))
      assertTrue(runCatching { source.libraryLetterIndex(LibraryQuery(libraryID = jf("lib"))) }.exceptionOrNull() is LibraryLettersUnavailable)
      assertFalse(counted.get())
    } finally {
      hold.countDown()
    }
  }

  @Test
  fun `the letter source passes a server that sorts and counts names`() = runTest {
    val names = ('a'..'x').map { "$it title" }
    val http = StubHttp { request ->
      if (request.path != "/Items") return@StubHttp null
      val bound = request.query("nameLessThan")
      val count = if (bound == null) names.size else names.count { it < bound }
      val items = if (request.query("limit") == "0") "[]" else rows(names)
      StubResponse(200, """{"TotalRecordCount":$count,"Items":$items,"StartIndex":0}""")
    }
    val index = JellyfinLibraryBrowseSource(service(http)).libraryLetterIndex(LibraryQuery(libraryID = jf("lib")), first = "C")
    assertEquals(names.size, index.total)
    assertEquals(2, index.before[2])
    // 27 counts and one page of titles to check the order.
    assertEquals(28, http.requests.size)
  }

  @Test
  fun `the chip list asks for the user views and adds merged and box set chips`() = runTest {
    val http = StubHttp { request ->
      if (request.path != "/UserViews") return@StubHttp null
      StubResponse(
        200,
        """{"Items":[
          {"Id":"m1","Name":"Movies","CollectionType":"movies"},
          {"Id":"sets","Name":"Genres","CollectionType":"boxsets"},
          {"Id":"m2","Name":"Kids","CollectionType":"movies"},
          {"Id":"t","Name":"Shows","CollectionType":"tvshows"}
        ]}""",
      )
    }
    val views = service(http).libraryViews()
    assertEquals(listOf("all-movies", "m1", "m2", "t", "sets"), views.map { it.id })
    assertEquals("Genres", views.last().name)
  }

  @Test
  fun `a box set row becomes a collection cell and a movie row does not`() = runTest {
    val http = StubHttp { request ->
      if (request.path != "/Items") return@StubHttp null
      StubResponse(
        200,
        JellyfinSdkFixtures.complete(
          """{"TotalRecordCount":2,"StartIndex":0,"Items":[
            {"Id":"${jf("box")}","Type":"BoxSet","Name":"Netflix","SortName":"netflix","ChildCount":24,"ImageTags":{"Primary":"p"},"UserData":{"Key":"k","Played":false}},
            {"Id":"${jf("film")}","Type":"Movie","Name":"Heat","ImageTags":{},"UserData":{"Key":"k","Played":false}}
          ]}""",
          BaseItemDtoQueryResult.serializer(),
        ),
      )
    }
    val query = LibraryQuery(LibraryView(jf("sets"), "Collections", LibraryKind.boxsets), LibraryPreferences.defaults)
    val page = service(http).libraryPage(query, startIndex = 0, limit = 60)
    assertEquals(listOf(true, false), page.items.map { it.isBoxSet })
    // only the box set carries a title count.
    assertEquals(listOf(24, null), page.items.map { it.titleCount })
    assertEquals("Netflix", page.items.first().name)
    assertEquals("BoxSet", http.requests.single().query("includeItemTypes"))
    assertEquals(jf("sets"), http.requests.single().query("parentId")?.replace("-", ""))
  }

  @Test
  fun `filter options for a merged chip come from every library`() = runTest {
    val http = StubHttp { request ->
      if (request.path != "/Items/Filters") return@StubHttp null
      StubResponse(200, """{"Genres":["Drama"],"Years":[1994],"OfficialRatings":["R"],"Tags":[]}""")
    }
    service(http).libraryFilterOptions(LibraryView.allMoviesID)
    val request = http.requests.single()
    assertNull(request.query("parentId"))
    assertEquals("Movie", request.query("includeItemTypes"))
  }

  @Test
  fun `filter options come from the legacy filters call`() = runTest {
    val http = StubHttp { request ->
      if (request.path != "/Items/Filters") return@StubHttp null
      StubResponse(200, """{"Genres":["Drama","Action"],"Years":[1994,2005],"OfficialRatings":["R","PG"],"Tags":[]}""")
    }
    val options = service(http).libraryFilterOptions(libraryID = jf("lib"))
    assertEquals(listOf("Action", "Drama"), options.genres)
    assertEquals(listOf(2000, 1990), options.decades)
    assertEquals(listOf("PG", "R"), options.officialRatings)
    assertEquals("Movie,Series", http.requests.single().query("includeItemTypes"))
  }

  @Test
  fun `the server version comes from the public system info`() = runTest {
    val http = StubHttp { request ->
      if (request.path != "/System/Info/Public") return@StubHttp null
      StubResponse(200, """{"Version":"10.11.1","ServerName":"x","Id":"x","ProductName":"Jellyfin Server"}""")
    }
    assertEquals("10.11.1", service(http).libraryServerVersion())
  }

  @Test
  fun `a grid item opens as a library match with the catalog art or the servers own`() {
    val service = service(StubHttp { null })
    val item = LibraryGridItem(
      id = jf("movie"), kind = CatalogKind.movie, name = "Heat", year = 1995, officialRating = "R", imdbID = "tt0113277",
      image = ImageRef(jf("movie"), ImageRef.Kind.primary, "p1"),
    )
    val catalog = service.catalogEntry(item, libraryArtwork = false)
    assertEquals(jf("movie"), catalog.libraryItemID)
    assertEquals("tt0113277", catalog.title.id)
    assertEquals("https://images.metahub.space/poster/small/tt0113277/img", catalog.title.poster)
    assertEquals("1995", catalog.title.releaseInfo)
    assertEquals("R", catalog.title.certification)
    val own = service.catalogEntry(item, libraryArtwork = true)
    assertTrue(assertNotNull(own.title.poster).contains("/Items/${jf("movie")}/Images/Primary?tag=p1"))
    // a title with no IMDb ID keeps its item ID and the server's art.
    val bare = service.catalogEntry(item.let { LibraryGridItem(id = it.id, kind = it.kind, name = it.name, image = it.image) }, libraryArtwork = false)
    assertEquals(jf("movie"), bare.title.id)
    assertTrue(assertNotNull(bare.title.poster).contains("tag=p1"))
  }

  private fun service(http: StubHttp): JellyfinService =
    JellyfinService(
      session = StoredSession(
        server = "https://jellyfin.example.test",
        serverName = "Fixture",
        userID = jf("user"),
        userName = "Fixture",
        accessToken = "token",
        deviceID = "device",
      ),
      clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "1", deviceName = "Tests"),
      http = http.client,
    )
}
