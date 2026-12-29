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
import app.navigator.core.PlaybackStream
import app.navigator.core.SkipSegment
import app.navigator.core.SkipSegmentAction
import app.navigator.core.StillWatchingPreset
import app.navigator.core.StreamingQuality
import app.navigator.core.TrackPreferenceStore
import app.navigator.core.TrackPreferences
import app.navigator.core.TrickplayInfo
import app.navigator.core.WatchProgress
import app.navigator.core.player.PlayerTextCue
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
private class FakeEngine(
  override val client: PlaybackClient,
  private val fail: Boolean = false,
  private val failKind: String = "unsupported",
) : PlayerEngine {
  var state = PlayerEngineSnapshot()
  val loads = mutableListOf<PlayerLoadRequest>()
  val seeks = mutableListOf<Double>()
  var stopped = false

  override fun snapshot(): PlayerEngineSnapshot = state

  override suspend fun load(request: PlayerLoadRequest) {
    loads += request
    if (fail) throw PlayerLoadException(failKind)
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

  override fun setSubtitleDelay(seconds: Double) {
    state = state.copy(subtitleDelay = seconds)
  }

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
  var trickplay: TrickplayInfo? = null
  var trickplayOpener: suspend (PlaybackSession, Map<String, String>, Double) -> OriginPreviewSource? = { _, _, _ -> null }
  var originOpener: suspend (String, Map<String, String>, Double, Double, Int) -> OriginPreviewSource? = { _, _, _, _, _ -> null }
  val trickplayOpens = mutableListOf<PlaybackSession>()
  val originOpens = mutableListOf<Triple<String, Map<String, String>, Int>>()
  var segmentList: List<SkipSegment> = emptyList()
  var preferences = PlaybackPreferenceValues()
  var download: String? = null
  val engines = mutableListOf<FakeEngine>()
  val sessionRequests = mutableListOf<PlaybackClient>()
  val reports = mutableListOf<Report>()
  val savedDownloads = mutableListOf<Pair<Double, Boolean>>()
  var flushed = 0
  var failKind = "unsupported"
  var serverConverts = true
  var homeReloads = 0
  var progressChanges = 0
  var streams: List<PlaybackStream> = emptyList()
  var textSubtitleURLs: Map<Int, String> = emptyMap()
  var cueFiles: Map<String, List<PlayerTextCue>> = emptyMap()

  override suspend fun subtitleCues(url: String): List<PlayerTextCue> = cueFiles[url] ?: emptyList()

  override fun now(): Double = scope.testScheduler.currentTime / 1000.0
  override val screenReaderRunning: Boolean get() = reader
  override val backgroundScope: CoroutineScope get() = scope

  override fun makeEngine(client: PlaybackClient): PlayerEngine =
    FakeEngine(client, fail = failDirect && (client == PlaybackClient.aether || !serverConverts), failKind = failKind)
      .also { engines += it }

  override suspend fun openTrickplayPreview(
    session: PlaybackSession,
    headers: Map<String, String>,
    playhead: Double,
  ): OriginPreviewSource? {
    trickplayOpens += session
    return trickplayOpener(session, headers, playhead)
  }

  override suspend fun openOriginPreview(
    url: String,
    headers: Map<String, String>,
    playhead: Double,
    duration: Double,
    maxWidthPx: Int,
  ): OriginPreviewSource? {
    originOpens += Triple(url, headers, maxWidthPx)
    return originOpener(url, headers, playhead, duration, maxWidthPx)
  }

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
    // a server that cannot convert hands every profile the same file.
    val direct = (client == PlaybackClient.aether || !serverConverts) && method == PlaybackMethod.directPlay
    return PlaybackSession(
      itemID = item.id,
      mediaSourceID = "source",
      playSessionID = "play",
      url = if (direct) "https://jelly.example/Videos/${item.id}/stream" else "https://jelly.example/Videos/${item.id}/master.m3u8",
      method = if (client == PlaybackClient.aether || !serverConverts) method else PlaybackMethod.transcode,
      durationSeconds = 1_200.0,
      streamingQuality = streamingQuality,
      canConvert = serverConverts,
      trickplay = trickplay,
      streams = streams,
      textSubtitleURLs = textSubtitleURLs,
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
  val stops = mutableListOf<WatchProgress>()

  override fun playbackStopped(progress: WatchProgress) {
    stops += progress
  }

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
  fun unplayableVideoSkipsAFallbackToTheSameFile() = runTest(dispatcher) {
    val environment = FakeEnvironment(this).apply {
      failDirect = true
      failKind = ExoPlayerEngine.VIDEO_UNSUPPORTED
      serverConverts = false
    }
    val model = model(environment)
    model.start()
    advanceTimeBy(1_000)
    runCurrent()

    // the second session is the same file, so no second engine opens it.
    assertEquals(listOf(PlaybackClient.aether, PlaybackClient.avPlayer), environment.sessionRequests)
    assertEquals(1, environment.engines.sumOf { it.loads.size })
    assertTrue(model.state.value.failed)
    model.close()
  }

  @Test
  fun unplayableVideoStillTriesAServerConversion() = runTest(dispatcher) {
    val environment = FakeEnvironment(this).apply {
      failDirect = true
      failKind = ExoPlayerEngine.VIDEO_UNSUPPORTED
    }
    val model = model(environment)
    model.start()
    play(1.0) { environment.engines.lastOrNull() }

    assertEquals(listOf(PlaybackClient.aether, PlaybackClient.avPlayer), environment.engines.map { it.client })
    assertFalse(model.state.value.failed)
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
  fun closeSaysWhereItStoppedBeforeTheServerKnows() = runTest(dispatcher) {
    val environment = FakeEnvironment(this)
    val model = model(environment)
    model.start()
    play(3.0) { environment.engines.lastOrNull() }
    val engine = environment.engines.single()
    engine.seek(engine.snapshot().duration / 2)
    play(1.0) { engine }
    model.close()

    val stop = environment.stops.single()
    assertEquals(0.5, stop.positionSeconds / stop.durationSeconds, 0.05)
    assertFalse(stop.played)
    assertEquals(0, environment.progressChanges)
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
  fun theQualityPickerNeedsAServerThatConverts() = runTest(dispatcher) {
    for (converts in listOf(true, false)) {
      val environment = FakeEnvironment(this).apply { serverConverts = converts }
      val model = model(environment)
      model.start()
      play(2.0) { environment.engines.lastOrNull() }

      assertEquals(converts, model.state.value.canChangeStreamingQuality)
      model.selectStreamingQuality(StreamingQuality.mbps2)
      runCurrent()
      assertEquals(if (converts) StreamingQuality.mbps2 else StreamingQuality.original, model.state.value.streamingQuality)
      assertEquals(converts, model.state.value.canChangeStreamingQuality)
      model.close()
      runCurrent()
    }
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

  private fun TestScope.secondaryModel(environment: FakeEnvironment): Pair<PlayerModel, FakeEngine> {
    fun text(index: Int, language: String) = PlaybackStream(
      index = index, kind = PlaybackStream.Kind.subtitle, language = language, codec = "subrip", isTextSubtitle = true,
    )
    environment.streams = listOf(text(2, "eng"), text(3, "spa"), text(4, "fra"), PlaybackStream(index = 5, kind = PlaybackStream.Kind.subtitle, codec = "pgssub"))
    environment.textSubtitleURLs = mapOf(2 to "u2", 3 to "u3", 4 to "u4")
    environment.cueFiles = mapOf(
      "u3" to listOf(PlayerTextCue(10.0, 12.0, "Hola"), PlayerTextCue(20.0, 22.0, "Adiós")),
      "u4" to listOf(PlayerTextCue(10.0, 12.0, "Bonjour")),
    )
    val model = model(environment)
    model.start()
    play(1.0) { environment.engines.lastOrNull() }
    val engine = environment.engines.single()
    // the main subtitle is the english track, stream 2.
    engine.state = engine.state.copy(
      subtitleTracks = listOf(PlayerTrack(id = 7, name = null, language = "eng", codec = "subrip")),
    )
    // picked by hand: the default preferences would otherwise turn the main subtitle off.
    model.selectSubtitle(7)
    play(0.5) { engine }
    return model to engine
  }

  @Test
  fun secondSubtitleChoicesLeaveOutPicturesAndTheMainTrack() = runTest(dispatcher) {
    val (model, _) = secondaryModel(FakeEnvironment(this))
    // a failed check must still stop the clock loop, or the test never ends.
    try {
      assertEquals(listOf(3, 4), model.state.value.secondarySubtitleTracks.map { it.id }.sorted())
      assertNull(model.state.value.selectedSecondarySubtitleID)
      assertEquals("", model.state.value.secondarySubtitleText)
    } finally {
      model.close()
    }
  }

  @Test
  fun secondSubtitleShowsTheCueAtTheClockMinusTheDelay() = runTest(dispatcher) {
    val (model, engine) = secondaryModel(FakeEnvironment(this))
    // a failed check must still stop the clock loop, or the test never ends.
    try {
      model.selectSecondarySubtitle(3)
      play(0.5) { engine }
      assertEquals(3, model.state.value.selectedSecondarySubtitleID)
      engine.state = engine.state.copy(position = 11.0)
      play(0.2) { null }
      assertEquals("Hola", model.state.value.secondarySubtitleText)
      engine.state = engine.state.copy(position = 15.0)
      play(0.2) { null }
      assertEquals("", model.state.value.secondarySubtitleText)
      // the main delay moves it too: a cue at 20 s shows at 21.5 s with a 1.5 s delay.
      model.setSubtitleDelay(1.5)
      engine.state = engine.state.copy(position = 21.5)
      play(0.2) { null }
      assertEquals("Adiós", model.state.value.secondarySubtitleText)
    } finally {
      model.close()
    }
  }

  @Test
  fun secondSubtitleKeepsShowingWhenTheMainSubtitleIsOff() = runTest(dispatcher) {
    val (model, engine) = secondaryModel(FakeEnvironment(this))
    // a failed check must still stop the clock loop, or the test never ends.
    try {
      model.selectSecondarySubtitle(3)
      play(0.5) { engine }
      model.selectSubtitle(null)
      engine.state = engine.state.copy(position = 11.0)
      play(0.3) { null }
      assertNull(model.state.value.selectedSubtitleTrackID)
      assertEquals("Hola", model.state.value.secondarySubtitleText)
      // with the main off, its track is a choice again.
      assertEquals(listOf(2, 3, 4), model.state.value.secondarySubtitleTracks.map { it.id }.sorted())
    } finally {
      model.close()
    }
  }

  @Test
  fun secondSubtitleSaysWhenItCouldNotLoad() = runTest(dispatcher) {
    val environment = FakeEnvironment(this)
    val (model, engine) = secondaryModel(environment)
    // a failed check must still stop the clock loop, or the test never ends.
    try {
      // this server cannot send the french track.
      environment.cueFiles -= "u4"
      model.selectSecondarySubtitle(4)
      play(0.5) { engine }
      assertEquals(4, model.state.value.selectedSecondarySubtitleID)
      assertTrue(model.state.value.secondarySubtitleFailed)
      model.selectSecondarySubtitle(3)
      play(0.5) { engine }
      assertFalse(model.state.value.secondarySubtitleFailed)
    } finally {
      model.close()
    }
  }

  @Test
  fun secondSubtitleTurnsOffWhenItBecomesTheMainTrack() = runTest(dispatcher) {
    val (model, engine) = secondaryModel(FakeEnvironment(this))
    // a failed check must still stop the clock loop, or the test never ends.
    try {
      model.selectSecondarySubtitle(3)
      play(0.5) { engine }
      engine.state = engine.state.copy(
        subtitleTracks = listOf(
          PlayerTrack(id = 7, name = null, language = "eng", codec = "subrip"),
          PlayerTrack(id = 8, name = null, language = "spa", codec = "subrip"),
        ),
      )
      model.selectSubtitle(8)
      play(0.5) { engine }
      assertNull(model.state.value.selectedSecondarySubtitleID)
      assertEquals("", model.state.value.secondarySubtitleText)
      model.selectSecondarySubtitle(null)
      assertNull(model.state.value.selectedSecondarySubtitleID)
    } finally {
      model.close()
    }
  }

  @Test
  fun seekClampsInsideTheTitle() {
    assertEquals(0.0, PlayerModel.clampSeekTime(-4.0, 100.0))
    assertEquals(99.9, PlayerModel.clampSeekTime(400.0, 100.0)!!, 1e-9)
    assertNull(PlayerModel.clampSeekTime(10.0, 0.0))
  }

  private fun stubPreviewSource(still: OriginStill? = OriginStill(PlayerThumbnail(320, 180), 60.0, 70.0), failOnRead: Boolean = false): Pair<OriginPreviewSource, () -> Boolean> {
    var closed = false
    var failed = false
    val source = object : OriginPreviewSource {
      override val count: Int = 0
      override val failed: Boolean get() = failed
      override suspend fun frame(at: Double): OriginStill? {
        if (failOnRead) {
          failed = true
          return null
        }
        return still
      }
      override fun nearest(to: Double, within: Double): OriginStill? = null
      override fun release() = Unit
      override fun playback(position: Double, ahead: Double, stalled: Boolean) = Unit
      override suspend fun close() {
        closed = true
      }
    }
    return source to { closed }
  }

  @Test
  fun scrubPreviewsPreferTrickplayWhenEnabledAndFallBackToNativeOnFailure() = runTest(dispatcher) {
    val trickplayInfo = TrickplayInfo(320, 180, 10, 10, 120, 10_000)
    val (trickplaySource, trickplayClosed) = stubPreviewSource(failOnRead = true)
    val nativeStill = OriginStill(PlayerThumbnail(640, 360), 60.0, 61.0)
    val (nativeSource, nativeClosed) = stubPreviewSource(still = nativeStill)

    val environment = FakeEnvironment(this).apply {
      trickplay = trickplayInfo
      preferences = PlaybackPreferenceValues(preferTrickplay = true)
      trickplayOpener = { _, _, _ -> trickplaySource }
      originOpener = { _, _, _, _, _ -> nativeSource }
    }
    val model = model(environment)
    try {
      model.setPreviewDecodeWidth(540)
      model.start()
      play(1.0) { environment.engines.lastOrNull() }

      assertEquals(1, environment.trickplayOpens.size)
      assertTrue(environment.originOpens.isEmpty())
      assertTrue(model.state.value.previewsEnabled)

      // trickplay fails on scrub: falls back to native for the rest of the session.
      model.beginScrub(60.0)
      runCurrent()
      assertTrue(trickplayClosed())
      assertEquals(1, environment.originOpens.size)
      assertEquals(540, environment.originOpens.single().third)
      assertEquals(nativeStill.image, model.scrubPreview.value.image)

      model.endScrub(60.0)
      assertNull(model.scrubPreview.value.image)
    } finally {
      model.close()
    }
    runCurrent()
    assertTrue(nativeClosed())
  }

  @Test
  fun scrubPreviewsSkipTrickplayWhenSettingIsOffOrWhenOffline() = runTest(dispatcher) {
    val trickplayInfo = TrickplayInfo(320, 180, 10, 10, 120, 10_000)
    val (nativeSource, _) = stubPreviewSource()

    // setting off: goes straight to native even when server has trickplay.
    val settingOff = FakeEnvironment(this).apply {
      trickplay = trickplayInfo
      preferences = PlaybackPreferenceValues(preferTrickplay = false)
      originOpener = { _, _, _, _, _ -> nativeSource }
    }
    val m1 = model(settingOff)
    try {
      m1.start()
      play(1.0) { settingOff.engines.lastOrNull() }
      assertTrue(settingOff.trickplayOpens.isEmpty())
      assertEquals(1, settingOff.originOpens.size)
      assertEquals("MediaBrowser Token=\"t\"", settingOff.originOpens.single().second["Authorization"])
    } finally {
      m1.close()
    }

    // downloaded playback: native local file only, no headers, never trickplay.
    val offline = FakeEnvironment(this).apply {
      download = "download-1"
      trickplay = trickplayInfo
      preferences = PlaybackPreferenceValues(preferTrickplay = true)
      originOpener = { _, _, _, _, _ -> nativeSource }
    }
    val m2 = model(offline)
    try {
      m2.start()
      play(1.0) { offline.engines.lastOrNull() }
      assertTrue(offline.trickplayOpens.isEmpty())
      assertEquals(1, offline.originOpens.size)
      assertEquals("file:///data/downloads/movie.mkv", offline.originOpens.single().first)
      assertTrue(offline.originOpens.single().second.isEmpty())
    } finally {
      m2.close()
    }
  }

  @Test
  fun transcodedPlaybackSkipsNativeOriginUnlessTrickplayIsAvailable() = runTest(dispatcher) {
    val noTrickplay = FakeEnvironment(this).apply {
      method = PlaybackMethod.transcode
      preferences = PlaybackPreferenceValues(streamingQuality = StreamingQuality.mbps4)
    }
    val m1 = model(noTrickplay)
    try {
      m1.start()
      play(1.0) { noTrickplay.engines.lastOrNull() }
      assertTrue(noTrickplay.trickplayOpens.isEmpty())
      assertTrue(noTrickplay.originOpens.isEmpty())
      assertFalse(m1.state.value.previewsEnabled)
    } finally {
      m1.close()
    }

    // with trickplay on a transcode, trickplay opens and failing does not open native.
    val (failingTrickplay, _) = stubPreviewSource(failOnRead = true)
    val withTrickplay = FakeEnvironment(this).apply {
      method = PlaybackMethod.transcode
      trickplay = TrickplayInfo(320, 180, 10, 10, 120, 10_000)
      preferences = PlaybackPreferenceValues(streamingQuality = StreamingQuality.mbps4, preferTrickplay = true)
      trickplayOpener = { _, _, _ -> failingTrickplay }
    }
    val m2 = model(withTrickplay)
    try {
      m2.start()
      play(1.0) { withTrickplay.engines.lastOrNull() }
      assertEquals(1, withTrickplay.trickplayOpens.size)
      assertTrue(m2.state.value.previewsEnabled)
      m2.beginScrub(60.0)
      runCurrent()
      assertTrue(withTrickplay.originOpens.isEmpty())
      assertFalse(m2.state.value.previewsEnabled)
    } finally {
      m2.close()
    }
  }
}
