package app.navigator.player

import app.navigator.core.ImageRef
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.MediaVersion
import app.navigator.core.PlaybackClient
import app.navigator.core.PlaybackMethod
import app.navigator.core.PlaybackPreferenceValues
import app.navigator.core.PlaybackReportSchedule
import app.navigator.core.PlaybackSession
import app.navigator.core.SkipSegment
import app.navigator.core.SkipSegmentAction
import app.navigator.core.StillWatchingPreset
import app.navigator.core.StreamingQuality
import app.navigator.core.TrackPreferenceStore
import app.navigator.core.TrackPreferences
import app.navigator.core.player.PlayerVideoFit
import app.navigator.ui.navigation.PlaybackRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A scripted engine: tests move its clock and status by hand. */
private class FakeEngine(override val client: PlaybackClient, private val fail: Boolean = false) : PlayerEngine {
  var state = PlayerEngineSnapshot()
  val loads = mutableListOf<PlayerLoadRequest>()
  val seeks = mutableListOf<Double>()
  var stopped = false

  override fun snapshot(): PlayerEngineSnapshot = state

  override suspend fun load(request: PlayerLoadRequest) {
    loads += request
    if (fail) throw PlayerLoadException("unsupported")
    state = state.copy(
      status = if (request.autoplay) PlayerStatus.Playing else PlayerStatus.Paused,
      position = request.startSeconds,
      duration = 1_200.0,
      hasFirstFrame = true,
      canSeek = true,
      maxRate = 2.0,
    )
  }

  override fun play() {
    state = state.copy(status = PlayerStatus.Playing)
  }

  override fun pause() {
    state = state.copy(status = PlayerStatus.Paused)
  }

  override fun seek(seconds: Double) {
    seeks += seconds
    state = state.copy(position = seconds)
  }

  override fun setRate(rate: Double) {
    state = state.copy(rate = rate)
  }

  override fun selectAudioTrack(id: Int) {
    state = state.copy(selectedAudioTrackID = id)
  }

  override fun selectSubtitleTrack(id: Int?) {
    state = state.copy(selectedSubtitleTrackID = id)
  }

  override fun setVideoFit(fit: PlayerVideoFit) {
    state = state.copy(videoFit = fit)
  }

  override fun setSubtitleDelay(seconds: Double) = Unit

  override fun setAudioDelay(seconds: Double) = Unit

  override fun stop() {
    stopped = true
  }

  /** Moves the clock forward while playing. */
  fun advance(seconds: Double) {
    state = state.copy(position = state.position + seconds)
  }
}

private data class Report(val event: PlaybackReportSchedule.Event, val position: Double)

private class FakeEnvironment(private val scope: TestScope) : PlayerEnvironment {
  var reader = false
  var failDirect = false
  var method = PlaybackMethod.directPlay
  var segmentList: List<SkipSegment> = emptyList()
  var preferences = PlaybackPreferenceValues()
  var download: String? = null
  val engines = mutableListOf<FakeEngine>()
  val sessionRequests = mutableListOf<PlaybackClient>()
  val reports = mutableListOf<Report>()
  val savedDownloads = mutableListOf<Pair<Double, Boolean>>()
  var flushed = 0
  var homeReloads = 0
  var progressChanges = 0

  override fun now(): Double = scope.testScheduler.currentTime / 1000.0
  override val screenReaderRunning: Boolean get() = reader
  override val backgroundScope: CoroutineScope get() = scope

  override fun makeEngine(client: PlaybackClient): PlayerEngine =
    FakeEngine(client, fail = failDirect && client == PlaybackClient.aether).also { engines += it }

  override val playbackPreferences: PlaybackPreferenceValues get() = preferences
  override val stillWatchingPreset: StillWatchingPreset = StillWatchingPreset.off
  override fun saveStreamingQuality(quality: StreamingQuality) = Unit
  override val hasService: Boolean = true
  override val authorizationHeader: String = "MediaBrowser Token=\"t\""
  override val serverAddress: String = "https://jelly.example"
  override fun imageURL(image: ImageRef, maxWidth: Int): String? = null
  override fun trackStore(): TrackPreferenceStore? = null
  override suspend fun trackPreferences(): TrackPreferences? = null

  override suspend fun playbackSession(item: MediaItem, client: PlaybackClient, mediaSourceID: String?, streamingQuality: StreamingQuality): PlaybackSession {
    sessionRequests += client
    val direct = client == PlaybackClient.aether && method == PlaybackMethod.directPlay
    return PlaybackSession(
      itemID = item.id,
      mediaSourceID = "source",
      playSessionID = "play",
      url = if (direct) "https://jelly.example/Videos/${item.id}/stream" else "https://jelly.example/Videos/${item.id}/master.m3u8",
      method = if (client == PlaybackClient.aether) method else PlaybackMethod.transcode,
      durationSeconds = 1_200.0,
    )
  }

  override suspend fun mediaVersions(item: MediaItem): List<MediaVersion> = emptyList()

  override suspend fun reportPlayback(
    event: PlaybackReportSchedule.Event,
    session: PlaybackSession,
    positionSeconds: Double,
    isPaused: Boolean,
    audioStreamIndex: Int?,
    subtitleStreamIndex: Int?,
  ) {
    reports += Report(event, positionSeconds)
  }

  override fun segments(item: MediaItem, session: PlaybackSession, preferences: PlaybackPreferenceValues): Flow<List<SkipSegment>> = flowOf(segmentList)
  override suspend fun nextEpisode(item: MediaItem): MediaItem? = null
  override suspend fun nextEpisodeAutoplay(): Boolean = true
  override suspend fun setPlayed(itemID: String) = Unit
  override fun watchProgressChanged() {
    progressChanges += 1
  }
  override suspend fun reloadHome() {
    homeReloads += 1
  }
  override suspend fun warmImages(urls: List<String>) = Unit

  override fun downloadID(item: MediaItem, mediaSourceID: String?): String? = download

  override fun localPlaybackSession(downloadID: String): PlaybackSession = PlaybackSession(
    itemID = "movie",
    mediaSourceID = "source",
    playSessionID = null,
    url = "file:///data/downloads/movie.mkv",
    method = PlaybackMethod.directPlay,
    startSeconds = 30.0,
    durationSeconds = 1_200.0,
  )

  override fun saveDownloadedProgress(downloadID: String, position: Double, played: Boolean) {
    savedDownloads += position to played
  }

  override fun flushDownloadProgress() {
    flushed += 1
  }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerModelTests {
  private val dispatcher = StandardTestDispatcher()
  private val movie = MediaItem(id = "movie", kind = MediaKind.movie, name = "Arrival", year = 2016)

  @BeforeEach
  fun setUp() = Dispatchers.setMain(dispatcher)

  @AfterEach
  fun tearDown() = Dispatchers.resetMain()

  private fun TestScope.model(environment: FakeEnvironment, request: PlaybackRequest = PlaybackRequest(movie, null)): PlayerModel =
    PlayerModel(request, environment, PlayerRun(StillWatchingPreset.off))

  /** Lets the open finish and the clock loop tick for `seconds`. */
  private fun TestScope.play(seconds: Double, engine: () -> FakeEngine?) {
    val steps = (seconds * 10).toInt()
    repeat(steps) {
      engine()?.let { if (it.state.isPlaying) it.advance(0.1) }
      advanceTimeBy(100)
      runCurrent()
    }
  }

  @Test
  fun directPlayOpensWithTheServerHeaderAndReportsStart() = runTest(dispatcher) {
    val environment = FakeEnvironment(this)
    val model = model(environment)
    model.start()
    play(2.0) { environment.engines.lastOrNull() }

    val engine = environment.engines.single()
    assertEquals(PlaybackClient.aether, engine.client)
    assertEquals("MediaBrowser Token=\"t\"", engine.loads.single().headers["Authorization"])
    assertTrue(model.state.value.firstFrame)
    assertTrue(model.state.value.isPlaying)
    assertEquals(PlaybackReportSchedule.Event.start, environment.reports.first().event)
    model.close()
  }

  @Test
  fun anEngineFailureFallsBackToTheServerStream() = runTest(dispatcher) {
    val environment = FakeEnvironment(this).apply { failDirect = true }
    val model = model(environment)
    model.start()
    play(1.0) { environment.engines.lastOrNull() }

    assertEquals(listOf(PlaybackClient.aether, PlaybackClient.avPlayer), environment.engines.map { it.client })
    assertTrue(environment.engines.first().stopped)
    assertFalse(environment.engines.last().stopped)
    assertFalse(model.state.value.failed)
    assertTrue(model.state.value.firstFrame)
    model.close()
  }

  @Test
  fun aTranscodedSessionPlaysOnTheStreamingEngine() = runTest(dispatcher) {
    val environment = FakeEnvironment(this).apply { method = PlaybackMethod.transcode }
    val model = model(environment)
    model.start()
    play(1.0) { environment.engines.lastOrNull() }

    assertEquals(listOf(PlaybackClient.aether, PlaybackClient.avPlayer), environment.engines.map { it.client })
    assertEquals(listOf(PlaybackClient.aether), environment.sessionRequests)
    assertTrue(environment.engines.first().stopped)
    model.close()
  }

  @Test
  fun closeReportsTheStopOnceAndReloadsHome() = runTest(dispatcher) {
    val environment = FakeEnvironment(this)
    val model = model(environment)
    model.start()
    play(3.0) { environment.engines.lastOrNull() }
    model.close()
    model.close()
    advanceTimeBy(1_000)
    runCurrent()

    assertEquals(1, environment.reports.count { it.event == PlaybackReportSchedule.Event.stop })
    assertEquals(PlaybackReportSchedule.Event.stop, environment.reports.last().event)
    assertTrue(environment.engines.single().stopped)
    assertEquals(1, environment.homeReloads)
    assertEquals(1, environment.progressChanges)
    assertFalse(model.state.value.keepScreenOn)
  }

  @Test
  fun aDownloadPlaysItsFileOfflineAndSavesProgressLocally() = runTest(dispatcher) {
    val environment = FakeEnvironment(this).apply { download = "download-1" }
    val model = model(environment)
    model.start()
    play(2.0) { environment.engines.lastOrNull() }
    model.close()
    runCurrent()

    val load = environment.engines.single().loads.single()
    assertEquals("file:///data/downloads/movie.mkv", load.url)
    assertTrue(load.headers.isEmpty())
    assertEquals(30.0, load.startSeconds)
    assertTrue(environment.sessionRequests.isEmpty())
    assertTrue(environment.reports.isEmpty())
    assertTrue(environment.savedDownloads.isNotEmpty())
    assertEquals(1, environment.flushed)
    assertFalse(model.state.value.canChangeStreamingQuality)
  }

  @Test
  fun theChromeHidesAfterFiveSecondsUnlessTalkBackIsOn() = runTest(dispatcher) {
    val environment = FakeEnvironment(this)
    val model = model(environment)
    model.start()
    play(7.0) { environment.engines.lastOrNull() }
    assertFalse(model.state.value.controlsVisible)
    model.close()

    val reader = FakeEnvironment(this).apply { this.reader = true }
    val spoken = model(reader)
    spoken.start()
    play(7.0) { reader.engines.lastOrNull() }
    assertTrue(spoken.state.value.controlsVisible)
    spoken.close()
  }

  @Test
  fun anAutoSkippedIntroJumpsToItsEnd() = runTest(dispatcher) {
    val environment = FakeEnvironment(this).apply {
      preferences = PlaybackPreferenceValues(actions = PlaybackPreferenceValues.defaultActions + (SkipSegment.Kind.intro to SkipSegmentAction.skip))
      segmentList = listOf(SkipSegment(SkipSegment.Kind.intro, start = 5.0, end = 60.0, source = SkipSegment.Source.jellyfin))
    }
    val model = model(environment)
    model.start()
    play(7.0) { environment.engines.lastOrNull() }

    val engine = environment.engines.single()
    assertTrue(engine.seeks.any { it >= 60.0 }, "seeks: ${engine.seeks}")
    assertTrue(engine.state.position >= 60.0)
    model.close()
  }

  @Test
  fun subtitlesTurnOffAndBackOn() = runTest(dispatcher) {
    val environment = FakeEnvironment(this)
    val model = model(environment)
    model.start()
    play(1.0) { environment.engines.lastOrNull() }
    val engine = environment.engines.single()
    engine.state = engine.state.copy(
      subtitleTracks = listOf(PlayerTrack(id = 7, name = "English", language = "eng", codec = "subrip")),
      selectedSubtitleTrackID = 7,
    )
    model.selectSubtitle(null)
    play(0.5) { engine }
    assertNull(model.state.value.selectedSubtitleTrackID)
    model.selectSubtitle(7)
    play(0.5) { engine }
    assertEquals(7, model.state.value.selectedSubtitleTrackID)
    model.close()
  }

  @Test
  fun seekClampsInsideTheTitle() {
    assertEquals(0.0, PlayerModel.clampSeekTime(-4.0, 100.0))
    assertEquals(99.9, PlayerModel.clampSeekTime(400.0, 100.0)!!, 1e-9)
    assertNull(PlayerModel.clampSeekTime(10.0, 0.0))
  }
}
