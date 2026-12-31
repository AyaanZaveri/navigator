package app.navigator.core

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.junit.jupiter.api.Test

private fun at(hours: Double): Instant = Instant.ofEpochSecond(1_800_000_000L + (hours * 3600).toLong())

/** A server whose schedule answers the tests can hold back or fail. */
private class GuideServer(val count: Int = 150, private val airing: LiveProgram? = null) : LiveTVSource {
  val pageStarts = mutableListOf<Int>()

  /** The channels of every schedule request, and the times it asked between. */
  val asks = mutableListOf<List<String>>()
  val times = mutableListOf<Pair<Instant, Instant>>()

  /** The first channel of each request that was cancelled. */
  val cancelled = mutableListOf<String>()
  private var running = 0
  var most = 0
  var holds = false

  /** A request with one of these channels fails. */
  var broken = setOf<String>()
  var isDown = false

  /** No request gets to the server. */
  var isAway = false

  /** Requests to turn down as one too many. */
  var busy = 0
  var title = "Show"

  /** Channels in place of the numbered ones. */
  var list: List<LiveChannel>? = null

  /** Holds back every page but the first. */
  var holdsPages = false

  /** Holds back the first page too. */
  var holdsFirst = false

  /** How many first pages fail. */
  var failures = 0

  /** The channels of the last visit. */
  var kept = listOf<LiveChannel>()
  val saves = mutableListOf<List<String>>()

  override suspend fun hasLiveTV(): Boolean = true

  override suspend fun liveGroups(): List<LiveChannelGroup> = emptyList()

  override suspend fun setLiveFavorite(favorite: Boolean, channelID: String) {}

  override suspend fun searchLiveChannels(term: String): List<LiveChannel> = emptyList()

  override suspend fun liveOrigin(channelID: String): LiveOrigin? = null

  override suspend fun savedLiveChannels(group: LiveChannelGroup): List<LiveChannel> = kept

  override suspend fun saveLiveChannels(channels: List<LiveChannel>, group: LiveChannelGroup) {
    saves.add(channels.map { it.id })
  }

  override suspend fun liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int): LiveChannelPage {
    pageStarts.add(startIndex)
    while (holdsPages && startIndex > 0) delay(2)
    while (holdsFirst) delay(2)
    if (failures > 0) {
      failures -= 1
      throw UnknownHostException("away")
    }
    val all = list ?: (0 until count).map { LiveChannel(id = "c$it", name = "Channel $it", current = airing?.copy(channelID = "c$it")) }
    return LiveChannelPage(channels = all.drop(startIndex).take(limit), total = all.size)
  }

  override suspend fun livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram> {
    asks.add(channelIDs)
    times.add(from to to)
    running += 1
    most = maxOf(most, running)
    try {
      while (holds) delay(2)
    } catch (cancel: kotlin.coroutines.cancellation.CancellationException) {
      cancelled.add(channelIDs.firstOrNull().orEmpty())
      throw cancel
    } finally {
      running -= 1
    }
    if (busy > 0) {
      busy -= 1
      throw InvalidStatusException(429)
    }
    if (isAway) throw UnknownHostException("away")
    if (isDown || channelIDs.any { it in broken }) throw SocketTimeoutException("timed out")
    return channelIDs.map { LiveProgram(id = "$it-$title", channelID = it, name = title, start = from, end = to) }
  }
}

// parity: browse.live-tv
@OptIn(ExperimentalCoroutinesApi::class)
class LiveGuideStoreTests {
  private suspend fun TestScope.guide(server: GuideServer, rest: Duration = 10.milliseconds): LiveGuideStore {
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope, opening = server.count, pageSize = server.count)
    store.waits = LiveGuideStore.Waits(rests = listOf(rest))
    store.start()
    return store
  }

  private suspend fun until(condition: () -> Boolean) {
    var tries = 0
    while (!condition() && tries < 500) {
      delay(10)
      tries += 1
    }
  }

  private suspend fun pause(milliseconds: Long = 50) = delay(milliseconds)

  private fun LiveGuideStore.shows(row: Int): String? = program(on = "c$row", at = at(1.0))?.name

  private fun LiveGuideStore.isLoading(row: Int, from: Double = 0.0, to: Double = 24.0): Boolean {
    val channel = channel(at = row) ?: return true
    return blocks(channel, from = at(from), to = at(to)).any { it.content == LiveGuideBlock.Content.Loading }
  }

  private fun program(name: String, from: Double, to: Double): LiveProgram {
    val now = Instant.now()
    return LiveProgram(
      id = name, channelID = "", name = name,
      start = now.plusSeconds((from * 3600).toLong()), end = now.plusSeconds((to * 3600).toLong()),
    )
  }

  @Test
  fun `the last visits channels show until the server answers`() = runTest {
    val server = GuideServer(count = 90, airing = program("New", from = -1.0, to = 1.0))
    server.kept = listOf(
      LiveChannel(id = "c1", name = "Channel 1", current = program("Old", from = -1.0, to = 1.0)),
      LiveChannel(id = "gone", name = "Gone", current = program("Over", from = -2.0, to = -1.0)),
    )
    server.holdsFirst = true
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope)
    val load = launch { store.start() }
    until { store.total.value != null }
    assertEquals(2, store.total.value)
    assertEquals(LiveGuideStore.Phase.loaded, store.phase.value)
    assertEquals("Old", store.program(on = "c1", at = Instant.now())?.name)
    // it ended while the app was closed.
    assertNull(store.program(on = "gone", at = Instant.now().minusSeconds(5400)))
    // the rows need not wait for the channels to ask for their schedules.
    store.show(rows = 0 until 2, from = Instant.now())
    until { server.asks.isNotEmpty() }
    assertEquals(listOf(listOf("c1", "gone")), server.asks)
    server.holdsFirst = false
    load.join()
    assertEquals("c0", store.channel(at = 0)?.id)
    assertTrue((0 until 90).none { store.channel(at = it)?.id == "gone" })
    until { server.saves.isNotEmpty() }
    assertEquals(listOf((0 until 60).map { "c$it" }), server.saves)
  }

  @Test
  fun `a server that is away keeps the last visits channels`() = runTest {
    val server = GuideServer(count = 3)
    server.kept = listOf(LiveChannel(id = "old", name = "Old"))
    server.failures = 3
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope)
    store.waits = LiveGuideStore.Waits(rests = listOf(50.milliseconds))
    store.start()
    // the file can be read before or after the request has failed.
    until { store.total.value != null }
    assertEquals(LiveGuideStore.Phase.loaded, store.phase.value)
    assertEquals("old", store.channel(at = 0)?.id)
    until { store.total.value == 3 }
    assertEquals("c0", store.channel(at = 0)?.id)
    assertEquals(3, store.total.value)
  }

  @Test
  fun `the whole day loads in one request`() = runTest {
    val server = GuideServer(count = 30)
    val store = guide(server)
    store.show(rows = 0 until 10, from = at(0.0))
    until { !store.isLoading(29) }
    assertEquals(listOf(30), server.asks.map { it.size })
    val (from, to) = server.times.first()
    assertTrue(from <= at(0.0) && to >= at(24.0))
  }

  @Test
  fun `a sideways change of the hours sends nothing`() = runTest {
    val server = GuideServer(count = 30)
    val store = guide(server)
    store.show(rows = 0 until 10, from = at(0.0))
    until { !store.isLoading(0) }
    assertTrue((0 until 22).all { !store.isLoading(0, from = it.toDouble(), to = it + 2.0) })
    store.show(rows = 0 until 10, from = at(0.0))
    // the guide moves on by a half hour within the same chunks.
    store.show(rows = 0 until 10, from = at(0.5))
    pause()
    assertEquals(1, server.asks.size)
  }

  @Test
  fun `the guide moving on asks only for the new hours`() = runTest {
    val server = GuideServer(count = 30)
    val store = guide(server)
    store.show(rows = 0 until 10, from = at(0.0))
    until { !store.isLoading(0) }
    store.show(rows = 0 until 10, from = at(4.5))
    until { server.asks.size == 2 }
    val (from, to) = server.times.last()
    assertEquals(at(28.0), from)
    assertEquals(at(34.0), to)
  }

  @Test
  fun `a cut answer is read to its end`() = runTest {
    // two programs of five at a time, as a server with a limit of its own.
    val stub = StubHttp { request ->
      val start = request.query("startIndex")?.toIntOrNull()
      if (request.query("enableTotalRecordCount") != "true" || request.query("limit") != "2000" || start == null) {
        null
      } else {
        val rows = (0 until 5).drop(start).take(2).joinToString(",") {
          """{"Id":"p$it","Name":"News","ChannelId":"1","StartDate":"2026-12-21T1$it:00:00Z","EndDate":"2026-12-21T1$it:30:00Z"}"""
        }
        StubResponse(200, """{"TotalRecordCount":5,"Items":[$rows]}""")
      }
    }
    val client: OkHttpClient = stub.client
    val service = JellyfinService(
      session = StoredSession(
        server = "https://cut.test",
        serverName = "Test",
        userID = jf("u"),
        userName = "user",
        accessToken = "token",
        deviceID = "device",
      ),
      clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "1", deviceName = "Test"),
      http = client,
    )
    val programs = service.livePrograms(listOf("1"), from = at(0.0), to = at(24.0))
    assertEquals(listOf("p0", "p1", "p2", "p3", "p4"), programs.map { it.id })
  }

  @Test
  fun `a failed batch does not stop another batch`() = runTest {
    val server = GuideServer(count = 500)
    server.broken = setOf("c0")
    val store = guide(server, rest = 60.seconds)
    store.show(rows = 0 until 10, from = at(0.0))
    until { store.shows(40) != null }
    assertEquals("Show", store.shows(40))
    store.show(rows = 300 until 310, from = at(0.0))
    until { store.shows(305) != null }
    assertEquals("Show", store.shows(305))
    assertTrue(store.isLoading(0))
  }

  @Test
  fun `the rows on screen are asked again after a failure and after scrolling away and back`() = runTest {
    val server = GuideServer(count = 500)
    server.isDown = true
    val store = guide(server)
    store.show(rows = 200 until 210, from = at(0.0))
    // more than the requests of the first try.
    until { server.asks.size > 3 }
    assertTrue(server.asks.size > 3)
    store.show(rows = 0 until 10, from = at(0.0))
    pause()
    server.isDown = false
    store.show(rows = 200 until 210, from = at(0.0))
    until { store.shows(205) != null }
    assertEquals("Show", store.shows(205))
  }

  @Test
  fun `a batch that keeps failing gets smaller until the bad channel is alone`() = runTest {
    val server = GuideServer()
    server.broken = setOf("c3")
    val store = guide(server)
    store.show(rows = 0 until 10, from = at(0.0))
    until { listOf("c3") in server.asks && (0 until 10).all { it == 3 || store.shows(it) != null } }
    val failed = server.asks.filter { "c3" in it }.map { it.size }
    assertEquals(listOf(40, 20, 10, 5, 2, 1), failed.take(6))
    assertEquals(listOf(3), (0 until 10).filter { store.shows(it) == null })
  }

  @Test
  fun `a reload skips pages queued by the previous read`() = runTest {
    val server = GuideServer(count = 3)
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope, opening = 1, pageSize = 2)
    store.start()
    // Reload before the queued page at 1 runs. The new first page already includes 1.
    store.reload()
    until { store.channel(at = 2) != null }
    assertEquals(listOf(0, 0, 2), server.pageStarts)
    assertEquals(listOf("c0", "c1", "c2"), (0..2).mapNotNull { store.channel(at = it)?.id })
  }

  @Test
  fun `a later copy with guide data is asked for its schedule`() = runTest {
    val server = GuideServer()
    val now = LiveProgram(id = "now", channelID = "hd", name = "Now", start = at(0.0), end = at(2.0))
    server.list = listOf(LiveChannel(id = "sd", name = "ZUM (EAST SD)"), LiveChannel(id = "hd", name = "ZUM (EAST)", current = now))
    server.holdsPages = true
    val store = LiveGuideStore(LiveChannelGroup.All, server, backgroundScope, opening = 1, pageSize = 1)
    store.start()
    store.show(rows = 0 until 1, from = at(0.0))
    until { !store.isLoading(0) }
    server.holdsPages = false
    until { server.asks.size == 2 }
    assertEquals(listOf(listOf("sd"), listOf("hd")), server.asks)
    assertTrue(!store.isLoading(0))
  }

  @Test
  fun `a passed request makes room for the rows on screen`() = runTest {
    val server = GuideServer(count = 1000)
    server.holds = true
    val store = guide(server)
    store.show(rows = 0 until 10, from = at(0.0))
    store.show(rows = 200 until 210, from = at(0.0))
    until { server.asks.size == 3 }
    val start = currentTime
    store.show(rows = 600 until 610, from = at(0.0))
    until { server.asks.size == 4 }
    assertTrue(currentTime - start >= 150)
    assertEquals("c600", server.asks.last().first())
    // the one farthest from the screen.
    until { server.cancelled == listOf("c0") }
    assertEquals(listOf("c0"), server.cancelled)
    server.holds = false
    until { store.shows(605) != null }
    assertEquals("Show", store.shows(605))
  }

  @Test
  fun `a refresh never turns a known cell into a loading one`() = runTest {
    val server = GuideServer(count = 30, airing = LiveProgram(id = "now", channelID = "", name = "Now", start = at(0.0), end = at(2.0)))
    val store = guide(server)
    store.show(rows = 0 until 10, from = at(0.0))
    until { store.shows(0) == "Show" }
    server.holds = true
    server.title = "Later"
    store.reload()
    assertTrue((0 until 30).all { !store.isLoading(it) && store.shows(it) == "Show" })
    store.relist()
    assertTrue((0 until 30).all { !store.isLoading(it) && store.shows(it) == "Show" })
    // a failure leaves them too.
    server.isDown = true
    server.holds = false
    pause()
    assertTrue((0 until 30).all { !store.isLoading(it) && store.shows(it) == "Show" })
    server.isDown = false
    until { store.shows(0) == "Later" }
    assertEquals("Later", store.shows(0))
  }

  @Test
  fun `at most three requests run at once`() = runTest {
    val server = GuideServer(count = 500)
    server.holds = true
    val store = guide(server)
    store.show(rows = 0 until 400, from = at(0.0))
    until { server.asks.size == 3 }
    store.show(rows = 0 until 400, from = at(0.0))
    pause(200)
    assertEquals(3, server.asks.size)
    server.holds = false
    until { store.shows(399) != null }
    assertEquals("Show", store.shows(399))
    assertEquals(3, server.most)
  }

  @Test
  fun `a fling over a thousand rows sends few requests`() = runTest {
    val server = GuideServer(count = 1100)
    server.holds = true
    val store = guide(server)
    for (first in 0..1000) {
      store.show(rows = first until first + 10, from = at(0.0))
      yield()
    }
    pause(400)
    // three on the way, and one that takes the place of a passed one once the fling rests.
    assertEquals(4, server.asks.size)
    server.holds = false
    until { (1000 until 1010).all { store.shows(it) != null } }
    pause(200)
    assertEquals(6, server.asks.size)
    assertTrue((1000 until 1010).all { store.shows(it) == "Show" })
  }

  @Test
  fun `a server with too many requests gets one rest for all of them`() = runTest {
    val server = GuideServer()
    server.busy = 2
    val store = guide(server)
    store.waits = store.waits.copy(busy = 200.milliseconds)
    val start = currentTime
    store.show(rows = 0 until 10, from = at(0.0))
    until { server.asks.size == 5 }
    assertTrue(currentTime - start >= 200)
    // no channel was at fault, so none goes in a smaller request.
    assertEquals(listOf(40, 40, 40, 40, 40), server.asks.map { it.size })
    until { store.shows(0) != null }
    assertEquals("Show", store.shows(0))
    assertNull(store.program(on = "c149", at = at(1.0)))
  }

  @Test
  fun `a server that was away gets full requests again`() = runTest {
    val server = GuideServer()
    server.isAway = true
    val store = guide(server)
    store.show(rows = 0 until 10, from = at(0.0))
    until { server.asks.size >= 12 }
    server.isAway = false
    until { (0 until 90).all { store.shows(it) != null } }
    assertTrue((0 until 90).all { store.shows(it) == "Show" })
    // no channel was at fault, so none ever goes in a smaller request.
    assertTrue(server.asks.filter { it.first() == "c0" }.all { it.size == 40 })
  }
}
