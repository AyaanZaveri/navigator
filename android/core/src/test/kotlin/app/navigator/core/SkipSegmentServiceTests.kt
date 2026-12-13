package app.navigator.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.sdk.model.api.MediaSegmentDto
import org.jellyfin.sdk.model.api.MediaSegmentType
import org.jellyfin.sdk.model.serializer.toUUID
import org.junit.jupiter.api.Test

class SegmentMappingTests {
  private fun dto(endTicks: Long, startTicks: Long, type: MediaSegmentType): MediaSegmentDto =
    MediaSegmentDto(id = jf("segment").toUUID(), itemId = jf("item").toUUID(), type = type, startTicks = startTicks, endTicks = endTicks)

  @Test
  fun `maps jellyfin segment types and ticks`() {
    // the kotlin sdk types Type, StartTicks and EndTicks as non-null, so the swift rows
    // with a nil type and a nil end cannot be built here. both are dropped in swift.
    val segments = JellyfinService.skipSegments(
      listOf(
        dto(endTicks = 1_342_100_000_0, startTicks = 1_263_000_000_0, type = MediaSegmentType.OUTRO),
        dto(endTicks = 900_000_000, startTicks = 300_000_000, type = MediaSegmentType.INTRO),
        dto(endTicks = 200_000_000, startTicks = 0, type = MediaSegmentType.RECAP),
        dto(endTicks = 1_400_000_000_0, startTicks = 1_350_000_000_0, type = MediaSegmentType.PREVIEW),
        dto(endTicks = 6_000_000_000, startTicks = 5_400_000_000, type = MediaSegmentType.COMMERCIAL),
        dto(endTicks = 100_000_000, startTicks = 0, type = MediaSegmentType.UNKNOWN),
        dto(endTicks = 10, startTicks = 10, type = MediaSegmentType.INTRO),
      ),
    )
    assertEquals(
      listOf(SkipSegment.Kind.recap, SkipSegment.Kind.intro, SkipSegment.Kind.commercial, SkipSegment.Kind.credits, SkipSegment.Kind.preview),
      segments.map { it.kind },
    )
    assertEquals(listOf(0.0, 30.0, 540.0, 1263.0, 1350.0), segments.map { it.start })
    assertEquals(listOf(20.0, 90.0, 600.0, 1342.1, 1400.0), segments.map { it.end })
    assertTrue(segments.all { it.source == SkipSegment.Source.jellyfin && it.trust == SkipSegment.Trust.exact && it.confidence == null })
    // the nil type row: the swift mapping drops a missing type like unknown.
    assertNull(JellyfinService.skipKind(null))
  }
}

class NextEpisodeSelectionTests {
  private val now: Instant = Instant.ofEpochSecond(1_800_000_000)

  // the sdk keeps dates as LocalDateTime in the system zone; jellyfinInstant() reads them back.
  private fun Instant.local(): LocalDateTime = LocalDateTime.ofInstant(this, ZoneId.systemDefault())

  private fun episode(
    id: String,
    season: Int = 1,
    number: Int,
    location: LocationType? = LocationType.FILE_SYSTEM,
    sources: Int? = null,
    placeholder: Boolean? = null,
    premiere: Instant? = null,
  ): BaseItemDto =
    BaseItemDto(
      id = jf(id).toUUID(), indexNumber = number, isPlaceHolder = placeholder, locationType = location, mediaSourceCount = sources,
      name = "Episode $number", parentIndexNumber = season, premiereDate = premiere?.local(), seriesId = jf("show").toUUID(),
      type = BaseItemKind.EPISODE,
    )

  private val BaseItemDto?.idString: String? get() = this?.id?.jellyfinId()

  @Test
  fun `takes the item after the current one`() {
    val items = listOf(episode("e1", number = 1), episode("e2", number = 2), episode("e3", number = 3))
    assertEquals(jf("e2"), JellyfinService.followingEpisode(items, currentID = jf("e1"), now = now).idString)
    assertEquals(jf("e3"), JellyfinService.followingEpisode(items, currentID = jf("e2"), now = now).idString)
  }

  @Test
  fun `skips virtual unaired and empty episodes`() {
    val items = listOf(
      episode("e1", number = 1),
      episode("e2", number = 2, location = LocationType.VIRTUAL),
      episode("e3", number = 3, sources = 0),
      episode("e4", number = 4, placeholder = true),
      episode("e5", number = 5, premiere = now.plusSeconds(86_400)),
      episode("e6", number = 6, premiere = now.minusSeconds(86_400)),
    )
    assertEquals(jf("e6"), JellyfinService.followingEpisode(items, currentID = jf("e1"), now = now).idString)
    assertNull(JellyfinService.followingEpisode(items.take(5), currentID = jf("e1"), now = now), "Nothing playable has aired yet")
  }

  @Test
  fun `end of series is nil`() {
    assertNull(JellyfinService.followingEpisode(listOf(episode("e9", number = 9)), currentID = jf("e9"), now = now))
    assertNull(JellyfinService.followingEpisode(emptyList(), currentID = jf("e9"), now = now))
  }

  @Test
  fun `follows the server order across seasons and specials`() {
    val items = listOf(
      episode("s1e10", season = 1, number = 10),
      episode("special", season = 0, number = 3),
      episode("s2e1", season = 2, number = 1),
    )
    assertEquals(jf("special"), JellyfinService.followingEpisode(items, currentID = jf("s1e10"), now = now).idString)
    val next = JellyfinService.followingEpisode(items, currentID = jf("special"), now = now)?.let { JellyfinService.mediaItem(it) }
    assertEquals(jf("s2e1"), next?.id)
    assertEquals(MediaKind.episode, next?.kind)
    assertEquals(2, next?.seasonNumber)
  }

  @Test
  fun `list without the current episode still skips it`() {
    val items = listOf(episode("e2", number = 2), episode("e3", number = 3))
    assertEquals(jf("e2"), JellyfinService.followingEpisode(items, currentID = jf("e1"), now = now).idString)
  }
}

class SkipTimingQueryTests {
  @Test
  fun `episode query uses the show i ds and the episode tvdb id`() {
    val query = JellyfinService.skipTimingQuery(
      kind = SkipTimingQuery.Kind.episode, ids = ProviderIDs(mapOf("Imdb" to "tt1442437", "Tmdb" to "1421", "Tvdb" to "95011")),
      episodeIDs = ProviderIDs(mapOf("Tvdb" to "5800000", "Imdb" to "tt9")), season = 8, episode = 16, durationSeconds = 1342.1,
    )
    assertEquals(
      SkipTimingQuery(
        kind = SkipTimingQuery.Kind.episode, imdbID = "tt1442437", tmdbID = 1421, tvdbID = 95011, tvdbEpisodeID = 5_800_000,
        season = 8, episode = 16, durationSeconds = 1342.1,
      ),
      query,
    )
  }

  @Test
  fun `no i ds or no episode numbers mean no query`() {
    assertNull(
      JellyfinService.skipTimingQuery(kind = SkipTimingQuery.Kind.movie, ids = ProviderIDs(mapOf("Imdb" to "bad", "Tmdb" to "0")), durationSeconds = 100.0),
    )
    assertNull(
      JellyfinService.skipTimingQuery(
        kind = SkipTimingQuery.Kind.episode, ids = ProviderIDs(mapOf("Tmdb" to "1")), season = null, episode = 1, durationSeconds = 100.0,
      ),
    )
    assertNull(JellyfinService.skipTimingQuery(kind = SkipTimingQuery.Kind.movie, ids = ProviderIDs(mapOf("tmdb" to "603")), durationSeconds = 0.0))
    assertEquals(
      603,
      JellyfinService.skipTimingQuery(kind = SkipTimingQuery.Kind.movie, ids = ProviderIDs(mapOf("tmdb" to "603")), durationSeconds = 8160.0)?.tmdbID,
    )
  }
}

class SegmentServiceTests {
  private val http = StubHttp { request -> segmentFixture(request) }

  private val service: JellyfinService = run {
    val base = "https://segments.example.test/jf"
    val session = StoredSession(
      server = base, serverName = "Fixture", userID = jf("test-user"), userName = "Fixture",
      accessToken = "fixture-token", deviceID = "fixture-device",
    )
    JellyfinService(
      session = session,
      clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "1", deviceName = "Tests"),
      http = http.client,
    )
  }

  private fun item(id: String, kind: MediaKind): MediaItem =
    MediaItem(
      id = jf(id), kind = kind, name = id, seriesID = if (kind == MediaKind.episode) jf("show") else null,
      seasonNumber = if (kind == MediaKind.episode) 8 else null, episodeNumber = if (kind == MediaKind.episode) 16 else null,
    )

  @Test
  fun `loads jellyfin segments`() = runTest {
    val segments = service.jellyfinSegments(itemID = jf("ep16"))
    assertEquals(listOf(SkipSegment.Kind.intro, SkipSegment.Kind.credits), segments.map { it.kind })
    assertEquals(90.0, segments.firstOrNull()?.end)
  }

  @Test
  fun `loads the next episode`() = runTest {
    val next = service.nextEpisode(item("ep16", MediaKind.episode))
    assertEquals(jf("ep18"), next?.id)
    assertNull(service.nextEpisode(item("movie", MediaKind.movie)))
  }

  @Test
  fun `reads and writes the autoplay setting`() = runTest {
    assertFalse(service.nextEpisodeAutoplay())
    // The fixture accepts the post only when every other field survives.
    service.setNextEpisodeAutoplay(true)
  }

  @Test
  fun `builds skip timing queries`() = runTest {
    val episode = service.skipTimingQuery(item("ep16", MediaKind.episode), durationSeconds = 1342.1)
    assertEquals(
      SkipTimingQuery(
        kind = SkipTimingQuery.Kind.episode, imdbID = "tt1442437", tmdbID = 1421, tvdbID = 95011, tvdbEpisodeID = 5_800_000,
        season = 8, episode = 16, durationSeconds = 1342.1,
      ),
      episode,
    )
    val movie = service.skipTimingQuery(item("movie", MediaKind.movie), durationSeconds = 8160.0)
    assertEquals(SkipTimingQuery(kind = SkipTimingQuery.Kind.movie, imdbID = "tt0133093", tmdbID = 603, durationSeconds = 8160.0), movie)
    assertNull(service.skipTimingQuery(item("missing", MediaKind.movie), durationSeconds = 8160.0))
  }
}

// the kotlin sdk sends ids with or without dashes; compare them without.
private fun String.undashed(): String = replace("-", "")

private fun segmentFixture(request: StubRequest): StubResponse {
  if (request.url.host != "segments.example.test") return StubResponse(422, "{}")
  fun value(key: String): String? = request.query(key)?.undashed()
  val path = request.path.removePrefix("/jf").undashed()
  return when {
    request.method == "GET" && path == "/MediaSegments/${jf("ep16")}" ->
      // the kotlin sdk requires Id and ItemId on every segment and TotalRecordCount and
      // StartIndex on the result, as real servers send them.
      StubResponse(
        200,
        """{"Items":[{"Id":"${jf("s1")}","ItemId":"${jf("ep16")}","Type":"Outro","StartTicks":12630000000,"EndTicks":13421000000},{"Id":"${jf("s2")}","ItemId":"${jf("ep16")}","Type":"Intro","StartTicks":300000000,"EndTicks":900000000},{"Id":"${jf("s3")}","ItemId":"${jf("ep16")}","Type":"Unknown","StartTicks":0,"EndTicks":10000000}],"TotalRecordCount":3,"StartIndex":0}""",
      )
    request.method == "GET" && path == "/Shows/${jf("show")}/Episodes" &&
      value("startItemId") == jf("ep16") && value("isMissing") == "false" && value("userId") == jf("test-user") ->
      // the kotlin sdk requires TotalRecordCount and StartIndex, as real servers send them.
      StubResponse(
        200,
        """{"Items":[{"Id":"${jf("ep16")}","Type":"Episode","Name":"16","ParentIndexNumber":8,"IndexNumber":16,"LocationType":"FileSystem"},{"Id":"${jf("ep17")}","Type":"Episode","Name":"17","ParentIndexNumber":8,"IndexNumber":17,"LocationType":"Virtual"},{"Id":"${jf("ep18")}","Type":"Episode","Name":"18","ParentIndexNumber":8,"IndexNumber":18,"LocationType":"FileSystem","SeriesId":"${jf("show")}"}],"TotalRecordCount":3,"StartIndex":0}""",
      )
    request.method == "GET" && path == "/Users/Me" ->
      // the kotlin sdk requires every non-optional UserConfiguration field, as real servers send them.
      StubResponse(
        200,
        """{"Id":"${jf("test-user")}","Name":"Fixture","Configuration":{"EnableNextEpisodeAutoPlay":false,"PlayDefaultAudioTrack":false,"AudioLanguagePreference":"jpn","DisplayMissingEpisodes":false,"GroupedFolders":[],"SubtitleMode":"Default","DisplayCollectionsView":false,"EnableLocalPassword":false,"OrderedViews":[],"LatestItemsExcludes":[],"MyMediaExcludes":[],"HidePlayedInLatest":true,"RememberAudioSelections":true,"RememberSubtitleSelections":true}}""",
      )
    request.method == "POST" && path == "/Users/Configuration" && value("userId") == jf("test-user") -> {
      val body = request.body?.let { runCatching { NavigatorJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
      fun field(name: String): JsonPrimitive? = body?.get(name) as? JsonPrimitive
      val kept = field("EnableNextEpisodeAutoPlay")?.booleanOrNull == true && field("PlayDefaultAudioTrack")?.booleanOrNull == false &&
        field("AudioLanguagePreference")?.contentOrNull == "jpn"
      if (kept) StubResponse(204, "") else StubResponse(422, "{}")
    }
    request.method == "GET" && path == "/Items/${jf("ep16")}" ->
      StubResponse(200, """{"Id":"${jf("ep16")}","Type":"Episode","Name":"16","ProviderIds":{"Tvdb":"5800000"}}""")
    request.method == "GET" && path == "/Items/${jf("show")}" ->
      StubResponse(200, """{"Id":"${jf("show")}","Type":"Series","Name":"Show","ProviderIds":{"Imdb":"tt1442437","Tmdb":"1421","Tvdb":"95011"}}""")
    request.method == "GET" && path == "/Items/${jf("movie")}" ->
      StubResponse(200, """{"Id":"${jf("movie")}","Type":"Movie","Name":"Movie","ProviderIds":{"Imdb":"tt0133093","Tmdb":"603"}}""")
    request.method == "GET" && path == "/Items/${jf("missing")}" ->
      StubResponse(200, """{"Id":"${jf("missing")}","Type":"Movie","Name":"Missing"}""")
    else -> StubResponse(404, "{}")
  }
}
