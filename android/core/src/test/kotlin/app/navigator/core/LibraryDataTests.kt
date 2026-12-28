package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.builtins.ListSerializer
import org.jellyfin.sdk.model.api.BaseItemDto
import org.junit.jupiter.api.Test

class LibraryDataTests {
  @Test
  fun `recent rows keep one card per title and the index requires imdb identity`() {
    val rows = decodeItems(
      """
      [
        {"Id":"${jf("first")}","Type":"Movie","Name":" Example ","ProviderIds":{"iMdB":"tt10"},"ProductionYear":2025,"Overview":" Synopsis ","Genres":[" Drama ","  "]},
        {"Id":"${jf("second")}","Type":"Movie","Name":"Duplicate","ProviderIds":{"IMDb":"tt10"}},
        {"Id":"${jf("wrong-kind")}","Type":"Series","Name":"Show","ProviderIds":{"IMDb":"tt10"}},
        {"Id":"${jf("missing")}","Type":"Movie","Name":"No match","ProviderIds":{"IMDb":"  tt11"}},
        {"Id":"${jf("later")}","Type":"Movie","Name":"Next","ProviderIds":{"IMDb":"tt12"}}
      ]
      """,
    )
    val index = JellyfinLibraryIndex(rows)
    assertEquals(mapOf("tt10" to jf("first"), "tt12" to jf("later")), index.movies)
    assertEquals(mapOf("tt10" to jf("wrong-kind")), index.series)
    val recent = JellyfinService.recentEntries(rows, kind = CatalogKind.movie)
    // A row with no valid IMDb ID still shows, under its item ID.
    assertEquals(listOf<String?>(jf("first"), jf("missing"), jf("later")), recent.map { it.libraryItemID })
    assertEquals(listOf("tt10", jf("missing"), "tt12"), recent.map { it.title.id })
    val first = assertNotNull(recent.firstOrNull()?.title)
    assertEquals("Example", first.name)
    assertEquals("Synopsis", first.overview)
    assertEquals(listOf("Drama"), first.genres)
    assertEquals("2025", first.releaseInfo)
    assertEquals("https://images.metahub.space/poster/small/tt10/img", first.poster)
    assertEquals(jf("first"), JellyfinService.exactLibraryMatch(listOf(rows[0]), kind = CatalogKind.movie, imdbID = "tt10"))
    assertNull(JellyfinService.exactLibraryMatch(rows.take(2), kind = CatalogKind.movie, imdbID = "tt10"))
    assertNull(JellyfinService.exactLibraryMatch(listOf(rows[2]), kind = CatalogKind.movie, imdbID = "tt10"))
  }

  @Test
  fun `jellyfin source gives library cards the servers artwork`() {
    val rows = decodeItems(
      """
      [{"Id":"${jf("first")}","Type":"Movie","Name":"Example","ProviderIds":{"Imdb":"tt10"}}]
      """,
    )
    val server = JellyfinService.LibraryArtwork(
      poster = "https://jf.example/Items/first/Images/Primary?tag=p",
      backdrop = "https://jf.example/Items/first/Images/Backdrop?tag=b",
      logo = "https://jf.example/Items/first/Images/Logo?tag=l",
    )
    val title = assertNotNull(JellyfinService.recentEntries(rows, kind = CatalogKind.movie, libraryArtwork = true) { server }.firstOrNull()?.title)
    assertEquals(server.poster, title.poster)
    assertEquals(server.backdrop, title.backdrop)
    assertEquals(server.logo, title.logo)
    // A row with no server artwork does not fall back to another source.
    val bare = assertNotNull(JellyfinService.recentEntries(rows, kind = CatalogKind.movie, libraryArtwork = true) { null }.firstOrNull()?.title)
    assertTrue(bare.backdrop == null && bare.logo == null)

    val resume = decodeItems(
      """
      [{"Id":"${jf("first")}","Type":"Movie","Name":"Example","UserData":{"Key":"k","PlaybackPositionTicks":10}}]
      """,
    )
    val entry = assertNotNull(
      JellyfinService.continueWatching(
        resume = resume,
        nextUp = emptyList(),
        index = JellyfinLibraryIndex(movies = mapOf("tt10" to jf("first"))),
        libraryArtwork = true,
      ) { server }.firstOrNull(),
    )
    assertEquals(server.backdrop, entry.entry.title.backdrop)
    assertEquals(server.logo, entry.entry.title.logo)
  }

  @Test
  fun `library titles without an imdb id keep their item id and server artwork`() {
    val rows = decodeItems(
      """
      [
        {"Id":"${jf("home")}","Type":"Movie","Name":"Home video"},
        {"Id":"${jf("film")}","Type":"Movie","Name":"Film","ProviderIds":{"Imdb":"tt10"}},
        {"Id":"${jf("anime")}","Type":"Series","Name":"Anime","ProviderIds":{"AniDB":"7"}}
      ]
      """,
    )
    val server = JellyfinService.LibraryArtwork(poster = "https://jf.example/p", backdrop = "https://jf.example/b", logo = null)
    val recent = JellyfinService.recentEntries(rows, kind = CatalogKind.movie) { server }
    assertEquals(listOf(jf("home"), "tt10"), recent.map { it.title.id })
    assertEquals(listOf<String?>(jf("home"), jf("film")), recent.map { it.libraryItemID })
    // The catalog art services look titles up by IMDb ID, so only the
    // title without one uses the server's art.
    assertEquals(server.poster, recent.firstOrNull()?.title?.poster)
    assertEquals("https://images.metahub.space/poster/small/tt10/img", recent.lastOrNull()?.title?.poster)
    assertEquals(
      listOf("movie:${jf("home")}", "movie:tt10", "series:${jf("anime")}"),
      JellyfinService.searchEntries(rows) { server }.map { it.id },
    )

    val resume = decodeItems(
      """
      [
        {"Id":"${jf("home")}","Type":"Movie","Name":"Home video","UserData":{"Key":"home","PlaybackPositionTicks":10}},
        {"Id":"${jf("pilot")}","Type":"Episode","Name":"Pilot","SeriesId":"${jf("anime")}","SeriesName":"Anime","ParentIndexNumber":1,"IndexNumber":1,"UserData":{"Key":"pilot","PlaybackPositionTicks":10}}
      ]
      """,
    )
    val entries = JellyfinService.continueWatching(resume = resume, nextUp = emptyList(), index = JellyfinLibraryIndex()) { server }
    assertEquals(listOf("movie:${jf("home")}", "series:${jf("anime")}"), entries.map { it.id })
    assertEquals(listOf<String?>(jf("home"), jf("anime")), entries.map { it.entry.libraryItemID })
    assertEquals(server.backdrop, entries.firstOrNull()?.entry?.title?.backdrop)
  }

  @Test
  fun `hero skips titles without a backdrop`() {
    fun entry(id: String, kind: CatalogKind, backdrop: Boolean): CatalogEntry =
      CatalogEntry(
        title = CatalogTitle(id = id, kind = kind, name = id).copy(backdrop = if (backdrop) "https://jf.example/$id" else null),
        libraryItemID = id,
      )
    val movies = listOf(entry("home", CatalogKind.movie, backdrop = false), entry("tt1", CatalogKind.movie, backdrop = true))
    val shows = listOf(entry("tt2", CatalogKind.series, backdrop = true), entry("tt3", CatalogKind.series, backdrop = true))
    assertEquals(listOf("tt2", "tt1", "tt3"), JellyfinService.featuredEntries(movies = movies, shows = shows).map { it.title.id })
  }

  @Test
  fun `search merge keeps library items and the card of the metadata source`() {
    fun entry(id: String, name: String, item: String? = null): CatalogEntry =
      CatalogEntry(title = CatalogTitle(id = id, kind = CatalogKind.movie, name = name), libraryItemID = item)
    val library = listOf(entry("tt2", "Library", item = "2"), entry("home", "Home video", item = "home"))
    val catalog = listOf(entry("tt1", "One"), entry("tt2", "Catalog"), entry("tt1", "Duplicate"))
    val catalogCards = SearchResults.merged(library = library, catalog = catalog, preferLibrary = false)
    assertEquals(listOf("Catalog", "Home video", "One"), catalogCards.map { it.title.name })
    assertEquals(listOf<String?>("2", "home", null), catalogCards.map { it.libraryItemID })
    val libraryCards = SearchResults.merged(library = library, catalog = catalog, preferLibrary = true)
    assertEquals(listOf("Library", "Home video", "One"), libraryCards.map { it.title.name })
    // The library index holds IMDb IDs only, so it keeps a title without one.
    assertEquals("home", mapToLibrary(listOf(entry("home", "Home video", item = "home")), index = JellyfinLibraryIndex()).firstOrNull()?.libraryItemID)
  }

  @Test
  fun `discovery preserves rank and suppresses short and already shown rows`() {
    fun movie(id: String): CatalogEntry = CatalogEntry(title = CatalogTitle(id = id, kind = CatalogKind.movie, name = id))
    val index = JellyfinLibraryIndex(movies = mapOf("tt1" to "1", "tt2" to "2", "tt3" to "3", "tt4" to "4"))
    val catalog = CatalogSection(id = "popular", name = "Popular movies", items = listOf("tt3", "tt1", "tt5", "tt2", "tt4").map(::movie))
    val short = CatalogSection(id = "short", name = "Short", items = listOf("tt1", "tt2", "tt5").map(::movie))
    val shown = CatalogSection(id = "recent", name = "Recent", items = listOf(movie("tt1")))
    val rows = JellyfinService.libraryDiscoverySections(listOf(short, catalog, catalog), index = index, shown = listOf(shown))
    assertEquals(listOf("library:popular", "library:popular"), rows.map { it.id })
    assertEquals(listOf<String?>("3", "2", "4"), rows.firstOrNull()?.items?.map { it.libraryItemID })
  }

  @Test
  fun `resume wins over next up and skips missing or invalid titles`() {
    val rows = decodeItems(
      """
      [
        {"Id":"${jf("paused")}","Type":"Episode","Name":"Second","SeriesId":"${jf("s")}","SeriesName":"Show","ParentIndexNumber":1,"IndexNumber":2,"RunTimeTicks":37200000000,"UserData":{"Key":"paused","PlaybackPositionTicks":590000000}},
        {"Id":"${jf("duplicate")}","Type":"Episode","Name":"Pilot","SeriesId":"${jf("s")}","SeriesName":"Show","ParentIndexNumber":1,"IndexNumber":1,"UserData":{"Key":"pilot","PlaybackPositionTicks":1}},
        {"Id":"${jf("movie")}","Type":"Movie","Name":"Movie","UserData":{"Key":"movie","PlaybackPositionTicks":1}},
        {"Id":"${jf("missing")}","Type":"Episode","Name":"Missing ID","ParentIndexNumber":1,"IndexNumber":3,"UserData":{"Key":"x","PlaybackPositionTicks":1}},
        {"Id":"${jf("unstarted")}","Type":"Movie","Name":"Unstarted","ProviderIds":{"IMDb":"tt12"}}
      ]
      """,
    )
    val next = decodeItems(
      """
      [
        {"Id":"${jf("third")}","Type":"Episode","Name":"Third","SeriesId":"${jf("s")}","SeriesName":"Show","ParentIndexNumber":1,"IndexNumber":3},
        {"Id":"${jf("special")}","Type":"Episode","Name":"Special","SeriesId":"${jf("s2")}","SeriesName":"Other Show","ParentIndexNumber":0,"IndexNumber":1},
        {"Id":"${jf("invalid")}","Type":"Episode","Name":"Invalid","SeriesId":"${jf("s3")}","SeriesName":"Invalid Show","ParentIndexNumber":1,"IndexNumber":0}
      ]
      """,
    )
    val index = JellyfinLibraryIndex(
      movies = mapOf("tt1" to jf("movie")),
      series = mapOf("tt1" to jf("s"), "tt2" to jf("s2"), "tt3" to jf("s3")),
    )
    val entries = JellyfinService.continueWatching(resume = rows, nextUp = next, index = index)
    assertEquals(listOf("series:tt1", "movie:tt1", "series:tt2"), entries.map { it.id })
    assertEquals(listOf(jf("paused"), jf("movie"), jf("special")), entries.map { it.playableItem.id })
    assertEquals(
      listOf(ContinueWatchingEntry.State.resume, ContinueWatchingEntry.State.resume, ContinueWatchingEntry.State.nextUp),
      entries.map { it.state },
    )
    assertEquals("S1 • E2 · 1h 2m left", entries.firstOrNull()?.resumeMenuSubtitle)
    assertEquals("1 hour 2 minutes left", entries.firstOrNull()?.timeLeft?.spoken)
    assertEquals(0.0, entries.lastOrNull()?.positionSeconds)
    assertNull(entries.lastOrNull()?.timeLeft)
    assertEquals("0m left", TimeLeftLabel(seconds = Double.POSITIVE_INFINITY).label)
    assertEquals("1 minute left", TimeLeftLabel(seconds = 60.0).spoken)
  }

  @Test
  fun `seasons and episodes map specials and multi episode files`() {
    val seasons = decodeItems(
      """
      [
        {"Id":"${jf("s2")}","Type":"Season","Name":" Second ","IndexNumber":2,"ChildCount":10,"UserData":{"Key":"s2","UnplayedItemCount":6}},
        {"Id":"${jf("specials")}","Type":"Season","IndexNumber":0,"ImageTags":{"Primary":"art"}},
        {"Id":"${jf("bad")}","Type":"Season","IndexNumber":-1}
      ]
      """,
    )
    val episodes = decodeItems(
      """
      [
        {"Id":"${jf("third")}","Type":"Episode","Name":"Third","ParentIndexNumber":2,"IndexNumber":3,"LocationType":"Virtual"},
        {"Id":"${jf("multi")}","Type":"Episode","Name":"Double-length premiere","ParentIndexNumber":2,"IndexNumber":1,"IndexNumberEnd":2,"SeriesId":"${jf("show")}","SeriesPrimaryImageTag":"series-art","ImageTags":{"Primary":"episode-art"},"RunTimeTicks":1200000000,"UserData":{"Key":"multi","Played":true,"IsFavorite":true,"PlaybackPositionTicks":590000000,"PlayedPercentage":50}},
        {"Id":"${jf("other")}","Type":"Episode","Name":"Wrong season","ParentIndexNumber":1,"IndexNumber":1}
      ]
      """,
    )
    val mapped = JellyfinService.seasons(seasons)
    assertEquals(listOf("Specials", "Second"), mapped.map { it.name })
    assertEquals("art", mapped.firstOrNull()?.poster?.tag)
    assertEquals(10, mapped.lastOrNull()?.episodeCount)
    assertEquals(6, mapped.lastOrNull()?.userData?.unplayedCount)
    val special = EpisodeCoordinates(season = 0, episode = 1)
    assertEquals(2, JellyfinService.selectedSeason(mapped, resume = special))
    assertEquals(0, JellyfinService.selectedSeason(mapped, chosen = 0))
    assertEquals(2, JellyfinService.nextSeason(mapped, after = 0))
    assertEquals(null, JellyfinService.nextSeason(mapped, after = 2))
    val empty = mapped + SeriesSeason(id = "s3", number = 3, name = null, episodeCount = 0)
    assertEquals(null, JellyfinService.nextSeason(empty, after = 2))
    assertEquals(special, JellyfinService.selectedEpisode(emptyList(), season = 0, requested = special))
    val selected = JellyfinService.episodes(episodes, season = 2)
    assertEquals(listOf(jf("multi"), jf("third")), selected.map { it.id })
    val first = assertNotNull(selected.firstOrNull())
    assertEquals("S2 • E1", first.coordinates.code)
    assertEquals(2, first.lastEpisodeNumber)
    assertTrue(first.userData.isPlayed && first.userData.isFavorite)
    assertEquals(0.5, first.userData.progress)
    assertEquals("2m left", first.timeLeft?.label)
    assertEquals("episode-art", first.image?.tag)
    assertEquals("series-art", first.item.poster?.tag)
    assertEquals(false, selected.lastOrNull()?.isPlayable)
  }

  @Test
  fun `details carry jellyfin people studios ratings and indexed chapters`() {
    val rows = decodeItems(
      """
      [
        {"Id":"${jf("movie")}","Type":"Movie","Name":"Movie","OfficialRating":"PG-13","CommunityRating":8.5,"CriticRating":79,"Genres":["Drama"],"ProviderIds":{"Imdb":"tt15","Tmdb":"444"},"Taglines":[" First "],"Studios":[{"Id":"${jf("studio")}","Name":"Apple TV+"}],"People":[{"Id":"${jf("actor")}","Name":"Actor","Type":"Actor","Role":"Lead","PrimaryImageTag":"face"},{"Id":"${jf("writer")}","Name":"Writer","Type":"Writer","PrimaryImageTag":"portrait"}],"Chapters":[{"Name":"Finale","StartPositionTicks":900000000,"ImageTag":"still"},{"StartPositionTicks":0},{"Name":"Invalid","StartPositionTicks":-1}]}
      ]
      """,
    )
    val details = assertNotNull(TitleDetails(rows[0]))
    assertEquals("PG-13", details.certification)
    assertEquals(8.5, details.communityRating)
    assertEquals(79, details.criticRating)
    assertEquals("tt15", details.imdbID)
    assertEquals(444, details.tmdbID)
    assertEquals("appletv", details.studios.firstOrNull()?.logoMark)
    assertEquals("hbomaxwordmark", TitleCompany.logoMark("HBO Max"))
    assertEquals("appletvcurrent", TitleCompany.logoMark("Apple TV"))
    assertNull(TitleCompany.logoMark("Netflix Studios"))
    val networkLogo = assertNotNull(details.studios.firstOrNull()?.networkLogo)
    assertTrue(networkLogo.aspect > 2)
    val svg = networkLogo.svg(ink = "#223344", surface = "#FFFFFF")
    assertTrue(svg.startsWith("<svg"))
    assertTrue(svg.contains("#223344"))
    assertFalse(svg.contains("__INK__"))
    assertEquals("Lead", details.cast.firstOrNull()?.role)
    assertEquals("face", details.cast.firstOrNull()?.image?.tag)
    assertEquals("portrait", details.crew.firstOrNull()?.image?.tag)
    assertEquals(listOf("Chapter 2", "Finale"), details.chapters.map { it.name })
    assertEquals(listOf(1, 0), details.chapters.map { it.index })
    assertEquals(listOf(0.0, 90.0), details.chapters.map { it.positionSeconds })
  }

  // decodes with the sdk's own json settings, after filling the fields it requires that
  // the swift fixtures leave out (see JellyfinSdkFixtures).
  private fun decodeItems(json: String): List<BaseItemDto> =
    JellyfinSdkFixtures.decode(json.trimIndent(), ListSerializer(BaseItemDto.serializer()))
}
