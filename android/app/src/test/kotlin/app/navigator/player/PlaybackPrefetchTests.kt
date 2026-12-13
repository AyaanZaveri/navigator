package app.navigator.player

import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.PlaybackMethod
import app.navigator.core.PlaybackPrefetchKey
import app.navigator.core.PlaybackPrefetchPolicy
import app.navigator.core.PlaybackSession
import app.navigator.core.StreamSelection
import app.navigator.core.StreamingQuality
import java.io.IOException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

/** A server whose lookups the test holds open or fails by hand. */
private class FakeServer(override val account: String = "https://jf.example|user") : PlaybackPrefetch.Server {
  val lookups = mutableListOf<Pair<String, String?>>()
  val versionRequests = mutableListOf<String>()
  var gate: CompletableDeferred<Unit>? = null
  var fail = false
  var method = PlaybackMethod.directPlay

  /** The version the server picks for a default lookup. */
  var defaultSource = "first"

  override suspend fun playbackSession(item: MediaItem, sourceID: String?): PlaybackSession {
    lookups += item.id to sourceID
    val number = lookups.size
    gate?.await()
    if (fail) throw IOException("server down")
    val source = sourceID ?: defaultSource
    return PlaybackSession(
      itemID = item.id,
      mediaSourceID = source,
      playSessionID = "ps$number",
      url = "https://jf.example/Videos/${item.id}/stream?static=true&MediaSourceId=$source&PlaySessionId=ps$number",
      method = method,
    )
  }

  override suspend fun versions(item: MediaItem): StreamSelection {
    versionRequests += item.id
    return StreamSelection(serverName = "Jellyfin", sources = emptyList())
  }
}

/** A warmer that runs [body] and records what it was asked for and whether it was cancelled. */
private class FakeWarmer(var body: suspend () -> Boolean = { true }) : PlaybackPrefetch.ByteWarmer {
  val urls = mutableListOf<String>()
  var cancelled = 0

  override suspend fun warm(session: PlaybackSession, bytes: Long): Boolean {
    urls += session.url
    assertEquals(PlaybackPrefetchPolicy.warmBytes, bytes)
    try {
      return body()
    } catch (cancel: kotlin.coroutines.cancellation.CancellationException) {
      cancelled += 1
      throw cancel
    }
  }
}

private class FakeNetwork(
  override var isConstrained: Boolean = false,
  override var isExpensive: Boolean = false,
) : PlaybackPrefetch.NetworkConditions

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackPrefetchTests {
  private val movie = MediaItem(id = "movie", kind = MediaKind.movie, name = "Arrival", year = 2016)
  private val other = MediaItem(id = "other", kind = MediaKind.movie, name = "Sicario", year = 2015)

  private class Harness(
    val prefetch: PlaybackPrefetch,
    val warmer: FakeWarmer,
    val network: FakeNetwork,
    val logs: MutableList<String>,
  )

  private fun TestScope.harness(scope: CoroutineScope = backgroundScope): Harness {
    val warmer = FakeWarmer()
    val network = FakeNetwork()
    val logs = mutableListOf<String>()
    val prefetch = PlaybackPrefetch(
      scope = scope,
      warmer = warmer,
      network = network,
      clock = { Instant.EPOCH.plusMillis(testScheduler.currentTime) },
      elapsedNanos = { testScheduler.currentTime * 1_000_000 },
      log = { logs += it },
    )
    return Harness(prefetch, warmer, network, logs)
  }

  @Test
  fun `lookups key by account item and source`() = runTest {
    val h = harness()
    val server = FakeServer()
    val otherAccount = FakeServer(account = "https://jf.example|someone-else")
    h.prefetch.prepare(movie, null, server)
    h.prefetch.prepare(movie, null, server)
    h.prefetch.prepare(movie, "second", server)
    h.prefetch.prepare(other, null, server)
    h.prefetch.prepare(movie, null, otherAccount)
    runCurrent()
    // the repeat is single flight; every other key looks up on its own.
    assertEquals(listOf<Pair<String, String?>>("movie" to null, "movie" to "second", "other" to null), server.lookups)
    assertEquals(listOf<Pair<String, String?>>("movie" to null), otherAccount.lookups)
    assertEquals(
      setOf(
        PlaybackPrefetchKey(server.account, "movie", null),
        PlaybackPrefetchKey(server.account, "movie", "second"),
        PlaybackPrefetchKey(server.account, "other", null),
        PlaybackPrefetchKey(otherAccount.account, "movie", null),
      ),
      h.prefetch.heldLookups,
    )
  }

  @Test
  fun `take never crosses accounts`() = runTest {
    val h = harness()
    h.prefetch.prepare(movie, null, FakeServer())
    runCurrent()
    assertNull(h.prefetch.take(movie, null, FakeServer(account = "https://jf.example|someone-else")))
    assertTrue(h.logs.contains("play: miss, no fresh lookup for Arrival"))
  }

  @Test
  fun `take joins a lookup still in flight`() = runTest {
    val h = harness()
    val server = FakeServer().apply { gate = CompletableDeferred() }
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    val taken = async { h.prefetch.take(movie, null, server) }
    advanceTimeBy(2.seconds)
    runCurrent()
    assertFalse(taken.isCompleted)
    server.gate!!.complete(Unit)
    runCurrent()
    val session = assertNotNull(taken.await())
    assertEquals("first", session.mediaSourceID)
    // one lookup served both the prefetch and play.
    assertEquals(1, server.lookups.size)
    assertTrue(h.logs.any { it.startsWith("play: hit for Arrival, joined in flight, waited 2.00s") }, h.logs.toString())
  }

  @Test
  fun `a ready lookup is a hit and play then forgets the item`() = runTest {
    val h = harness()
    val server = FakeServer()
    h.prefetch.prepare(movie, null, server)
    h.prefetch.prepare(movie, "second", server)
    runCurrent()
    assertNotNull(h.prefetch.take(movie, null, server))
    assertTrue(h.logs.contains("play: hit for Arrival, ready"))
    // the other version's resume point is old once the title plays.
    assertTrue(h.prefetch.heldLookups.none { it.itemID == "movie" })
    assertNull(h.prefetch.take(movie, null, server))
  }

  @Test
  fun `lookups expire after five minutes`() = runTest {
    val h = harness()
    val server = FakeServer()
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    advanceTimeBy(5.minutes + 1.seconds)
    assertNull(h.prefetch.take(movie, null, server))
    assertTrue(h.logs.contains("play: miss, no fresh lookup for Arrival"))
  }

  @Test
  fun `a stale lookup is pruned so prepare looks up again`() = runTest {
    val h = harness()
    val server = FakeServer()
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    advanceTimeBy(4.minutes)
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    assertEquals(1, server.lookups.size)
    advanceTimeBy(2.minutes)
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    assertEquals(2, server.lookups.size)
  }

  @Test
  fun `a chosen version takes a default lookup that resolved to it`() = runTest {
    val h = harness()
    val server = FakeServer().apply { defaultSource = "remux" }
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    val session = assertNotNull(h.prefetch.take(movie, "remux", server))
    assertEquals("remux", session.mediaSourceID)
    assertEquals(1, server.lookups.size)
  }

  @Test
  fun `a chosen version misses a default lookup for another version`() = runTest {
    val h = harness()
    val server = FakeServer().apply { defaultSource = "remux" }
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    assertNull(h.prefetch.take(movie, "web", server))
  }

  @Test
  fun `a failed lookup is dropped so play asks again`() = runTest {
    val h = harness()
    val server = FakeServer().apply { fail = true }
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    assertTrue(h.prefetch.heldLookups.isEmpty())
    assertTrue(h.logs.any { it.startsWith("lookup failed: Arrival [default]") })
    assertNull(h.prefetch.take(movie, null, server))
  }

  @Test
  fun `a lookup that fails while play waits is a miss`() = runTest {
    val h = harness()
    val server = FakeServer().apply {
      gate = CompletableDeferred()
      fail = true
    }
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    val taken = async { h.prefetch.take(movie, null, server) }
    runCurrent()
    server.gate!!.complete(Unit)
    runCurrent()
    assertNull(taken.await())
    assertTrue(h.logs.contains("play: miss, the lookup for Arrival failed"))
  }

  @Test
  fun `bytes warm after the lookup by the exact stream url`() = runTest {
    val h = harness()
    val server = FakeServer()
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    val session = assertNotNull(h.prefetch.take(movie, null, server))
    assertEquals(listOf(session.url), h.warmer.urls)
    assertTrue(h.logs.contains("bytes warm: Arrival in 0.00s"), h.logs.toString())
  }

  @Test
  fun `metered networks run lookups but not bytes`() = runTest {
    val h = harness()
    h.network.isExpensive = true
    val server = FakeServer()
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    assertEquals(1, server.lookups.size)
    assertTrue(h.warmer.urls.isEmpty())
    assertTrue(h.logs.contains("bytes skipped: Arrival (metered)"))
    assertNotNull(h.prefetch.take(movie, null, server))
  }

  @Test
  fun `data saver or the setting turns prefetch off`() = runTest {
    val h = harness()
    assertTrue(h.prefetch.allowed(enabled = true))
    assertFalse(h.prefetch.allowed(enabled = false))
    h.network.isConstrained = true
    assertFalse(h.prefetch.allowed(enabled = true))
  }

  @Test
  fun `hls sessions take the lookup only`() = runTest {
    val h = harness()
    val server = FakeServer().apply { method = PlaybackMethod.transcode }
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    assertTrue(h.warmer.urls.isEmpty())
    assertTrue(h.logs.contains("bytes skipped: Arrival (not direct play)"))
    assertNotNull(h.prefetch.take(movie, null, server))
  }

  @Test
  fun `play waits for a warm that finishes inside the limit`() = runTest {
    val h = harness()
    h.warmer.body = {
      delay(1.seconds)
      true
    }
    val server = FakeServer()
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    val started = currentTime
    assertNotNull(h.prefetch.take(movie, null, server))
    assertEquals(1_000, currentTime - started)
    assertEquals(0, h.warmer.cancelled)
    assertTrue(h.logs.contains("play: waited for the warm 1.00s for Arrival"), h.logs.toString())
  }

  @Test
  fun `play cancels a warm still running at the join limit`() = runTest {
    val h = harness()
    h.warmer.body = { awaitCancellation() }
    val server = FakeServer()
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    val started = currentTime
    assertNotNull(h.prefetch.take(movie, null, server))
    assertEquals(PlaybackPrefetchPolicy.warmJoinLimit.inWholeMilliseconds, currentTime - started)
    runCurrent()
    assertEquals(1, h.warmer.cancelled)
    assertTrue(h.logs.contains("play: warm too slow, cancelled after 3.00s for Arrival"), h.logs.toString())
  }

  @Test
  fun `the join limit holds even when the warm ignores cancellation`() = runTest {
    val h = harness()
    // stands in for a warm whose thread sits in a blocking read.
    val stubborn = backgroundScope.launch {
      withContext(NonCancellable) { delay(30.seconds) }
    }
    val started = currentTime
    assertFalse(h.prefetch.join(stubborn, "Arrival"))
    assertEquals(PlaybackPrefetchPolicy.warmJoinLimit.inWholeMilliseconds, currentTime - started)
    assertTrue(stubborn.isCancelled)
  }

  @Test
  fun `the default lookup prefetches the version list after it`() = runTest {
    val h = harness()
    val server = FakeServer().apply { gate = CompletableDeferred() }
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    // two cold requests would make the server gather twice.
    assertTrue(server.versionRequests.isEmpty())
    server.gate!!.complete(Unit)
    runCurrent()
    assertEquals(listOf("movie"), server.versionRequests)
    h.prefetch.versions(movie, server)
    assertEquals(listOf("movie"), server.versionRequests)
    assertEquals(setOf(PlaybackPrefetchKey(server.account, "movie", null)), h.prefetch.heldLists)
  }

  @Test
  fun `a chosen version lookup does not prefetch the list`() = runTest {
    val h = harness()
    val server = FakeServer()
    h.prefetch.prepare(movie, "second", server)
    runCurrent()
    assertTrue(server.versionRequests.isEmpty())
  }

  @Test
  fun `a stale version list asks the server again`() = runTest {
    val h = harness()
    val server = FakeServer()
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    advanceTimeBy(5.minutes + 1.seconds)
    h.prefetch.versions(movie, server)
    assertEquals(listOf("movie", "movie"), server.versionRequests)
  }

  @Test
  fun `forget cancels the item's warms`() = runTest {
    val h = harness()
    h.warmer.body = { awaitCancellation() }
    val server = FakeServer()
    h.prefetch.prepare(movie, null, server)
    runCurrent()
    h.prefetch.forget("movie")
    runCurrent()
    assertEquals(1, h.warmer.cancelled)
    assertTrue(h.prefetch.heldLookups.isEmpty())
  }

  @Test
  fun `the next episode's warm is joined by its url`() = runTest {
    val h = harness()
    h.warmer.body = {
      delay(2.seconds)
      true
    }
    val next = PlaybackSession(
      itemID = "e2",
      mediaSourceID = "s",
      playSessionID = "ps",
      url = "https://jf.example/Videos/e2/stream?PlaySessionId=ps",
      method = PlaybackMethod.directPlay,
    )
    h.prefetch.warmNext(next, "Episode 2", enabled = true, streamingQuality = StreamingQuality.original)
    runCurrent()
    // a different session never joins it.
    h.prefetch.joinNextWarm(next.copy(url = "https://jf.example/other"), "Episode 2")
    assertEquals(0, currentTime)
    h.prefetch.joinNextWarm(next, "Episode 2")
    assertEquals(2_000, currentTime)
    assertTrue(h.logs.contains("play: waited for the warm 2.00s for Episode 2"), h.logs.toString())
  }

  @Test
  fun `the next episode warms only direct play at original quality on an unmetered network`() = runTest {
    val h = harness()
    val direct = PlaybackSession(
      itemID = "e2",
      mediaSourceID = "s",
      playSessionID = "ps",
      url = "https://jf.example/Videos/e2/stream",
      method = PlaybackMethod.directPlay,
    )
    h.prefetch.warmNext(direct, "E2", enabled = false, streamingQuality = StreamingQuality.original)
    h.prefetch.warmNext(direct.copy(method = PlaybackMethod.transcode), "E2", enabled = true, streamingQuality = StreamingQuality.original)
    h.prefetch.warmNext(direct, "E2", enabled = true, streamingQuality = StreamingQuality.entries.first { it != StreamingQuality.original })
    h.network.isExpensive = true
    h.prefetch.warmNext(direct, "E2", enabled = true, streamingQuality = StreamingQuality.original)
    runCurrent()
    assertTrue(h.warmer.urls.isEmpty())
    assertTrue(h.logs.contains("next: bytes skipped for E2 (metered)"))
    h.network.isExpensive = false
    h.prefetch.warmNext(direct, "E2", enabled = true, streamingQuality = StreamingQuality.original)
    runCurrent()
    assertEquals(listOf(direct.url), h.warmer.urls)
  }

  @Test
  fun `only http direct play urls warm bytes`() {
    val direct = PlaybackSession(itemID = "m", mediaSourceID = "s", playSessionID = null, url = "https://jf/x", method = PlaybackMethod.directPlay)
    assertTrue(PlaybackPrefetch.canWarmBytes(direct))
    assertFalse(PlaybackPrefetch.canWarmBytes(direct.copy(url = "file:///data/download.mkv")))
    assertFalse(PlaybackPrefetch.canWarmBytes(direct.copy(method = PlaybackMethod.transcode)))
  }
}
