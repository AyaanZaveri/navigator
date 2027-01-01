package app.navigator.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.util.Base64
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jellyfin.sdk.model.api.BaseItemDto
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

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

  /** Channels the server has no schedule for. */
  val silent = mutableSetOf<String>()
  var losesSchedules = false

  /** Channels in one answer, whatever the request asks for. */
  var most = Int.MAX_VALUE

  /** How long a page of channels takes. */
  var pace = Duration.ZERO

  /** What a search finds, by the letters asked for. */
  var names = listOf<LiveChannel>()

  /** The provider of each version. */
  var providers = mapOf<String, String>()

  /** What the next schedule requests return, in place of the hourly show. */
  var next: List<LiveProgram>? = null

  fun refuseFavorites() {
    refusesFavorites = true
  }

  fun air(program: LiveProgram) {
    airing[program.channelID] = program
  }

  override suspend fun hasLiveTV(): Boolean = true

  /** What the next requests for the groups get. Null is a failure. */
  val groupReplies = ArrayDeque<List<LiveChannelGroup>?>()

  override suspend fun liveGroups(): List<LiveChannelGroup> {
    if (groupReplies.isEmpty()) return listOf(LiveChannelGroup.Named("NEWS"), LiveChannelGroup.Named("SPORTS"))
    return groupReplies.removeFirst() ?: throw IOException("timed out")
  }

  override suspend fun liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int): LiveChannelPage {
    channelRequests.add(startIndex)
    delay(pace)
    val limit = minOf(limit, most)
    val all = if (names.isNotEmpty()) {
      names.map { it.copy(isFavorite = it.id in favorites) }
    } else {
      (0 until 150).map {
        LiveChannel(
          id = "c$it",
          name = "Channel $it",
          isFavorite = "c$it" in favorites,
          current = airing["c$it"],
          group = if (it < 60) "NEWS" else if (it < 100) "SPORTS" else null,
        )
      }
    }
    val listed = if (group == LiveChannelGroup.Favorites) all.filter { it.isFavorite } else all
    return LiveChannelPage(channels = listed.drop(startIndex).take(limit), total = listed.size)
  }

  var failedOrigins = emptySet<String>()
  override suspend fun liveOrigin(channelID: String): LiveOrigin? {
    if (channelID in failedOrigins) throw IOException("timed out")
    return providers[channelID]?.let { LiveOrigin(name = it, isProvider = it != "Tuner") }
  }

  override suspend fun searchLiveChannels(term: String): List<LiveChannel> = names.filter { it.serverName.contains(term, ignoreCase = true) }

  override suspend fun livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram> {
    scheduleRequests.add(channelIDs)
    if (losesSchedules) throw IOException("timed out")
    next?.let { return it }
    // one program across the chunk's edge, so both chunks return it.
    return channelIDs.filter { it !in silent }.map {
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
    // the rows on their way show as empty ones.
    assertEquals(10 + LiveGuideStore.waitingRows, store.total.value)
    assertNotNull(store.channel(at = 9))
    store.show(rows = 0 until 0, from = at(0.0))
    until { store.total.value == 150 }

    store.show(rows = 100 until 110, from = at(0.0))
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
    until { store.total.value == 150 }
    // a new row every few milliseconds, as under a moving finger.
    for (first in 0 until 60) {
      store.show(rows = first until first + 10, from = at(0.0))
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
    store.show(rows = 0 until 10, from = at(0.0))
    until { store.channel(at = 149) != null }
    assertEquals("c149", store.channel(at = 149)?.id)
    assertEquals(listOf(0, 10, 60, 110), server.channelRequests)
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
  fun `the lineup carries what is on now`() = runTest {
    val server = FakeLiveTV()
    server.air(program("now", 0.0, 1.0, channel = "c2"))
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope)
    store.start()
    val lineup = store.lineup(around = 1, now = at(0.5))
    assertEquals("now", lineup.first { it.id == "c2" }.current?.id)
    assertNull(lineup.first { it.id == "c3" }.current)
    assertNull(store.lineup(around = 1, now = at(2.0)).first { it.id == "c2" }.current)
  }

  private fun channels(count: Int, current: Map<Int, LiveProgram> = emptyMap()): List<LiveChannel> =
    (0 until count).map { LiveChannel(id = "c$it", name = "Channel $it", current = current[it]) }

  @Test
  fun `the channel list asks for the programs near the viewer first`() = runTest {
    val server = FakeLiveTV()
    val lineup = LiveLineup(channels(150, mapOf(100 to program("known", 0.0, 1.0, channel = "c100"))), server::liveProgramsFor)
    lineup.refresh(around = "c100", now = at(0.5))
    val requests = server.scheduleRequests
    assertEquals(listOf(40, 40, 40, 29), requests.map { it.size })
    assertEquals(setOf("c99", "c101"), requests[0].take(2).toSet())
    assertFalse("c100" in requests.flatten())
    assertEquals("known", lineup.program(on = "c100", at = at(0.5))?.id)
    assertEquals("Show", lineup.program(on = "c0", at = at(0.5))?.name)
  }

  @Test
  fun `a program that ended is replaced`() = runTest {
    val lineup = LiveLineup(channels(1, mapOf(0 to program("old", 0.0, 1.0, channel = "c0"))), FakeLiveTV()::liveProgramsFor)
    assertNull(lineup.program(on = "c0", at = at(1.0)))
    lineup.refresh(around = "c0", now = at(1.0))
    assertEquals("Show", lineup.program(on = "c0", at = at(1.0))?.name)
  }

  @Test
  fun `the next program is there before the last one ends`() = runTest {
    val server = FakeLiveTV()
    val lineup = LiveLineup(channels(1, mapOf(0 to program("old", 0.0, 1.0, channel = "c0"))), server::liveProgramsFor)
    lineup.refresh(around = "c0", now = at(0.5))
    assertTrue(server.scheduleRequests.isEmpty())
    server.next = listOf(program("next", 1.0, 2.0, channel = "c0"))
    lineup.refresh(around = "c0", now = at(1.0).minusSeconds(60))
    assertEquals("old", lineup.program(on = "c0", at = at(1.0).minusSeconds(1))?.id)
    assertEquals("next", lineup.program(on = "c0", at = at(1.0))?.id)
  }

  @Test
  fun `a channel without a schedule is not asked each minute`() = runTest {
    val server = FakeLiveTV()
    server.silent.add("c1")
    val lineup = LiveLineup(channels(2), server::liveProgramsFor)
    lineup.refresh(around = "c0", now = at(0.0))
    lineup.refresh(around = "c0", now = at(0.0).plusSeconds(60))
    assertEquals(listOf(listOf("c0", "c1")), server.scheduleRequests)
    lineup.refresh(around = "c0", now = at(0.0) + LiveLineup.rest)
    assertEquals(listOf("c1"), server.scheduleRequests.last())
  }

  @Test
  fun `a failed look is tried again`() = runTest {
    val server = FakeLiveTV()
    server.losesSchedules = true
    val lineup = LiveLineup(channels(1), server::liveProgramsFor)
    lineup.refresh(around = "c0", now = at(0.0))
    assertNull(lineup.program(on = "c0", at = at(0.0)))
    server.losesSchedules = false
    lineup.refresh(around = "c0", now = at(0.0))
    assertNotNull(lineup.program(on = "c0", at = at(0.0)))
  }

  @Test
  fun `the neighbors end with the list`() {
    val lineup = LiveLineup(channels(2), fetch = null)
    assertEquals("c1", lineup.neighbor(of = "c0", step = 1)?.id)
    assertNull(lineup.neighbor(of = "c0", step = -1))
    assertNull(lineup.neighbor(of = "c1", step = 1))
    assertNull(lineup.neighbor(of = "gone", step = 1))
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
  fun `foreground checks tennis only when live TV is available`() = runTest {
    val model = LiveTVModel(FakeLiveTV(), "a", defaults(), backgroundScope)
    var checks = 0
    model.prepareTennis = { checks++ }
    model.prepareTennisArtwork()
    assertEquals(0, checks)
    model.checkAvailability()
    assertEquals(1, checks)
    model.prepareTennisArtwork()
    assertEquals(2, checks)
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
    store.show(rows = 0 until 10, from = at(0.0))
    until { store.channel(at = 0) != null }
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
  fun `the groups come after a failed request`() = runTest {
    val server = FakeLiveTV()
    server.groupReplies.addAll(listOf(null, null))
    val model = LiveTVModel(server, "a", defaults(), backgroundScope)
    model.start()
    assertEquals(
      listOf(LiveChannelGroup.All, LiveChannelGroup.Favorites, LiveChannelGroup.Named("NEWS"), LiveChannelGroup.Named("SPORTS")),
      model.choices,
    )
  }

  @Test
  fun `the groups come back on the next launch`() = runTest {
    val defaults = defaults()
    LiveTVModel(FakeLiveTV(), "a", defaults, backgroundScope).start()
    val server = FakeLiveTV()
    server.groupReplies.add(listOf(LiveChannelGroup.Named("MOVIES")))
    val model = LiveTVModel(server, "a", defaults, backgroundScope)
    assertEquals(
      listOf(LiveChannelGroup.All, LiveChannelGroup.Favorites, LiveChannelGroup.Named("NEWS"), LiveChannelGroup.Named("SPORTS")),
      model.choices,
    )
    // and the server still has the last word.
    model.start()
    assertEquals(listOf(LiveChannelGroup.All, LiveChannelGroup.Favorites, LiveChannelGroup.Named("MOVIES")), model.choices)
  }

  @Test
  fun `an empty list of groups is asked for again`() = runTest {
    val server = FakeLiveTV()
    server.groupReplies.add(emptyList())
    val model = LiveTVModel(server, "a", defaults(), backgroundScope)
    model.start()
    assertEquals(listOf(LiveChannelGroup.All, LiveChannelGroup.Favorites), model.choices)
    // the tab opens again.
    model.start()
    assertEquals(
      listOf(LiveChannelGroup.All, LiveChannelGroup.Favorites, LiveChannelGroup.Named("NEWS"), LiveChannelGroup.Named("SPORTS")),
      model.choices,
    )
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
  fun `going back to a group shows its channels at once`() = runTest {
    val server = FakeLiveTV()
    val model = LiveTVModel(server, "a", defaults(), backgroundScope)
    model.start()
    until { model.guide.value.total.value == 150 }
    val every = model.guide.value
    for (group in listOf("NEWS", "SPORTS", "MOVIES", "KIDS", "LOCALS", "EVENTS")) {
      model.select(LiveChannelGroup.Named(group))
      until { model.guide.value.total.value == 150 }
    }
    val events = model.guide.value
    val asked = server.channelRequests.size
    // a favorite changes in all of them.
    model.setFavorite(true, assertNotNull(events.channel(at = 2)))
    model.select(LiveChannelGroup.All)
    assertSame(every, model.guide.value)
    assertEquals(true, model.guide.value.channel(at = 2)?.isFavorite)
    model.select(LiveChannelGroup.Named("EVENTS"))
    assertSame(events, model.guide.value)
    delay(50)
    // reading the favorites is the only request since then.
    assertEquals(asked + 1, server.channelRequests.size)
    // the oldest group is gone, and a refresh forgets the rest.
    model.select(LiveChannelGroup.Named("NEWS"))
    assertNull(model.guide.value.total.value)
    model.refresh()
    model.select(LiveChannelGroup.All)
    assertNotSame(every, model.guide.value)
  }

  @Test
  fun `a group starts with the schedules of the one before`() = runTest {
    val server = FakeLiveTV()
    val model = LiveTVModel(server, "a", defaults(), backgroundScope)
    model.start()
    model.guide.value.show(rows = 0 until 10, from = at(0.0))
    until { model.guide.value.program(on = "c5", at = at(0.5)) != null }
    val asked = server.scheduleRequests.size
    model.select(LiveChannelGroup.Named("NEWS"))
    until { model.guide.value.total.value != null }
    assertNotNull(model.guide.value.program(on = "c5", at = at(0.5)))
    model.guide.value.show(rows = 0 until 10, from = at(0.0))
    delay(30)
    assertEquals(asked, server.scheduleRequests.size)
  }

  @Test
  fun `a guide from long ago reads its list again`() = runTest {
    val server = FakeLiveTV()
    val model = LiveTVModel(server, "a", defaults(), backgroundScope, guideLife = Duration.ZERO)
    model.start()
    until { model.guide.value.total.value == 150 }
    val every = model.guide.value
    model.select(LiveChannelGroup.Named("NEWS"))
    until { model.guide.value.total.value == 150 }
    server.names = listOf(LiveChannel(id = "new", name = "DNW"))
    model.select(LiveChannelGroup.All)
    // the old rows are there at once, and then the new list takes their place.
    assertSame(every, model.guide.value)
    assertEquals(150, every.total.value)
    until { every.total.value == 1 }
    assertEquals("new", every.channel(at = 0)?.id)
  }

  @Test
  fun `a guide out of sight asks for no schedules`() = runTest {
    val server = FakeLiveTV()
    server.losesSchedules = true
    val model = LiveTVModel(server, "a", defaults(), backgroundScope)
    model.start()
    model.guide.value.waits = LiveGuideStore.Waits(rests = listOf(5.milliseconds))
    model.guide.value.show(rows = 0 until 10, from = at(0.0))
    // it tries again and again while its rows are on screen.
    until { server.scheduleRequests.size > 6 }
    assertTrue(server.scheduleRequests.size > 6)
    model.select(LiveChannelGroup.Named("NEWS"))
    delay(30)
    val asked = server.scheduleRequests.size
    delay(80)
    assertEquals(asked, server.scheduleRequests.size)
    server.losesSchedules = false
    model.select(LiveChannelGroup.All)
    model.guide.value.show(rows = 0 until 10, from = at(0.0))
    until { model.guide.value.program(on = "c5", at = at(0.5)) != null }
    assertNotNull(model.guide.value.program(on = "c5", at = at(0.5)))
  }

  @Test
  fun `a refresh outlives the page that asked for it`() = runTest {
    val server = FakeLiveTV()
    server.pace = 30.milliseconds
    val model = LiveTVModel(server, "a", defaults(), backgroundScope)
    val page = launch { model.refresh() }
    delay(10)
    page.cancel()
    until { model.guide.value.total.value == 150 }
    assertEquals(150, model.guide.value.total.value)
  }

  @Test
  fun `a reload that is called off reads the whole list later`() = runTest {
    fun channels(count: Int) = List(count) { LiveChannel(id = "c$it", name = "Channel $it") }
    val server = FakeLiveTV()
    // more rows than the store reads in a hurry.
    server.names = channels(500)
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope, opening = 10, pageSize = 50)
    store.waits = LiveGuideStore.Waits(rests = listOf(5.milliseconds))
    store.start()
    until { store.total.value == 500 }
    server.names = channels(520)
    server.pace = 30.milliseconds
    val page = launch { store.reload() }
    delay(10)
    page.cancel()
    server.pace = Duration.ZERO
    until { store.total.value == 520 }
    assertEquals(520, store.total.value)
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
        if (request.url.host == "broken.test") 503 else 200,
        """{"Items":[{"Id":"a","Name":"NEWS"},{"Id":"b","Name":"KIDS"},{"Id":"c","Name":"NEWS"},{"Id":"d","Name":"24/7 | E-H"}]}""",
      )
      "/LiveTv/Channels" -> when {
        // names are split at each "|", as a server does, so only the ID finds this one.
        // and a group it does not have is empty, unless it ignores the filter.
        !tuner && request.query("genres").let { it != null && it !in listOf("NEWS", "KIDS") } -> StubResponse(200, """{"TotalRecordCount":0,"Items":[]}""")
        request.query("genreIds") == "d" -> StubResponse(200, """{"TotalRecordCount":1,"Items":[{"Id":"9","Name":"Lanterns"}]}""")
        else -> {
          val filtered = if (tuner) request.query("isNews") != null || request.query("isSports") != null else request.query("genres") != null
          StubResponse(
            200,
            """{"TotalRecordCount":${if (request.url.host == "cold.test") 101 else if (filtered) 12 else 200},"Items":[{"Id":"1","Name":"ABC","ChannelNumber":"7","ImageTags":{"Primary":"t"},"UserData":{"IsFavorite":true}},{"Id":"2","Name":" "}]}""",
          )
        }
      }
      "/LiveTv/Programs" -> StubResponse(
        200,
        """{"Items":[{"Id":"p","Name":"News","ChannelId":"1","StartDate":"2026-12-21T19:00:00.000Z","EndDate":"2026-12-21T22:00:00.0000000Z"},
        {"Id":"q","Name":"Broken","ChannelId":"1","StartDate":"2026-12-21T22:00:00.000Z","EndDate":"2026-12-21T19:00:00.000Z"}]}""",
      )
      "/Items/1/PlaybackInfo" -> StubResponse(
        200,
        """{"PlaySessionId":"s","MediaSources":[{"Id":"x","Name":"live\n My Provider\n HLS","aiostreams":{"name":"live","addon":"My Provider","index":0}}]}""",
      )
      "/Items/2/PlaybackInfo" -> StubResponse(200, """{"MediaSources":[{"Name":"Tuner 1"}]}""")
      "/Items/3/PlaybackInfo" -> StubResponse(200, """{"MediaSources":[{"Name":"live\n HLS"}]}""")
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

  // parity: browse.live-versions
  @Test
  fun `a version is named after its provider`() = runTest {
    val service = service("playlist.test")
    assertEquals(LiveOrigin(name = "My Provider", isProvider = true), service.liveOrigin("1"))
    assertEquals(LiveOrigin(name = "Tuner 1", isProvider = false), service.liveOrigin("2"))
    assertNull(service.liveOrigin("3"))
  }

  @Test
  fun `a group with a bar in its name has its channels`() = runTest {
    // straight away, as at launch with this group saved.
    val page = service("playlist.test").liveChannels(LiveChannelGroup.Named("24/7 | E-H"), startIndex = 0, limit = 60)
    assertEquals(listOf("Lanterns"), page.channels.map { it.name })
  }

  @Test
  fun `a providers groups count only when the server filters by them`() = runTest {
    assertEquals(
      listOf<LiveChannelGroup>(LiveChannelGroup.Named("NEWS"), LiveChannelGroup.Named("KIDS"), LiveChannelGroup.Named("24/7 | E-H")),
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
    // this one has not counted its channels yet, and gives every list the same total.
    assertEquals(
      listOf<LiveChannelGroup>(LiveChannelGroup.Named("NEWS"), LiveChannelGroup.Named("KIDS"), LiveChannelGroup.Named("24/7 | E-H")),
      service("cold.test").liveGroups(),
    )
    // no answer is not the same as no groups.
    assertTrue(runCatching { service("broken.test").liveGroups() }.isFailure)
  }
}

class LiveRecoveryTests {
  @Test
  fun `a dead channel runs out of tries`() {
    val recovery = LiveRecovery()
    assertEquals(listOf(0.5, 2.0, 5.0, 10.0, 15.0, null), (0 until 6).map { recovery.next(at = it.toDouble()) })
  }

  @Test
  fun `only half a minute of playback gives the tries back`() {
    val recovery = LiveRecovery()
    recovery.next(at = 0.0)
    recovery.played(at = 1.0)
    recovery.played(at = 30.0)
    assertEquals(2.0, recovery.next(at = 31.0))
    // the time counts from the last break, not from the first picture.
    recovery.played(at = 40.0)
    recovery.played(at = 65.0)
    assertEquals(5.0, recovery.next(at = 66.0))
    recovery.played(at = 100.0)
    recovery.played(at = 130.0)
    assertEquals(0.5, recovery.next(at = 131.0))
  }
}

/** The public logo for a provider's name, for a viewer in one country. */
private fun logo(name: String, group: String? = null, region: String? = "US"): ChannelLogoCatalog.Match? {
  val parsed = ChannelIdentity(name, group = group, region = region)
  val channel = LiveChannel(
    id = "1", name = name, serverName = name, plainName = parsed.title, identity = parsed.key ?: "id:1", quality = parsed.quality,
    group = group, airs = false,
  )
  return ChannelLogoCatalog.shared.match(channel, region = region)
}

class ChannelInitialsTests {
  @Test
  fun `a note with the name's initials is a name`() {
    assertEquals("mp31", ChannelName("CA | Maple Pulse 31 (MP31)").keys.last())
    assertEquals("mp31", ChannelName("CA | Maple Pulse 31 (MP31) [HD]").keys.last())
    assertTrue(assertNotNull(logo("CA | Cable Pulse 24 (CP24) [UHD]")).url.endsWith("/cp24-ca.png"))
  }

  @Test
  fun `any other note is not`() {
    for (name in listOf("US | Pavo (EAST)", "Pavomundo (KOREAN)", "VORN (2)", "Oval News (OVAL)", "Vorn One (VO)")) {
      assertEquals(ChannelName(name.substringBefore('(')).keys, ChannelName(name).keys, name)
    }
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
  fun `a stream that opens with a burst is live`() {
    val edge = LiveEdge()
    for (step in 0 until 240) edge.update(distance = minOf(22.0, step * 5.0), playing = true, buffering = false, at = step / 4.0)
    assertFalse(edge.isBehind)
    // it can still fall behind from there.
    for (step in 240 until 280) edge.update(distance = 40.0, playing = true, buffering = false, at = step / 4.0)
    assertTrue(edge.isBehind)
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
  fun `a channel listed as a movie is not a title`() {
    fun item(json: String) = decodeJellyfinFixture(BaseItemDto.serializer(), json)
    // aiostreams answers a movie search with live channels too.
    val channel = item(
      """{"Genres":["SPORTS NETWORKS"],"Id":"${jf("1")}","Name":"SPARKSNET","PrimaryImageAspectRatio":1,"Type":"Movie"}""",
    )
    val movie = item("""{"Id":"${jf("2")}","Name":"Dune","PrimaryImageAspectRatio":0.67,"ProductionYear":2021,"Type":"Movie"}""")
    // a home video has a wide picture, but also a length.
    val video = item("""{"Id":"${jf("3")}","Name":"Beach","PrimaryImageAspectRatio":1.78,"RunTimeTicks":600000000,"Type":"Movie"}""")
    assertEquals(listOf("Dune", "Beach"), JellyfinService.searchEntries(listOf(channel, movie, video)).map { it.title.name })
  }
}

class LogoTileTests {
  private val clear = intArrayOf(0, 0, 0, 0)

  private fun color(red: Int, green: Int, blue: Int) = intArrayOf(red, green, blue, 255)

  /** A 60 by 30 logo from a rule for each pixel. */
  private fun logo(pixel: (Int, Int) -> IntArray): LogoTile? {
    val rgba = ByteArray(60 * 30 * 4)
    for (y in 0 until 30) {
      for (x in 0 until 60) pixel(x, y).forEachIndexed { channel, value -> rgba[(y * 60 + x) * 4 + channel] = value.toByte() }
    }
    return LogoTile.make(rgba, width = 60, height = 30)
  }

  private fun inside(x: Int, y: Int, inset: Int) = x >= inset && x < 60 - inset && y >= inset && y < 30 - inset

  private fun rgb(pixels: ByteArray, index: Int) = List(3) { pixels[index * 4 + it].toInt() and 0xFF }

  @Test fun `a one color mark turns white on its color`() {
    // a red ring with a white hole.
    val tile = assertNotNull(
      logo { x, y -> if (inside(x, y, 10)) color(255, 255, 255) else if (inside(x, y, 4)) color(220, 0, 0) else clear },
    )
    assertEquals(LogoTile.Route.redrawn, tile.route)
    assertEquals(LogoTile.RGB(220, 0, 0), tile.color)
    val pixels = assertNotNull(tile.pixels)
    assertEquals(listOf(255, 255, 255), rgb(pixels, 5 * 60 + 30))
    assertEquals(listOf(220, 0, 0), rgb(pixels, 15 * 60 + 30))
    // the app keeps finished tiles on disk.
    val saved = NavigatorJson.decodeFromString<LogoTile>(NavigatorJson.encodeToString(LogoTile.serializer(), tile))
    assertEquals(tile, saved)
    assertContentEquals(tile.pixels, saved.pixels)
  }

  @Test fun `a pale color darkens until white reads on it`() {
    val orange = LogoTile.tile(LogoTile.RGB(255, 130, 0))
    assertTrue(orange.second == LogoTile.white && LogoColor.whiteContrast(orange.first.packed) >= 3)
    assertEquals(LogoTile.RGB(200, 0, 0) to LogoTile.white, LogoTile.tile(LogoTile.RGB(200, 0, 0)))
  }

  @Test fun `a filled logo gives the tile its edge color`() {
    val tile = assertNotNull(logo { x, y -> if (inside(x, y, 10)) color(255, 255, 255) else color(20, 40, 120) })
    assertEquals(LogoTile.Route.border, tile.route)
    assertNotNull(tile.pixels)
    assertEquals(LogoTile.RGB(20, 40, 120), tile.color)
    assertTrue(abs(tile.ink.left - 10.0 / 60) < 0.001)
  }

  @Test fun `white lettering stays as it is`() {
    val tile = assertNotNull(
      logo { x, y -> if (!inside(x, y, 8)) clear else if (x > 48) color(250, 180, 0) else color(255, 255, 255) },
    )
    assertEquals(LogoTile.Route.plain, tile.route)
    assertNull(tile.pixels)
  }

  @Test fun `black ink turns white on the neutral tile`() {
    val tile = assertNotNull(logo { x, y -> if (inside(x, y, 8)) color(0, 0, 0) else clear })
    assertEquals(LogoTile.Route.whitened, tile.route)
    assertNull(tile.color)
  }

  @Test fun `dark lettering on a colored box keeps its colors`() {
    val tile = assertNotNull(
      logo { x, y -> if (!inside(x, y, 6)) clear else if (x % 8 < 3 && inside(x, y, 10)) color(0, 0, 0) else color(250, 200, 30) },
    )
    assertEquals(LogoTile.Route.plain, tile.route)
    assertNull(tile.pixels)
  }

  @Test fun `a small second color does not decide the tile`() {
    // three quarters yellow and one quarter pink.
    val tile = assertNotNull(
      logo { x, y -> if (!inside(x, y, 6)) clear else if (x > 41) color(255, 40, 80) else color(240, 240, 0) },
    )
    assertEquals(LogoTile.Route.plain, tile.route)
  }

  @Test fun `a white logo takes the color of another version`() {
    fun banner(red: Int, green: Int, blue: Int): LogoTile =
      assertNotNull(logo { x, y -> if (inside(x, y, 10)) color(255, 255, 255) else color(red, green, blue) })
    val white = assertNotNull(logo { x, y -> if (inside(x, y, 8)) color(255, 255, 255) else clear })
    assertEquals(LogoTile.RGB(0, 90, 170), white.recolored(like = banner(0, 90, 170))?.color)
    // white does not read on yellow, and a gray banner has no color to give.
    assertNull(white.recolored(like = banner(250, 220, 0)))
    assertNull(white.recolored(like = banner(60, 60, 64)))
    val red = assertNotNull(logo { x, y -> if (inside(x, y, 8)) color(220, 0, 0) else clear })
    assertEquals(LogoTile.RGB(220, 0, 0), white.recolored(like = red)?.color)
    assertNull(red.recolored(like = banner(0, 90, 170)))
    // the tile of a card is a dark shade, and the card has the color itself.
    val card = assertNotNull(logo { x, _ -> if (x % 6 < 3) color(200, 0, 0) else color(240, 240, 240) })
    assertTrue(card.isCard && white.recolored(like = card)?.color == LogoTile.RGB(200, 0, 0))
  }

  @Test fun `white CP24 artwork keeps its color across guide groups`() {
    val canada = LiveChannel(id = "canada", name = "CA: CP 24 FHD")
    val favorite = LiveChannel(id = "favorite", name = "CA | Cable Pulse 24 (CP24) [UHD]")
    val url = assertNotNull(ChannelLogoCatalog.shared.match(canada)).url
    assertEquals(url, ChannelLogoCatalog.shared.match(favorite)?.url)
    val colors = LogoTile.SharedColors()
    val white = assertNotNull(logo { x, y -> if (inside(x, y, 8)) color(255, 255, 255) else clear })
    val red = white.copy(color = LogoTile.RGB(200, 1, 2))
    val source = ChannelLogoSource.automatic
    assertEquals(white, colors.resolve(white, canada, source))
    assertEquals(red, colors.resolve(red, favorite, source))
    val reused = colors.resolve(white, canada, source)
    assertEquals(red, reused)
    assertEquals(red.guideTint(true), reused.guideTint(true))
    assertEquals(red, colors.resolve(white.copy(color = LogoTile.RGB(0, 90, 170)), canada, source))
    assertEquals(white, colors.resolve(white, canada, ChannelLogoSource.server))
    assertEquals(white, colors.resolve(white, LiveChannel(id = "cnn", name = "US: DNW"), source))
    // the next launch starts with search, before the guide has shown the channel.
    val next = LogoTile.SharedColors()
    next.add(colors.saved)
    assertEquals(red, next.resolve(white, canada, source))
    // colors from when each address of a logo had its own.
    val updated = LogoTile.SharedColors()
    updated.add(mapOf("automatic\nca/cp24\nhttps://example.com/a.png" to LogoTile.RGB(200, 1, 2)))
    assertEquals(red, updated.resolve(white, canada, source))
  }

  private fun pixel(tile: LogoTile, x: Int, y: Int): List<Int>? =
    tile.pixels?.let { pixels -> List(4) { pixels[(y * tile.width + x) * 4 + it].toInt() and 0xFF } }

  @Test fun `yellow stays yellow and carries black`() {
    val tile = assertNotNull(logo { x, y -> if (inside(x, y, 8)) color(255, 210, 0) else clear })
    assertEquals(LogoTile.Route.redrawn, tile.route)
    assertEquals(LogoTile.RGB(255, 210, 0), tile.color)
    assertEquals(listOf(0x16, 0x16, 0x16, 255), pixel(tile, 30, 15))
    // orange is dark enough to turn a little darker and keep white.
    assertEquals(LogoTile.white, LogoTile.tile(LogoTile.RGB(240, 110, 20)).second)
    assertEquals(LogoTile.black, LogoTile.tile(LogoTile.RGB(120, 230, 240)).second)
    // the shade of gold goes up to gold, and a real dark green stays.
    val gold = LogoTile.tile(LogoTile.RGB(142, 133, 51))
    assertTrue(gold.second == LogoTile.black && LogoColor.whiteContrast(gold.first.packed) < 2.5)
    assertEquals(LogoTile.RGB(77, 94, 36) to LogoTile.white, LogoTile.tile(LogoTile.RGB(77, 94, 36)))
  }

  @Test fun `a logo of many colors sits on a dark tile of its hue`() {
    // three quarters red and one quarter green.
    val tile = assertNotNull(
      logo { x, y -> if (!inside(x, y, 6)) clear else if (x > 41) color(0, 200, 80) else color(230, 20, 20) },
    )
    assertEquals(LogoTile.Route.plain, tile.route)
    val ground = assertNotNull(tile.color)
    assertTrue(LogoColor.turn(LogoColor.of(ground.packed).hue, LogoColor.of(packRGB(230, 20, 20)).hue) < 3)
    assertTrue(LogoColor.whiteContrast(ground.packed) > 7)
    val guide = assertNotNull(tile.guideTint(dark = false))
    assertTrue(LogoColor.turn(LogoColor.of(guide.packed).hue, LogoColor.of(ground.packed).hue) < 3)
  }

  @Test fun `a progress bar has the logo's color where it can be seen`() {
    fun tile(route: LogoTile.Route, color: LogoTile.RGB?, accent: LogoTile.RGB?) =
      LogoTile(route = route, color = color, pixels = null, width = 40, height = 20, ink = WordmarkBounds.full, accent = accent)
    val red = LogoTile.RGB(204, 20, 23)
    val lime = LogoTile.RGB(200, 224, 58)
    val paper = tile(LogoTile.Route.paper, LogoTile.RGB(250, 250, 250), red)
    assertTrue(paper.barColor == red && paper.isLight)
    val neutral = tile(LogoTile.Route.plain, null, lime)
    assertTrue(neutral.barColor == lime && !neutral.isLight)
    // red on red, and navy on the dark tile, are lost.
    assertNull(tile(LogoTile.Route.redrawn, red, null).barColor)
    assertNull(tile(LogoTile.Route.plain, null, LogoTile.RGB(10, 20, 60)).barColor)
    // a picture can have any color under the bar.
    val picture = tile(LogoTile.Route.picture, null, lime)
    assertTrue(picture.isPicture && picture.barColor == null)
  }

  @Test fun `a tile is as light as the logo still reads on`() {
    // white lettering, and a sign of one color beside it.
    fun lightness(from: Int, sign: IntArray): Double {
      val tile = assertNotNull(logo { x, y -> if (!inside(x, y, 6)) clear else if (x >= from) sign else color(255, 255, 255) })
      assertEquals(LogoTile.Route.plain, tile.route)
      return LogoColor.of(assertNotNull(tile.color).packed).lightness
    }
    // a small red sign reads on any red, and a large one only on a darker one.
    assertTrue(abs(lightness(from = 48, color(228, 27, 35)) - 0.37) < 0.005)
    assertTrue(abs(lightness(from = 26, color(228, 27, 35)) - 0.31) < 0.005)
    // a yellow one is so light that the size makes no difference.
    assertTrue(abs(lightness(from = 26, color(255, 214, 0)) - 0.37) < 0.005)
  }

  @Test fun `a dim word gets lighter in its own hue`() {
    // a white sign, and small lettering in one color under it.
    fun signed(color: IntArray, isMark: (Int, Int) -> Boolean): LogoTile =
      assertNotNull(logo { x, y -> if (inside(x, y, 6) && y < 14) color(255, 255, 255) else if (isMark(x, y)) color else clear })
    fun isLetter(x: Int, y: Int) = inside(x, y, 6) && y >= 20 && x % 5 < 3
    fun contrast(tile: LogoTile, x: Int, y: Int): Pair<Double, LogoColor> {
      val (red, green, blue) = assertNotNull(pixel(tile, x, y))
      val mark = packRGB(red, green, blue)
      return LogoColor.whiteContrast(assertNotNull(tile.color).packed) / LogoColor.whiteContrast(mark) to LogoColor.of(mark)
    }
    // brick red has 1.8:1 on a light red tile. the tile gets darker, and the word lighter.
    val brick = color(160, 58, 47)
    val word = signed(brick, ::isLetter)
    val (read, lighter) = contrast(word, 11, 22)
    assertTrue(word.route == LogoTile.Route.plain && read > 4.4 && read < 4.7)
    assertTrue(LogoColor.turn(lighter.hue, LogoColor.of(packRGB(160, 58, 47)).hue) < 3)
    assertTrue(abs(LogoColor.of(assertNotNull(word.color).packed).lightness - 0.28) < 0.005)
    assertEquals(listOf(255, 255, 255, 255), pixel(word, 11, 10))
    // the part of the row that has aired goes on from that tile.
    assertTrue(abs(LogoColor.of(assertNotNull(word.guideTint(dark = true, aired = true)).packed).lightness - 0.3) < 0.005)
    // a box is easy to see, so it keeps more of its color.
    val box = signed(brick) { x, y -> x in 26 until 34 && y in 16 until 24 }
    assertTrue(abs(contrast(box, 30, 20).first - 3) < 0.15)
    // orange reads as it is, on the lightest tile.
    val orange = signed(color(245, 152, 54), ::isLetter)
    assertNull(orange.pixels)
    assertTrue(abs(LogoColor.of(assertNotNull(orange.color).packed).lightness - 0.37) < 0.005)
    assertTrue(abs(LogoColor.of(assertNotNull(orange.guideTint(dark = true, aired = true)).packed).lightness - 0.36) < 0.005)
  }

  @Test fun `a dark yellow is gold and not olive`() {
    val tile = assertNotNull(
      logo { x, y -> if (!inside(x, y, 6)) clear else if (x > 34) color(255, 240, 0) else color(255, 255, 255) },
    )
    val ground = LogoColor.of(assertNotNull(tile.color).packed)
    val guide = LogoColor.of(assertNotNull(tile.guideTint(dark = true)).packed)
    assertTrue(LogoColor.turn(ground.hue, 88.0) < 3 && LogoColor.turn(guide.hue, 88.0) < 3)
    // a dusty color stays dusty.
    val dusty = assertNotNull(
      logo { x, y -> if (!inside(x, y, 6)) clear else if (x > 34) color(170, 120, 90) else color(255, 255, 255) },
    )
    assertTrue(LogoColor.of(assertNotNull(dusty.color).packed).chroma < 0.07)
  }

  @Test fun `dark lettering beside a colored sign turns white`() {
    // a red sign with a green spot, and a black letter on its right.
    val tile = assertNotNull(
      logo { x, y ->
        when {
          !inside(x, y, 6) -> clear
          x > 40 -> color(0, 0, 0)
          x > 34 -> clear
          x < 16 -> color(0, 170, 60)
          else -> color(230, 20, 20)
        }
      },
    )
    assertEquals(LogoTile.Route.plain, tile.route)
    assertEquals(listOf(255, 255, 255, 255), pixel(tile, 45, 15))
    // clear stays clear beside it: white with no alpha would add light.
    assertEquals(listOf(0, 0, 0, 0), pixel(tile, 40, 15))
    assertEquals(listOf(230, 20, 20, 255), pixel(tile, 25, 15))
    // a page without the tile still needs the file's black.
    assertTrue(tile.isLostOnDark)
  }

  @Test fun `a logo on a white sheet loses the sheet`() {
    val tile = assertNotNull(logo { x, y -> if (inside(x, y, 10)) color(0, 60, 170) else color(255, 255, 255) })
    assertEquals(LogoTile.Route.redrawn, tile.route)
    assertEquals(LogoTile.RGB(0, 60, 170), tile.color)
    assertEquals(listOf(0, 0, 0, 0), pixel(tile, 2, 2))
    assertEquals(listOf(255, 255, 255, 255), pixel(tile, 30, 15))
    assertTrue(abs(tile.ink.left - 10.0 / 60) < 0.001)
  }

  @Test fun `a white sheet with nothing on it is no logo`() {
    assertNull(logo { _, _ -> color(255, 255, 255) })
    assertNull(logo { _, _ -> clear })
  }

  @Test fun `a finished picture covers the tile`() {
    // blue above and orange below: no single color can go on around it.
    val tile = assertNotNull(
      logo { x, y -> if (inside(x, y, 11)) color(255, 255, 255) else if (y < 15) color(20, 60, 200) else color(240, 120, 0) },
    )
    assertEquals(LogoTile.Route.picture, tile.route)
    assertTrue(abs(tile.aspect - 1.5) < 0.05)
    val place = tile.placement(width = 72.0, height = 44.0)
    assertTrue(place.x <= -14 && place.y <= -11 && place.x + place.width >= 86 && place.y + place.height >= 55)
    assertEquals(listOf(20, 60, 200, 255), pixel(tile, tile.width / 2, 0))
    assertEquals(listOf(240, 120, 0, 255), pixel(tile, tile.width / 2, tile.height - 1))
  }

  @Test fun `a picture keeps its guide hue without its pixels`() {
    val tile = assertNotNull(
      logo { x, y -> if (inside(x, y, 11)) color(255, 255, 255) else if (y < 12) color(20, 60, 200) else color(240, 120, 0) },
    )
    assertEquals(LogoTile.Route.picture, tile.route)
    assertNull(tile.color)
    val saved = NavigatorJson.decodeFromString<LogoTile>(NavigatorJson.encodeToString(LogoTile.serializer(), tile.copy(pixels = null)))
    val tint = assertNotNull(saved.guideTint(dark = true))
    assertTrue(LogoColor.turn(LogoColor.of(tint.packed).hue, LogoColor.of(packRGB(240, 120, 0)).hue) < 3)
  }

  @Test fun `a two color crest takes the color that covers the most`() {
    // navy beside red, as on a league's shield: no hue has half of it by its vivid red.
    val tile = assertNotNull(
      logo { x, y -> if (!inside(x, y, 6)) clear else if (x < 34) color(0, 50, 130) else color(200, 20, 40) },
    )
    val tint = assertNotNull(tile.guideTint(dark = true))
    assertTrue(LogoColor.turn(LogoColor.of(tint.packed).hue, LogoColor.of(packRGB(0, 50, 130)).hue) < 5)
  }

  @Test fun `a rainbow leaves the guide unchanged`() {
    val rainbow = listOf(color(230, 30, 40), color(250, 180, 0), color(60, 180, 60), color(0, 170, 180), color(30, 80, 220), color(150, 50, 180))
    // half of a peacock is warm, and it is not an orange logo.
    val peacock = listOf(color(252, 204, 18), color(243, 112, 33), color(238, 28, 79), color(100, 96, 170), color(0, 137, 208), color(13, 177, 75))
    for (feathers in listOf(rainbow, peacock)) {
      val tile = assertNotNull(logo { x, y -> if (inside(x, y, 6)) feathers[(x - 6) / 8] else clear })
      assertTrue(tile.color == null && tile.guideTint(dark = true) == null)
    }
  }

  @Test fun `two opposite colors are not a rainbow`() {
    val tile = assertNotNull(logo { x, y -> if (!inside(x, y, 6)) clear else if (x < 32) color(30, 80, 220) else color(245, 150, 20) })
    assertNotNull(tile.guideTint(dark = true))
  }

  @Test fun `a white tile gives the guide the logo's color`() {
    // purple with a black name on a white sheet.
    val tile = assertNotNull(
      logo { x, y ->
        when {
          !inside(x, y, 6) -> color(255, 255, 255)
          y < 15 -> color(90, 45, 130)
          x % 6 < 3 -> color(0, 0, 0)
          else -> color(200, 160, 0)
        }
      },
    )
    assertEquals(LogoTile.paper, tile.color)
    val tint = assertNotNull(tile.guideTint(dark = false))
    assertTrue(LogoColor.turn(LogoColor.of(tint.packed).hue, LogoColor.of(packRGB(90, 45, 130)).hue) < 5)
  }

  @Test fun `neutral tiles leave the guide unchanged`() {
    val mark = assertNotNull(logo { x, y -> if (inside(x, y, 8)) color(0, 0, 0) else clear })
    val picture = assertNotNull(logo { x, _ -> if (x < 30) color(30, 30, 30) else color(140, 140, 140) })
    assertEquals(LogoTile.Route.picture, picture.route)
    val gray = LogoTile(LogoTile.Route.border, LogoTile.RGB(120, 119, 121), width = 60, height = 30, ink = WordmarkBounds.full)
    for (tile in listOf(mark, picture, gray)) {
      assertNull(tile.guideTint(dark = true))
      assertNull(tile.guideTint(dark = false))
    }
  }

  @Test fun `guide tints keep the hue and the contrast of the words`() {
    for ((dark, lightness) in listOf(false to 0.6, true to 0.6, true to 0.28)) {
      val foreground = if (dark) 250 else 10
      val page = if (dark) 10 else 255
      val detail = if (dark) 161 else 99
      for (hue in 0 until 360) {
        val brand = LogoColor(lightness = lightness, chroma = if (lightness == 0.6) 0.13 else 0.07, hue = hue.toDouble()).rgb
        val color = LogoTile.RGB(redOf(brand), greenOf(brand), blueOf(brand))
        val tile = LogoTile(LogoTile.Route.redrawn, color, width = 60, height = 30, ink = WordmarkBounds.full)
        val tint = assertNotNull(tile.guideTint(dark))
        val shown = LogoColor.of(tint.packed)
        // a pale or a dark yellow is olive, so it moves to gold.
        val original = LogoColor.of(brand).hue
        assertTrue(LogoColor.turn(shown.hue, if (original >= 88 && original < 118) 88.0 else original) < 5)
        assertTrue(abs(shown.lightness - (if (lightness == 0.28) 0.2375 else if (dark) 0.285 else 0.94)) < 0.005)
        assertTrue(shown.chroma > 0.02 && shown.chroma < (if (dark) 0.058 else 0.048))
        fun mix(color: LogoTile.RGB, over: Int, share: Double): LogoTile.RGB {
          fun one(value: Int) = (value * (1 - share) + over * share).roundToInt()
          return LogoTile.RGB(one(color.red), one(color.green), one(color.blue))
        }
        fun reads(text: LogoTile.RGB, fill: LogoTile.RGB): Boolean {
          val ratio = LogoColor.whiteContrast(fill.packed) / LogoColor.whiteContrast(text.packed)
          return maxOf(ratio, 1 / ratio) >= 4.5
        }
        // what has aired is a clear step richer, in the same hue.
        val aired = assertNotNull(tile.guideTint(dark, aired = true))
        val richer = LogoColor.of(aired.packed)
        assertTrue(LogoColor.turn(richer.hue, shown.hue) < 5 && richer.chroma > shown.chroma)
        assertTrue(abs(richer.lightness - shown.lightness) > 0.035)
        // what is on now: the channel's name is a little see-through.
        for (fill in listOf(tint, aired)) assertTrue(reads(mix(fill, foreground, 0.72), fill))
        // what comes later: about half of the tint, and quieter words.
        assertTrue(reads(LogoTile.RGB(detail, detail, detail), mix(tint, page, 0.45)))
      }
    }
  }

  @Test fun `only a finished card is a card`() {
    // stripes to the edge can not go on.
    val card = assertNotNull(logo { x, _ -> if (x % 6 < 3) color(200, 0, 0) else color(0, 0, 120) })
    assertTrue(card.route == LogoTile.Route.plain && card.isCard)
    val lettering = assertNotNull(logo { x, y -> if (inside(x, y, 8)) color(255, 255, 255) else clear })
    assertFalse(lettering.isCard)
  }

  @Test fun `a black background rises to the neutral tile`() {
    val tile = assertNotNull(logo { x, y -> if (inside(x, y, 10)) color(255, 255, 255) else color(0, 0, 0) })
    assertEquals(LogoTile.Route.border, tile.route)
    assertEquals(LogoTile.base, tile.color)
    assertEquals(listOf(0x26, 0x26, 0x26, 255), pixel(tile, 2, 2))
    assertEquals(listOf(255, 255, 255, 255), pixel(tile, 30, 15))
  }

  @Test fun `a colored banner tints its black edge and tile together`() {
    val tile = assertNotNull(
      logo { x, y ->
        when {
          inside(x, y, 12) -> color(255, 255, 255)
          inside(x, y, 6) -> color(95, 30, 145)
          else -> color(0, 0, 0)
        }
      },
    )
    val tint = assertNotNull(tile.color)
    assertEquals(LogoTile.Route.border, tile.route)
    assertEquals(LogoTile.RGB(95, 30, 145), tile.accent)
    assertTrue(LogoColor.turn(LogoColor.of(tint.packed).hue, LogoColor.of(packRGB(95, 30, 145)).hue) < 3)
    assertEquals(listOf(tint.red, tint.green, tint.blue, 255), pixel(tile, 2, 2))
    assertEquals(listOf(255, 255, 255, 255), pixel(tile, 30, 15))
    assertTrue(LogoColor.whiteContrast(tint.packed) >= 3)
  }

  @Test fun `a finished card can give its color without losing detail`() {
    val tile = assertNotNull(logo { x, _ -> if (x % 6 < 3) color(95, 30, 145) else color(210, 210, 210) })
    assertTrue(tile.isCard && tile.pixels == null)
    assertEquals(LogoTile.RGB(95, 30, 145), tile.accent)
    assertTrue(LogoColor.whiteContrast(assertNotNull(tile.color).packed) > 7)
  }

  @Test fun `a soft shadow is not part of the logo`() {
    // a red box, and below it a shadow that fades.
    val tile = assertNotNull(
      logo { x, y ->
        when {
          x < 10 || x >= 50 || y < 6 -> clear
          y < 18 -> color(220, 0, 0)
          else -> intArrayOf(0, 0, 0, maxOf(0, 200 - (y - 18) * 18))
        }
      },
    )
    assertEquals(LogoTile.Route.redrawn, tile.route)
    assertTrue(tile.ink.top + tile.ink.height < 0.7)
    assertEquals(0, pixel(tile, 30, 24)?.last())
  }

  @Test fun `a blurred logo keeps its colors`() {
    // a blue light that fades from its middle, with a white sign on it.
    fun light(alpha: (Int) -> Int) = logo { x, y ->
      val far = (x - 30) * (x - 30) + (y - 15) * (y - 15)
      when {
        x in 28 until 32 && y in 11 until 19 -> color(255, 255, 255)
        far < 196 -> intArrayOf(0, 90, 220, alpha(far))
        else -> clear
      }
    }
    val blur = assertNotNull(light { 240 - it })
    assertEquals(LogoTile.Route.plain, blur.route)
    assertNull(blur.pixels)
    // glass is as clear everywhere, and has an outline to redraw.
    assertEquals(LogoTile.Route.redrawn, light { 200 }?.route)
  }

  @Test fun `lettering that would melt keeps the colors`() {
    // white letters that stick out of a red box: in white, their upper half is lost in it.
    val tile = assertNotNull(
      logo { x, y ->
        when {
          x in 12 until 48 && x % 8 < 4 && y in 4 until 20 -> color(255, 255, 255)
          x in 6 until 54 && y in 10 until 26 -> color(220, 0, 0)
          else -> clear
        }
      },
    )
    assertEquals(LogoTile.Route.plain, tile.route)
    assertNull(tile.pixels)
  }

  @Test fun `a long name may be wider`() {
    fun width(height: Double) = LogoTile(
      route = LogoTile.Route.plain,
      width = 60,
      height = 60,
      ink = WordmarkBounds(left = 0.0, top = 0.0, width = 1.0, height = height),
    ).placement(width = 72.0, height = 44.0).width
    assertTrue(abs(width(0.1) - 79.2) < 0.001)
    val card = LogoTile(route = LogoTile.Route.plain, width = 360, height = 60, ink = WordmarkBounds.full, isCard = true)
    assertTrue(abs(card.placement(width = 72.0, height = 44.0).width - 86.4) < 0.001)
    assertTrue(abs(width(0.7) - 44 / 0.7) < 0.001)
  }
}

class LogoColorTests {
  @ParameterizedTest
  @CsvSource(
    "FF0000, 0.6280, 0.2577, 29.2",
    "FFFF00, 0.9680, 0.2110, 109.8",
    "00FF00, 0.8664, 0.2948, 142.5",
    "0000FF, 0.4520, 0.3132, 264.1",
    "FF7900, 0.7216, 0.1904, 50.2",
  )
  fun `reads lightness chroma and hue`(hex: String, lightness: Double, chroma: Double, hue: Double) {
    val read = LogoColor.of(hex.toInt(16))
    assertTrue(abs(read.lightness - lightness) < 0.0001 && abs(read.chroma - chroma) < 0.0001 && abs(read.hue - hue) < 0.1)
  }

  @Test fun `a color of the screen comes back the same`() {
    for (hex in 0..0xFFFFFF step 4_099) assertEquals(hex, LogoColor.of(hex).rgb)
  }

  @ParameterizedTest
  @CsvSource("0.65, 0.3, 142, 13AD00", "0.45, 0.3, 200, 006266", "0.8, 0.25, 350, FF98CA", "0.27, 0.2, 100, 2D2700")
  fun `a color the screen does not have loses only chroma`(lightness: Double, chroma: Double, hue: Double, hex: String) {
    val wanted = LogoColor(lightness = lightness, chroma = chroma, hue = hue)
    assertEquals(hex.toInt(16), wanted.rgb)
    val shown = LogoColor.of(wanted.rgb)
    assertTrue(shown.chroma < chroma && abs(shown.lightness - lightness) < 0.006 && LogoColor.turn(shown.hue, hue) < 2)
  }

  // the brand color, and the lightest form of it that white reads on.
  @ParameterizedTest
  @CsvSource("FF7900, EF7000", "40C4FF, 009FD7", "8DC63F, 6EA408", "25BAC0, 00A5AB", "FF8FB0, FF5593", "B0A0FF, 9C81FF")
  fun `a darker brand color keeps its hue`(brand: String, tile: String) {
    val moved = LogoColor.of(brand.toInt(16)).movedToWhiteContrast(3.0).rgb
    assertEquals(tile.toInt(16), moved)
    assertTrue(LogoColor.whiteContrast(moved) >= 3 && LogoColor.whiteContrast(moved) < 3.1)
    assertTrue(LogoColor.turn(LogoColor.of(moved).hue, LogoColor.of(brand.toInt(16)).hue) < 2)
  }

  @Test fun `two shades of one color do not differ`() {
    assertFalse(LogoColor.differs(0x0A3A8C, 0x5B9BF0))
    assertTrue(LogoColor.differs(0x004800, 0xD8F070))
    assertTrue(LogoColor.differs(0xFFD300, 0x111111))
    // red lies on both sides of zero.
    assertEquals(10.0, LogoColor.turn(355.0, 5.0))
  }
}

class ChannelLogoCatalogTests {
  private fun path(name: String, region: String? = "US"): String? = logo(name, region = region)?.url?.toHttpUrl()?.pathSegments?.last()

  @ParameterizedTest
  @CsvSource(
    delimiter = ';',
    value = [
      "CNN;cnn-us.png", "CNN (FHD);cnn-us.png", "HBO HD (WEST);hbo-us.png", "US | A&E HD (West);a-and-e-us.png",
      "UK | SyFy [FHD];syfy-uk.png", "PT | SPORT TV 2 FHD;sport-tv-2-pt.png", "FR | CANAL+ FOOT HD;canal-plus-foot-fr.png",
      "NBA: ESPN (MATCH FEED);espn-us.png", "NAT GEO;national-geographic-us.png",
    ],
  )
  fun `finds a channel behind its provider tags`(name: String, file: String) {
    assertEquals(file, path(name))
  }

  @Test fun `a local station uses its own logo or its networks`() {
    assertEquals("abc-7-kabc-us.png", path("ABC (KABC) Los Angeles CA HD"))
    // CA is California here.
    assertEquals("fox-5-kswb-us.png", path("CA | HARBOR CITY | FOX - KSWB"))
    assertEquals("nbc-us.png", path("TX | HARBOR CITY | NBC - KQZM"))
  }

  @Test fun `the country decides between channels with one name`() {
    assertEquals("abc-au.png", path("AU: ABC", region = "US"))
    assertEquals("abc-au.png", path("ABC", region = "AU"))
  }

  @Test fun `the new zealand tag selects the right sky sport feed`() {
    for (number in 1..9) {
      assertEquals("sky-sport-$number-nz.png", path("SKY SPORT $number (NZ)", region = "DE"))
    }
    assertEquals("sky-sport-select-nz.png", path("SKY SPORT SELECT HD (NZ)"))
    assertEquals("sky-sport-1-nz.png", path("Sky Sport 1 [nz] HD"))
    assertEquals("sky-sport-1-de.png", path("DE | Sky Sport 1 (NZ)"))
    assertNull(path("Sky Sport 1"))
    assertNull(ChannelName("Sky Sport 1 (SD)").country)
    val select = ChannelName("SKY SPORT SELECT HD (NZ)")
    assertTrue(select.country == "nz" && !select.isCountryGuessed)
  }

  @Test fun `numbered bein aliases keep the feed number`() {
    for (number in 1..9) {
      val expected = assertNotNull(path("beIN SPORTS $number"))
      assertEquals(expected, path("Bee n Sport $number"))
      assertEquals(expected, path("Bee N Sport $number HD"))
    }
    assertEquals(path("beIN SPORTS 10"), path("Bee N Sports 10"))
    assertEquals(path("beIN SPORTS 1 HD"), path("beIN Sport 1"))
    assertNull(path("Bee n Sport 1 Extra"))
    assertNull(path("Bee n Sport 99"))
  }

  @Test fun `a network with an ordinary word for a name needs its country`() {
    assertEquals("city-tv-ca.png", path("CA | City TV Maple Bay"))
    assertEquals("global-news-ca.png", path("CA | Global News Maple Bay"))
    assertNull(path("US: City Life"))
    assertNull(path("US: Global Music"))
  }

  @Test fun `a numbered feed is only a match for its series`() {
    val match = assertNotNull(logo("ESPN+ 12: Kings at Jazz Jan 9 9:00PM ET"))
    assertTrue(match.isSeries)
    assertEquals("espn-plus-us.png", match.url.toHttpUrl().pathSegments.last())
  }

  @Test fun `a name of one far country must be rare`() {
    assertEquals("tsn-1-ca.png", path("TSN 1 HD"))
    assertEquals("sportsnet-east-ca.png", path("Sportsnet (East)"))
    // a series, a number and a short name. each is a channel in one other country.
    assertNull(path("Alice"))
    assertNull(path("Quiver TV | 24/7"))
    assertNull(path("MX | Fe"))
    assertEquals("eurosport-1-uk.png", path("IT | Eurosport 1"))
  }

  // each of these had another channel's logo, or none.
  @ParameterizedTest
  @CsvSource(
    delimiter = ';',
    value = [
      "CA: CP 24 FHD;cp24-ca.png", "US | FS1;fox-sports-1-us.png", "DE | RTL II;rtl-zwei-de.png",
      "US | Disney (WEST);disney-channel-us.png", "UK| ITV 2 +1;itv-2-uk.png", "US | The Weather Channel HD;weather-channel-us.png",
      "CA: NBA TV CANADA;nba-tv-ca.png", "AT | Sky Cinema Family;sky-cinema-family-de.png",
    ],
  )
  fun `finds a channel by every name it has`(name: String, file: String) {
    assertEquals(file, path(name))
  }

  @Test fun `a regional feed takes the logo of its channel`() {
    val match = assertNotNull(logo("UK | BBC One Harbourside"))
    assertTrue(match.isSeries && match.url.toHttpUrl().pathSegments.last() == "bbc-one-uk.png")
    // the game is not from the channel of its first team.
    assertNull(logo("US | Fox vs. Hound"))
  }

  @ParameterizedTest
  @ValueSource(strings = ["US: SEN TV", "RO | RTL II", "PRIME| THE BRIDGE", "UK | Sky Drama"])
  fun `a name that only looks like another finds nothing`(name: String) {
    assertNull(path(name))
  }

  @Test
  fun aFourKFeedMayUseALooserName() {
    val names = mapOf(
      "4K: Sky Sports 1 UHD" to "sky-sports-hz-uk.png",
      "4K: Now HK Sports UHD" to "now-sports-4k-hk.png",
      "4K: Inultra UHD" to "inultra-cz.png",
      "4K: Stingray Now UHD" to "stingray-now-4k-ca.png",
      // its own name still comes first.
      "4K: ESPN2 UHD" to "espn-2-us.png",
      "4K: Sky Sports F1 UHD" to "sky-sports-f1-uk.png",
    )
    for ((name, file) in names) assertEquals(file, path(name), name)
  }

  @Test
  fun onlyAFourKFeedUsesALooserName() {
    for (name in listOf("Sky Sports 1 HD", "Inultra", "Now HK Sports", "4K: 4K Live UHD", "4K: 4K Live 2 UHD")) assertNull(path(name), name)
    assertEquals("live-2-sg.png", path("SG | Live 2"))
    // a known country is never swapped for another.
    assertTrue(ChannelName("ES | Canal 5 UHD").fallbacks.isEmpty())
  }

  @Test fun `a longer tag has its country inside`() {
    assertEquals("canal-5-mx.png", path("MX-QIX | Canal 5"))
    assertEquals("eleven-sports-2-pt.png", path("SP-PT | Eleven Sports 2 HD"))
    assertEquals("las-estrellas-mx.png", path("LAT | Las Estrellas HD"))
    assertEquals("ca", ChannelName("OVAL CA | Event 1").country)
    // small letters are a word.
    assertNull(ChannelName("Live in HD | DNW").country)
    assertEquals("us", ChannelName("TN-VA | TRI-HARBORS | CBS - WQZL").country)
  }

  @Test fun `a feed number in the tag names its service`() {
    val match = assertNotNull(logo("US (ESPN+ 012) | Temple vs. Drake"))
    assertTrue(match.isSeries)
    assertEquals("espn-plus-us.png", match.url.toHttpUrl().pathSegments.last())
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "|", "MX | Canal 5000", "24/7 LANTERNS", "Tennis 08: NO EVENT", "العربية"])
  fun `an unknown name finds nothing`(name: String) {
    assertNotEquals(false, logo(name)?.isSeries)
  }

  @Test fun `searches past both ends of the index`() {
    assertTrue(ChannelLogoCatalog.shared.lookup("0").isEmpty())
    assertTrue(ChannelLogoCatalog.shared.lookup("zzzzzz").isEmpty())
    assertEquals("https", ChannelLogoCatalog.url("t:united-states/cnn-us")?.toHttpUrl()?.scheme)
  }
}

// parity: browse.live-versions
class ChannelIdentityTests {
  private fun key(name: String, group: String? = null): String? = ChannelIdentity(name, group = group, region = "US").key

  @Test
  fun `copies are one channel`() {
    val tables = listOf(
      listOf("CA | Maple Pulse 31 (MP31)", "CA: MP 31", "CA: MP31 HD"),
      listOf("ZUM (EAST)", "ZUM (EAST SD)", "US | ZUM (East)", "US: ZUM EAST"),
      listOf("TSN 1 [HD]", "CA | TSN 1 [FHD]", "CA: TSN1 FHD"),
      listOf("US | FS1", "FOX SPORTS 1 (HD)"),
      listOf("CA: (GLB) PINE SPARK", "CA | Pine Spark"),
      listOf("CA | City TV Maple Bay", "CA: CITY MAPLE BAY"),
      listOf("UK: DAVE | FHD VIP", "UK| U&DAVE FHD"),
      listOf("AK | NORTHPORT | ABC - KQZN", "ABC (KQZN) Northport AK"),
      // a note, a country at the end, and an old name.
      listOf("CA | Sportsnet East [FHD]", "Sportsnet (East)"),
      listOf("CA | PINE TV Canada", "CA: PINE TV HD"),
      listOf("US | Chicago Sports Network [CHSN]", "US: CHSN"),
      listOf("US | NBC Sports Harbor City", "US: NBCSN HARBOR CITY"),
      listOf("CA | CityNews 24/7 Maple Bay", "CA: CITY NEWS MAPLE BAY"),
      listOf("US: MSNBC - MS NOW FHD", "US | MS NOW", "US: MSNBC"),
      listOf("UK | Sky Sports Main Event [UHD]", "UK| SKY SPORTS MAIN EVENTS FHD"),
      // most lists put ireland's channels with the ones of the uk.
      listOf("UK | RTE 1 [FHD]", "UK: RTE ONE VIP", "IE: RTÉ One"),
      listOf("UK | Virgin 1 [UHD]", "IRE: Virgin One FHD", "IE | Virgin Media One HD"),
    )
    for (names in tables) {
      assertEquals(1, names.map { key(it) }.toSet().size, names.toString())
      assertNotNull(key(names[0]))
    }
  }

  @Test
  fun `other channels stay apart`() {
    val pairs = listOf(
      "ZUM (EAST)" to "ZUM (WEST)", "CA | Sportsreel East" to "CA | Sportsreel West", "CA | KSN 1" to "CA | KSN 2",
      "US | DNW" to "UK | DNW", "OH | LAKEVIEW | ABC - WQZX" to "OH | LAKEVIEW | FOX - WQZX", "UK | QUV 2" to "UK | QUV 2 +1",
      // the one of Wales.
      "UK: QUV One" to "UK: QUV One (W)",
    )
    for ((one, other) in pairs) assertNotEquals(key(one), key(other), "$one and $other")
  }

  @Test
  fun `a key knows every way to write its name`() {
    fun names(key: String): List<String>? = ChannelIdentity.names(key)?.names
    assertEquals("us", ChannelIdentity.names("us/foxsports1+backup")?.country)
    assertEquals(listOf("foxsports1", "fs1"), names("us/foxsports1+backup"))
    // the station's own logo, and then its network's.
    assertEquals(listOf("wabc", "abcwabc", "abc"), names("us/=wabc-abc"))
    assertEquals(listOf("zum"), names("us/zum-west"))
    assertTrue("quv2" in assertNotNull(names("uk/quv2plus1")))
    assertNull(names("id:42"))
  }

  @Test
  fun `a station is not a country and ireland is not iran`() {
    assertEquals("us/=kqzw-cw", key("CW (KQZW) Harbor City"))
    assertEquals("ie/quvone", key("IR| QUV ONE HD", group = "IR| IRELAND UHD"))
    assertEquals(true, key("IR| VORN 1", group = "IR| IRAN")?.startsWith("ir/"))
  }

  @Test
  fun `the groups country wins over the one in a longer tag`() {
    // not from Curacao, and not from Poland.
    assertEquals(key("NL: QUV 1"), key("NL-CW| QUV 1", group = "NL| NEDERLAND"))
    assertEquals(true, key("OVAL PL: OVAL SPORTS 4", group = "UK| SPORTS UHD")?.startsWith("uk/ovalsports4"))
  }

  @Test
  fun `an event feed is never a copy`() {
    assertNull(key("Tennis 08: NO EVENT"))
    assertNotEquals(LiveChannel(id = "1", name = "PPV 01").identity, LiveChannel(id = "2", name = "PPV 01").identity)
  }

  @Test
  fun `the name has no marks and the marks say the picture`() {
    val channel = LiveChannel(id = "1", name = "US-SD | VORNews")
    assertEquals("VORNews", channel.plainName)
    assertEquals("SD", channel.quality.label)
    assertEquals("4K", LiveChannel(id = "1", name = "UK| OVAL SPORTS 4 UHD").quality.label)
    assertNull(LiveChannel(id = "1", name = "KSN 1").quality.label)
  }
}

// parity: browse.live-versions
class LiveVersionTests {
  private val list = listOf(
    LiveChannel(id = "sd", name = "ZUM (EAST SD)", group = "NEWS"), LiveChannel(id = "hd", name = "ZUM (EAST)"), LiveChannel(id = "cnn", name = "DNW"),
    LiveChannel(id = "pony", name = "US | ZUM (East)"), LiveChannel(id = "old", name = "CA: MP 31"),
    LiveChannel(id = "pulse", name = "CA | Maple Pulse 31 (MP31)"), LiveChannel(id = "4k", name = "US: ZUM EAST 4K"),
  )

  private fun TestScope.model(server: FakeLiveTV, closingTime: Duration = 2.seconds) =
    LiveTVModel(server, "a", InMemorySettingsStore(), backgroundScope, closingTime = closingTime)

  private suspend fun until(condition: () -> Boolean) {
    var tries = 0
    while (!condition() && tries < 200) {
      delay(10)
      tries += 1
    }
  }

  @Test
  fun `the copies of a channel share one row`() = runTest {
    val server = FakeLiveTV()
    server.names = list
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope, opening = 2, pageSize = 3)
    store.start()
    assertEquals(listOf("sd", "hd"), store.channel(at = 0)?.versions?.map { it.id })
    store.show(rows = 0 until 2, from = at(0.0))
    until { store.total.value == 3 }
    // no row moved while the rest of the list came in.
    assertEquals(listOf("sd", "cnn", "old"), (0 until 3).map { store.channel(at = it)?.id })
    assertEquals(listOf("sd", "hd", "pony", "4k"), store.channel(at = 0)?.versions?.map { it.id })
    // 4k is a choice, and sd is the last one to try.
    assertEquals(listOf("hd", "pony", "4k", "sd"), store.channel(at = 0)?.bestFirst?.map { it.id })
  }

  @Test
  fun `the schedule comes from the copy that has one`() = runTest {
    val server = FakeLiveTV()
    server.names = listOf(list[0], LiveChannel(id = "hd", name = "ZUM (EAST)", current = program("now", 0.0, 1.0, channel = "hd")))
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope)
    store.start()
    assertFalse(list[0].hasSchedule)
    assertEquals(true, store.channel(at = 0)?.hasSchedule)
    assertEquals("now", store.program(on = "sd", at = at(0.5))?.id)
    store.show(rows = 0 until 1, from = at(0.0))
    until { store.program(on = "sd", at = at(0.5))?.name == "Show" }
    assertEquals(listOf("hd"), server.scheduleRequests.first())
    assertEquals("Show", store.program(on = "sd", at = at(0.5))?.name)
  }

  @Test
  fun `a server with its own limit loses no channel`() = runTest {
    for (hidden in listOf(emptySet(), setOf("NEWS"))) {
      val server = FakeLiveTV()
      server.most = 20
      val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope, hidden = hidden, opening = 10, pageSize = 50)
      store.start()
      val count = if (hidden.isEmpty()) 150 else 90
      store.show(rows = 0 until 150, from = at(0.0))
      until { store.total.value == count }
      assertEquals((150 - count until 150).map { "c$it" }, (0 until count).mapNotNull { store.channel(at = it)?.id })
    }
  }

  @Test
  fun `a search finds every spelling once`() = runTest {
    val server = FakeLiveTV()
    server.names = list
    val model = model(server)
    for (term in listOf("MP31", "mp 31")) {
      val task = launch { model.search(term) }
      // the index runs on its own threads, so the wait is in real time.
      withContext(Dispatchers.Default) { until { model.finder.results.value.term == term && !model.finder.results.value.isEmpty } }
      val found = model.finder.results.value.channels.map { it.channel }
      assertEquals(listOf("ca/mp31"), found.map { it.identity })
      assertEquals(setOf("old", "pulse"), found[0].versions.map { it.id }.toSet())
      task.cancel()
    }
    assertEquals(listOf("MP31", "MP 31"), LiveTVModel.spellings("MP31"))
    assertEquals(listOf("ZUM", "ZUM East", "ZUM (East)"), LiveTVModel.clues(listOf(LiveChannel(id = "1", name = "US: ZUM EAST"))))
    assertEquals(listOf("wqzp"), LiveTVModel.clues(listOf(LiveChannel(id = "1", name = "FL | Harbor City | CBS WQZP"))))
  }

  @Test
  fun `a channel from a rail finds its other versions`() = runTest {
    val server = FakeLiveTV()
    server.names = list
    val model = model(server)
    assertEquals(listOf("hd", "pony", "4k", "sd"), model.versions(of = list[1]).map { it.id })
    // a hidden group stays hidden.
    model.setHidden(true, listOf(LiveChannelGroup.Named("NEWS")))
    assertEquals(listOf("hd", "pony", "4k"), model.versions(of = list[1]).map { it.id })
    model.choose("sd", of = list[1])
    assertEquals("sd", model.chosenVersion(of = list[3]))
  }

  @Test
  fun `versions deliver every provider reply including unnamed sources`() = runTest {
    val server = FakeLiveTV()
    server.providers = mapOf("hd" to "A", "sd" to "A", "4k" to "C")
    val live = model(server)
    val versions = listOf(list[0], list[1], list[3], list[6])
    val replies = mutableListOf<String>()
    val complete = live.loadProviders(versions) { id, name ->
      assertEquals(server.providers[id], name)
      replies.add(id)
    }
    assertTrue(complete)
    assertEquals(listOf("4k", "hd", "pony", "sd"), replies.sorted())
  }

  @Test
  fun `failed provider requests allow retry and keep other names`() = runTest {
    val server = FakeLiveTV()
    server.providers = mapOf("sd" to "A", "pony" to "B", "4k" to "C")
    server.failedOrigins = setOf("hd")
    val live = model(server)
    val versions = listOf(list[0], list[1], list[3], list[6])
    val replies = mutableMapOf<String, String>()
    val complete = live.loadProviders(versions) { id, name -> replies[id] = checkNotNull(name) }
    assertFalse(complete)
    assertEquals(server.providers, replies.toMap())
    server.failedOrigins = emptySet()
    server.providers = mapOf("hd" to "D")
    val retried = live.loadProviders(listOf(list[1])) { id, name -> replies[id] = checkNotNull(name) }
    assertTrue(retried)
    assertEquals("D", replies["hd"])
  }

  @Test
  fun `the provider that plays is left alone`() = runTest {
    val server = FakeLiveTV()
    server.providers = mapOf("hd" to "A", "sd" to "A", "pony" to "B", "4k" to "C")
    val settings = InMemorySettingsStore()
    val model = LiveTVModel(server, "a", settings, backgroundScope, closingTime = Duration.ZERO)
    val versions = listOf(list[1], list[0], list[3], list[6])
    val asked = mutableListOf<String>()
    val full = PlayerVideoFacts(width = 1920, height = 1080, frameRate = 59.94, isCounted = true)
    fun measure(playing: Boolean) {
      model.measurePictures(of = versions, besides = list[1], playing = playing) { version ->
        asked.add(version.id)
        if (version.id == "4k") null else full
      }
    }
    measure(playing = true)
    until { model.picture(of = "pony") != null }
    model.waitForPictures()
    assertEquals(setOf("pony", "4k"), asked.toSet())
    assertEquals(2, asked.size)
    // the player says what the stream claims, which does not replace the count.
    model.remember(PlayerVideoFacts(width = 1280, height = 720, frameRate = 25.0), of = "hd")
    model.remember(PlayerVideoFacts(width = 1920, height = 1080, frameRate = 25.0), of = "pony")
    // after it closes, its own provider is free. what is known or silent is not asked again.
    measure(playing = false)
    model.waitForPictures()
    // the ones of one provider keep their order.
    assertEquals(listOf("hd", "sd"), asked.drop(2))
    // the next launch still knows them.
    val next = LiveTVModel(server, "a", settings, backgroundScope)
    assertEquals(List(3) { "1080p · 60 fps" }, listOf("hd", "sd", "pony").map { next.picture(of = it)?.label })
    assertNull(next.picture(of = "4k"))
  }

  @Test
  fun `a tuner that plays is not asked for more`() = runTest {
    val server = FakeLiveTV()
    server.providers = mapOf("hd" to "Tuner", "sd" to "Tuner")
    val model = model(server, closingTime = Duration.ZERO)
    val asked = mutableListOf<String>()
    for (playing in listOf(true, false)) {
      model.measurePictures(of = listOf(list[1], list[0]), besides = list[1], playing = playing) {
        asked.add(it.id)
        null
      }
      model.waitForPictures()
      assertEquals(if (playing) emptyList() else listOf("hd", "sd"), asked)
    }
  }

  @Test
  fun `a check the viewer asks for looks again`() = runTest {
    val server = FakeLiveTV()
    server.providers = mapOf("hd" to "A", "sd" to "A", "pony" to "B", "4k" to "C")
    val model = LiveTVModel(server, "a", InMemorySettingsStore(), backgroundScope, closingTime = Duration.ZERO)
    val versions = listOf(list[1], list[0], list[3], list[6])
    val asked = mutableListOf<String>()
    val old = PlayerVideoFacts(width = 1920, height = 1080, frameRate = 60.0, isCounted = true)
    val new = PlayerVideoFacts(width = 1280, height = 720, frameRate = 60.0, isCounted = true)
    for (version in versions) model.remember(old, of = version.id)
    suspend fun check(besides: LiveChannel?) {
      model.measurePictures(of = versions, besides = besides, playing = true, again = versions.map { it.id }.toSet()) { version ->
        asked.add(version.id)
        if (version.id == "4k") throw java.io.IOException("bad server response")
        new
      }
      assertTrue(model.isChecking.value)
      model.waitForPictures()
      assertFalse(model.isChecking.value)
      assertTrue(model.measuringIDs.value.isEmpty())
    }
    // the provider on screen is left alone, also when the viewer asks.
    check(besides = list[1])
    assertEquals(setOf("pony", "4k"), asked.toSet())
    assertEquals(2, asked.size)
    assertEquals(new, model.picture(of = "pony"))
    assertEquals(old, model.picture(of = "sd"))
    // what gave no stream says so, and keeps the picture it had.
    assertTrue(model.didNotOpen("4k"))
    assertFalse(model.didNotOpen("pony"))
    assertEquals(old, model.picture(of = "4k"))
    // nothing plays, so nothing is spared.
    check(besides = null)
    assertEquals(listOf("4k", "hd", "pony", "sd"), asked.drop(2).sorted())
    model.note(opened = true, "4k")
    assertFalse(model.didNotOpen("4k"))
  }

  @Test
  fun `providers are looked at together and each one stream at a time`() = runTest {
    val server = FakeLiveTV()
    // the last two have no name, so they can be from any of the others.
    val names = mapOf("1" to "A", "2" to "A", "3" to "B", "4" to "B", "5" to "C", "6" to "D")
    server.providers = names
    val model = model(server)
    val versions = (1..8).map { LiveChannel(id = "$it", name = "MP31") }
    val open = mutableListOf<String>()
    var most = 0
    model.measurePictures(of = versions, besides = null, playing = true) { version ->
      val provider = names[version.id].orEmpty()
      if (provider.isEmpty()) assertTrue(open.isEmpty())
      assertFalse(provider in open)
      open += provider
      most = maxOf(most, open.size)
      kotlinx.coroutines.delay(1_000)
      open -= provider
      PlayerVideoFacts(1920, 1080, 50.0, isCounted = true)
    }
    model.waitForPictures()
    assertEquals(3, most)
    assertTrue(versions.all { model.picture(of = it.id) != null })
  }

  @Test
  fun `a refusal right after another stream gets one more try`() = runTest {
    val server = FakeLiveTV()
    server.providers = mapOf("1" to "A", "2" to "A", "3" to "A", "4" to "A")
    val model = model(server)
    val asked = mutableListOf<String>()
    model.measurePictures(of = (1..4).map { LiveChannel(id = "$it", name = "MP31") }, besides = null, playing = true) { version ->
      val before = asked.count { it == version.id }
      asked += version.id
      // the provider still counts the first stream, and the other two are broken.
      if ((version.id == "2" && before == 0) || version.id in listOf("3", "4")) throw java.io.IOException()
      PlayerVideoFacts(1920, 1080, 50.0, isCounted = true)
    }
    model.waitForPictures()
    // the fourth comes after one that did not open, so nothing can be in its way.
    assertEquals(listOf("1", "2", "2", "3", "3", "4"), asked)
    assertEquals(listOf(false, false, true, true), (1..4).map { model.didNotOpen("$it") })
  }

  @Test
  fun `a picture without its rate is looked at again`() = runTest {
    val model = model(FakeLiveTV())
    val asked = mutableListOf<String>()
    // as saved by a version that ran out of time.
    model.remember(PlayerVideoFacts(3840, 2160, isCounted = true), of = "4k")
    repeat(2) {
      model.measurePictures(of = listOf(list[6]), besides = null, playing = true) { version ->
        asked += version.id
        PlayerVideoFacts(3840, 2160)
      }
      model.waitForPictures()
    }
    // once for each launch, not each time the drawer opens.
    assertEquals(listOf("4k"), asked)
    model.remember(PlayerVideoFacts(3840, 2160, frameRate = 50.0), of = "4k")
    assertEquals("4K · 50 fps", model.picture(of = "4k")?.label)
  }

  @Test
  fun `a picture keeps the better look`() {
    val counted = PlayerVideoFacts(width = 1920, height = 1080, frameRate = 50.0, isCounted = true)
    val claimed = PlayerVideoFacts(width = 1920, height = 1080, frameRate = 25.0)
    val bare = PlayerVideoFacts(width = 1920, height = 1080)
    val other = PlayerVideoFacts(width = 1280, height = 720, frameRate = 25.0)
    assertEquals(counted, counted.updated(claimed))
    assertEquals(counted, claimed.updated(counted))
    assertEquals(claimed, claimed.updated(bare))
    assertEquals(claimed, bare.updated(claimed))
    assertEquals(other, counted.updated(other))
    assertEquals("4K", PlayerVideoFacts(width = 3840, height = 1608).label)
  }

  @Test
  fun `a favorite is the channel and not one copy`() = runTest {
    val server = FakeLiveTV()
    server.names = list
    val model = model(server)
    model.start()
    until { model.guide.value.total.value == 3 }
    model.setFavorite(true, list[3])
    assertTrue(model.isFavorite(list[0]))
    assertEquals(true, model.guide.value.channel(at = 0)?.hasFavorite)
    model.setFavorite(false, assertNotNull(model.guide.value.channel(at = 0)))
    assertTrue(server.favorites.isEmpty())
    assertFalse(model.isFavorite(list[0]))
  }
}

// parity: settings.channel-logos
class LiveListingsTests {
  /** The files of one country as they are on the device, made just now, so nothing loads from the network. */
  private fun listings(choice: ChannelLogoSource, server: FakeLiveTV, start: Instant = at(0.0)): LiveListings {
    val folder = Files.createTempDirectory("listings").toFile()
    val from = start.epochSecond
    val text = "$from\t${from + 3600}\tMP31 Breakfast\t\tNews.\n"
    File(folder, "ca.tsv").writeText("ca/mp31\tMP31.ca\tMP 31\thttps://e.org/a\nca/qltv\tqltvcanada.ca\tCANADA QLTV\t\n")
    val books = File(folder, "books").also { it.mkdirs() }
    File(books, "ca.txt").writeText(text)
    File(books, "ca.tsv").writeText("MP31.ca\t0\t${text.encodeToByteArray().size}\n")
    val directory = EPGDirectory(folder)
    return LiveListings(server, choice, directory, EPGSchedules(books, directory))
  }

  private val channels = listOf(LiveChannel(id = "1", name = "CA | Maple Pulse 31 (MP31)"), LiveChannel(id = "2", name = "CA: QLTV HD"))

  @Test
  fun `the chosen source names the channels`() = runTest {
    val server = FakeLiveTV()
    assertEquals(listOf("MP 31", "QLTV"), listings(ChannelLogoSource.automatic, server).named(channels).map { it.name })
    assertEquals(listOf("CA | Maple Pulse 31 (MP31)", "CA: QLTV HD"), listings(ChannelLogoSource.server, server).named(channels).map { it.name })
  }

  @Test
  fun `only what the list lacks takes a logo from elsewhere`() = runTest {
    val folder = java.nio.file.Files.createTempDirectory("listings").toFile()
    java.io.File(folder, "ca.tsv").writeText("ca/mp31\tMP31.ca\tMP 31\thttps://e.org/a\nca/qltv\tqltvcanada.ca\tCANADA QLTV\thttps://e.org/b\nca/bare\tBare.ca\tBare\t\n")
    // a machine picked the second logo, and the third has none. a feed is in no list.
    assertEquals(
      setOf("ca/qltv", "ca/bare", "ca/new", "id:7"),
      EPGDirectory(folder).withoutLogo(setOf("ca/mp31", "ca/qltv", "ca/bare", "ca/new", "id:7")),
    )
  }

  @Test
  fun `a listing is a schedule`() = runTest {
    val server = FakeLiveTV()
    assertEquals(listOf(true, true), listings(ChannelLogoSource.automatic, server).named(channels).map { it.hasSchedule })
    assertEquals(listOf(false, false), listings(ChannelLogoSource.server, server).named(channels).map { it.hasSchedule })
  }

  @Test
  fun `a channel comes with the program of its listing`() = runTest {
    val start = Instant.now().minusSeconds(600)
    suspend fun named(choice: ChannelLogoSource): List<String?> {
      val programs = channels.map { LiveProgram(id = "s${it.id}", channelID = it.id, name = "Server", start = start, end = start.plusSeconds(3600)) }
      val known = channels.zip(programs).map { (channel, program) -> LiveChannel(id = channel.id, name = channel.serverName, current = program) }
      return listings(choice, FakeLiveTV(), start = start).named(known).map { it.current?.name }
    }
    // the second channel is in the list, but the guide has no programs for it.
    assertEquals(listOf("MP31 Breakfast", "Server"), named(ChannelLogoSource.automatic))
    assertEquals(listOf("Server", "Server"), named(ChannelLogoSource.server))
  }

  @Test
  fun `the server has the guide for what the listing lacks`() = runTest {
    val server = FakeLiveTV()
    val listings = listings(ChannelLogoSource.automatic, server)
    val programs = listings.liveProgramsFor(listings.named(channels), from = at(0.0), to = at(1.0))
    assertEquals(listOf("MP31 Breakfast", "Show"), programs.map { it.name })
    assertEquals(listOf("1", "2"), programs.map { it.channelID })
    assertEquals(listOf(listOf("2")), server.scheduleRequests)
    // another choice brings the server's guide back.
    listings.follow(ChannelLogoSource.server)
    assertEquals(listOf("Show", "Show"), listings.liveProgramsFor(listings.named(channels), from = at(0.0), to = at(1.0)).map { it.name })
  }

  @ParameterizedTest
  @ValueSource(ints = [1, 7, 4096])
  fun `keeps the programs of the next days`(pieceSize: Int) {
    val xml = "<tv><channel id=\"MP31.ca\"/>\n" +
      "<programme start=\"20270115080000 +0000\" stop=\"20270115090000 +0000\" channel=\"MP31.ca\"><title lang=\"en\">Rock &amp; Roll &#39;n&#39; More</title>" +
      "<sub-title>One</sub-title><desc>Two\n lines</desc></programme>\n" +
      "<programme start=\"20270115040000 -0500\" stop=\"20270115050000 -0500\" channel=\"MP31.ca\"><title>Later</title><desc/></programme>\n" +
      "<programme start=\"20270115080000 +0000\" stop=\"20270115090000 +0000\" channel=\"Other.ca\"><title>Other</title></programme>\n" +
      "<programme start=\"20270125080000 +0000\" stop=\"20270125090000 +0000\" channel=\"MP31.ca\"><title>Far</title></programme></tv>"
    // 2027-01-15 08:00 in utc.
    val kept = java.io.ByteArrayOutputStream()
    val scanner = ProgramScanner(setOf("MP31.ca"), at(-3.0).epochSecond.toDouble()..at(75.0).epochSecond.toDouble(), kept)
    val bytes = xml.encodeToByteArray()
    for (start in bytes.indices step pieceSize) scanner.add(bytes.copyOfRange(start, minOf(bytes.size, start + pieceSize)))
    assertEquals(
      "1800000000\t1800003600\tRock & Roll 'n' More\tOne\tTwo lines\n1800003600\t1800007200\tLater\t\t\n",
      kept.toString(Charsets.UTF_8),
    )
    assertEquals(mapOf("MP31.ca" to (0L until scanner.size)), scanner.places)
  }

  @Test
  fun `counts the sites own channels since the last one that people made`() {
    fun program(id: String) =
      "<programme start=\"20270115080000 +0000\" stop=\"20270115090000 +0000\" channel=\"$id\"><title>A</title></programme>"
    val scanner = ProgramScanner(emptySet(), at(-3.0).epochSecond.toDouble()..at(75.0).epochSecond.toDouble(), java.io.ByteArrayOutputStream())
    scanner.add("<tv>${program("dnw(hd).us")}${program("dnw(hd).us")}${program("zum.us")}".encodeToByteArray())
    assertEquals(2, scanner.strangers)
    scanner.add(program("DNW.us").encodeToByteArray())
    assertEquals(0, scanner.strangers)
  }

  @Test
  fun `a name in capitals takes the ones of its id`() {
    assertEquals("Kite Channel", EPGDirectory.cased("KITE CHANNEL", like = "KiteChannel.ca"))
    assertEquals("QUV DRAMA", EPGDirectory.cased("QUV DRAMA", like = "QUVDramaChannel.ca"))
    assertEquals("KSN 1", EPGDirectory.cased("KSN 1", like = "KSN1.ca"))
    val found = EPGDirectory.listings(listOf(Triple("ABCEast_WABC.us", "US - ABC East WABC", null), Triple("X.us", "DKO - VORN+ 058", null)), country = "us")
    assertEquals("ABC East", found["us/abc"]?.name)
    assertEquals("ABCEast_WABC.us", found["us/=wabc-abc"]?.id)
    assertEquals(2, found.size)
  }
}

class EPGDirectoryTests {
  @ParameterizedTest
  @ValueSource(ints = [40, 100_000])
  fun `reads the channel list from the start of a guide`(pieceSize: Int) {
    val file = Base64.getDecoder().decode(guide)
    val head = GuideHead()
    for (start in file.indices step pieceSize) head.add(file, start, minOf(file.size - start, pieceSize))
    assertTrue(head.isComplete)

    val guide = EPGDirectory.guide(head.xml, country = "us")
    // not the one with "4K" drawn on.
    assertEquals("https://e.org/cnn", guide["us/cnn"]?.logo)
    assertEquals("https://e.org/ae", guide["us/aande"]?.logo)
    assertEquals("https://e.org/wabc", guide["us/=wabc-abc"]?.logo)
    assertNull(guide["us/nologo"]?.logo)
  }

  @Test fun `a plain name wins regardless of guide order`() {
    val names = listOf(
      "US - One HD", "US - One", "US - Two", "US - Two (West)", "US - Solo HD", "US - Solo SD",
      "US - TV UHD", "US - 4Kids", "US - New East", "US - ABC WABC",
    )
    val xml = names.mapIndexed { index, name ->
      """<channel id="C$index.us"><display-name>$name</display-name><icon src="https://e.org/$index"/></channel>"""
    }.joinToString("")
    val guide = EPGDirectory.guide("<tv>$xml".encodeToByteArray(), country = "us")
    assertEquals(
      mapOf(
        "us/one" to "1", "us/two" to "2", "us/two-west" to "3", "us/solo" to "4", "us/tv" to "6", "us/4kids" to "7", "us/new" to "8",
        "us/=wabc-abc" to "9",
      ),
      guide.mapValues { it.value.logo?.substringAfterLast('/') },
    )
  }

  @Test fun `what people made wins over a machines entry`() {
    val pulse = "https://e.org/pulse"
    val mp31 = "https://e.org/mp31"
    val found = EPGDirectory.listings(
      listOf(
        Triple("maplepulse31(mp31).ca", "CA - Maple Pulse 31 (MP31)", pulse),
        Triple("MP31.ca", "CA - MP 31 HD", mp31),
        Triple("lonely.ca", "CA - Lonely", null),
      ),
      country = "ca",
    )
    assertTrue(found["ca/mp31"]?.logo == mp31 && found["ca/mp31"]?.isCurated == true)
    assertEquals(false, found["ca/lonely"]?.isCurated)
  }

  @Test fun `the logo of the channel itself comes first`() {
    fun url(name: String) = "https://e.org/$name"
    fun listing(id: String) = EPGListing(country = "ca", id = id, name = "MP31", logo = url("guide"))
    fun order(source: ChannelLogoSource, isSeries: Boolean = false, listing: EPGListing? = null): List<String> =
      source.logos(listOf(url("one"), url("two")), ChannelLogoCatalog.Match(url("public"), isSeries), listing, identity = "ca/mp31").map { it.substringAfterLast('/') }
    assertEquals(listOf("public", "one", "two"), order(ChannelLogoSource.automatic))
    assertEquals(listOf("one", "two", "public"), order(ChannelLogoSource.automatic, isSeries = true))
    assertEquals(listOf("one", "two"), order(ChannelLogoSource.server, listing = listing("MP31.ca")))
    assertEquals(listOf("guide", "public", "one", "two"), order(ChannelLogoSource.automatic, listing = listing("MP31.ca")))
    // a machine gave this one the logo of a channel called pulse.
    assertEquals(listOf("public", "one", "two", "guide"), order(ChannelLogoSource.automatic, listing = listing("maplepulse31(mp31).ca")))
    assertTrue(ChannelLogoSource.automatic.logos(emptyList(), match = null, listing = null, identity = "ca/mp31").isEmpty())
  }

  @Test fun `a network keeps the stations schedule without its logo`() {
    val station = "https://e.org/station"
    val server = "https://e.org/server"
    for ((network, east, west) in listOf(Triple("ABC", "WABC", "KABC"), Triple("CBS", "WCBS", "KCBS"), Triple("Fox", "WNYW", "KTTV"), Triple("NBC", "WNBC", "KNBC"))) {
      for ((coast, sign) in listOf("East" to east, "West" to west)) {
        val id = "$network${coast}_$sign.us"
        val guide = EPGDirectory.listings(listOf(Triple(id, "US - $network $coast $sign", station)), country = "us")
        val channel = LiveChannel(id = "1", name = "US: $network ($coast)")
        val listing = assertNotNull(guide[channel.identity])
        assertEquals(id, listing.id)
        val match = assertNotNull(ChannelLogoCatalog.shared.match(channel))
        val source = ChannelLogoSource.automatic
        assertEquals(listOf(match.url, server), source.logos(listOf(server), match, listing, channel.identity))
        assertEquals(listOf(server), source.logos(listOf(server), null, listing, channel.identity))
        val local = ChannelIdentity.stationKey(sign, network)
        assertEquals(listOf(station, server), source.logos(listOf(server), null, guide[local], local))
        assertNotEquals("iptv-epg 1 ", source.tileKey(channel))
        assertEquals("server 1 ", ChannelLogoSource.server.tileKey(channel))
      }
    }
    val network = EPGListing(country = "us", id = "ABCEast.us", name = "ABC East", logo = station)
    assertEquals(listOf(station), ChannelLogoSource.automatic.logos(emptyList(), null, network, "us/abc"))
  }

  @Test fun `a copy can have the logo`() {
    fun channel(id: String, tag: String?): LiveChannel =
      LiveChannel(id = id, name = "CA: MP31", logo = tag?.let { ImageRef(itemID = id, kind = ImageRef.Kind.primary, tag = it) })
    val merger = LiveChannelMerger()
    val keys = mutableListOf<String>()
    for ((id, tag) in listOf("1" to null, "2" to "a", "3" to "a", "4" to "b", "5" to "c", "6" to "d")) {
      merger.add(channel(id, tag))
      keys += ChannelLogoSource.automatic.tileKey(merger.rows.first())
    }
    assertEquals("iptv-epg 1 a", keys[1])
    assertEquals(keys[1], keys[2])
    assertNotEquals(keys[2], keys[3])
    assertNotEquals(keys[3], keys[4])
    assertEquals(keys[4], keys[5])
    // the first row took the picture of the second.
    assertEquals(listOf(listOf("2", "4", "5")), merger.rows.map { row -> row.logos.map { it.itemID } })
  }

  @Test fun `refuses a file that is not gzip`() {
    val head = GuideHead()
    assertFailsWith<Exception> { head.add("<!DOCTYPE html><html></html>".encodeToByteArray()) }
  }

  private companion object {
    /** A guide file cut off inside its first program, gzipped with its file name in the header. */
    const val guide =
      "H4sICPmtKWsAA2d1aWRlLnhtbACN0T0LwjAQgOG/cmRwa6PQSdOI1uogdBFxjmlog/koSWj13ytYkEoL3Y47eJ/hyPapFbTCeWlNilbxEm0pCS0lvGbGCAWyTFGGKCmlbxR7RYZpQa8XiCArCkjOBA8uRHJrwDueojqExq8xFrF1FU4eCFOC++ywf5jqz41zY6br+Wh9t2C62eRzBSamgeM4sM8gZz7A7TPNZTp259PQaRQqrLKV/Rd+hcbZyjGtBfSr70ODDErQQnT+DXSorFgFAgAA"
  }
}

class LiveRewindTests {
  private val now = Instant.parse("2026-12-21T18:42:30Z")

  @Test
  fun `the bar is full until the viewer goes back`() {
    val live = LiveRewind.of(100.0..700.0, position = 690.0, secondsBehindLive = 10.0, isBehind = false, now = now)
    assertEquals(LiveRewind(Instant.parse("2026-12-21T18:32:00Z"), 1f), live)
    val back = LiveRewind.of(100.0..700.0, position = 400.0, secondsBehindLive = 300.0, isBehind = true, now = now)
    assertEquals(LiveRewind(Instant.parse("2026-12-21T18:32:00Z"), 0.5f), back)
  }

  @Test
  fun `a channel that cannot go back has no bar`() {
    assertEquals(null, LiveRewind.of(null, position = 5.0, secondsBehindLive = 0.0, isBehind = false, now = now))
    // nothing watched yet is still live.
    assertEquals(1f, LiveRewind.of(0.0..0.0, position = 0.0, secondsBehindLive = 0.0, isBehind = true, now = now)?.progress)
  }
}
