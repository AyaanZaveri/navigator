package app.navigator.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.navigator.core.ImageRef
import app.navigator.core.HapticFeedback
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.MediaVersion
import app.navigator.core.PlaybackChapter
import app.navigator.core.PlaybackClient
import app.navigator.core.PlaybackMethod
import app.navigator.core.PlaybackPreferenceValues
import app.navigator.core.PlaybackReportSchedule
import app.navigator.core.PlaybackSession
import app.navigator.core.RememberedTracks
import app.navigator.core.SecondarySubtitle
import app.navigator.core.SkipSegment
import app.navigator.core.SkipSegmentAction
import app.navigator.core.SkipSegmentPlan
import app.navigator.core.SkipSegmentState
import app.navigator.core.StreamingQuality
import app.navigator.core.WatchProgress
import app.navigator.core.player.AutoChapters
import app.navigator.core.player.PlayerContinuationMath
import app.navigator.core.player.PlayerTextCue
import app.navigator.core.player.PlayerTrackLanguage
import app.navigator.core.player.PlayerVideoFit
import app.navigator.core.runCatchingCancellable
import app.navigator.ui.navigation.PlaybackRequest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * One playback: the engine, the server session and reports, and the chrome
 * state the overlay draws. Ported from `PlayerModel.swift`, which follows
 * `mobile/components/playback/player-overlay.tsx`.
 *
 * The chrome reads [state] and calls the action methods. Each model plays
 * one item; moving to the next episode makes a new model (see [onAdvance]).
 * The screen keeps the model in its own `ViewModelStore` and clears it on
 * close, which also calls [close].
 */
class PlayerModel(
  request: PlaybackRequest,
  private val environment: PlayerEnvironment,
  private val run: PlayerRun,
  private var prepared: PreparedEpisode? = null,
) : ViewModel() {
  val item: MediaItem = request.item

  // a route.player for a downloaded item plays its file, so downloads keep working offline.
  private val downloadID: String? = request.downloadID ?: environment.downloadID(request.item, request.mediaSourceID)

  /** The version to play, or null for the server's default. */
  private var mediaSourceID: String? = request.mediaSourceID

  val title: PlayerTitle = run {
    val online = downloadID == null
    // library artwork first, then the catalog artwork of the screen that
    // started playback (the home hero has no library images).
    fun image(ref: ImageRef?, width: Int): String? = if (online && ref != null) environment.imageURL(ref, width) else null
    val library = image(item.backdrop ?: item.poster, 1920)
    val handed = request.artwork?.backdrop
    PlayerTitle.from(
      item = item,
      artwork = library ?: handed,
      // a library image can be missing on the server; the art the hero or card showed stands in before the poster.
      fallbackArtwork = if (library != null) handed ?: image(item.poster, 1280) else null,
      logo = image(item.logo, 1200) ?: request.artwork?.logo,
    )
  }

  private val _engine = MutableStateFlow<PlayerEngine?>(null)

  /** The engine playing now. The screen attaches its video surface and media session to it. */
  val engine: StateFlow<PlayerEngine?> = _engine.asStateFlow()

  private val _state = MutableStateFlow(PlayerUiState(title = title))

  /** What the chrome draws. */
  val state: StateFlow<PlayerUiState> = _state.asStateFlow()

  private val _events = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /** Haptics and TalkBack announcements. */
  val events: SharedFlow<PlayerEvent> = _events.asSharedFlow()

  /** Called to move to the next episode. The screen swaps the model. */
  var onAdvance: ((PlayerModel, PreparedEpisode) -> Unit)? = null

  /** Called when the viewer stops at "Still watching?". */
  var onStop: (() -> Unit)? = null

  private var session: PlaybackSession? = null
  private var loadFailed = false
  /**
   * The media source whose video this device cannot decode when played
   * as is, so a fallback that would play the same file again stops early.
   */
  private var unplayableVideoSource: String? = null
  private var streamingQuality: StreamingQuality = StreamingQuality.original
  // kept while a quality change reopens the stream, so its button stays put.
  private var canChangeStreamingQuality = false

  private data class QualityResume(
    val position: Double,
    val autoplay: Boolean,
    val rate: Double,
    val fit: PlayerVideoFit,
    // the reopened stream should keep the tracks on screen, not re-run preferences.
    val tracks: RememberedTracks,
  )

  private var qualityResume: QualityResume? = null

  // chrome
  private var chromeVisible = true
  private var drawer: PlayerDrawer? = null
  private var scrubbing = false
  private var scrubTime: Double? = null
  private var seekFeedback: SeekFeedback? = null
  // parity: player.hold-speed
  private var speedBoost = false
  private var speedMenuOpen = false
  private var showTotalDuration = false
  // parity: player.progress-report
  private var progressed = false

  // parity: player.subtitle-secondary
  // the second subtitle lasts for this playback only, and the host draws it from a webvtt fetch.
  private var secondaryID: Int? = null
  private var secondaryCues: List<PlayerTextCue> = emptyList()
  /** The file could not be fetched or held no cues. */
  private var secondaryFailed = false
  private var secondaryLoad: Job? = null
  private var secondaryChoices: Triple<PlaybackSession, Int?, List<PlayerTrackRow>>? = null

  // skip segments
  private var segments: List<SkipSegment> = emptyList()
  private var skipPrompt: SkipPrompt? = null
  private var skipPromptActive = false
  private var skipPromptHolding = false

  // next episode
  private var nextEpisode: MediaItem? = null
  private var autoplay = true
  private var upNext = UpNextPhase.hidden
  private var countdown: PlayerCountdown? = null

  private var preferences = PlaybackPreferenceValues()
  private var skipState = SkipSegmentState()
  private var skipShownAt = 0.0
  private var undoUntil: Double? = null
  private var segmentTask: Job? = null
  private var continuationTask: Job? = null
  private var preloadTask: Job? = null
  private var preparedNext: PreparedEpisode? = null
  private var endCountdownUsed = false
  private var schedule = PlaybackReportSchedule()
  private val trackSelection = PlayerTrackSelection(environment::now)
  private var reportChain: Job? = null
  private var loop: Job? = null
  private var startTask: Job? = null
  private var feedbackTask: Job? = null
  private var lastInteraction = environment.now()
  private var lastCanAutoHide = false
  private var pendingSeek: Pair<Double, Double>? = null
  private var savedRate = 1.0
  private var closed = false
  private var progressStart: Double? = null
  private var lastLogicTick = Double.NEGATIVE_INFINITY
  private var previewDecodeWidthPx: Int = MediaMetadataOriginSession.MAX_DECODE_WIDTH_PX

  private val scrubPreviews: ScrubPreviewLoader = ScrubPreviewLoader(
    scope = viewModelScope,
    closeScope = environment.backgroundScope,
    now = environment::now,
    openOriginSession = { url, headers, playhead, duration ->
      environment.openOriginPreview(url, headers, playhead, duration, previewDecodeWidthPx)
    },
    onAvailabilityChanged = { if (!closed) publish() },
  )

  /**
   * The scrub preview thumbnail for the active drag. Kept off [state] so a
   * newly decoded frame recomposes only the preview box, not the whole chrome.
   */
  val scrubPreview: StateFlow<ScrubPreviewState> = scrubPreviews.state

  private val chapterPreviews = ChapterPreviewLoader(scope = viewModelScope, closeScope = environment.backgroundScope)

  /** Keyframes for chapters the server has no image for, by chapter start. Kept off [state] like [scrubPreview]. */
  val chapterImages: StateFlow<Map<Double, PlayerThumbnail>> = chapterPreviews.images

  // chapters read from the file when the server sends none, as iOS does.
  private var chapterTask: Job? = null
  private var generated: List<AutoChapters.Mark> = emptyList()
  private var embeddedChapters: List<PlaybackChapter> = emptyList()
  private var embeddedChaptersKey: String? = null
  private var embeddedChaptersTask: Job? = null

  // MARK: Derived state

  private val snapshot: PlayerEngineSnapshot get() = _engine.value?.snapshot() ?: PlayerEngineSnapshot()

  private val PlayerEngineSnapshot.engineFailed: Boolean get() = loadFailed || failed

  private val PlayerEngineSnapshot.totalDuration: Double
    get() = if (_engine.value != null) duration else session?.durationSeconds ?: 0.0

  /**
   * The engine clock, holding a fresh seek target for up to 1.4 seconds
   * so the bar does not jump back while the seek lands.
   */
  private fun effectiveTime(s: PlayerEngineSnapshot = snapshot): Double {
    val pending = pendingSeek
    if (pending != null && abs(s.position - pending.first) >= 0.8 && environment.now() - pending.second < 1.4) return pending.first
    return s.position
  }

  private fun controlsVisible(s: PlayerEngineSnapshot): Boolean =
    !s.hasFirstFrame || s.engineFailed || s.ended || drawer != null || scrubbing || chromeVisible

  private fun upNextVisible(s: PlayerEngineSnapshot): Boolean =
    nextEpisode != null && upNext.showsCard && drawer == null && s.hasFirstFrame && !s.engineFailed

  /** The credits start, for marking the item played. */
  private val creditsStart: Double? get() = segments.filter { it.kind == SkipSegment.Kind.credits }.minOfOrNull { it.start }

  /**
   * Segments the pill offers. Credits that run to the end belong to the
   * Up Next card when there is a next episode.
   */
  private fun pillSegments(duration: Double): List<SkipSegment> {
    if (nextEpisode == null || duration <= 0) return segments
    return segments.filter { !SkipSegmentPlan.creditsReachEnd(it, duration) }
  }

  // talkback users cannot chase controls that hide on a timer, so they stay.
  private fun canAutoHide(s: PlayerEngineSnapshot): Boolean =
    !environment.screenReaderRunning && s.hasFirstFrame && s.isPlaying && !s.ended && !s.engineFailed && !s.isBuffering && !scrubbing &&
      drawer == null && !speedMenuOpen && !speedBoost

  private fun chapters(): List<PlayerChapterItem> {
    val server = session?.chapters.orEmpty()
    val list = server.ifEmpty { embeddedChapters }
    if (generated.isNotEmpty() && AutoChapters.markers(list.map { AutoChapters.Mark(it.startSeconds, it.name.orEmpty()) },
        session?.durationSeconds ?: Double.MAX_VALUE) != null) return generated.mapIndexed { index, mark -> PlayerChapterItem(index, mark.title, mark.time) }
    val unnamed = if (generated.isEmpty()) emptyList() else AutoChapters.placeholders(list.map { it.name.orEmpty() })
    return list.mapIndexed { index, chapter ->
      val title = if (unnamed.getOrNull(index) == true) {
        generated.firstOrNull { it.time == chapter.startSeconds }?.title ?: chapter.name
      } else chapter.name
      PlayerChapterItem(index, title, chapter.startSeconds, chapter.imageURL)
    }
  }

  /**
   * The rows of the Second subtitles choice: text tracks without the main
   * one. A pick that is gone (the main track became it, or another version
   * opened) turns the second subtitle off.
   */
  private fun secondaryRows(s: PlayerEngineSnapshot): List<PlayerTrackRow> {
    val session = session ?: return emptyList()
    val main = trackSelection.subtitleServerIndex(s, session)
    val cached = secondaryChoices
    val rows = if (cached != null && cached.first === session && cached.second == main) {
      cached.third
    } else {
      val tracks = SecondarySubtitle.choices(session, main).mapIndexed { index, stream ->
        val track = PlayerTrack(
          id = stream.index, name = stream.title, language = stream.language, codec = stream.codec,
          isDefault = stream.isDefault, isForced = stream.isForced, isExternal = stream.isExternal, serverStreamIndex = stream.index,
        )
        PlayerTrackRow(track, track.display(index))
      }
      PlayerTrackLanguage.sorted(tracks) { it.display }.also { secondaryChoices = Triple(session, main, it) }
    }
    if (secondaryID != null && rows.none { it.id == secondaryID }) clearSecondary()
    return rows
  }

  private fun clearSecondary() {
    secondaryLoad?.cancel()
    secondaryLoad = null
    secondaryID = null
    secondaryCues = emptyList()
    secondaryFailed = false
  }

  /** Rebuilds [state] from the engine and the model's own values. */
  private fun publish(s: PlayerEngineSnapshot = snapshot) {
    val failed = s.engineFailed
    val controls = controlsVisible(s)
    val secondary = controls && !scrubbing
    val upNextShown = upNextVisible(s)
    val prompt = skipPrompt
    val pill = prompt != null && skipPromptActive && s.hasFirstFrame && !failed && drawer == null && !scrubbing && !upNextShown &&
      (prompt.undo || controls || skipPromptHolding)
    val now = environment.now()
    val audioRows = s.audioTracks.rows()
    val subtitleRows = s.subtitleTracks.rows()
    val secondaryRows = secondaryRows(s)
    _state.value = _state.value.copy(
      firstFrame = s.hasFirstFrame,
      failed = failed,
      ended = s.ended,
      isPlaying = s.isPlaying,
      isBuffering = s.isBuffering,
      position = scrubTime ?: effectiveTime(s),
      duration = s.totalDuration,
      buffered = s.buffered,
      canSeek = s.canSeek,
      progressed = progressed,
      chromeVisible = chromeVisible,
      controlsVisible = controls,
      secondaryVisible = secondary,
      centerVisible = secondary && s.hasFirstFrame && !failed && drawer == null,
      drawer = drawer,
      scrubbing = scrubbing,
      scrubTime = scrubTime,
      previewsEnabled = scrubPreviews.available,
      seekFeedback = seekFeedback,
      showTotalDuration = showTotalDuration,
      speedBoost = speedBoost,
      rate = s.rate,
      supportedSpeeds = speeds.filter { it <= s.maxRate + 0.001 },
      canChangeSpeed = s.maxRate >= 2,
      speedMenuOpen = speedMenuOpen,
      videoFit = s.videoFit,
      audioTracks = audioRows,
      subtitleTracks = subtitleRows,
      secondarySubtitleTracks = secondaryRows,
      selectedSecondarySubtitleID = secondaryID,
      secondarySubtitleFailed = secondaryFailed,
      // the main delay moves this line too; cues are on the file clock, so the clock runs that far behind.
      secondarySubtitleText = if (secondaryID == null) "" else SecondarySubtitle.activeText(secondaryCues, s.position, s.subtitleDelay),
      selectedAudioTrackID = s.selectedAudioTrackID,
      selectedSubtitleTrackID = s.selectedSubtitleTrackID,
      hasTracks = s.audioTracks.isNotEmpty() || s.subtitleTracks.isNotEmpty(),
      subtitleDelay = s.subtitleDelay,
      supportsSubtitleDelay = s.supportsSubtitleDelay,
      audioDelay = s.audioDelay,
      supportsAudioDelay = s.supportsAudioDelay,
      chapters = chapters(),
      timelineSegments = segments.filter { preferences.action(it.kind) != SkipSegmentAction.off },
      skipPrompt = prompt,
      skipPillVisible = pill,
      nextEpisode = nextEpisode,
      upNext = upNext,
      upNextVisible = upNextShown,
      countdown = countdown,
      countdownRemaining = countdown?.remaining(now)?.coerceAtLeast(0.0) ?: 0.0,
      autoplay = autoplay,
      upNextInCredits = upNext == UpNextPhase.offered && SkipSegmentPlan.endCredits(segments, s.totalDuration) != null,
      streamingQuality = streamingQuality,
      canChangeStreamingQuality = canChangeStreamingQuality,
      keepScreenOn = s.isPlaying,
    )
  }

  // MARK: Lifecycle

  /** Opens the stream. The screen calls it once its fade has started. */
  fun start() {
    if (startTask != null || closed) return
    loadFailed = false
    // retry tries the file again, in case it was a one-off.
    unplayableVideoSource = null
    preferences = environment.playbackPreferences
    streamingQuality = preferences.streamingQuality
    run.stillWatching.preset = preferences.stillWatching
    beginOpen()
    startLoop()
    publish()
    // a downloaded episode must not request an online next episode.
    if (downloadID != null) return
    startContinuation()
  }

  private fun beginOpen() {
    val previous = reportChain
    startTask = viewModelScope.launch {
      // finish the old playback session before starting another one.
      previous?.join()
      open(preferDirect = true)
      if (isActive) startTask = null
      publish()
    }
  }

  // parity: player.error-retry
  /** The Retry button after a failure. */
  fun retry() {
    startTask?.cancel()
    startTask = null
    if (downloadID == null) enqueueStop(position = qualityResume?.position)
    scrubPreviews.reset()
    resetChapters()
    _engine.value?.stop()
    _engine.value = null
    session = null
    chromeVisible = true
    start()
  }

  /**
   * Reopen the same version and resume without sending the viewer back
   * to the title screen. The new quality also applies to later episodes.
   */
  fun selectStreamingQuality(quality: StreamingQuality) {
    val engine = _engine.value ?: return
    val session = session ?: return
    if (!canChangeStreamingQuality || quality == streamingQuality || closed) return
    recordInput()
    startTask?.cancel()
    startTask = null
    val s = engine.snapshot()
    val resume = QualityResume(
      position = effectiveTime(s),
      autoplay = s.status != PlayerStatus.Paused,
      rate = if (speedBoost) savedRate else s.rate,
      fit = s.videoFit,
      tracks = trackSelection.current(engine, session),
    )
    qualityResume = resume
    mediaSourceID = session.mediaSourceID
    streamingQuality = quality
    environment.saveStreamingQuality(quality)
    preferences = preferences.copy(streamingQuality = quality)

    // stop the old session before the next transcode can start.
    if (schedule.started) {
      val tracks = trackSelection.report(engine, session)
      if (tracks != trackSelection.lastReport) enqueueTrackReport(tracks)
    }
    enqueueStop(position = resume.position)
    scrubPreviews.reset()
    resetChapters()
    engine.stop()
    _engine.value = null
    this.session = null
    pendingSeek = null
    scrubbing = false
    scrubTime = null
    speedBoost = false
    progressed = false
    progressStart = null

    // preloaded playback info was negotiated with the previous cap.
    preloadTask?.cancel()
    preloadTask = null
    preparedNext = null
    prepared = prepared?.copy(session = null)
    closeDrawer()
    bumpAutoHide()
    beginOpen()
    publish()
  }

  /** Media requests to the server carry the Jellyfin header; other hosts and files get none. */
  private fun headers(session: PlaybackSession): Map<String, String> {
    val auth = environment.authorizationHeader ?: return session.httpHeaders
    val server = environment.serverAddress ?: return session.httpHeaders
    if (session.httpHeaders.containsKey("Authorization") || !session.url.startsWith(server)) return session.httpHeaders
    return session.httpHeaders + ("Authorization" to auth)
  }

  private fun nowPlaying(): PlayerNowPlaying = PlayerNowPlaying(title = title.title, subtitle = title.metadataLine, artwork = title.artwork)

  // parity: player.engine-fallback
  /**
   * Direct play first, as AetherEngine does in Swift. A stream ExoPlayer
   * cannot open falls back to the server's HLS with the AVPlayer profile.
   */
  private suspend fun open(preferDirect: Boolean) {
    downloadID?.let {
      openDownloaded(it, preferDirect)
      return
    }
    if (!environment.hasService) {
      loadFailed = true
      return
    }
    var engine = environment.makeEngine(if (preferDirect) PlaybackClient.aether else PlaybackClient.avPlayer)
    var attached = false
    try {
      // starts now if no page started it, and runs beside the lookup.
      environment.prefetchTrackPreferences()
      resolveVersion()
      if (closed) return
      val readyPrepared = prepared?.session
      var ready = if (
        readyPrepared != null && engine.client == PlaybackClient.aether &&
        readyPrepared.streamingQuality == streamingQuality &&
        (readyPrepared.mediaSourceID == mediaSourceID || mediaSourceID == null)
      ) {
        // loaded while the last episode played. its opening bytes may
        // still be downloading; finishing them beats a second connection.
        prepared = prepared?.copy(session = null)
        environment.joinNextWarm(readyPrepared, item.name)
        readyPrepared
      } else {
        // looked up (and its bytes warmed) while the title page or stream
        // list was open. a quality change reopens at a new position, so it
        // asks the server.
        val early = if (qualityResume == null) {
          environment.prefetchedSession(item, engine.client, mediaSourceID, streamingQuality)
        } else {
          null
        }
        early ?: environment.playbackSession(item, engine.client, mediaSourceID, streamingQuality)
      }
      val resume = qualityResume
      val override = environment.debugStartOverride(item.id, ready.durationSeconds)
      if (resume != null) {
        ready = ready.copy(startSeconds = resume.position)
      } else if (override != null) {
        ready = ready.copy(startSeconds = override)
      }
      val freshTracks = environment.trackPreferences()
      if (closed) return
      // a server that cannot convert hands back the same file, which would
      // spend another long open only to fail the same way.
      // (each session has its own url, so the source id is the match.)
      if (ready.method == PlaybackMethod.directPlay && ready.mediaSourceID == unplayableVideoSource) {
        loadFailed = true
        return
      }
      // a quality cap makes the server send hls, which the avplayer profile describes.
      if (engine.client == PlaybackClient.aether && ready.method != PlaybackMethod.directPlay) {
        engine.stop()
        engine = environment.makeEngine(PlaybackClient.avPlayer)
      }
      trackSelection.reset(environment.trackStore(), seriesID = item.seriesID, fresh = freshTracks, carry = qualityResume?.tracks)
      session = ready
      canChangeStreamingQuality = ready.canConvert
      schedule = PlaybackReportSchedule(resumePosition = ready.startSeconds)
      loadSegments(ready)
      _engine.value = engine
      scrubPreviews.attach(engine)
      attached = true
      if (resume != null) {
        engine.setVideoFit(resume.fit)
        engine.setRate(resume.rate)
      }
      publish()
      engine.load(PlayerLoadRequest(ready, nowPlaying(), autoplay = resume?.autoplay ?: true, headers = headers(ready)))
      if (closed || _engine.value !== engine) return
      qualityResume = null
      trackSelection.ready = true
      trackSelection.apply(engine, ready)
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (failure: Throwable) {
      if (closed) return
      if ((failure as? PlayerLoadException)?.kind == ExoPlayerEngine.VIDEO_UNSUPPORTED) unplayableVideoSource = session?.mediaSourceID
      if (preferDirect && engine.client == PlaybackClient.aether) {
        // the server's hls is the fallback for a stream the engine cannot open.
        enqueueStop(position = qualityResume?.position)
        engine.stop()
        _engine.value = null
        session = null
        reportChain?.join()
        if (closed) return
        resetChapters()
        open(preferDirect = false)
      } else {
        loadFailed = true
      }
    } finally {
      // an engine that never reached the screen still holds a decoder.
      if (!attached) engine.stop()
    }
  }

  /**
   * Resolve the media directly from durable storage. An engine failure
   * can retry once, but never falls back to an online stream.
   */
  private suspend fun openDownloaded(id: String, preferDirect: Boolean) {
    val local = environment.localPlaybackSession(id)
    if (local == null || !local.url.startsWith("file:") || closed) {
      loadFailed = true
      return
    }
    val engine = environment.makeEngine(PlaybackClient.aether)
    try {
      trackSelection.reset(environment.trackStore(), seriesID = item.seriesID, fresh = null)
      session = local
      schedule = PlaybackReportSchedule(resumePosition = local.startSeconds)
      _engine.value = engine
      scrubPreviews.attach(engine)
      publish()
      engine.load(PlayerLoadRequest(local, nowPlaying(), headers = emptyMap()))
      if (closed || _engine.value !== engine) return
      trackSelection.ready = true
      trackSelection.apply(engine, local)
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (_: Throwable) {
      if (closed) return
      engine.stop()
      _engine.value = null
      if (preferDirect) openDownloaded(id, preferDirect = false) else loadFailed = true
    }
  }

  private fun saveDownloadedProgress(id: String, sample: PlaybackReportSchedule.Sample) {
    val played = sample.ended || SkipSegmentPlan.completesItem(position = sample.position, duration = sample.duration)
    environment.saveDownloadedProgress(id, sample.position, played)
  }

  /**
   * Ends playback, reports the stop, and refreshes Continue Watching.
   * Moving to the next episode passes `advancing`: the item is marked
   * played when it counts as watched, and Home reloads only after the
   * last episode closes.
   */
  fun close(advancing: Boolean = false) {
    if (closed) return
    val engine = _engine.value
    val s = engine?.snapshot()
    val markPlayed = advancing && s != null &&
      SkipSegmentPlan.completesItem(position = if (s.ended) s.duration else s.position, duration = s.duration, creditsStart = creditsStart)
    closed = true
    // first, so the page under the player shows it before its own reload.
    val stopped = schedule.lastSample
    if (stopped != null) {
      val position = qualityResume?.position ?: stopped.position
      WatchProgress.stopped(item.id, position, stopped.duration, ended = stopped.ended, markedPlayed = markPlayed)
        ?.let(environment::playbackStopped)
    }
    loop?.cancel()
    startTask?.cancel()
    segmentTask?.cancel()
    continuationTask?.cancel()
    preloadTask?.cancel()
    feedbackTask?.cancel()
    scrubPreviews.reset()
    resetChapters()
    if (downloadID == null) {
      // a change just before close should not wait for the 15 s progress cadence.
      val session = session
      if (schedule.started && engine != null && session != null) {
        val tracks = trackSelection.report(engine, session)
        if (tracks != trackSelection.lastReport) enqueueTrackReport(tracks)
      }
      enqueueStop(position = qualityResume?.position)
    }
    val final = if (downloadID != null) schedule.close() else null
    engine?.stop()
    _state.value = _state.value.copy(keepScreenOn = false)
    if (downloadID != null) {
      final?.sample?.let { saveDownloadedProgress(downloadID, it) }
      environment.flushDownloadProgress()
      return
    }
    val previous = reportChain
    val itemID = item.id
    environment.backgroundScope.launch {
      previous?.join()
      // after the stop report, which would otherwise record a position.
      if (markPlayed) runCatchingCancellable { environment.setPlayed(itemID) }
      // the title page under the player reloads what play continues
      environment.watchProgressChanged()
      if (!advancing) runCatchingCancellable { environment.reloadHome() }
    }
  }

  override fun onCleared() {
    close()
  }

  /** Runs `block` after every report before it, outside the model's lifetime. */
  private fun chain(block: suspend () -> Unit) {
    val previous = reportChain
    reportChain = environment.backgroundScope.launch {
      previous?.join()
      runCatchingCancellable { block() }
    }
  }

  /** Send the latest track choice ahead of the stop report. */
  private fun enqueueTrackReport(tracks: PlayerTrackSelection.Report) {
    val session = session ?: return
    if (!environment.hasService) return
    val position = schedule.lastSample?.position ?: return
    trackSelection.lastReport = tracks
    chain {
      environment.reportPlayback(
        PlaybackReportSchedule.Event.progress, session, position, isPaused = true,
        audioStreamIndex = tracks.audio, subtitleStreamIndex = tracks.subtitle,
      )
    }
  }

  /**
   * End the report chain for the current session. A transcode can be
   * running before the first frame, so send a stop even without a sample.
   */
  private fun enqueueStop(position: Double? = null) {
    val final = schedule.close()
    val session = session ?: return
    if (!environment.hasService) return
    val events = final?.events ?: if (session.method != PlaybackMethod.directPlay) listOf(PlaybackReportSchedule.Event.stop) else emptyList()
    if (events.isEmpty()) return
    val time = position ?: final?.sample?.position ?: session.startSeconds
    chain {
      for (event in events) runCatchingCancellable { environment.reportPlayback(event, session, time, isPaused = true) }
    }
  }

  // MARK: Clock loop

  private fun startLoop() {
    if (loop != null) return
    loop = viewModelScope.launch {
      while (isActive) {
        // the bar redraws at 10 hz; the rules run at the swift tick, 4 hz.
        delay(100)
        tick()
      }
    }
  }

  private fun tick() {
    val engine = _engine.value
    if (engine == null || closed) {
      if (!closed) publish()
      return
    }
    val now = environment.now()
    var s = engine.snapshot()
    if (now - lastLogicTick < 0.25) {
      publish(s)
      return
    }
    lastLogicTick = now
    session?.let { trackSelection.apply(engine, it) }
    s = engine.snapshot()

    // progressed: the clock moved a second past where the first frame
    // showed, which a resumed title must also earn.
    if (!progressed && s.hasFirstFrame) {
      val start = progressStart
      if (start != null) {
        if (s.position - start > 1) progressed = true
      } else {
        progressStart = s.position
      }
    }
    pendingSeek?.let { pending ->
      if (abs(s.position - pending.first) < 0.8 || now - pending.second >= 1.4) pendingSeek = null
    }

    // auto-hide restarts its five seconds whenever hiding becomes allowed.
    val can = canAutoHide(s)
    if (can && !lastCanAutoHide) lastInteraction = now
    lastCanAutoHide = can
    if (chromeVisible && can && controlsVisible(s) && now - lastInteraction >= AUTO_HIDE_DELAY) chromeVisible = false

    if (s.hasFirstFrame) {
      updateSkipPrompt(engine, s, now)
      updateUpNext(s)
      if (closed) return
    }

    if (s.hasFirstFrame && session != null) {
      ensureOriginPreview(s)
      ensureEmbeddedChapters()
      ensureAutoChapters(s)
      ensureChapterImages(s)
      scrubPreviews.playback(position = s.position, ahead = s.buffered - s.position, stalled = s.isBuffering)
    }

    report(engine, s, now)
    publish()
  }

  private fun report(engine: PlayerEngine, s: PlayerEngineSnapshot, now: Double) {
    val session = session ?: return
    if (!trackSelection.ready) return
    val tracks = trackSelection.report(engine, session)
    val events = schedule.update(
      position = s.position,
      duration = s.duration,
      ended = s.ended,
      paused = s.status == PlayerStatus.Paused,
      firstFrame = s.hasFirstFrame,
      now = now,
      forceProgress = downloadID == null && tracks != trackSelection.lastReport,
    )
    val sample = schedule.lastSample
    if (events.isEmpty() || sample == null) return
    if (downloadID != null) {
      saveDownloadedProgress(downloadID, sample)
      return
    }
    if (!environment.hasService) return
    trackSelection.lastReport = tracks
    chain {
      for (event in events) {
        runCatchingCancellable {
          environment.reportPlayback(
            event, session, sample.position, isPaused = sample.paused,
            audioStreamIndex = tracks.audio, subtitleStreamIndex = tracks.subtitle,
          )
        }
      }
    }
  }

  // MARK: Interaction

  /**
   * Restart the auto-hide countdown. Every caller is viewer input, so
   * this also resets the still watching check.
   */
  fun bumpAutoHide() {
    lastInteraction = environment.now()
    recordInput()
  }

  /** A touch, remote or keyboard input. */
  fun recordInput() {
    run.stillWatching.recordInput()
  }

  fun showChrome() {
    chromeVisible = true
    bumpAutoHide()
    publish()
  }

  fun togglePlay() {
    val engine = _engine.value ?: return
    if (engine.snapshot().isPlaying) engine.pause() else engine.play()
    showChrome()
  }

  /** Media keys and the picture in picture buttons: play without touching the chrome. */
  fun play() {
    _engine.value?.play()
    recordInput()
    publish()
  }

  fun pause() {
    _engine.value?.pause()
    recordInput()
    publish()
  }

  /**
   * A seek the viewer made. Skipped segments ahead of the new playhead
   * are offered again.
   */
  fun seek(to: Double) {
    val target = engineSeek(to) ?: return
    skipState.rearm(afterSeekTo = target)
    undoUntil = null
    bumpAutoHide()
    publish()
  }

  /** Moves the playhead without counting as the viewer's seek, for skips. */
  private fun engineSeek(time: Double): Double? {
    val engine = _engine.value ?: return null
    val target = clampSeekTime(time, engine.snapshot().duration) ?: return null
    pendingSeek = target to environment.now()
    engine.seek(target)
    return target
  }

  fun seekBy(delta: Double) {
    val engine = _engine.value ?: return
    val s = engine.snapshot()
    if (!s.canSeek) return
    val current = effectiveTime(s)
    if (!current.isFinite()) return
    val target = clampSeekTime(current + delta, s.duration) ?: return
    seek(target)
    flashSeekFeedback(forward = delta > 0)
  }

  private fun flashSeekFeedback(forward: Boolean) {
    val step = SEEK_STEP.toInt()
    val amount = seekFeedback?.let { if (it.forward == forward) it.amount + step else step } ?: step
    seekFeedback = SeekFeedback(forward, amount)
    feedbackTask?.cancel()
    feedbackTask = viewModelScope.launch {
      delay(750)
      seekFeedback = null
      publish()
    }
    publish()
  }

  /** A single tap on the video toggles the chrome, or closes a drawer. */
  fun surfaceTap() {
    recordInput()
    if (drawer != null) {
      closeDrawer()
      return
    }
    val s = snapshot
    if (!s.hasFirstFrame || s.engineFailed) return
    chromeVisible = !chromeVisible
    if (chromeVisible) bumpAutoHide()
    publish(s)
  }

  /** A double tap: the outer thirds seek 10 seconds, the middle plays or pauses. */
  fun surfaceDoubleTap(x: Double, width: Double) {
    recordInput()
    val s = snapshot
    if (!s.hasFirstFrame || s.engineFailed) return
    if (drawer != null) {
      closeDrawer()
      return
    }
    val ratio = if (x.isFinite() && width.isFinite() && width > 0) x / width else 0.5
    when {
      ratio <= 0.32 -> {
        _events.tryEmit(PlayerEvent.SelectionHaptic)
        seekBy(-SEEK_STEP)
      }
      ratio >= 0.68 -> {
        _events.tryEmit(PlayerEvent.SelectionHaptic)
        seekBy(SEEK_STEP)
      }
      else -> {
        // the middle is play and pause, so it presses like the play button.
        _events.tryEmit(PlayerEvent.Haptic(HapticFeedback.impact))
        togglePlay()
      }
    }
  }

  /** Holding the video plays at 2x until [endSpeedBoost]. */
  fun beginSpeedBoost() {
    val engine = _engine.value ?: return
    val s = engine.snapshot()
    if (s.maxRate < 2 || !s.hasFirstFrame || s.engineFailed || s.ended || drawer != null || speedBoost) return
    savedRate = s.rate
    speedBoost = true
    recordInput()
    // a hold took effect, as a launcher's long press does.
    _events.tryEmit(PlayerEvent.Haptic(HapticFeedback.hold))
    engine.setRate(2.0)
    publish()
  }

  fun endSpeedBoost() {
    if (!speedBoost) return
    speedBoost = false
    _events.tryEmit(PlayerEvent.Haptic(HapticFeedback.drop))
    _engine.value?.setRate(savedRate)
    bumpAutoHide()
    publish()
  }

  /** The speed menu is open. The chrome stays up under it. */
  fun setSpeedMenuOpen(open: Boolean) {
    speedMenuOpen = open
    bumpAutoHide()
    publish()
  }

  fun setSpeed(rate: Double) {
    _engine.value?.setRate(rate)
    bumpAutoHide()
    publish()
  }

  fun cycleVideoFit() {
    val engine = _engine.value ?: return
    engine.setVideoFit(engine.snapshot().videoFit.next)
    bumpAutoHide()
    publish()
  }

  fun toggleDrawer(panel: PlayerDrawer) {
    chromeVisible = true
    drawer = if (drawer == panel) null else panel
    bumpAutoHide()
    publish()
  }

  fun closeDrawer() {
    drawer = null
    bumpAutoHide()
    publish()
  }

  fun selectAudio(id: Int) {
    val engine = _engine.value
    val session = session
    if (engine != null && session != null) trackSelection.selectAudio(id, engine, session)
    bumpAutoHide()
    publish()
  }

  /** Null turns subtitles off. */
  fun selectSubtitle(id: Int?) {
    val engine = _engine.value
    val session = session
    if (engine != null && session != null) trackSelection.selectSubtitle(id, engine, session)
    bumpAutoHide()
    publish()
  }

  /** The second subtitle track, by server stream index. Null turns it off. */
  fun selectSecondarySubtitle(id: Int?) {
    val session = session
    clearSecondary()
    val url = if (id != null && session != null) SecondarySubtitle.url(session, id) else null
    if (id != null && url != null) {
      secondaryID = id
      secondaryLoad = viewModelScope.launch {
        // a failed fetch keeps the pick, and its row says so: some servers cannot send a track built into the video.
        val cues = runCatchingCancellable { environment.subtitleCues(url) }.getOrDefault(emptyList())
        if (secondaryID == id) {
          secondaryCues = cues
          secondaryFailed = cues.isEmpty()
          publish()
        }
      }
    }
    bumpAutoHide()
    publish()
  }

  /**
   * Retimes the subtitles of this file. Timing is kept for this file
   * only, as on the web: another release of the episode is cut differently.
   */
  fun setSubtitleDelay(seconds: Double) {
    _engine.value?.setSubtitleDelay(seconds)
    bumpAutoHide()
    publish()
  }

  fun setAudioDelay(seconds: Double) {
    _engine.value?.setAudioDelay(seconds)
    bumpAutoHide()
    publish()
  }

  fun selectChapter(chapter: PlayerChapterItem) {
    seek(chapter.time)
    closeDrawer()
  }

  /** Taps on the trailing time switch between time left and the total. */
  fun toggleTimeDisplay() {
    if (!controlsVisible(snapshot)) return
    _events.tryEmit(PlayerEvent.SelectionHaptic)
    showTotalDuration = !showTotalDuration
    bumpAutoHide()
    publish()
  }

  // MARK: Scrubbing

  /** Sets the target pixel width for native keyframe decodes, clamped to [320, 640]. */
  fun setPreviewDecodeWidth(pixels: Int) {
    previewDecodeWidthPx = pixels.coerceIn(
      app.navigator.core.player.PreviewPlanning.maxFrameWidth,
      MediaMetadataOriginSession.MAX_DECODE_WIDTH_PX,
    )
  }

  private fun ensureOriginPreview(s: PlayerEngineSnapshot) {
    val session = session ?: return
    val useTrickplay = downloadID == null && preferences.preferTrickplay && session.trickplay != null
    // only direct-play files (remote or downloaded) use a parallel keyframe reader;
    // opening a second connection to a server transcode can restart it.
    val useNative = session.method == PlaybackMethod.directPlay
    val authHeaders = if (downloadID == null) headers(session) else emptyMap()
    val trickplayHeaders = environment.authorizationHeader?.let { mapOf("Authorization" to it) } ?: emptyMap()
    val playhead = s.position
    val total = s.totalDuration
    val widthPx = previewDecodeWidthPx

    val nativeOpener: (suspend () -> OriginPreviewSource?)? = if (useNative) {
      { environment.openOriginPreview(session.url, authHeaders, playhead, total, widthPx) }
    } else {
      null
    }
    val key = "${session.itemID}:${session.mediaSourceID}:${session.url}:$useTrickplay"
    if (useTrickplay) {
      scrubPreviews.openSources(
        key = key,
        primary = { environment.openTrickplayPreview(session, trickplayHeaders, playhead) },
        fallback = nativeOpener,
      )
    } else if (nativeOpener != null) {
      scrubPreviews.openSources(key = key, primary = nativeOpener, fallback = null)
    }
  }

  /** Reads the file's own chapters once per file, when the server sent none. */
  private fun ensureEmbeddedChapters() {
    val session = session ?: return
    if (session.chapters.isNotEmpty() || session.method != PlaybackMethod.directPlay) return
    if (!EmbeddedChapters.mayHaveChapters(session.container)) return
    val key = "${session.itemID}:${session.mediaSourceID}:${session.url}"
    if (embeddedChaptersKey == key) return
    embeddedChaptersKey = key
    embeddedChaptersTask?.cancel()
    val headers = if (downloadID == null) headers(session) else emptyMap()
    embeddedChaptersTask = viewModelScope.launch {
      val chapters = environment.readEmbeddedChapters(session.url, headers)
      if (closed || embeddedChaptersKey != key) return@launch
      // a single mark at the start is not a chapter list worth showing.
      embeddedChapters = if (chapters.size > 1) chapters else emptyList()
      publish()
    }
  }

  /**
   * Chapter images start once the scrub loader's file reader is open (so they
   * share it), or when the Chapters drawer opens. Not while buffering: the
   * reader would compete with playback for the connection.
   */
  private fun ensureChapterImages(s: PlayerEngineSnapshot) {
    val session = session ?: return
    if (session.method != PlaybackMethod.directPlay) return
    val list = state.value.chapters
    if (list.isEmpty() || list.all { it.imageURL != null }) return
    val shared = scrubPreviews.keyframeSource
    if (drawer != PlayerDrawer.chapters && (shared == null || s.isBuffering)) return
    val usesTrickplay = downloadID == null && preferences.preferTrickplay && session.trickplay != null
    val headers = if (downloadID == null) headers(session) else emptyMap()
    val total = s.totalDuration
    val widthPx = previewDecodeWidthPx
    chapterPreviews.load(
      key = "${session.itemID}:${session.mediaSourceID}:${session.url}",
      chapters = list,
      duration = total,
      playhead = s.position,
      shared = { scrubPreviews.keyframeSource },
      // with trickplay the scrub loader reads tiles, not the file, so chapters open their own reader.
      open = if (usesTrickplay) {
        { environment.openOriginPreview(session.url, headers, Double.NaN, total, widthPx) }
      } else {
        null
      },
    )
  }

  private fun ensureAutoChapters(s: PlayerEngineSnapshot) {
    val source = session ?: return
    val duration = source.durationSeconds ?: s.totalDuration
    if (!preferences.autoChapters || chapterTask != null || duration <= 0) return
    chapterTask = viewModelScope.launch {
      embeddedChaptersTask?.join()
      segmentTask?.join()
      if (closed || session !== source) return@launch
      val original = source.chapters.ifEmpty { embeddedChapters }
      val marks = runCatchingCancellable {
        environment.autoChapters(source, item, original, segments, duration)
      }.getOrNull() ?: return@launch
      if (isActive && !closed && session === source && marks.isNotEmpty()) {
        generated = marks
        publish()
      }
    }
  }

  private fun resetChapters() {
    chapterTask?.cancel()
    chapterTask = null
    generated = emptyList()
    chapterPreviews.close()
    embeddedChaptersTask?.cancel()
    embeddedChaptersTask = null
    embeddedChaptersKey = null
    embeddedChapters = emptyList()
  }

  fun beginScrub(time: Double) {
    recordInput()
    scrubbing = true
    scrubTime = time
    chromeVisible = true
    val s = snapshot
    _engine.value?.let { scrubPreviews.attach(it) }
    if (s.hasFirstFrame) ensureOriginPreview(s)
    scrubPreviews.request(time, duration = s.totalDuration)
    publish(s)
  }

  fun scrub(time: Double) {
    scrubTime = time
    val s = snapshot
    scrubPreviews.request(time, duration = s.totalDuration)
    publish(s)
  }

  /** Ends a scrub. A null time cancels it; otherwise the player seeks there. */
  fun endScrub(commit: Double?) {
    scrubPreviews.end()
    scrubbing = false
    scrubTime = null
    if (commit != null) seek(commit)
    bumpAutoHide()
    publish()
  }

  // MARK: Version

  /** The version playing now, when the item has several. */
  private val currentVersion: PlayerContinuationMath.Version?
    get() {
      val session = session ?: return null
      if (session.versions.size <= 1) return null
      val version = session.versions.firstOrNull { it.id == session.mediaSourceID } ?: return null
      return PlayerContinuationMath.Version(version.id, version.title, version.technicalLine)
    }

  /**
   * Plays the version that matches the last episode's, by name or
   * technical line, when the preload has not matched it already.
   */
  private suspend fun resolveVersion() {
    val prepared = prepared ?: return
    val match = prepared.match ?: return
    if (mediaSourceID != null || prepared.versionResolved) return
    this.prepared = prepared.copy(versionResolved = true)
    val versions = runCatchingCancellable { environment.mediaVersions(item) }.getOrNull() ?: return
    mediaSourceID = PlayerContinuationMath.matchingVersion(match, versions.map(::version))
  }

  private fun version(version: MediaVersion): PlayerContinuationMath.Version =
    PlayerContinuationMath.Version(version.id, version.title, version.technicalLine)

  // MARK: Segments

  /** Starts the segment loader. Playback never waits for it. */
  private fun loadSegments(session: PlaybackSession) {
    segmentTask?.cancel()
    skipState = SkipSegmentState(session.startSeconds)
    val duration = session.durationSeconds ?: 0.0
    environment.debugFakeSegments(duration)?.let { fake ->
      segments = SkipSegmentPlan.merge(jellyfin = fake, online = emptyList(), duration = duration)
      return
    }
    prepared?.segments?.let {
      segments = it
      return
    }
    val values = preferences
    segmentTask = viewModelScope.launch {
      runCatchingCancellable {
        environment.segments(item, session, values).collect { plan ->
          if (plan != segments) {
            segments = plan
            publish()
          }
        }
      }
    }
  }

  /**
   * Auto-skips a segment playback just crossed, and keeps the pill on the
   * segment under the playhead.
   */
  private fun updateSkipPrompt(engine: PlayerEngine, s: PlayerEngineSnapshot, now: Double) {
    val time = effectiveTime(s)
    val actions = preferences.actions
    if (!scrubbing) {
      val crossed = skipState.autoSkip(advancingTo = time, segments = segments, actions = actions)
      if (crossed != null) {
        if (nextEpisode != null && SkipSegmentPlan.creditsReachEnd(crossed, s.duration)) {
          // skipping credits that run to the end is moving on. with
          // autoplay off, the up next card offers it instead.
          requestAutomaticAdvance()
          return
        }
        engineSeek(crossed.end)
        _events.tryEmit(PlayerEvent.SelectionHaptic)
        undoUntil = now + PlayerContinuationMath.undoWindow
        showPrompt(SkipPrompt(crossed, undo = true), now)
        _events.tryEmit(PlayerEvent.SegmentSkipped(crossed.kind))
        return
      }
    }

    val until = undoUntil
    if (until != null && skipPrompt?.undo == true) {
      if (now < until) return
      undoUntil = null
    }

    val active = skipState.active(time = time, segments = pillSegments(s.duration), actions = actions)
    if (active != null) {
      val current = skipPrompt
      if (current != null && !current.undo && current.segment.kind == active.kind &&
        current.segment.start < active.end && active.start < current.segment.end
      ) {
        // the same segment, perhaps with new edges from a re-merge.
        if (current.segment != active) skipPrompt = SkipPrompt(active, undo = false)
        skipPromptActive = true
      } else {
        showPrompt(SkipPrompt(active, undo = false), now)
        if (!upNextVisible(s)) _events.tryEmit(PlayerEvent.SkipAvailable(active.kind))
      }
    } else if (skipPromptActive) {
      skipPromptActive = false
    }

    skipPromptHolding = skipPromptActive &&
      (environment.screenReaderRunning || now - skipShownAt < PlayerContinuationMath.skipPillHold)
  }

  private fun showPrompt(prompt: SkipPrompt, now: Double) {
    skipShownAt = now
    skipPrompt = prompt
    skipPromptActive = true
    skipPromptHolding = true
  }

  /** The pill's action: skip the segment, or take an auto-skip back. */
  fun activateSkipPrompt() {
    val prompt = skipPrompt ?: return
    if (!skipPromptActive) return
    bumpAutoHide()
    if (prompt.undo) {
      // the segment is offered again and only asks from now on.
      skipState.undoSkip(prompt.segment)
      undoUntil = null
      engineSeek(prompt.segment.start)
      skipShownAt = environment.now()
      skipPrompt = SkipPrompt(prompt.segment, undo = false)
    } else if (nextEpisode != null && SkipSegmentPlan.creditsReachEnd(prompt.segment, snapshot.totalDuration)) {
      playNext()
    } else {
      // marked before the seek: late position updates can land a few
      // frames before the segment's end.
      skipState.markSkipped(prompt.segment)
      engineSeek(prompt.segment.end)
      skipPromptActive = false
    }
    publish()
  }

  // MARK: Next episode

  /** Looks up the next episode and the server's autoplay setting. */
  private fun startContinuation() {
    if (item.kind != MediaKind.episode || !environment.hasService) return
    continuationTask = viewModelScope.launch {
      val next = coroutineScope {
        val nextRequest = async { runCatchingCancellable { environment.nextEpisode(item) }.getOrNull() }
        if (run.autoplay == null) {
          run.autoplay = runCatchingCancellable { environment.nextEpisodeAutoplay() }.getOrNull() ?: true
        }
        nextRequest.await()
      }
      if (closed) return@launch
      autoplay = run.autoplay ?: true
      nextEpisode = next
      publish()
    }
  }

  /** The Up Next card: when it shows, its countdown, and the end of the file. */
  private fun updateUpNext(s: PlayerEngineSnapshot) {
    val next = nextEpisode ?: return
    val duration = s.duration
    if (duration <= 0) return
    val position = effectiveTime(s)
    val cardTime = SkipSegmentPlan.upNextTime(segments, duration)

    if (preloadTask == null && cardTime != null &&
      PlayerContinuationMath.shouldPreloadNext(position = position, duration = duration, cardTime = cardTime)
    ) {
      preload(next)
    }

    if (s.ended) {
      when (upNext) {
        UpNextPhase.offered, UpNextPhase.hidden, UpNextPhase.dismissed -> {
          if (upNext == UpNextPhase.offered && countdown != null) {
            // the countdown ran into the end of the file.
            requestAutomaticAdvance()
            return
          }
          // at the real end a 5 s countdown runs once more.
          if (!endCountdownUsed) {
            endCountdownUsed = true
            showCard(UpNextPhase.ended, countdown = if (autoplay) SkipSegmentPlan.endCountdown else null)
          }
        }
        UpNextPhase.ended, UpNextPhase.stillWatching, UpNextPhase.advancing -> Unit
      }
    } else if (cardTime != null) {
      when (upNext) {
        UpNextPhase.hidden -> if (SkipSegmentPlan.offersUpNext(position, segments, duration)) {
          showCard(UpNextPhase.offered, countdown = if (autoplay) SkipSegmentPlan.countdownLength(remaining = duration - position) else null)
        }
        UpNextPhase.offered, UpNextPhase.dismissed, UpNextPhase.ended -> {
          // seeking back before the card hides it. it can come back.
          if (position < cardTime - 1) {
            upNext = UpNextPhase.hidden
            countdown = null
            endCountdownUsed = false
          }
        }
        UpNextPhase.stillWatching, UpNextPhase.advancing -> Unit
      }
    }

    val current = countdown ?: return
    val now = environment.now()
    val counting = upNext == UpNextPhase.ended || (upNext == UpNextPhase.offered && s.isPlaying)
    val running = autoplay && counting && drawer == null && !scrubbing && !environment.screenReaderRunning
    val updated = if (current.running == running) current else current.setting(running, now)
    countdown = updated
    if (updated.running && updated.remaining(now) <= 0) {
      countdown = null
      requestAutomaticAdvance()
    }
  }

  private fun showCard(phase: UpNextPhase, countdown: Double?) {
    upNext = phase
    this.countdown = countdown?.let { PlayerCountdown(total = it, remaining = it, anchor = environment.now(), running = false) }
    val next = nextEpisode
    if (next != null && drawer == null) _events.tryEmit(PlayerEvent.UpNext(next))
  }

  /**
   * Moves on without input: asks "Still watching?" first when the check
   * is due. Never with autoplay off or while TalkBack runs.
   */
  private fun requestAutomaticAdvance() {
    if (nextEpisode == null || closed || !autoplay || environment.screenReaderRunning) return
    if (upNext == UpNextPhase.advancing || upNext == UpNextPhase.stillWatching) return
    if (run.stillWatching.shouldPrompt()) {
      upNext = UpNextPhase.stillWatching
      countdown = null
      _events.tryEmit(PlayerEvent.StillWatchingPrompt)
      return
    }
    run.stillWatching.recordAutoAdvance()
    advance()
  }

  /** The Next episode button, the card's play button, and Continue. */
  fun playNext() {
    recordInput()
    advance()
  }

  /** "Watch credits" or "Cancel". */
  fun dismissUpNext() {
    recordInput()
    bumpAutoHide()
    upNext = UpNextPhase.dismissed
    countdown = null
    publish()
  }

  /** "Stop" at "Still watching?" closes the player. */
  fun stopWatching() {
    recordInput()
    onStop?.invoke()
  }

  private fun advance() {
    val next = nextEpisode ?: return
    if (closed || upNext == UpNextPhase.advancing) return
    upNext = UpNextPhase.advancing
    countdown = null
    var episode = preparedNext ?: PreparedEpisode(item = next)
    if (!episode.versionResolved) episode = episode.copy(match = currentVersion)
    publish()
    onAdvance?.invoke(this, episode)
  }

  /**
   * Loads the next episode's session, segments and artwork ahead of the
   * card.
   */
  private fun preload(next: MediaItem) {
    if (!environment.hasService) return
    val match = currentVersion
    val values = preferences
    val artwork = preloadArtwork(next)
    preloadTask = viewModelScope.launch {
      var episode = PreparedEpisode(item = next, match = match)
      if (match != null) {
        runCatchingCancellable { environment.mediaVersions(next) }.getOrNull()?.let { versions ->
          episode = episode.copy(mediaSourceID = PlayerContinuationMath.matchingVersion(match, versions.map(::version)))
        }
      }
      episode = episode.copy(versionResolved = true)
      val session = runCatchingCancellable {
        environment.playbackSession(next, PlaybackClient.aether, episode.mediaSourceID, values.streamingQuality)
      }.getOrNull()
      if (session != null) {
        environment.prefetchTrackPreferences()
        // the debrid link's first byte takes 2 to 3 s; spend it now.
        environment.warmNext(session, next.name)
        var plan: List<SkipSegment>? = null
        runCatchingCancellable { environment.segments(next, session, values).collect { plan = it } }
        episode = episode.copy(session = session, segments = plan)
      }
      runCatchingCancellable { environment.warmImages(artwork) }
      if (!isActive) return@launch
      preparedNext = episode
    }
  }

  /**
   * The images the next episode shows first: the loading backdrop and
   * wordmark, and the card's still.
   */
  private fun preloadArtwork(item: MediaItem): List<String> {
    val urls = stillSources(item).take(1).toMutableList()
    (item.backdrop ?: item.poster)?.let { environment.imageURL(it, 1920) }?.let { urls += it }
    item.logo?.let { environment.imageURL(it, 1200) }?.let { urls += it }
    return urls
  }

  /**
   * The episode's own still, then the show's backdrop. Episode items
   * carry the show's images, so the still is asked for by ID; Jellyfin
   * serves it without a tag.
   */
  fun stillSources(item: MediaItem): List<String> {
    if (!environment.hasService) return emptyList()
    val urls = mutableListOf<String>()
    if (item.kind == MediaKind.episode) {
      environment.imageURL(ImageRef(itemID = item.id, kind = ImageRef.Kind.primary, tag = ""), 480)?.let { urls += it }
    }
    (item.backdrop ?: item.poster)?.let { environment.imageURL(it, 480) }?.let { urls += it }
    return urls
  }

  companion object {
    /** Seconds one double tap or seek button moves. */
    const val SEEK_STEP: Double = 10.0

    /** Controls hide after this many seconds of uninterrupted playback. */
    const val AUTO_HIDE_DELAY: Double = 5.0

    /** Apple's default speeds, as `PlayerTimelineMath.speeds`. */
    val speeds: List<Double> = listOf(0.5, 1.0, 1.25, 1.5, 2.0)

    /** A seek target inside the file, never the last frame, as `PlayerTimelineMath.clampSeekTime`. */
    fun clampSeekTime(time: Double, duration: Double): Double? {
      if (!duration.isFinite() || duration <= 0 || !time.isFinite()) return null
      return min(max(0.0, duration - 0.1), max(0.0, time))
    }
  }
}
