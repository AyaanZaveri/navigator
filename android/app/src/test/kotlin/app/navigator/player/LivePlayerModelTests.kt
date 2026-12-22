package app.navigator.player

import app.navigator.core.LiveChannel
import app.navigator.core.LivePlayback
import app.navigator.core.LiveProgram
import app.navigator.core.LiveStream
import app.navigator.core.PlaybackClient
import app.navigator.core.player.PlayerVideoFit
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Plays every address except those in [broken]. */
private class FakeLiveEngine(private val broken: Set<String>) : PlayerEngine {
  override val client: PlaybackClient = PlaybackClient.aether
  var state = PlayerEngineSnapshot()
  val loads = mutableListOf<String>()
  var stopped = false

  override fun snapshot(): PlayerEngineSnapshot = state
  override suspend fun load(request: PlayerLoadRequest) {
    loads += request.url
    if (request.url in broken) throw PlayerLoadException("source")
    state = PlayerEngineSnapshot(status = PlayerStatus.Playing, hasFirstFrame = true, position = 60.0, liveRange = 0.0..60.0)
  }
  override fun unload() {
    state = PlayerEngineSnapshot()
  }
  override fun play() {
    state = state.copy(status = PlayerStatus.Playing)
  }
  override fun pause() {
    state = state.copy(status = PlayerStatus.Paused)
  }
  override fun seek(seconds: Double) {
    state = state.copy(position = seconds, secondsBehindLive = 60.0 - seconds)
  }
  override fun seekToLive() = seek(60.0)
  override fun setRate(rate: Double) = Unit
  override fun selectAudioTrack(id: Int) = Unit
  override fun selectSubtitleTrack(id: Int?) = Unit
  override fun setVideoFit(fit: PlayerVideoFit) = Unit
  override fun setSubtitleDelay(seconds: Double) = Unit
  override fun setAudioDelay(seconds: Double) = Unit
  override fun stop() {
    stopped = true
  }
}

private class FakeLiveSource : LivePlayerSource {
  val opened = mutableListOf<String>()
  val closed = mutableListOf<String?>()
  var streams: (String) -> List<LiveStream> = { listOf(LiveStream("http://tv/$it.m3u8"), LiveStream("http://tv/$it.ts")) }
  var gate: CompletableDeferred<Unit>? = null

  override suspend fun playback(channelID: String): LivePlayback {
    opened += channelID
    gate?.await()
    return LivePlayback(streams(channelID), liveStreamID = "tuner-$channelID-${opened.size}")
  }
  override suspend fun programs(channelID: String, from: Instant, to: Instant): List<LiveProgram> = emptyList()
  override suspend fun close(playback: LivePlayback) {
    closed += playback.liveStreamID
  }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LivePlayerModelTests {
  private val one = LiveChannel(id = "1", name = "One")
  private val two = LiveChannel(id = "2", name = "Two")
  private val source = FakeLiveSource()

  private fun TestScope.model(engine: FakeLiveEngine) = LivePlayerModel(
    request = LiveRequest(one, listOf(one, two)),
    source = source,
    scope = backgroundScope,
    backgroundScope = backgroundScope,
    makeEngine = { engine },
    uptime = { testScheduler.currentTime / 1000.0 },
    clock = { Instant.ofEpochMilli(1_800_000_000_000L + testScheduler.currentTime) },
  )

  @Test
  fun `the plain stream plays before the playlist`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    assertEquals(listOf("http://tv/1.ts"), engine.loads)
    assertTrue(model.state.value.live)
    assertTrue(model.state.value.canGoBack)
  }

  @Test
  fun `a broken stream gives its turn to the next one`() = runTest {
    val engine = FakeLiveEngine(broken = setOf("http://tv/1.ts"))
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    assertEquals(listOf("http://tv/1.ts", "http://tv/1.m3u8"), engine.loads)
    assertTrue(model.state.value.live)
    assertTrue(source.closed.isEmpty())
  }

  @Test
  fun `a channel with no working stream says so and gives the tuner back`() = runTest {
    val engine = FakeLiveEngine(broken = setOf("http://tv/1.ts", "http://tv/1.m3u8"))
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    assertTrue(model.state.value.failed)
    assertEquals(listOf<String?>("tuner-1-1"), source.closed)
  }

  @Test
  fun `another channel closes the first one's tuner`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    assertEquals(two, model.neighbor(1))
    assertNull(model.neighbor(-1))
    model.tune(two)
    assertFalse(model.state.value.firstFrame)
    advanceTimeBy(1_000)
    assertEquals(listOf<String?>("tuner-1-1"), source.closed)
    assertEquals("http://tv/2.ts", engine.loads.last())
    assertTrue(model.state.value.live)
  }

  @Test
  fun `a tuner that opens after the player closed is given back`() = runTest {
    source.gate = CompletableDeferred()
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(500)
    model.close()
    source.gate?.complete(Unit)
    advanceTimeBy(500)
    assertEquals(listOf<String?>("tuner-1-1"), source.closed)
    assertTrue(engine.loads.isEmpty())
  }

  @Test
  fun `a channel that breaks opens again with a new address`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    engine.state = engine.state.copy(liveBroken = true)
    advanceTimeBy(300)
    assertTrue(model.state.value.reconnecting)
    // the picture stays up while it reconnects.
    assertTrue(model.state.value.firstFrame)
    advanceTimeBy(5_000)
    assertFalse(model.state.value.reconnecting)
    assertEquals(listOf("1", "1"), source.opened)
    assertEquals(listOf<String?>("tuner-1-1"), source.closed)
  }

  @Test
  fun `a channel that breaks gets all its tries before it gives up`() = runTest {
    val broken = mutableSetOf<String>()
    val engine = FakeLiveEngine(broken)
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    broken += listOf("http://tv/1.ts", "http://tv/1.m3u8")
    engine.state = PlayerEngineSnapshot(status = PlayerStatus.Failed("source"), hasFirstFrame = true)
    // the first two tries fail. the third finds the channel back on the air.
    advanceTimeBy(4_000)
    assertTrue(model.state.value.reconnecting)
    assertFalse(model.state.value.failed)
    broken.clear()
    advanceTimeBy(6_000)
    assertTrue(model.state.value.live)
    assertFalse(model.state.value.reconnecting)
    assertEquals(3, source.closed.size)
  }

  @Test
  fun `a stream that ends early gives its turn to the playlist, and a steady one does not`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(20_000)
    engine.state = engine.state.copy(status = PlayerStatus.Ended)
    advanceTimeBy(3_000)
    assertEquals(listOf("http://tv/1.ts", "http://tv/1.m3u8"), engine.loads)
    assertTrue(model.state.value.live)
    advanceTimeBy(130_000)
    engine.state = engine.state.copy(status = PlayerStatus.Ended)
    advanceTimeBy(3_000)
    assertEquals("http://tv/1.m3u8", engine.loads.last())
    assertEquals(3, engine.loads.size)
  }

  @Test
  fun `go live returns from a jump back`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    assertFalse(model.seek(10.0))
    assertTrue(model.seek(-10.0))
    advanceTimeBy(500)
    assertTrue(model.state.value.isBehind)
    model.goLive()
    advanceTimeBy(500)
    assertFalse(model.state.value.isBehind)
    assertEquals(60.0, engine.state.position)
  }
}
