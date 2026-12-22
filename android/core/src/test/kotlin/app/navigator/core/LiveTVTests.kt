package app.navigator.core

import java.io.IOException
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.BaseItemDto
import org.junit.jupiter.api.Test

private fun at(hours: Double): Instant = Instant.ofEpochSecond(1_800_000_000L + (hours * 3600).roundToLong())

private fun program(id: String, from: Double, to: Double, channel: String = "c"): LiveProgram =
  LiveProgram(id = id, channelID = channel, name = id, start = at(from), end = at(to))

/** Every chunk near the test times, so no filler reads as loading. */
private val everyChunk = LiveGuideTimeline.chunks(from = at(-48.0), to = at(72.0)).toSet()

class LiveGuideTimelineTests {
  // 1_800_000_000 is 08:00 utc, on a half hour but not on a chunk edge.
  @Test
  fun `the guide starts at the last half hour`() {
    assertEquals(at(0.0), LiveGuideTimeline.start(at(0.4)))
    assertEquals(at(0.5), LiveGuideTimeline.start(at(0.5)))
    assertEquals(at(0.5), LiveGuideTimeline.start(at(0.99)))
  }

  @Test
  fun `a row is clipped to the guide and has no holes`() {
    val blocks = LiveGuideTimeline.blocks(
      channelID = "c",
      programs = listOf(program("a", -1.0, 1.0), program("b", 2.0, 9.0)),
      loaded = everyChunk,
      from = at(0.0),
      to = at(4.0),
    )
    assertEquals(listOf(at(0.0), at(1.0), at(2.0)), blocks.map { it.start })
    assertEquals(listOf(at(1.0), at(2.0), at(4.0)), blocks.map { it.end })
    assertEquals(listOf("a", null, "b"), blocks.map { it.program?.id })
    assertEquals(LiveGuideBlock.Content.Unknown, blocks[1].content)
  }

  @Test
  fun `an overlapping program starts after the one before it`() {
    val blocks = LiveGuideTimeline.blocks(
      channelID = "c",
      programs = listOf(program("a", 0.0, 1.1), program("inside", 0.2, 1.0), program("b", 1.0, 2.0)),
      loaded = everyChunk,
      from = at(0.0),
      to = at(2.0),
    )
    assertEquals(listOf("a", "b"), blocks.map { it.program?.id })
    assertEquals(at(1.1), blocks[1].start)
    assertEquals(at(2.0), blocks[1].end)
  }

  @Test
  fun `a channel with no schedule is one block`() {
    val blocks = LiveGuideTimeline.blocks(channelID = "c", programs = emptyList(), loaded = everyChunk, from = at(0.0), to = at(24.0))
    assertEquals(1, blocks.size)
    assertEquals(LiveGuideBlock.Content.Unknown, blocks.first().content)
    assertEquals(at(24.0), blocks.first().end)
  }

  @Test
  fun `time that has not loaded reads as loading`() {
    val first = LiveGuideTimeline.chunk(at = at(0.0))
    val edge = LiveGuideTimeline.interval(ofChunk = first).end
    val blocks = LiveGuideTimeline.blocks(channelID = "c", programs = emptyList(), loaded = setOf(first), from = at(0.0), to = at(24.0))
    assertEquals(listOf(LiveGuideBlock.Content.Unknown, LiveGuideBlock.Content.Loading), blocks.map { it.content })
    assertEquals(listOf(edge, at(24.0)), blocks.map { it.end })
  }

  @Test
  fun `a range that ends on a chunk edge does not need the next chunk`() {
    val first = LiveGuideTimeline.interval(ofChunk = 10)
    assertEquals(10..10, LiveGuideTimeline.chunks(from = first.start, to = first.end))
    assertEquals(10..11, LiveGuideTimeline.chunks(from = first.start, to = first.end.plusSeconds(60)))
  }
}

/** A server with 150 channels, two groups and an hourly schedule. */
private class FakeLiveTV : LiveTVSource {
  val favorites = mutableSetOf<String>()
  val channelRequests = mutableListOf<Int>()
  val scheduleRequests = mutableListOf<List<String>>()
  private var refusesFavorites = false
  private val airing = mutableMapOf<String, LiveProgram>()

  fun refuseFavorites() {
    refusesFavorites = true
  }

  fun air(program: LiveProgram) {
    airing[program.channelID] = program
  }

  override suspend fun hasLiveTV(): Boolean = true

  override suspend fun liveGroups(): List<LiveChannelGroup> =
    listOf(LiveChannelGroup.Named("NEWS"), LiveChannelGroup.Named("SPORTS"))

  override suspend fun liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int): LiveChannelPage {
    channelRequests.add(startIndex)
    val all = (0 until 150).map {
      LiveChannel(
        id = "c$it",
        name = "Channel $it",
        isFavorite = "c$it" in favorites,
        current = airing["c$it"],
        group = if (it < 60) "NEWS" else if (it < 100) "SPORTS" else null,
      )
    }
    val listed = if (group == LiveChannelGroup.Favorites) all.filter { it.isFavorite } else all
    return LiveChannelPage(channels = listed.drop(startIndex).take(limit), total = listed.size)
  }

  override suspend fun livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram> {
    scheduleRequests.add(channelIDs)
    // one program across the chunk's edge, so both chunks return it.
    return channelIDs.map {
      LiveProgram(
        id = "$it-p${from.epochSecond / 1_000_000}",
        channelID = it,
        name = "Show",
        start = from.minusSeconds(3600),
        end = to.plusSeconds(3600),
      )
    }
  }

  override suspend fun setLiveFavorite(favorite: Boolean, channelID: String) {
    if (refusesFavorites) throw IOException("bad server response")
    if (favorite) favorites.add(channelID) else favorites.remove(channelID)
  }
}

class LiveTVStoreTests {
  private fun defaults() = InMemorySettingsStore()

  private suspend fun until(condition: () -> Boolean) {
    var tries = 0
    while (!condition() && tries < 200) {
      delay(10)
      tries += 1
    }
  }

  @Test
  fun `only the rows near the screen load their schedules`() = runTest {
    val server = FakeLiveTV()
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope, opening = 10, pageSize = 50)
    store.start()
    assertEquals(150, store.total.value)
    assertNotNull(store.channel(at = 9))

    store.show(rows = 100 until 110, from = at(0.0), to = at(1.0))
    fun shownProgram() = store.channel(at = 105)?.let { store.program(on = it.id, at = at(0.5)) }
    until { shownProgram() != null }
    assertEquals("Show", shownProgram()?.name)
    // the top of the list was never near the screen.
    assertNull(store.program(on = "c0", at = at(0.5)))
    val asked = server.scheduleRequests.flatten()
    assertEquals(asked.size, asked.toSet().size)
  }

  @Test
  fun `a scroll that never rests still loads`() = runTest {
    val store = LiveGuideStore(LiveChannelGroup.All, FakeLiveTV(), backgroundScope, opening = 10, pageSize = 50)
    store.start()
    // a new row every few milliseconds, as under a moving finger.
    for (first in 0 until 60) {
      store.show(rows = first until first + 10, from = at(0.0), to = at(1.0))
      delay(4)
    }
    assertTrue((60 until 70).all { store.channel(at = it) != null })
    assertNotNull(store.program(on = "c60", at = at(0.5)))
  }

  @Test
  fun `the rest of the list follows at rest`() = runTest {
    val server = FakeLiveTV()
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope, opening = 10, pageSize = 50)
    store.start()
    store.show(rows = 0 until 10, from = at(0.0), to = at(1.0))
    until { store.channel(at = 149) != null }
    assertEquals("c149", store.channel(at = 149)?.id)
    assertEquals(listOf(0, 0, 50, 100), server.channelRequests)
  }

  @Test
  fun `a row has what is on before its schedule`() = runTest {
    val server = FakeLiveTV()
    server.air(program("now", 0.0, 1.0, channel = "c2"))
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope)
    store.start()
    assertEquals("now", store.program(on = "c2", at = at(0.5))?.id)
    assertTrue(server.scheduleRequests.isEmpty())
  }

  @Test
  fun `the lineup stops where channels are not loaded`() = runTest {
    val store = LiveGuideStore(LiveChannelGroup.All, FakeLiveTV(), backgroundScope, opening = 60, pageSize = 100)
    store.start()
    val lineup = store.lineup(around = 58)
    assertEquals("c0", lineup.first().id)
    assertEquals("c59", lineup.last().id)
    assertTrue(store.lineup(around = 100).isEmpty())
  }

  @Test
  fun `a favorite shows at once and goes back when the server refuses`() = runTest {
    val server = FakeLiveTV()
    val model = LiveTVModel(server, "a", defaults(), backgroundScope)
    model.start()
    val channel = assertNotNull(model.guide.value.channel(at = 3))
    model.setFavorite(true, channel)
    assertEquals(listOf("c3"), model.favorites.value.map { it.id })
    assertEquals(true, model.guide.value.channel(at = 3)?.isFavorite)

    server.refuseFavorites()
    assertFailsWith<IOException> { model.setFavorite(false, channel) }
    assertEquals(listOf("c3"), model.favorites.value.map { it.id })
    assertEquals(true, model.guide.value.channel(at = 3)?.isFavorite)
  }

  @Test
  fun `the last group and the tab come back on the next launch`() = runTest {
    val defaults = defaults()
    val first = LiveTVModel(FakeLiveTV(), "a", defaults, backgroundScope)
    assertFalse(first.isAvailable.value)
    first.checkAvailability()
    first.start()
    first.select(LiveChannelGroup.Named("SPORTS"))
    val second = LiveTVModel(FakeLiveTV(), "a", defaults, backgroundScope)
    assertTrue(second.isAvailable.value)
    assertEquals(LiveChannelGroup.Named("SPORTS"), second.selected.value)
    // another account has its own.
    val other = LiveTVModel(FakeLiveTV(), "b", defaults, backgroundScope)
    assertFalse(other.isAvailable.value)
    assertEquals(LiveChannelGroup.All, other.selected.value)
  }

  @Test
  fun `hidden groups leave the list without moving a row`() = runTest {
    val store = LiveGuideStore(LiveChannelGroup.All, FakeLiveTV(), backgroundScope, hidden = setOf("NEWS"), opening = 10, pageSize = 50)
    store.start()
    // the first channels are all hidden, which is not an empty list.
    assertEquals(LiveGuideStore.Phase.loading, store.phase.value)
    store.show(rows = 0 until 10, from = at(0.0), to = at(1.0))
    until { store.total.value == 40 || store.total.value == 90 }
    assertEquals("c60", store.channel(at = 0)?.id)
    until { store.total.value == 90 }
    assertEquals("c60", store.channel(at = 0)?.id)
    assertEquals("c100", store.channel(at = 40)?.id)
    assertEquals("c149", store.channel(at = 89)?.id)
    until { store.program(on = "c60", at = at(0.5)) != null }
    assertNotNull(store.program(on = "c60", at = at(0.5)))
    // a reload keeps the rows it has not read again yet.
    store.reload()
    assertEquals(90, store.total.value)
  }

  @Test
  fun `hidden groups are saved and leave the choices`() = runTest {
    val defaults = defaults()
    val model = LiveTVModel(FakeLiveTV(), "a", defaults, backgroundScope)
    model.start()
    model.select(LiveChannelGroup.Named("SPORTS"))
    model.setHidden(true, listOf(LiveChannelGroup.Named("SPORTS"), LiveChannelGroup.Favorites))
    model.applyHidden()
    assertEquals(listOf(LiveChannelGroup.All, LiveChannelGroup.Favorites, LiveChannelGroup.Named("NEWS")), model.choices)
    assertEquals(LiveChannelGroup.All, model.selected.value)
    until { model.guide.value.total.value == 110 }
    assertEquals(110, model.guide.value.total.value)

    val next = LiveTVModel(FakeLiveTV(), "a", defaults, backgroundScope)
    assertEquals(setOf("SPORTS"), next.hiddenGroups.value)
    next.setHidden(false, next.hiddenGroups.value.map { LiveChannelGroup.Named(it) })
    next.applyHidden()
    until { next.guide.value.total.value == 150 }
    assertEquals(150, next.guide.value.total.value)
  }

  @Test
  fun `a group the provider dropped falls back to every channel`() = runTest {
    val defaults = defaults()
    defaults.setString("livetv.group.a", "group:GONE")
    val model = LiveTVModel(FakeLiveTV(), "a", defaults, backgroundScope)
    assertEquals(LiveChannelGroup.Named("GONE"), model.selected.value)
    model.start()
    assertEquals(LiveChannelGroup.All, model.selected.value)
  }
}

class LiveStreamTests {
  private val server = "https://media.test/jellyfin"

  private fun streams(json: String): List<LiveStream> =
    JellyfinService.liveStreams(mediaSourceFixtures(json), server = server, channelID = "c", authorization = "token")

  @Test
  fun `the providers streams open directly in the servers order`() {
    val found = streams(
      """[{"Id":"1","IsRemote":true,"SupportsDirectPlay":true,"Path":"http://tv.test/1.m3u8"},
      {"Id":"2","IsRemote":true,"SupportsDirectPlay":true,"Path":"http://tv.test/1.ts","RequiredHttpHeaders":{"User-Agent":"x"}},
      {"Id":"3","IsRemote":true,"SupportsDirectPlay":true,"Path":"http://tv.test/1.ts"}]""",
    )
    assertEquals(listOf("http://tv.test/1.m3u8", "http://tv.test/1.ts"), found.map { it.url })
    // a provider never gets the server's token.
    assertEquals(listOf(emptyMap(), mapOf("User-Agent" to "x")), found.map { it.headers })
  }

  @Test
  fun `a shared tuner stream uses the servers public address`() {
    val found = streams(
      """[{"Id":"1","IsRemote":false,"SupportsDirectPlay":true,"Path":"http://127.0.0.1:8096/LiveTv/LiveStreamFiles/abc/stream.ts"}]""",
    )
    assertEquals(
      listOf(LiveStream("https://media.test/jellyfin/LiveTv/LiveStreamFiles/abc/stream.ts", mapOf("Authorization" to "token"))),
      found,
    )
  }

  @Test
  fun `a transcode comes after every direct stream`() {
    val found = streams(
      """[{"Id":"1","IsRemote":true,"SupportsDirectPlay":true,"Path":"/dev/tuner0","TranscodingUrl":"/videos/c/master.m3u8"},
      {"Id":"2","IsRemote":true,"SupportsDirectPlay":true,"Path":"http://tv.test/1.ts"}]""",
    )
    assertEquals(listOf("http://tv.test/1.ts", "https://media.test/jellyfin/videos/c/master.m3u8"), found.map { it.url })
  }
}

/** The calls themselves, against a stub server. */
class LiveTVServiceTests {
  private val stub = StubHttp { request ->
    val tuner = request.url.host == "tuner.test"
    when (request.path) {
      "/UserViews" -> StubResponse(200, """{"Items":[{"Id":"l","Name":"Live TV","CollectionType":"livetv"}]}""")
      "/Genres" -> StubResponse(
        200,
        """{"Items":[{"Id":"a","Name":"NEWS"},{"Id":"b","Name":"KIDS"},{"Id":"c","Name":"NEWS"},{"Id":"d","Name":"24/7 | A-D"}]}""",
      )
      "/LiveTv/Channels" -> when {
        // names are split at each "|", as a server does, so only the ID finds this one.
        request.query("genres")?.contains("|") == true -> StubResponse(200, """{"TotalRecordCount":0,"Items":[]}""")
        request.query("genreIds") == "d" -> StubResponse(200, """{"TotalRecordCount":1,"Items":[{"Id":"9","Name":"Batman"}]}""")
        else -> {
          val filtered = if (tuner) request.query("isNews") != null || request.query("isSports") != null else request.query("genres") != null
          StubResponse(
            200,
            """{"TotalRecordCount":${if (filtered) 12 else 200},"Items":[{"Id":"1","Name":"ABC","ChannelNumber":"7","ImageTags":{"Primary":"t"},"UserData":{"IsFavorite":true}},{"Id":"2","Name":" "}]}""",
          )
        }
      }
      "/LiveTv/Programs" -> StubResponse(
        200,
        """{"Items":[{"Id":"p","Name":"News","ChannelId":"1","StartDate":"2026-12-21T19:00:00.000Z","EndDate":"2026-12-21T22:00:00.0000000Z"},
        {"Id":"q","Name":"Broken","ChannelId":"1","StartDate":"2026-12-21T22:00:00.000Z","EndDate":"2026-12-21T19:00:00.000Z"}]}""",
      )
      else -> null
    }
  }

  private fun service(host: String): JellyfinService = JellyfinService(
    session = StoredSession(
      server = "https://$host",
      serverName = "Test",
      userID = jf("u"),
      userName = "user",
      accessToken = "token",
      deviceID = "device",
    ),
    clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "1", deviceName = "Test"),
    http = stub.client,
  )

  @Test
  fun `rows with no name or backward times are dropped`() = runTest {
    val service = service("playlist.test")
    val page = service.liveChannels(LiveChannelGroup.All, startIndex = 0, limit = 60)
    assertEquals(200, page.total)
    assertEquals(
      listOf(LiveChannel(id = "1", name = "ABC", number = "7", logo = ImageRef("1", ImageRef.Kind.primary, "t"), isFavorite = true)),
      page.channels,
    )
    val programs = service.livePrograms(listOf("1"), from = at(0.0), to = at(1.0))
    assertEquals(listOf("p"), programs.map { it.id })
    // servers write dates with three or seven decimals.
    assertEquals(180 * 60, programs.first().end.epochSecond - programs.first().start.epochSecond)
    assertTrue(service.hasLiveTV())
  }

  @Test
  fun `a group with a bar in its name has its channels`() = runTest {
    // straight away, as at launch with this group saved.
    val page = service("playlist.test").liveChannels(LiveChannelGroup.Named("24/7 | A-D"), startIndex = 0, limit = 60)
    assertEquals(listOf("Batman"), page.channels.map { it.name })
  }

  @Test
  fun `a providers groups count only when the server filters by them`() = runTest {
    assertEquals(
      listOf<LiveChannelGroup>(LiveChannelGroup.Named("NEWS"), LiveChannelGroup.Named("KIDS"), LiveChannelGroup.Named("24/7 | A-D")),
      service("playlist.test").liveGroups(),
    )
    // this one ignores the group filter, and knows which channels show news and sports.
    assertEquals(
      listOf<LiveChannelGroup>(
        LiveChannelGroup.InCategory(LiveChannelGroup.Category.news),
        LiveChannelGroup.InCategory(LiveChannelGroup.Category.sports),
      ),
      service("tuner.test").liveGroups(),
    )
  }
}

class LiveRecoveryTests {
  @Test
  fun `a dead channel runs out of tries`() {
    val recovery = LiveRecovery()
    assertEquals(listOf(0.5, 2.0, 5.0, null), (0 until 4).map { recovery.next(at = it.toDouble()) })
  }

  @Test
  fun `only a minute of playback gives the tries back`() {
    val recovery = LiveRecovery()
    recovery.next(at = 0.0)
    recovery.played(at = 1.0)
    recovery.played(at = 30.0)
    assertEquals(2.0, recovery.next(at = 31.0))
    // the minute counts from the last break, not from the first picture.
    recovery.played(at = 40.0)
    recovery.played(at = 95.0)
    assertEquals(5.0, recovery.next(at = 96.0))
    recovery.played(at = 100.0)
    recovery.played(at = 160.0)
    assertEquals(0.5, recovery.next(at = 161.0))
  }
}

class LiveEdgeTests {
  /** A stream in ten-second segments: the distance climbs and drops all the time. */
  private fun run(edge: LiveEdge, from: Double, seconds: Double, offset: Double = 0.0, playing: Boolean = true): Set<Boolean> {
    val seen = mutableSetOf<Boolean>()
    for (step in 0 until (seconds * 4).toInt()) {
      val time = from + step / 4.0
      edge.update(distance = offset + 4 + abs(time % 10), playing = playing, buffering = false, at = time)
      seen.add(edge.isBehind)
    }
    return seen
  }

  @Test
  fun `a moving buffer never changes the answer`() {
    val edge = LiveEdge()
    assertEquals(setOf(false), run(edge, from = 0.0, seconds = 120.0))
    edge.jumpedBack()
    assertEquals(setOf(true), run(edge, from = 120.0, seconds = 120.0, offset = 10.0))
    edge.returnedToLive()
    assertEquals(setOf(false), run(edge, from = 240.0, seconds = 120.0))
  }

  @Test
  fun `only a long pause puts the viewer behind`() {
    val edge = LiveEdge()
    run(edge, from = 0.0, seconds = 20.0)
    assertEquals(setOf(false), run(edge, from = 20.0, seconds = 3.0, playing = false))
    assertTrue(true in run(edge, from = 23.0, seconds = 4.0, playing = false))
  }

  @Test
  fun `a jump that lands near live counts as live`() {
    val edge = LiveEdge()
    run(edge, from = 0.0, seconds = 20.0)
    edge.jumpedBack()
    edge.update(distance = 22.0, playing = true, buffering = false, at = 20.0)
    assertTrue(edge.reachesLive(by = 10.0))
    edge.update(distance = 34.0, playing = true, buffering = false, at = 20.25)
    assertFalse(edge.reachesLive(by = 10.0))
  }
}

class LiveChannelInSearchTests {
  @Test
  fun `a name that starts with the search comes first`() {
    val names = listOf("SPORTSNET ONE", "CA | TSN 2", "TSN 1", "Spectrum Sportsnet", "TSN+", "CA: Tsn 4K")
    val channels = names.map { LiveChannel(id = it, name = it) }
    assertEquals(
      listOf("TSN 1", "TSN+", "CA | TSN 2", "CA: Tsn 4K", "SPORTSNET ONE", "Spectrum Sportsnet"),
      channels.bestMatches("tsn ").map { it.name },
    )
    // punctuation alone has nothing to rank by.
    assertEquals(names, channels.bestMatches("+").map { it.name })
  }

  @Test
  fun `a channel listed as a movie is not a title`() {
    fun item(json: String) = decodeJellyfinFixture(BaseItemDto.serializer(), json)
    // aiostreams answers a movie search with live channels too.
    val channel = item(
      """{"Genres":["SPORTS NETWORKS"],"Id":"${jf("1")}","Name":"SPORTSNET","PrimaryImageAspectRatio":1,"Type":"Movie"}""",
    )
    val movie = item("""{"Id":"${jf("2")}","Name":"Dune","PrimaryImageAspectRatio":0.67,"ProductionYear":2021,"Type":"Movie"}""")
    // a home video has a wide picture, but also a length.
    val video = item("""{"Id":"${jf("3")}","Name":"Beach","PrimaryImageAspectRatio":1.78,"RunTimeTicks":600000000,"Type":"Movie"}""")
    assertEquals(listOf("Dune", "Beach"), JellyfinService.searchEntries(listOf(channel, movie, video)).map { it.title.name })
  }
}
