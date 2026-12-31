package app.navigator.player

import app.navigator.core.InMemorySettingsStore
import app.navigator.core.LiveChannel
import app.navigator.core.LiveGame
import app.navigator.core.LiveChannelGroup
import app.navigator.core.LiveChannelPage
import app.navigator.core.LiveOrigin
import app.navigator.core.LivePlayback
import app.navigator.core.LiveProgram
import app.navigator.core.LiveStream
import app.navigator.core.LiveTVModel
import app.navigator.core.LiveTVSource
import app.navigator.core.PlaybackClient
import app.navigator.core.PlayerVideoFacts
import app.navigator.core.player.PlayerVideoFit
import java.io.IOException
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
  override fun selectAudioTrack(id: Int) {
    state = state.copy(selectedAudioTrackID = id)
  }
  override fun selectSubtitleTrack(id: Int?) {
    state = state.copy(selectedSubtitleTrackID = id)
  }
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
  var schedule: List<LiveProgram> = emptyList()
  /** How many schedule requests fail before one answers. */
  var scheduleFailures = 0
  var scheduleRequests = 0

  override suspend fun playback(channelID: String): LivePlayback {
    opened += channelID
    gate?.await()
    return LivePlayback(streams(channelID), liveStreamID = "tuner-$channelID-${opened.size}")
  }
  override suspend fun programs(channels: List<LiveChannel>, from: Instant, to: Instant): List<LiveProgram> {
    scheduleRequests += 1
    if (scheduleRequests <= scheduleFailures) throw IOException("busy")
    return schedule
  }
  override suspend fun close(playback: LivePlayback) {
    closed += playback.liveStreamID
  }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LivePlayerModelTests {
  private val one = LiveChannel(id = "1", name = "One")
  private val two = LiveChannel(id = "2", name = "Two")
  private val source = FakeLiveSource()

  private var subtitlesWanted = false

  // the screen has its shape, as after the player opened, unless a test says otherwise.
  private fun TestScope.model(
    engine: FakeLiveEngine,
    channel: LiveChannel = one,
    settled: Boolean = true,
    keepPicture: suspend () -> Unit = {},
  ) = LivePlayerModel(
    request = LiveRequest(channel, listOf(channel, two)),
    source = source,
    scope = backgroundScope,
    backgroundScope = backgroundScope,
    makeEngine = { engine },
    uptime = { testScheduler.currentTime / 1000.0 },
    clock = { Instant.ofEpochMilli(1_800_000_000_000L + testScheduler.currentTime) },
    wantsSubtitles = subtitlesWanted,
    onSubtitlesChange = { subtitlesWanted = it },
    keepPicture = keepPicture,
  ).also { it.isSettled = settled }

  private fun show(name: String, channelID: String = "1", from: Long = -40, to: Long = 60): LiveProgram {
    val now = Instant.ofEpochMilli(1_800_000_000_000L)
    return LiveProgram(id = name, channelID = channelID, name = name, start = now.plusSeconds(from), end = now.plusSeconds(to))
  }

  private fun captions(id: Int, language: String? = null) = PlayerTrack(id, "Closed captions", language, PlayerTrack.CEA_608)

  @Test
  fun `a channel with no guide shows how far back the viewer can go`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    assertNull(model.state.value.program)
    assertEquals(1f, model.state.value.rewind?.progress)
    model.seek(-10.0)
    assertEquals(0.833f, model.state.value.rewind?.progress)
    model.tune(two)
    assertNull(model.state.value.rewind)
  }

  @Test
  fun `a viewer who went back sees how much more has been broadcast`() = runTest {
    val start = Instant.ofEpochMilli(1_800_000_000_000L - 40_000)
    val show = LiveProgram(id = "p", channelID = "1", name = "Show", start = start, end = start.plusSeconds(100))
    val engine = FakeLiveEngine(broken = emptySet())
    val model = LivePlayerModel(
      request = LiveRequest(one.copy(current = show), emptyList()),
      source = source,
      scope = backgroundScope,
      backgroundScope = backgroundScope,
      makeEngine = { engine },
      uptime = { testScheduler.currentTime / 1000.0 },
      clock = { Instant.ofEpochMilli(1_800_000_000_000L) },
    )
    model.isSettled = true
    model.start()
    advanceTimeBy(1_000)
    assertEquals(0.4f to 0.4f, model.state.value.run { progress to broadcast })
    model.seek(-10.0)
    advanceTimeBy(500)
    assertEquals(0.3f to 0.4f, model.state.value.run { progress to broadcast })
  }

  @Test
  fun `subtitles stay on for the next channel and after a new load`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    engine.state = engine.state.copy(subtitleTracks = listOf(captions(2000)))
    advanceTimeBy(500)
    // the viewer has not asked for them.
    assertNull(model.state.value.selectedSubtitleTrackID)
    model.selectSubtitle(2000)
    assertTrue(subtitlesWanted)
    assertEquals(2000, model.state.value.selectedSubtitleTrackID)

    model.tune(two)
    advanceTimeBy(1_000)
    assertNull(model.state.value.selectedSubtitleTrackID)
    engine.state = engine.state.copy(subtitleTracks = listOf(captions(3000)))
    advanceTimeBy(600)
    assertEquals(3000, model.state.value.selectedSubtitleTrackID)

    model.selectSubtitle(null)
    advanceTimeBy(600)
    assertFalse(subtitlesWanted)
    assertNull(model.state.value.selectedSubtitleTrackID)
  }

  @Test
  fun `the chosen language comes back when a channel has several`() = runTest {
    subtitlesWanted = true
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    engine.state = engine.state.copy(subtitleTracks = listOf(captions(1, "en"), captions(2, "es")))
    advanceTimeBy(500)
    assertEquals(1, model.state.value.selectedSubtitleTrackID)
    model.selectSubtitle(2)
    model.tune(two)
    advanceTimeBy(1_000)
    engine.state = engine.state.copy(subtitleTracks = listOf(captions(7, "en"), captions(8, "es")))
    advanceTimeBy(600)
    assertEquals(8, model.state.value.selectedSubtitleTrackID)
  }

  @Test
  fun `the controls stay while the drawer is open`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    model.openDrawer(LiveDrawer.tracks)
    advanceTimeBy(10_000)
    assertTrue(model.state.value.controlsVisible)
    model.closeDrawer()
    advanceTimeBy(6_000)
    assertFalse(model.state.value.controlsVisible)
  }

  @Test
  fun `the channel list opens while a channel loads, the tracks do not`() = runTest {
    source.gate = CompletableDeferred()
    val model = model(FakeLiveEngine(broken = emptySet()))
    model.start()
    advanceTimeBy(1_000)
    model.openDrawer(LiveDrawer.tracks)
    assertNull(model.state.value.drawer)
    model.openDrawer(LiveDrawer.channels)
    source.gate?.complete(Unit)
    advanceTimeBy(1_000)
    // the picture came, and the viewer is still choosing.
    assertTrue(model.state.value.live)
    assertEquals(LiveDrawer.channels, model.state.value.drawer)
  }

  @Test
  fun `a choice in the channel list closes it and changes the channel`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    model.openDrawer(LiveDrawer.channels)
    model.selectChannel(two)
    assertNull(model.state.value.drawer)
    advanceTimeBy(1_000)
    assertEquals("http://tv/2.ts", engine.loads.last())
    // the channel on screen does not start over.
    model.openDrawer(LiveDrawer.channels)
    model.selectChannel(two)
    assertNull(model.state.value.drawer)
    advanceTimeBy(1_000)
    assertEquals(2, engine.loads.size)
  }

  @Test
  fun `the channel list stays when the channel fails, and the same choice tries again`() = runTest {
    val broken = mutableSetOf("http://tv/1.ts", "http://tv/1.m3u8")
    val model = model(FakeLiveEngine(broken))
    model.start()
    model.openDrawer(LiveDrawer.channels)
    advanceTimeBy(1_000)
    assertTrue(model.state.value.failed)
    assertEquals(LiveDrawer.channels, model.state.value.drawer)
    broken.clear()
    model.selectChannel(one)
    advanceTimeBy(1_000)
    assertTrue(model.state.value.live)
  }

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

  // parity: search.live-games
  @Test
  fun `a game keeps its title and its place in the list on each of its channels`() = runTest {
    val stations = listOf("TSN", "NBA TV", "RDS").mapIndexed { at, name -> LiveChannel(id = "g$at", name = name) }
    val game = stations[0].copy(game = LiveGame("Wizards vs Raptors", sides = emptyList(), channels = stations))
    source.schedule = listOf(show("NBA Basketball", "g0"))
    val model = model(FakeLiveEngine(emptySet()), channel = game)
    assertEquals("TSN" to "Wizards vs Raptors", model.state.value.channel.name to model.state.value.gameTitle)
    model.start()
    advanceTimeBy(1_000)
    assertEquals(listOf("g0", "g1", "g2"), model.state.value.versions.map { it.id })
    assertEquals("Two", model.neighbor(1)?.name)

    model.openDrawer(LiveDrawer.versions)
    source.schedule = listOf(show("NBA : Wizards - Raptors", "g2"))
    model.selectVersion(model.state.value.versions[2])
    advanceTimeBy(1_000)
    val state = model.state.value
    assertEquals(listOf("g0", "g2"), source.opened)
    assertEquals(Triple("RDS", "Wizards vs Raptors", null), Triple(state.channel.name, state.gameTitle, state.drawer))
    assertEquals("NBA : Wizards - Raptors", state.program?.name)
    assertEquals("NBA TV", state.channelOf(stations[1]).name)
    // the game is one row of the list, whatever channel shows it.
    assertEquals("Two", model.neighbor(1)?.name)

    model.tune(two)
    advanceTimeBy(1_000)
    assertEquals(null to "Two", model.state.value.gameTitle to model.state.value.channel.name)
    model.close()
  }

  @Test
  fun `a channel of a game that does not open gives its turn to the next channel`() = runTest {
    val stations = listOf("TSN", "NBA TV").mapIndexed { at, name -> LiveChannel(id = "g$at", name = name) }
    val game = stations[0].copy(game = LiveGame("Wizards vs Raptors", sides = emptyList(), channels = stations))
    val model = model(FakeLiveEngine(setOf("http://tv/g0.ts", "http://tv/g0.m3u8")), channel = game)
    model.start()
    advanceTimeBy(5_000)
    assertEquals("g1" to "NBA TV", model.state.value.versionID to model.state.value.channel.name)
    assertEquals("Wizards vs Raptors", model.state.value.gameTitle)
    model.close()
  }

  // parity: browse.live-versions
  @Test
  fun `a version that does not play gives its turn to the next one`() = runTest {
    val engine = FakeLiveEngine(broken = setOf("http://tv/1.ts", "http://tv/1.m3u8"))
    val channel = one.copy(copies = listOf(LiveChannel(id = "3", name = "One")))
    val model = LivePlayerModel(
      request = LiveRequest(channel, listOf(channel)),
      source = source,
      scope = backgroundScope,
      backgroundScope = backgroundScope,
      makeEngine = { engine },
      uptime = { testScheduler.currentTime / 1000.0 },
      clock = { Instant.ofEpochMilli(1_800_000_000_000L + testScheduler.currentTime) },
    )
    model.isSettled = true
    model.start()
    advanceTimeBy(1_000)
    assertEquals(listOf("1", "3"), source.opened)
    assertEquals("3", model.state.value.versionID)
    assertTrue(model.state.value.live)
    // the broken one's tuner went back.
    assertEquals(listOf<String?>("tuner-1-1"), source.closed)
  }

  @Test
  fun `a check spares the provider on screen until the player closes`() = runTest {
    val providers = mapOf("1" to "A", "3" to "A", "4" to "B")
    val live = LiveTVModel(ProviderLiveTV(providers), accountKey = "test", defaults = InMemorySettingsStore(), scope = backgroundScope)
    val channel = one.copy(copies = listOf("3", "4").map { LiveChannel(id = it, name = "One") })
    val measured = mutableListOf<String>()
    val model = LivePlayerModel(
      request = LiveRequest(channel, listOf(channel)),
      source = source,
      scope = backgroundScope,
      backgroundScope = backgroundScope,
      makeEngine = { FakeLiveEngine(broken = emptySet()) },
      uptime = { testScheduler.currentTime / 1000.0 },
      clock = { Instant.ofEpochMilli(1_800_000_000_000L + testScheduler.currentTime) },
      live = live,
      measureStream = {
        measured += it.url
        if ("/4" in it.url) throw IOException("bad server response") else PlayerVideoFacts(1920, 1080, 50.0, isCounted = true)
      },
      // the setting is off and the network is cellular, so only what the viewer asks for gets a look.
      checksVersions = false,
      mayMeasureAfterClose = { false },
    )
    model.isSettled = true
    model.start()
    advanceTimeBy(1_000)
    model.openDrawer(LiveDrawer.versions)
    advanceTimeBy(1_000)
    assertTrue(measured.isEmpty())
    model.checkVersions()
    assertTrue(live.isChecking.value)
    advanceTimeBy(1_000)
    assertFalse(live.isChecking.value)
    assertEquals(listOf("http://tv/4.ts"), measured)
    assertTrue(live.didNotOpen("4"))
    assertEquals(setOf("3"), model.state.value.unchecked)
    model.close()
    // the provider needs a moment to see that its stream closed.
    advanceTimeBy(1_000)
    assertEquals(1, measured.size)
    advanceTimeBy(2_000)
    assertEquals(listOf("http://tv/4.ts", "http://tv/3.ts"), measured)
    assertEquals("1080p · 50 fps", live.picture(of = "3")?.label)
    // every tuner went back.
    assertEquals(source.opened.size, source.closed.size)
  }

  @Test
  fun `a channel with three broken versions says so`() = runTest {
    val engine = FakeLiveEngine(broken = setOf("1", "3", "4", "5").flatMap { listOf("http://tv/$it.ts", "http://tv/$it.m3u8") }.toSet())
    val channel = one.copy(copies = listOf("3", "4", "5").map { LiveChannel(id = it, name = "One") })
    val model = LivePlayerModel(
      request = LiveRequest(channel, listOf(channel)),
      source = source,
      scope = backgroundScope,
      backgroundScope = backgroundScope,
      makeEngine = { engine },
      uptime = { testScheduler.currentTime / 1000.0 },
      clock = { Instant.ofEpochMilli(1_800_000_000_000L + testScheduler.currentTime) },
    )
    model.isSettled = true
    model.start()
    advanceTimeBy(5_000)
    // three tries and no more: the fourth is left alone.
    assertEquals(3, source.opened.size)
    assertTrue(model.state.value.failed)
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
  fun `the last picture stays until the next channel shows`() = runTest {
    val model = model(FakeLiveEngine(broken = emptySet()))
    model.start()
    assertFalse(model.state.value.holdsPicture)
    advanceTimeBy(1_000)
    source.gate = CompletableDeferred()
    model.tune(two)
    // a second quick change still has the first picture.
    model.tune(one)
    assertTrue(model.state.value.holdsPicture)
    source.gate?.complete(Unit)
    advanceTimeBy(1_000)
    assertTrue(model.state.value.live)
    assertFalse(model.state.value.holdsPicture)
  }

  @Test
  fun `a slow channel says so, and its old picture does not come back`() = runTest {
    val model = model(FakeLiveEngine(broken = emptySet()))
    model.start()
    advanceTimeBy(1_000)
    source.gate = CompletableDeferred()
    model.tune(two)
    advanceTimeBy(4_900)
    assertFalse(model.state.value.slow)
    advanceTimeBy(200)
    assertTrue(model.state.value.slow)
    model.tune(one)
    assertFalse(model.state.value.slow)
    assertFalse(model.state.value.holdsPicture)
    source.gate?.complete(Unit)
    advanceTimeBy(6_000)
    assertFalse(model.state.value.slow)
  }

  @Test
  fun `try again shows the loading state for a channel that played before`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    source.streams = { emptyList() }
    engine.state = engine.state.copy(status = PlayerStatus.Failed("source"))
    advanceTimeBy(60_000)
    assertTrue(model.state.value.failed)
    source.gate = CompletableDeferred()
    model.retry()
    assertTrue(model.state.value.loading)
    assertFalse(model.state.value.live)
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
  fun `the first state already has the program`() = runTest {
    val onNow = model(FakeLiveEngine(broken = emptySet()), channel = one.copy(current = show("News")))
    assertEquals("News", onNow.state.value.program?.name)
    assertFalse(onNow.state.value.knowsProgram)
    // a program that has ended must not name the channel.
    val over = model(FakeLiveEngine(broken = emptySet()), channel = one.copy(current = show("Old", from = -100, to = -10)))
    assertNull(over.state.value.program)
  }

  @Test
  fun `the schedule's answer says whether a program is known`() = runTest {
    val model = model(FakeLiveEngine(broken = emptySet()))
    source.schedule = listOf(show("News"))
    model.start()
    assertFalse(model.state.value.knowsProgram)
    advanceTimeBy(100)
    assertTrue(model.state.value.knowsProgram)
    assertEquals("News", model.state.value.program?.name)
    // the next channel is not answered yet.
    source.scheduleFailures = Int.MAX_VALUE
    model.tune(two)
    assertFalse(model.state.value.knowsProgram)
    assertNull(model.state.value.program)
  }

  @Test
  fun `a schedule that fails is asked for again after 5 and 15 seconds`() = runTest {
    source.scheduleFailures = 2
    val model = model(FakeLiveEngine(broken = emptySet()))
    model.start()
    advanceTimeBy(100)
    assertEquals(1, source.scheduleRequests)
    assertFalse(model.state.value.knowsProgram)
    advanceTimeBy(5_000)
    assertEquals(2, source.scheduleRequests)
    assertFalse(model.state.value.knowsProgram)
    advanceTimeBy(15_000)
    assertEquals(3, source.scheduleRequests)
    // an empty answer is an answer too.
    assertTrue(model.state.value.knowsProgram)
    assertNull(model.state.value.program)
  }

  @Test
  fun `a schedule that never answers is no schedule`() = runTest {
    source.scheduleFailures = Int.MAX_VALUE
    val model = model(FakeLiveEngine(broken = emptySet()))
    model.start()
    advanceTimeBy(20_000)
    assertFalse(model.state.value.knowsProgram)
    advanceTimeBy(1_000)
    assertEquals(3, source.scheduleRequests)
    assertTrue(model.state.value.knowsProgram)
  }

  @Test
  fun `the engine loads only once the screen has settled`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine, settled = false)
    model.start()
    advanceTimeBy(1_000)
    // the server is asked at once. the engine waits, and so do the controls.
    assertEquals(listOf("1"), source.opened)
    assertTrue(engine.loads.isEmpty())
    assertFalse(model.state.value.controlsVisible)
    model.isSettled = true
    assertTrue(model.state.value.controlsVisible)
    advanceTimeBy(1_000)
    assertEquals(listOf("http://tv/1.ts"), engine.loads)
    assertTrue(model.state.value.live)
  }

  @Test
  fun `leaving stops the sound and keeps the pause button as it was`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine)
    model.start()
    advanceTimeBy(1_000)
    assertTrue(model.state.value.isPlaying)
    model.leave()
    assertTrue(model.state.value.isClosing)
    assertEquals(PlayerStatus.Paused, engine.state.status)
    model.leave()
    model.togglePlay()
    model.tune(two)
    advanceTimeBy(1_000)
    assertEquals(PlayerStatus.Paused, engine.state.status)
    assertTrue(model.state.value.isPlaying)
    assertEquals("1", model.state.value.channel.id)
  }

  @Test
  fun `a player that leaves before it settled loads nothing`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val model = model(engine, settled = false)
    model.start()
    advanceTimeBy(1_000)
    model.leave()
    model.isSettled = true
    advanceTimeBy(1_000)
    assertTrue(engine.loads.isEmpty())
    model.close()
    advanceTimeBy(100)
    assertEquals(listOf<String?>("tuner-1-1"), source.closed)
  }

  @Test
  fun `the last picture is copied before its stream ends`() = runTest {
    val engine = FakeLiveEngine(broken = emptySet())
    val copies = mutableListOf<Boolean>()
    // true when the stream still held the picture.
    val model = model(engine, keepPicture = { copies += engine.state.hasFirstFrame })
    model.start()
    advanceTimeBy(1_000)
    assertTrue(copies.isEmpty())
    model.tune(two)
    // a second quick change has no new picture to copy.
    model.tune(one)
    advanceTimeBy(1_000)
    assertEquals(listOf(true), copies)
    model.tune(two)
    advanceTimeBy(1_000)
    assertEquals(listOf(true, true), copies)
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

private class ProviderLiveTV(private val providers: Map<String, String>) : LiveTVSource {
  override suspend fun hasLiveTV(): Boolean = true
  override suspend fun liveGroups(): List<LiveChannelGroup> = emptyList()
  override suspend fun liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int): LiveChannelPage = LiveChannelPage(emptyList(), 0)
  override suspend fun livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram> = emptyList()
  override suspend fun setLiveFavorite(favorite: Boolean, channelID: String) = Unit
  override suspend fun liveOrigin(channelID: String): LiveOrigin? = providers[channelID]?.let { LiveOrigin(it, isProvider = true) }
}
