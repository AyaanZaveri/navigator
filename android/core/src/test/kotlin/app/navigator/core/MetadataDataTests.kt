package app.navigator.core

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Test

class MetadataDataTests {
  @Test
  fun `cinemeta catalog validates artwork and keeps provider order`() {
    val data = provider(
      """
      {"metas":[
        {"id":"tt123","type":"movie","name":" Example ","year":"2024–2025","contentRating":{"value":"PG"},"imdbRating":"8.34","released":"2024-02-29","background":"https://images.metahub.space/background/medium/tt123/img","poster":"https://user:password@example.test/poster.jpg","genres":[" One ","Two","Three","Four","Five"]},
        {"id":"tt123","type":"movie","name":"Duplicate"},
        {"id":"bad","type":"movie","name":"Invalid"},
        {"id":"tt124","type":"series","name":"Wrong type"},
        {"id":"tt125","type":"movie","name":"Next","imdbRating":11}
      ]}
      """.trimIndent(),
    )
    val parsed = CinemetaClient.parseCatalog(data, kind = CatalogKind.movie, limit = 20)
    assertEquals(listOf("tt123", "tt125"), parsed.map { it.id })
    val first = assertNotNull(parsed.firstOrNull())
    assertEquals("Example", first.name)
    assertEquals(2024, first.year)
    assertEquals("PG", first.certification)
    assertEquals("8.3", first.imdbRatingLabel)
    assertEquals(listOf("One", "Two", "Three", "Four"), first.genres)
    assertNull(first.poster)
    assertNull(parsed.lastOrNull()?.imdbRating)
    val section = CatalogSection(id = "cinemeta-movie", name = "Popular movies", items = parsed.map { CatalogEntry(title = it) })
    val featured = MetadataClient.cinemetaFeatured(listOf(section), today = "2024-03-01")
    assertEquals(listOf("tt123"), featured.map { it.title.id })
    assertEquals("https://images.metahub.space/logo/medium/tt123/img", featured.firstOrNull()?.title?.logo)
    assertFalse(hasPremiered("2023-02-29", today = "2024-03-01"))
    assertFalse(hasPremiered("2024", today = "2024-03-01"))
    assertFalse(hasPremiered("2024-03-02", today = "2024-03-01"))
  }

  @Test
  fun `cinemeta series groups specials and deduplicates episodes and networks`() {
    val data = provider(
      """
      {"id":"tt200","type":"series","name":"Show","moviedb_id":123,"networks":[{"id":10,"name":"HBO","logo":"https://image.tmdb.org/t/p/w300/logo.png"},"hbo"," BBC One "],"videos":[{"season":2,"episode":3,"name":"Third"},{"season":0,"episode":1,"runtime":55,"rating":"7.5","thumbnail":"https://episodes.metahub.space/tt200/0/1/w500.jpg"},{"season":2,"episode":3,"name":"Duplicate"},{"season":2,"episode":0}]}
      """.trimIndent(),
    )
    val title = assertNotNull(CinemetaClient.parseTitle(data, kind = CatalogKind.series))
    assertEquals(123, title.tmdbID)
    assertEquals(listOf("Specials", "Season 2"), title.seasons?.map { it.name })
    assertEquals(listOf<Int?>(1, 1), title.seasons?.map { it.episodeCount })
    assertEquals(listOf("Episode 1", "Third"), title.episodes?.map { it.name })
    assertEquals("55 min", title.episodes?.firstOrNull()?.runtimeLabel)
    val enriched = title.episodes?.firstOrNull()?.applying(EpisodeMetadata(runtimeMinutes = 53, rating = 8.1))
    assertEquals("53 min", enriched?.runtimeLabel)
    assertEquals(8.1, enriched?.rating)
    assertEquals(CatalogEpisode.RatingSource.tmdb, enriched?.ratingSource)
    assertEquals(7.5, title.episodes?.firstOrNull()?.rating)
    assertEquals(listOf("HBO", "BBC One"), title.networks?.map { it.name })
    assertEquals("logo.png", title.networks?.firstOrNull()?.logo?.lastPathComponent)
  }

  @Test
  fun `tmdb enrichment retains cinemeta rating and missing fields`() {
    val cinemeta = provider(
      """
      {"id":"tt123","type":"movie","name":"Cinemeta title","description":"Public synopsis","imdbRating":"8.1","poster":"https://images.metahub.space/poster/small/tt123/img"}
      """.trimIndent(),
    )
    val details = provider(
      """
      {"id":7,"title":"TMDB title","runtime":98,"release_date":"2024-01-01","images":{"logos":[{"iso_639_1":null,"file_path":"/neutral.png"},{"iso_639_1":"en","file_path":"/english.svg"}],"backdrops":[{"file_path":"/unknown.jpg","vote_average":10},{"iso_639_1":"en","file_path":"/title.jpg","vote_average":9},{"iso_639_1":null,"file_path":"/lower.jpg","vote_average":5},{"iso_639_1":null,"file_path":"/textless.jpg","vote_average":8}]},"release_dates":{"results":[{"iso_3166_1":"US","release_dates":[{"type":4,"certification":"PG"},{"type":3,"certification":"PG-13"}]}]},"credits":{"cast":[{"id":3,"name":"Actor","character":"Lead","profile_path":"/face.jpg"},{"id":3,"name":"Duplicate"}],"crew":[{"id":5,"name":"Director","job":"Director"}]},"vote_average":9.7}
      """.trimIndent(),
    )
    val merged = assertNotNull(
      CatalogTitle.merge(
        CinemetaClient.parseTitle(cinemeta, kind = CatalogKind.movie),
        TMDBClient.parseTitle(details, kind = CatalogKind.movie, imdbID = "tt123"),
      ),
    )
    assertEquals("TMDB title", merged.name)
    assertEquals(8.1, merged.imdbRating)
    assertEquals("Public synopsis", merged.overview)
    assertEquals("images.metahub.space", merged.poster?.toHttpUrl()?.host)
    assertEquals("PG-13", merged.certification)
    assertEquals("98 min", merged.runtimeLabel)
    assertEquals("neutral.png", merged.logo?.lastPathComponent)
    assertEquals("textless.jpg", merged.textlessBackdrop?.lastPathComponent)
    assertEquals(listOf("Actor", "Director"), merged.people?.map { it.name })
    assertEquals("face.jpg", merged.people?.firstOrNull()?.publicImage?.lastPathComponent)
  }

  @Test
  fun `aggregate cast keeps roles images and name fallbacks`() {
    val aggregate = TitlePerson(id = "1", name = "Alex", role = "First / Second")
    val regular = TitlePerson(id = "1", name = "Alex", role = "Third", publicImage = "https://example.test/alex.png")
    val cast = TitlePerson.mergeCast(aggregate = listOf(aggregate), regular = listOf(regular), names = listOf(" alex ", "Jamie", "Jamie"))
    assertEquals(listOf("Alex", "Jamie"), cast.map { it.name })
    assertEquals("First / Second", cast[0].role)
    assertEquals(regular.publicImage, cast[0].publicImage)
  }

  @Test
  fun `season facts skip wrong season and unrated episodes`() {
    val facts = TMDBClient.parseSeasonFacts(
      provider(
        """
        {"season_number":0,"episodes":[{"season_number":0,"episode_number":1,"runtime":44,"vote_count":0,"vote_average":6},{"season_number":0,"episode_number":2,"vote_count":8,"vote_average":7.8},{"season_number":1,"episode_number":3,"runtime":40}]}
        """.trimIndent(),
      ),
      season = 0,
    )
    assertEquals("44 min", facts[1]?.runtimeLabel)
    assertNull(facts[1]?.rating)
    assertEquals(7.8, facts[2]?.rating)
    assertNull(facts[3])
  }

  @Test
  fun `titles one letter off go last`() {
    fun titles(vararg names: String, poster: String? = "https://example.com/p.jpg", year: Int? = 2020) =
      names.map { CatalogEntry(CatalogTitle(id = it, kind = CatalogKind.movie, name = it, poster = poster, year = year)) }
    fun order(term: String, vararg names: String) = SearchResults(term = term, movies = titles(*names)).all.map { it.title.name }
    assertEquals(
      listOf("Winning Time: The Rise of the Lakers Dynasty", "Laker Girls", "Access Sportsnet: Los Angeles", "Takers", "The Lakes"),
      order("lakers", "Takers", "Winning Time: The Rise of the Lakers Dynasty", "The Lakes", "Access Sportsnet: Los Angeles", "Laker Girls"),
    )
    // the German names of these have "Spur" in them.
    assertEquals(listOf("The Naked Spur", "Black Spurs", "Zodiac", "Evil"), order("spurs", "Zodiac", "Evil", "The Naked Spur", "Black Spurs"))
    // a typing mistake, a name in another language and a name with a hyphen keep the catalog's order.
    assertEquals(listOf("Inception", "Interception"), order("incepton", "Inception", "Interception"))
    assertEquals(listOf("Money Heist", "La Casa de Papel: The Story"), order("la casa de papel", "Money Heist", "La Casa de Papel: The Story"))
    assertEquals(listOf("Spider-Man: No Way Home", "Spiderman Fan Film"), order("spiderman", "Spider-Man: No Way Home", "Spiderman Fan Film"))
    assertEquals(listOf("Alien", "Aliens in the Attic"), order("aliens", "Alien", "Aliens in the Attic"))

    assertTrue(SearchResults(term = "dune part two", movies = titles("Dune: Part Two")).hasNamesake)
    assertFalse(SearchResults(term = "dune", movies = titles("Dune: Part Two")).hasNamesake)
    assertFalse(SearchResults(term = "").hasNamesake)
    // a film that nobody has a poster or a year of does not move tonight's game down.
    assertFalse(SearchResults(term = "red wings", movies = titles("Red Wings", poster = null) + titles("Red Wings", year = null)).hasNamesake)
  }

  @Test
  fun `search lists library titles first and sorts exact compatibility normalized titles first`() {
    val index = JellyfinLibraryIndex(movies = mapOf("tt1" to jf("movie")), series = mapOf("tt3" to jf("show")))
    val movies = listOf(CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "Zulu"), CatalogTitle(id = "tt2", kind = CatalogKind.movie, name = "Ｆ１"))
    val series = listOf(CatalogTitle(id = "tt3", kind = CatalogKind.series, name = "F1"), CatalogTitle(id = "tt4", kind = CatalogKind.series, name = "Later"))
    val result = SearchResults(term = " f1 ", movies = movies.map(index::entry), series = series.map(index::entry))
    assertEquals(listOf("tt3", "tt2", "tt1", "tt4"), result.all.map { it.title.id })
    assertEquals(listOf(jf("show"), null, jf("movie"), null), result.all.map { it.libraryItemID })
    assertEquals(listOf("tt2", "tt1"), result.items(SearchFilter.movie).map { it.title.id })
    assertTrue(result.movieCount == 2 && result.seriesCount == 2)
  }

  @Test
  fun `settings normalize secrets and default to cinemeta without tmdb token`() {
    assertEquals(MetadataProvider.cinemeta, MetadataPreferences(provider = MetadataProvider.tmdb, tmdbToken = " \n ").provider)
    val settings = MetadataPreferences(provider = MetadataProvider.cinemeta, tmdbToken = " token ", mdbListKey = " key\n")
    assertEquals(MetadataProvider.cinemeta, settings.provider)
    assertEquals("token", settings.tmdbToken)
    assertEquals("key", settings.mdbListKey)
    val error = assertFailsWith<CatalogError> { validateCredential("invalid token") }
    assertEquals(CatalogError.InvalidCredential, error)
  }

  @Test
  fun `jellyfin is the default source and keeps without a tmdb token`() {
    assertEquals(MetadataProvider.jellyfin, MetadataPreferences().provider)
    assertTrue(MetadataPreferences().usesLibraryMetadata)
    assertEquals(MetadataProvider.jellyfin, MetadataPreferences(provider = MetadataProvider.jellyfin, tmdbToken = null).provider)
    assertFalse(MetadataPreferences(provider = MetadataProvider.tmdb, tmdbToken = "token").usesLibraryMetadata)
    assertTrue(MetadataClient(preferences = MetadataPreferences(provider = MetadataProvider.jellyfin)).usesLibraryMetadata)
    assertFalse(MetadataClient(preferences = MetadataPreferences(provider = MetadataProvider.cinemeta)).usesLibraryMetadata)
  }

  @Test
  fun `credential errors name the provider as mobile does`() {
    val tmdb = MetadataSettings.CredentialError.Provider.tmdb
    val mdbList = MetadataSettings.CredentialError.Provider.mdbList
    fun failure(provider: MetadataSettings.CredentialError.Provider, error: Throwable) =
      MetadataSettings.CredentialError(provider, error)
    assertEquals("TMDB did not accept this read access token.", failure(tmdb, CatalogError.RejectedCredential).errorDescription)
    assertEquals("MDBList did not accept this API key.", failure(mdbList, CatalogError.RejectedCredential).errorDescription)
    assertEquals("Enter your TMDB read access token.", failure(tmdb, CatalogError.InvalidCredential).errorDescription)
    // URLError(.notConnectedToInternet) arrives from okhttp as an UnknownHostException.
    assertEquals("Could not reach MDBList. Check your connection and try again.", failure(mdbList, UnknownHostException()).errorDescription)
    // URLError(.timedOut) arrives from okhttp as a SocketTimeoutException.
    assertEquals("TMDB request timed out. Try again.", failure(tmdb, SocketTimeoutException()).errorDescription)
    assertEquals("TMDB could not complete this request. Try again.", failure(tmdb, CatalogError.HttpStatus(500)).errorDescription)
  }

  @Test
  fun `catalog title fills the library title page shapes`() {
    fun episode(season: Int, number: Int): CatalogEpisode =
      CatalogEpisode(
        id = "tt1:$season:$number", coordinates = assertNotNull(EpisodeCoordinates(season = season, episode = number)),
        name = "E$number", overview = null, thumbnail = null, releaseDate = "2025-11-08",
        runtimeLabel = null, imdbRating = null, rating = null, ratingSource = null,
      )
    val title = CatalogTitle(id = "tt1234567", kind = CatalogKind.series, name = "Show").copy(
      imdbRating = 8.1,
      certification = "TV-MA",
      episodes = listOf(episode(2, 1), episode(1, 2), episode(1, 1), episode(1, 1)),
    )
    val details = TitleDetails(catalog = title, item = MediaItem(id = title.id, kind = MediaKind.series, name = title.name))
    assertEquals("tt1234567", details.imdbID)
    assertEquals(8.1, details.communityRating)
    assertEquals("TV-MA", details.certification)
    assertFalse(details.isPlayable)
    val seasons = SeriesEpisode.catalogSeasons(title)
    assertEquals(listOf(1, 2), seasons[1]?.map { it.coordinates.episode })
    assertEquals(listOf(1), seasons[2]?.map { it.coordinates.episode })
    assertEquals("tt1234567", seasons[1]?.firstOrNull()?.item?.seriesID)
    assertEquals(0.0, seasons[1]?.firstOrNull()?.userData?.positionSeconds)
  }

  @Test
  fun `tmdb logos rank english first then by votes`() {
    val data = provider(
      """
      {"logos":[
        {"file_path":"/neutral.png","iso_639_1":null,"vote_average":9,"vote_count":3},
        {"file_path":"/low.png","iso_639_1":"en","vote_average":5.1,"vote_count":1},
        {"file_path":"/high.png","iso_639_1":"en","vote_average":5.4,"vote_count":2},
        {"file_path":"/tie-more.png","iso_639_1":"en","vote_average":5.1,"vote_count":4},
        {"file_path":"/vector.svg","iso_639_1":"en","vote_average":10,"vote_count":9},
        {"file_path":"/french.png","iso_639_1":"fr","vote_average":10,"vote_count":9},
        {"file_path":"no-slash.png","iso_639_1":"en","vote_average":10,"vote_count":9}
      ]}
      """.trimIndent(),
    )
    assertEquals(listOf("/high.png", "/tie-more.png", "/low.png", "/neutral.png"), TMDBClient.rankedLogoPaths(data["logos"]?.rows ?: emptyList()))
    // a huge original comes as the sized copy, and a small one as it is.
    val sized = provider("""[{"file_path":"/huge.png","iso_639_1":"en","width":14481}]""")
    assertEquals("https://image.tmdb.org/t/p/w1280/huge.png", TMDBClient.logo(sized.rows))
    val small = provider("""[{"file_path":"/small.png","iso_639_1":"en","width":617}]""")
    assertEquals("https://image.tmdb.org/t/p/original/small.png", TMDBClient.logo(small.rows))
    for (size in listOf("original", "w1280")) {
      assertEquals("https://image.tmdb.org/t/p/w500/a.png", ArtworkURL.cardLogo("https://image.tmdb.org/t/p/$size/a.png"))
    }
    assertEquals("https://image.tmdb.org/t/p/w185/a.png", TMDBClient.imageURL(path = "/a.png", size = "w185"))
    assertNull(TMDBClient.imageURL(path = "a.png", size = "w185"))
  }

  private fun provider(json: String): ProviderJSON = ProviderJSON.decode(json.toByteArray(Charsets.UTF_8))

  // URL.lastPathComponent for the web URL strings the port keeps.
  private val String.lastPathComponent: String get() = toHttpUrl().pathSegments.last()
}
