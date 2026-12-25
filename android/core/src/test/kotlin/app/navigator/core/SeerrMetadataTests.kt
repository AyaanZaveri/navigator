package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Seerr stands in for TMDB. The bodies are cut down from a real Seerr 3 server. */
class SeerrMetadataTests {
  private val dune = """{"id":438631,"adult":false,"title":"Dune","releaseDate":"2021-09-15","overview":"Paul Atreides","imdbId":"tt1160419","runtime":155,
    "posterPath":"/poster.jpg","backdropPath":"/backdrop.jpg","voteAverage":7.8,"voteCount":16396,"genres":[{"id":878,"name":"Science Fiction"}],
    "releases":{"results":[{"iso_3166_1":"US","release_dates":[{"certification":"PG-13","type":3}]}]},
    "credits":{"cast":[{"id":1190668,"name":"Timothée Chalamet","character":"Paul Atreides","profilePath":"/face.jpg"}],
    "crew":[{"id":137427,"name":"Denis Villeneuve","job":"Director","profilePath":null}]},
    "collection":{"id":726871,"name":"Dune Collection"},"externalIds":{"imdbId":"tt1160419"},"mediaInfo":{"status":5,"title":"Not metadata"}}"""
  private val partTwo = """{"id":693134,"title":"Dune: Part Two","releaseDate":"2024-02-27","imdbId":"tt15239678","externalIds":{"imdbId":"tt15239678"},"genres":[]}"""
  private val show = """{"id":1399,"name":"Game of Thrones","firstAirDate":"2011-04-17","episodeRunTime":[],"externalIds":{"imdbId":"tt0944947"},
    "createdBy":[{"id":9813,"name":"David Benioff","profile_path":"/benioff.jpg"}],"networks":[{"id":49,"name":"HBO","logoPath":"/hbo.png"}],
    "contentRatings":{"results":[{"iso_3166_1":"US","rating":"TV-MA"}]},
    "credits":{"cast":[{"id":22970,"name":"Peter Dinklage","character":"Tyrion Lannister","profilePath":"/dinklage.jpg"}],"crew":[]}}"""
  private val search = """{"page":1,"totalPages":1,"totalResults":3,"results":[
    {"id":438631,"mediaType":"movie","title":"Dune","releaseDate":"2021-09-15","posterPath":"/poster.jpg","genreIds":[878]},
    {"id":1399,"mediaType":"tv","name":"Game of Thrones","firstAirDate":"2011-04-17","posterPath":"/show.jpg"},
    {"id":5,"mediaType":"person","name":"Someone"}]}"""

  private fun answer(request: StubRequest): StubResponse? = when (request.path) {
    "/api/v1/search", "/api/v1/discover/trending" -> StubResponse(body = search)
    "/api/v1/movie/438631" -> StubResponse(body = dune)
    "/api/v1/movie/693134" -> StubResponse(body = partTwo)
    "/api/v1/movie/438631/recommendations" ->
      StubResponse(body = """{"results":[{"id":693134,"mediaType":"movie","title":"Dune: Part Two","releaseDate":"2024-02-27"}]}""")
    "/api/v1/collection/726871" ->
      StubResponse(body = """{"id":726871,"name":"Dune Collection","parts":[{"id":693134,"mediaType":"movie","title":"Dune: Part Two","releaseDate":"2024-02-27","backdropPath":"/two.jpg"},{"id":438631,"mediaType":"movie","title":"Dune"}]}""")
    "/api/v1/tv/1399" -> StubResponse(body = show)
    "/api/v1/tv/1399/season/1" ->
      StubResponse(body = """{"seasonNumber":1,"episodes":[{"id":63056,"seasonNumber":1,"episodeNumber":1,"name":"Winter Is Coming","voteAverage":8.2,"voteCount":562,"stillPath":"https://image.tmdb.org/t/p/original//still.jpg"}]}""")
    else -> null
  }

  private val session = SeerrSession("http://seerr.test", SeerrMethod.key, "key", userId = 1, userName = "admin", permissions = 2)

  private fun client(http: StubHttp, provider: MetadataProvider = MetadataProvider.jellyfin) =
    MetadataClient(preferences = MetadataPreferences(provider), session = http.client, seerr = session)

  @Test
  fun `a movie reads its text artwork and credits from seerr`() = runTest {
    val http = StubHttp(::answer)
    val title = client(http).title(CatalogKind.movie, "tt1160419")
    assertEquals("Dune", title.name)
    assertEquals(438631, title.tmdbID)
    assertEquals(2021, title.year)
    assertEquals("155 min", title.runtimeLabel)
    assertEquals("PG-13", title.certification)
    assertEquals(listOf("Science Fiction"), title.genres)
    assertEquals("https://image.tmdb.org/t/p/w500/poster.jpg", title.poster)
    assertEquals("https://image.tmdb.org/t/p/w1280/backdrop.jpg", title.backdrop)
    assertEquals(listOf("Timothée Chalamet", "Denis Villeneuve"), title.people?.map { it.name })
    assertEquals("https://image.tmdb.org/t/p/w185/face.jpg", title.people?.first()?.publicImage)
    // the lookup is encoded, because seerr answers 400 to a bare colon
    val lookup = http.requests.first { it.url.host == "seerr.test" }
    assertEquals("query=imdb%3Att1160419", lookup.url.encodedQuery)
    assertEquals("key", lookup.headers["X-Api-Key"])
  }

  @Test
  fun `a show reads its networks creators and cast`() = runTest {
    val metadata = client(StubHttp(::answer))
    val title = metadata.title(CatalogKind.series, "tt0944947")
    assertEquals("TV-MA", title.certification)
    assertEquals("https://image.tmdb.org/t/p/w300/hbo.png", title.networks?.first()?.logo)
    assertTrue(title.people.orEmpty().any { it.name == "David Benioff" && it.credit == "Creator" })
    assertEquals(listOf<String?>("Tyrion Lannister"), metadata.seriesCast(1399).map { it.role })
    assertEquals(8.2, metadata.seasonFacts(1399, 1)[1]?.rating)
  }

  @Test
  fun `search splits seerrs mixed results by kind`() = runTest {
    val http = StubHttp(::answer)
    val metadata = client(http)
    assertEquals(listOf("tt1160419"), metadata.search(CatalogKind.movie, "imdb:dune & co").map { it.id })
    assertEquals(listOf("tt0944947"), metadata.search(CatalogKind.series, "thrones").map { it.id })
    // a typed prefix is a word to search for, not one of seerr's lookups
    assertEquals("language=en-US&page=1&query=imdb%20dune%20%26%20co", http.requests.first().url.encodedQuery)
  }

  @Test
  fun `related titles the collection and trending come from seerr`() = runTest {
    val http = StubHttp(::answer)
    val metadata = client(http)
    val dune = CatalogTitle(id = "tt1160419", kind = CatalogKind.movie, name = "Dune", tmdbID = 438631)
    assertEquals(listOf("tt15239678"), metadata.related(dune).map { it.id })
    val collection = assertNotNull(metadata.movieCollection(dune))
    assertEquals("Dune Collection", collection.name)
    assertEquals(listOf("Dune: Part Two"), collection.parts.map { it.title.name })
    assertEquals(listOf("tt1160419"), metadata.searchDiscovery()?.items?.map { it.title.id })
    // seerr has no image lists, so nothing asks for them
    assertTrue(http.requests.none { it.path.endsWith("/images") })
  }

  @Test
  fun `cinemeta answers when seerr does not or was not chosen`() = runTest {
    fun cinemeta(request: StubRequest): StubResponse? = when {
      request.url.host == "seerr.test" -> null
      "/meta/" in request.path -> StubResponse(body = """{"meta":{"id":"tt1160419","type":"movie","name":"Dune from Cinemeta"}}""")
      else -> StubResponse(body = """{"metas":[{"id":"tt1160419","type":"movie","name":"Dune from Cinemeta"}]}""")
    }
    val expired = client(StubHttp { cinemeta(it) ?: StubResponse(403, """{"message":"You do not have permission"}""") })
    assertEquals(listOf("Dune from Cinemeta"), expired.search(CatalogKind.movie, "dune").map { it.name })
    assertEquals("Dune from Cinemeta", expired.title(CatalogKind.movie, "tt1160419").name)

    val working = StubHttp { cinemeta(it) ?: answer(it) }
    assertEquals("Dune from Cinemeta", client(working, MetadataProvider.cinemeta).title(CatalogKind.movie, "tt1160419").name)
    assertTrue(working.requests.none { it.url.host == "seerr.test" })
  }

  @Test
  fun `a server that does not answer is left alone for a while`() = runTest {
    val server = session.copy(server = "http://asleep.test")
    val offline = StubHttp { throw java.io.IOException("timed out") }
    assertFailsWith<CatalogError.Unavailable> { SeerrMetadata(server, SeerrClient(offline.client)).json("movie/438631", emptyMap(), timeout = 1.0) }
    // it answers again, but the next titles do not wait to find out
    val back = StubHttp(::answer)
    assertFailsWith<CatalogError.Unavailable> { SeerrMetadata(server, SeerrClient(back.client)).json("movie/438631", emptyMap(), timeout = 1.0) }
    assertTrue(back.requests.isEmpty())
  }

  @Test
  fun `seerr is not asked for what it does not have`() {
    assertNull(SeerrMetadata.route("movie/1/images", emptyMap()))
    assertNull(SeerrMetadata.route("discover/movie", emptyMap()))
    assertNull(SeerrMetadata.route("movie/top_rated", emptyMap()))
    assertNull(SeerrMetadata.route("authentication", emptyMap()))
    // seerr answers 400 to a parameter it does not list
    val details = SeerrMetadata.route("movie/1", mapOf("language" to "en-US", "append_to_response" to "images"))
    assertEquals(mapOf("language" to "en-US"), details?.query)
    assertEquals(emptyMap(), SeerrMetadata.route("trending/movie/week", mapOf("include_adult" to "false"))?.query)
  }

  @Test
  fun `an episode still keeps only its file path`() {
    val row = SeerrMetadata.tmdb(
      ProviderJSON.decode("""{"stillPath":"https://image.tmdb.org/t/p/original//still.jpg","posterPath":"/poster.jpg","iso_3166_1":"US"}"""),
    )
    assertEquals("/still.jpg", row["still_path"]?.text)
    assertEquals("/poster.jpg", row["poster_path"]?.text)
    assertEquals("US", row["iso_3166_1"]?.text)
  }

  @Test
  fun `connecting seerr starts new title caches once`() = runTest {
    val store = InMemorySecureStore()
    var reloads = 0
    val settings = MetadataSettings(store = store).apply { onTitleRevisionChange = { reloads += 1 } }
    settings.restore()
    settings.useSeerr(session)
    assertEquals(1, settings.titleRevision.value)
    assertEquals(1, reloads)

    // the next launch knows the server, even when seerr connects before the settings open
    val relaunched = MetadataSettings(store = store).apply { onTitleRevisionChange = { reloads += 1 } }
    relaunched.useSeerr(session)
    relaunched.restore()
    assertEquals(1, relaunched.titleRevision.value)
    assertEquals(1, reloads)

    // a chosen provider keeps its caches, because seerr supplies nothing to it
    relaunched.save(MetadataPreferences(MetadataProvider.cinemeta))
    relaunched.useSeerr(null)
    assertEquals(2, relaunched.titleRevision.value)
  }
}
