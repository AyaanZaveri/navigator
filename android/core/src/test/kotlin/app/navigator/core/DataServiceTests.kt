package app.navigator.core

import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.jupiter.api.Test

class DataServiceTests {
  @Test
  fun `card actions send the expected jellyfin requests`() = runBlocking {
    val service = mockService()
    assertTrue(service.setPlayed(true, itemID = jf("movie")).isPlayed)
    assertFalse(service.setPlayed(false, itemID = jf("movie")).isPlayed)
    assertTrue(service.setFavorite(true, itemID = jf("movie")).isFavorite)
    assertFalse(service.setFavorite(false, itemID = jf("movie")).isFavorite)
    assertEquals(true, service.setLike(true, itemID = jf("movie")).likes)
    assertEquals(false, service.setLike(false, itemID = jf("movie")).likes)
    assertNull(service.setLike(null, itemID = jf("movie")).likes)
    assertEquals(0.0, service.removeFromContinueWatching(itemID = jf("movie")).positionSeconds)
  }

  @Test
  fun `finds a title when the server ignores the provider filter`() = runBlocking {
    val service = mockService()
    suspend fun availability(id: String): LibraryAvailability =
      service.libraryAvailability(CatalogTitle(id = id, kind = CatalogKind.movie, name = "Movie"), index = JellyfinLibraryIndex())
    // the filter works and finds nothing, so nothing is searched.
    assertEquals(LibraryAvailability.Missing, availability("tt602"))
    assertEquals(LibraryAvailability.Available(itemID = jf("ignored-filter")), availability("tt600"))
    // the filter is known to be ignored, so it is not asked again (422
    // here). the search answers with another film.
    assertEquals(LibraryAvailability.Missing, availability("tt601"))
  }

  @Test
  fun `sdk queries carry user and resolve episode ranges`() = runBlocking {
    val service = mockService()
    val seasons = service.loadSeasons(seriesID = jf("show"))
    assertEquals(listOf("Specials", "Season 2"), seasons.map { it.name })
    val code = assertNotNull(EpisodeCoordinates(season = 2, episode = 2))
    val episode = service.loadEpisode(seriesID = jf("show"), coordinates = code)
    assertEquals(jf("episode"), episode?.id)
    assertEquals(jf("episode"), service.loadNextUpEpisode(seriesID = jf("show"))?.id)
    val title = CatalogTitle(id = "tt500", kind = CatalogKind.series, name = "Show")
    assertEquals(LibraryAvailability.Available(itemID = jf("show")), service.libraryAvailability(title, index = JellyfinLibraryIndex()))
    val selection = service.loadMediaSources(CatalogEntry(title = title, libraryItemID = jf("show")), episode = code)
    assertEquals(listOf("source-a", "source-b"), selection.sources.map { it.id })
  }

  @Test
  fun `play uses the file covering the requested episode`() = runBlocking {
    val service = mockService()
    val episodes = service.loadEpisodes(seriesID = jf("show"), season = 2)
    val requested = assertNotNull(EpisodeCoordinates(season = 2, episode = 2))
    val special = assertNotNull(EpisodeCoordinates(season = 0, episode = 1))
    val seasons = service.loadSeasons(seriesID = jf("show"))
    val season = JellyfinService.selectedSeason(seasons, resume = special)
    assertEquals(2, season)
    assertEquals(jf("episode"), JellyfinService.playEpisode(episodes, season = season, requested = requested)?.id)
    assertEquals(jf("episode"), JellyfinService.playEpisode(episodes, season = season, requested = special)?.id)
    assertNull(JellyfinService.playEpisode(emptyList(), season = season, requested = requested))
  }

  @Test
  fun `catalog play resolves the library show and its next up episode`() = runBlocking {
    val service = mockService()
    val entry = CatalogEntry(title = CatalogTitle(id = "tt500", kind = CatalogKind.series, name = "Show"))
    val availability = assertIs<LibraryAvailability.Available>(service.libraryAvailability(entry))
    assertEquals(jf("show"), availability.itemID)
    val show = MediaItem(id = availability.itemID, kind = MediaKind.series, name = entry.title.name)
    val target = service.playTarget(show)
    assertEquals(jf("episode"), target.id)
    assertEquals(2, target.seasonNumber)
  }

  @Test
  fun `home refresh restores and keeps a dismissed next up episode hidden`() = runBlocking {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val library = mockService()
      val metadata = MetadataClient(session = DataFixture.http.client)
      val store = HomeStore(library = library, metadata = metadata, cache = cache)
      store.load()
      val home = assertNotNull(store.content.value)
      assertNull(store.error.value)
      assertEquals(listOf("tt40", "tt500"), home.featured.map { it.title.id })
      assertEquals(listOf("jellyfin:recent-movies", "jellyfin:recent-shows", "library:cinemeta-movie"), home.sections.map { it.id })
      assertEquals(listOf<String?>(jf("movie-41"), jf("movie-42"), jf("movie-43")), home.sections.lastOrNull()?.items?.map { it.libraryItemID })
      assertEquals(listOf(ContinueWatchingEntry.State.resume, ContinueWatchingEntry.State.nextUp), home.continueWatching.map { it.state })
      val next = assertNotNull(home.continueWatching.lastOrNull())
      // the player closed on the next up episode: it leads the row at once, with its progress.
      store.apply(WatchProgress(next.playableItem.id, positionSeconds = 300.0, durationSeconds = 1200.0, played = false))
      val stopped = assertNotNull(store.content.value?.continueWatching?.firstOrNull())
      assertEquals(next.playableItem.id, stopped.playableItem.id)
      assertEquals(0.25, stopped.progress)
      store.refresh()
      store.removeFromContinueWatching(next)
      assertEquals(listOf(ContinueWatchingEntry.State.resume), store.content.value?.continueWatching?.map { it.state })
      val restored = HomeStore(library = library, metadata = metadata, cache = cache)
      restored.restore()
      assertEquals(store.content.value, restored.content.value)
      restored.refresh()
      assertEquals(listOf(ContinueWatchingEntry.State.resume), restored.content.value?.continueWatching?.map { it.state })
      restored.clear()
      assertNull(restored.content.value)
      assertNull(cache.home(scope = StartupCache.Scope(session = library.session)))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `a new title revision skips the old providers home and a retired store stays quiet`() = runBlocking {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val library = mockService()
      val metadata = MetadataClient(session = DataFixture.http.client)
      val old = HomeStore(library = library, metadata = metadata, titleRevision = 0, cache = cache)
      old.load()
      assertNotNull(old.content.value)

      // The provider changed: the next store must not show the old titles.
      val next = HomeStore(library = library, metadata = metadata, titleRevision = 1, cache = cache)
      next.restore()
      assertNull(next.content.value)

      // A retired store neither publishes nor saves a refresh.
      val retired = HomeStore(library = library, metadata = metadata, titleRevision = 2, cache = cache)
      retired.retire()
      retired.load(force = true)
      assertNull(retired.content.value)
      assertNull(cache.home(scope = StartupCache.Scope(session = library.session), titleRevision = 2))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `full catalog home keeps every discovery title and skips the library only cache`() = runBlocking {
    val directory = temporaryDirectory()
    try {
      val cache = StartupCache(directory = directory)
      val library = mockService()
      val metadata = MetadataClient(session = DataFixture.http.client)
      val filtered = HomeStore(library = library, metadata = metadata, cache = cache)
      filtered.load()
      val libraryRow = assertNotNull(filtered.content.value?.sections?.firstOrNull { it.id == "library:cinemeta-movie" })

      // The library-only Home saved above must not stand in for the full one.
      val full = HomeStore(library = library, metadata = metadata, cache = cache, libraryOnly = false)
      full.restore()
      assertNull(full.content.value)
      full.refresh()
      val sections = assertNotNull(full.content.value?.sections)
      assertFalse(sections.any { it.id.startsWith("library:") })
      val row = assertNotNull(sections.firstOrNull { it.id == "catalog:cinemeta-movie" })
      // The filter drops titles the recent rails already show; full rows keep them.
      assertTrue(row.items.size > libraryRow.items.size)
      assertTrue(row.items.any { it.libraryItemID == jf("movie-41") })
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `credential validation checks provider responses`() = runBlocking {
    val metadata = MetadataClient(
      preferences = MetadataPreferences(provider = MetadataProvider.tmdb, tmdbToken = "fixture-token", mdbListKey = "fixture-key"),
      session = DataFixture.http.client,
    )
    metadata.validateTMDBToken()
    metadata.validateMDBListKey()
    val invalid = TMDBClient(token = "wrong-token", session = DataFixture.http.client)
    val error = assertFailsWith<CatalogError> { invalid.validateToken() }
    assertEquals(CatalogError.RejectedCredential, error)
  }

  @Test
  fun `tmdb resolves imdb ids in rank order with adult and invalid results removed`() = runBlocking {
    val client = TMDBClient(token = "fixture-token", session = DataFixture.http.client)
    val results = client.search(kind = CatalogKind.movie, query = "a+b/c")
    assertEquals(listOf("tt40", "tt41"), results.map { it.id })
    assertEquals(listOf("Updated duplicate", "Second"), results.map { it.name })
    assertEquals(40, results.firstOrNull()?.tmdbID)
    // The row's one detail request brings the card art: the textless
    // poster (not the better voted English one) and the logo.
    assertEquals("https://image.tmdb.org/t/p/w500/plain.jpg", results.firstOrNull()?.textlessPoster)
    assertEquals("https://image.tmdb.org/t/p/original/logo.png", results.firstOrNull()?.logo)
    assertNull(results.lastOrNull()?.textlessPoster)
    // List rows carry only genre IDs, so the names come from the details.
    assertEquals(listOf("Drama", "Thriller"), results.firstOrNull()?.genres)
  }

  @Test
  fun `card artwork needs a tmdb token`() = runBlocking {
    val metadata = MetadataClient(preferences = MetadataPreferences(provider = MetadataProvider.cinemeta), session = DataFixture.http.client)
    assertFalse(metadata.findsCardArtwork)
    assertEquals(CardArtwork(), metadata.cardArtwork(CatalogTitle(id = "tt40", kind = CatalogKind.movie, name = "Base")))
  }

  @Test
  fun `card artwork falls back to the best textless backdrop`() = runBlocking {
    val metadata = MetadataClient(
      preferences = MetadataPreferences(provider = MetadataProvider.cinemeta, tmdbToken = "fixture-token"),
      session = DataFixture.http.client,
    )
    val title = CatalogTitle(id = "tt41", kind = CatalogKind.movie, name = "Second").copy(tmdbID = 41)
    val artwork = metadata.cardArtwork(title)
    // Every poster carries text, so the card crops the best voted
    // backdrop with no language.
    assertNull(artwork.textlessPoster)
    assertEquals("https://image.tmdb.org/t/p/w1280/scene-better.jpg", artwork.textlessBackdrop)
    assertEquals("https://image.tmdb.org/t/p/original/logo41.png", artwork.logo)
  }

  @Test
  fun `provider fallback and search library mapping use the store rules`() = runBlocking {
    val metadata = MetadataClient(
      preferences = MetadataPreferences(provider = MetadataProvider.tmdb, tmdbToken = "fixture-token", mdbListKey = "fixture-key"),
      session = DataFixture.http.client,
    )
    val detail = metadata.title(kind = CatalogKind.movie, imdbID = "tt40")
    assertEquals("Enriched", detail.name)
    assertEquals(8.2, detail.imdbRating)
    assertEquals(88, metadata.rottenTomatoesRating(kind = CatalogKind.movie, imdbID = "tt40"))
    val related = metadata.related(detail)
    assertEquals(listOf("tt41", "tt42", "tt43"), related.map { it.id })

    val results = metadata.searchTitles(query = "a+b/c", index = JellyfinLibraryIndex(movies = mapOf("tt40" to "jellyfin-movie")))
    assertEquals(listOf<String?>("jellyfin-movie", null), results.all.map { it.libraryItemID })
    val cinemeta = MetadataClient(session = DataFixture.http.client)
    val search = cinemeta.search(kind = CatalogKind.movie, query = "a+b/c")
    assertEquals(listOf("tt42"), search.map { it.id })
    val discovery = cinemeta.searchDiscovery(index = JellyfinLibraryIndex(movies = mapOf("tt41" to "jellyfin-41")))
    assertEquals(listOf<String?>(null, "jellyfin-41", null, null), discovery?.items?.map { it.libraryItemID })
  }

  @Test
  fun `discovery tracks the selected type and never shows the previous kind`() = runBlocking {
    val http = StubHttp { request ->
      when {
        request.path == "/3/trending/tv/week" && request.headers["Authorization"] == "Bearer fixture-token" ->
          StubResponse(200, """{"results":[{"id":51,"name":"Series"}]}""")
        request.path == "/3/tv/51" -> StubResponse(200, """{"id":51,"external_ids":{"imdb_id":"tt51"}}""")
        request.path == "/catalog/series/top.json" -> StubResponse(200, """{"metas":[{"id":"tt52","type":"series","name":"Another series"}]}""")
        else -> DataFixture.response(request)
      }
    }
    val store = SearchStore()
    store.loadDiscovery(metadata = MetadataClient(session = http.client))
    assertEquals("Popular movies", store.matchingDiscovery?.name)
    store.selectFilter(SearchFilter.series)
    assertNull(store.matchingDiscovery)
    assertTrue(store.items.isEmpty())
    val index = JellyfinLibraryIndex(series = mapOf("tt51" to "show", "tt52" to "other"))
    fun metadata(token: String) = MetadataClient(
      preferences = MetadataPreferences(provider = MetadataProvider.tmdb, tmdbToken = token), session = http.client,
    )
    store.loadDiscovery(metadata("fixture-token"), kind = store.filter.value.discoveryKind, index = index)
    assertEquals("Trending TV shows", store.matchingDiscovery?.name)
    assertEquals(listOf<String?>("show"), store.items.map { it.libraryItemID })
    assertEquals(listOf(CatalogKind.series), store.items.map { it.title.kind })
    store.loadDiscovery(metadata("wrong-token"), kind = CatalogKind.series, index = index)
    assertEquals("Popular TV shows", store.matchingDiscovery?.name)
    assertEquals(listOf<String?>("other"), store.items.map { it.libraryItemID })
    for (filter in listOf(SearchFilter.movie, SearchFilter.all)) {
      store.selectFilter(filter)
      assertEquals(CatalogKind.movie, store.filter.value.discoveryKind)
      assertTrue(store.items.isEmpty())
    }
  }

  @Test
  fun `a title with no poster picture goes last`() = runBlocking {
    val results = MetadataClient(session = DataFixture.http.client).searchTitles(query = "posters")
    // only a clear "not there" counts; a server that fails keeps its poster.
    assertEquals(listOf("Poster", "No answer", "Gone"), results.all.map { it.title.name })
    assertEquals(listOf(true, true, false), results.all.map { it.title.poster != null })
    // the title the viewer typed still leads.
    val exact = SearchResults(term = "gone", movies = results.all)
    assertEquals("Gone", exact.all.first().title.name)
  }

  @Test
  fun `search lists library matches first with the catalogs other titles`() = runBlocking {
    val metadata = MetadataClient(
      preferences = MetadataPreferences(provider = MetadataProvider.tmdb, tmdbToken = "fixture-token"),
      session = DataFixture.http.client,
    )
    val results = metadata.searchTitles(query = "a+b/c", library = mockService(), index = JellyfinLibraryIndex())
    val movies = results.items(SearchFilter.movie)
    assertEquals(listOf("tt41", jf("home"), "tt40"), movies.map { it.title.id })
    assertEquals(listOf<String?>(jf("movie"), jf("home"), null), movies.map { it.libraryItemID })
    // TMDB is the source, so the library's match keeps the catalog's card.
    assertEquals("Second", movies.firstOrNull()?.title?.name)
    assertTrue(movies[1].title.poster?.contains("/Items/${jf("home")}/Images/Primary") == true)
    assertEquals(listOf<String?>(jf("show")), results.items(SearchFilter.series).map { it.libraryItemID })
    // A title with no IMDb ID has nothing to look up in the catalog.
    assertFailsWith<CatalogError> { metadata.title(kind = CatalogKind.movie, imdbID = jf("home")) }
  }

  @Test
  fun `recent rows ask for the images their cards draw`() = runBlocking {
    val movies = mockService().loadRecentlyAdded(kind = CatalogKind.movie, libraryArtwork = true)
    assertTrue(movies.firstOrNull()?.title?.poster?.contains("/Items/${jf("movie")}/Images/Primary") == true)
  }

  private fun temporaryDirectory(): File =
    Files.createTempDirectory("navigator-data-tests").toFile()

  private fun mockService(): JellyfinService {
    val base = "https://jellyfin.example.test/instance"
    val session = StoredSession(
      server = base,
      serverName = "Fixture Jellyfin",
      userID = jf("test-user"),
      userName = "Fixture",
      accessToken = "fixture-token",
      deviceID = "fixture-device",
    )
    return JellyfinService(
      session = session,
      clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "1", deviceName = "Tests"),
      http = DataFixture.http.client,
    )
  }
}

/** The server and providers these tests talk to. [HomeLoadTests] puts its own timing on it. */
internal object DataFixture {
  val http = StubHttp { request -> response(request) }

  private fun jellyfin(json: String, items: Boolean = true): String =
    if (items) JellyfinSdkFixtures.complete(json, BaseItemDtoQueryResult.serializer()) else json

  private fun userData(json: String): String = JellyfinSdkFixtures.complete(json, UserItemDataDto.serializer())

  fun response(request: StubRequest): StubResponse {
    fun value(key: String): String? = request.query(key)?.let(::undashed)
    val path = undashed(request.path)
    val method = request.method
    val (status, body) = when (request.url.host) {
      "jellyfin.example.test" -> {
        if (value("userId") != jf("test-user") || !path.startsWith("/instance/")) return StubResponse(422, "{}")
        val route = path.removePrefix("/instance")
        when {
          method == "POST" && route == "/UserPlayedItems/${jf("movie")}" -> 200 to userData("""{"Key":"movie","Played":true}""")
          method == "DELETE" && route == "/UserPlayedItems/${jf("movie")}" -> 200 to userData("""{"Key":"movie","Played":false}""")
          method == "POST" && route == "/UserFavoriteItems/${jf("movie")}" -> 200 to userData("""{"Key":"movie","IsFavorite":true}""")
          method == "DELETE" && route == "/UserFavoriteItems/${jf("movie")}" -> 200 to userData("""{"Key":"movie","IsFavorite":false}""")
          method == "POST" && route == "/UserItems/${jf("movie")}/Rating" -> {
            val likes = value("likes")
            if (likes == null || likes !in listOf("true", "false")) return StubResponse(422, "{}")
            200 to userData("""{"Key":"movie","Likes":$likes}""")
          }
          method == "DELETE" && route == "/UserItems/${jf("movie")}/Rating" -> 200 to userData("""{"Key":"movie"}""")
          method == "POST" && (route == "/UserItems/${jf("movie")}/UserData" || route == "/UserItems/${jf("episode")}/UserData") -> {
            if (!resumeResetBody(request)) return StubResponse(422, "{}")
            200 to userData("""{"Key":"updated","PlaybackPositionTicks":0}""")
          }
          method == "GET" && route == "/Shows/${jf("show")}/Seasons" && value("enableUserData") == "true" ->
            200 to jellyfin("""{"Items":[{"Id":"${jf("season")}","Type":"Season","IndexNumber":2},{"Id":"${jf("specials")}","Type":"Season","IndexNumber":0}]}""")
          method == "GET" && route == "/Shows/${jf("show")}/Episodes" && value("season") == "2" && value("enableUserData") == "true" ->
            200 to jellyfin(episodeResult)
          method == "GET" && route == "/Shows/NextUp" && value("seriesId") == jf("show") && value("limit") == "1" ->
            200 to jellyfin(episodeResult)
          method == "GET" && route == "/Items" && value("anyProviderIdEquals") == "imdb.tt500" ->
            200 to jellyfin("""{"Items":[{"Id":"${jf("show")}","Type":"Series","ProviderIds":{"Imdb":"tt500"}}]}""")
          method == "GET" && route == "/Items" && value("anyProviderIdEquals") == "imdb.tt601" -> 422 to "{}"
          method == "GET" && route == "/Items" && value("anyProviderIdEquals") == "imdb.tt600" ->
            200 to jellyfin("""{"Items":[{"Id":"${jf("popular")}","Type":"Movie","ProviderIds":{"Imdb":"tt1"}},{"Id":"${jf("popular-2")}","Type":"Movie","ProviderIds":{"Imdb":"tt2"}}]}""")
          method == "GET" && route == "/Items" && value("anyProviderIdEquals") == "imdb.tt602" -> 200 to jellyfin("""{"Items":[]}""")
          method == "GET" && route == "/Items" && value("searchTerm") == "tt600" ->
            200 to jellyfin("""{"Items":[{"Id":"${jf("ignored-filter")}","Type":"Movie","ProviderIds":{"Imdb":"tt600"}}]}""")
          method == "GET" && route == "/Items" && value("searchTerm") == "tt601" ->
            200 to jellyfin("""{"Items":[{"Id":"${jf("popular")}","Type":"Movie","ProviderIds":{"Imdb":"tt1"}}]}""")
          method == "GET" && route == "/Items" && value("searchTerm") == "tt602" -> 422 to "{}"
          method == "GET" && route == "/Items" && value("searchTerm") == "a+b/c" && value("enableImages") == "true" ->
            200 to jellyfin(
              """{"Items":[{"Id":"${jf("movie")}","Type":"Movie","Name":"Movie","ProviderIds":{"Imdb":"tt41"}},{"Id":"${jf("home")}","Type":"Movie","Name":"Home video","ImageTags":{"Primary":"p"}},{"Id":"${jf("show")}","Type":"Series","Name":"Show","ProviderIds":{"Imdb":"tt500"}}]}""",
            )
          method == "GET" && route == "/Items" && value("limit") == "24" && value("sortBy") == "DateCreated" ->
            when (value("includeItemTypes")) {
              // Cards draw the server's image tags, which the server leaves out unless asked.
              // The Home hero needs a backdrop, so both rows carry one.
              "Movie" -> {
                val tags = if (value("enableImages") == "true") ""","ImageTags":{"Primary":"p"},"BackdropImageTags":["b"]""" else ""
                200 to jellyfin("""{"Items":[{"Id":"${jf("movie")}","Type":"Movie","Name":"Movie","ProviderIds":{"Imdb":"tt40"}$tags}]}""")
              }
              "Series" -> {
                val tags = if (value("enableImages") == "true") ""","ImageTags":{"Primary":"p"},"BackdropImageTags":["b"]""" else ""
                200 to jellyfin("""{"Items":[{"Id":"${jf("show")}","Type":"Series","Name":"Show","ProviderIds":{"Imdb":"tt500"}$tags}]}""")
              }
              else -> 422 to "{}"
            }
          method == "GET" && route == "/Items" && value("recursive") == "true" && value("enableUserData") == "false" ->
            200 to jellyfin(libraryIndexResult)
          method == "GET" && route == "/UserItems/Resume" -> 404 to "{}"
          method == "GET" && route == "/Users/${jf("test-user")}/Items/Resume" ->
            200 to jellyfin("""{"Items":[{"Id":"${jf("movie")}","Type":"Movie","Name":"Movie","ProviderIds":{"Imdb":"tt40"},"UserData":{"Key":"movie","PlaybackPositionTicks":300000000}}]}""")
          method == "GET" && route == "/Shows/NextUp" && value("enableResumable") == "false" ->
            200 to jellyfin(episodeResult)
          method == "GET" && route == "/Items/${jf("episode")}/PlaybackInfo" ->
            200 to JellyfinSdkFixtures.complete(
              """{"MediaSources":[{"Id":"source-a","Name":"4K"},{"Id":"source-b","Name":"1080p"}]}""",
              PlaybackInfoResponse.serializer(),
            )
          else -> 422 to "{}"
        }
      }
      "api.themoviedb.org" -> {
        if (request.headers["Authorization"] != "Bearer fixture-token") return StubResponse(401, "{}")
        when {
          path == "/3/authentication" -> 200 to """{"success":true}"""
          path == "/3/search/movie" && value("query") == "a+b/c" && value("include_adult") == "false" ->
            200 to """{"results":[{"id":40,"title":"First"},{"id":43,"title":"Adult","adult":true},{"id":41,"title":"Second"},{"id":40,"title":"Updated duplicate"},{"id":42,"title":"No match"}]}"""
          path == "/3/search/tv" && value("query") == "a+b/c" -> 200 to """{"results":[]}"""
          path == "/3/movie/40" && value("append_to_response") == "external_ids,images" ->
            200 to """{"id":40,"genres":[{"id":18,"name":"Drama"},{"id":53,"name":"Thriller"}],"external_ids":{"imdb_id":"tt40"},"images":{"posters":[{"file_path":"/titled.jpg","iso_639_1":"en","vote_average":9},{"file_path":"/plain.jpg","iso_639_1":null,"vote_average":5}],"logos":[{"file_path":"/logo.png","iso_639_1":"en"}]}}"""
          path == "/3/movie/41" && value("append_to_response") == "external_ids,images" ->
            200 to """{"id":41,"external_ids":{"imdb_id":"tt41"}}"""
          path == "/3/movie/42" && value("append_to_response") == "external_ids,images" ->
            200 to """{"id":99,"external_ids":{"imdb_id":"tt42"}}"""
          path == "/3/find/tt40" && value("external_source") == "imdb_id" -> 200 to """{"movie_results":[{"id":40}]}"""
          path == "/3/movie/40" && value("append_to_response") == "credits,images,external_ids,release_dates" ->
            200 to """{"id":40,"title":"Enriched","external_ids":{"imdb_id":"tt40"}}"""
          path == "/3/movie/40/recommendations" -> 503 to "{}"
          path == "/3/movie/41/images" && value("include_image_language") == "en,null" ->
            200 to """{"id":41,"posters":[{"file_path":"/titled.jpg","iso_639_1":"en"}],"backdrops":[{"file_path":"/scene-en.jpg","iso_639_1":"en","vote_average":9},{"file_path":"/scene.jpg","iso_639_1":null,"vote_average":4},{"file_path":"/scene-better.jpg","iso_639_1":null,"vote_average":6}],"logos":[{"file_path":"/logo41.png","iso_639_1":"en"}]}"""
          else -> 422 to "{}"
        }
      }
      "v3-cinemeta.strem.io" -> {
        if (request.headers["Authorization"] != null) return StubResponse(422, "{}")
        when (path) {
          "/meta/movie/tt40.json" -> 200 to """{"meta":{"id":"tt40","type":"movie","name":"Base","imdbRating":"8.2"}}"""
          "/catalog/movie/top.json" ->
            200 to """{"metas":[{"id":"tt40","type":"movie","name":"Current"},{"id":"tt41","type":"movie","name":"Next"},{"id":"tt42","type":"movie","name":"Another"},{"id":"tt43","type":"movie","name":"Fourth"}]}"""
          "/catalog/movie/top/search=a%2Bb%2Fc.json" -> 200 to """{"metas":[{"id":"tt42","type":"movie","name":"Another"}]}"""
          "/catalog/movie/top/search=posters.json" ->
            200 to """{"metas":[{"id":"tt1","type":"movie","name":"Gone","poster":"https://images.metahub.space/poster/small/tt1/img"},{"id":"tt2","type":"movie","name":"Poster","poster":"https://images.metahub.space/poster/small/tt2/img"},{"id":"tt3","type":"movie","name":"No answer","poster":"https://images.metahub.space/poster/small/tt3/img"}]}"""
          else -> 422 to "{}"
        }
      }
      "images.metahub.space" ->
        when {
          method != "HEAD" -> 422 to "{}"
          "tt1" in path -> 404 to ""
          "tt2" in path -> 200 to ""
          else -> 503 to ""
        }
      "cinemeta-catalogs.strem.io" -> 503 to "{}"
      "api.mdblist.com" -> {
        if (value("apikey") != "fixture-key") return StubResponse(422, "{}")
        when (path) {
          "/user" -> 200 to """{"user":"fixture"}"""
          "/imdb/movie/tt40" -> 200 to """{"type":"movie","ids":{"imdb":"tt40"},"ratings":[{"source":"tomatoes","value":88}]}"""
          else -> 422 to "{}"
        }
      }
      else -> 422 to "{}"
    }
    return StubResponse(status, body, mapOf("Content-Type" to "application/json"))
  }

  private val episodeResult: String
    get() = """{"Items":[{"Id":"${jf("episode")}","Type":"Episode","Name":"Double","SeriesId":"${jf("show")}","SeriesName":"Show","ParentIndexNumber":2,"IndexNumber":1,"IndexNumberEnd":2}]}"""

  private val libraryIndexResult = """
    {"Items":[
      {"Id":"${jf("movie")}","Type":"Movie","ProviderIds":{"Imdb":"tt40"}},
      {"Id":"${jf("movie-41")}","Type":"Movie","ProviderIds":{"Imdb":"tt41"}},
      {"Id":"${jf("movie-42")}","Type":"Movie","ProviderIds":{"Imdb":"tt42"}},
      {"Id":"${jf("movie-43")}","Type":"Movie","ProviderIds":{"Imdb":"tt43"}},
      {"Id":"${jf("show")}","Type":"Series","ProviderIds":{"Imdb":"tt500"}}
    ]}
  """.trimIndent()

  private fun resumeResetBody(request: StubRequest): Boolean {
    val json = request.body?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return false
    val ints = json.mapValues { (_, value) -> runCatching { value.jsonPrimitive.intOrNull }.getOrNull() }
    return ints == mapOf("PlaybackPositionTicks" to 0)
  }
}
