package app.navigator.player

import app.navigator.core.HapticFeedback
import app.navigator.core.JellyfinService
import app.navigator.core.LiveChannel
import app.navigator.core.LiveEdge
import app.navigator.core.LiveGame
import app.navigator.core.LiveGuideTimeline
import app.navigator.core.LiveLineup
import app.navigator.core.LivePlayback
import app.navigator.core.LiveProgram
import app.navigator.core.LiveRecovery
import app.navigator.core.LiveRewind
import app.navigator.core.LiveStream
import app.navigator.core.LiveTVModel
import app.navigator.core.PlayerVideoFacts
import app.navigator.core.PlaybackClient
import app.navigator.core.closeLive
import app.navigator.core.feedName
import app.navigator.core.gameVersions
import app.navigator.core.livePlayback
import app.navigator.core.livePrograms
import app.navigator.core.runCatchingCancellable
import app.navigator.core.station
import app.navigator.core.player.PlayerTimelineMath
import app.navigator.core.player.PlayerVideoFit
import java.io.IOException
import java.time.Instant
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A channel to watch, and the list it was opened from for channel up and down. */
data class LiveRequest(val channel: LiveChannel, val lineup: List<LiveChannel>)

/** The server calls the live player makes, so JVM tests can stand in for them. */
interface LivePlayerSource {
  suspend fun playback(channelID: String): LivePlayback

  suspend fun programs(channels: List<LiveChannel>, from: Instant, to: Instant): List<LiveProgram>

  /** Gives the server's tuner back. */
  suspend fun close(playback: LivePlayback)
}

class JellyfinLivePlayerSource(private val service: JellyfinService, private val live: LiveTVModel? = null) : LivePlayerSource {
  override suspend fun playback(channelID: String): LivePlayback = service.livePlayback(channelID, PlaybackClient.aether)

  // the guide data of the settings choice, as on the lists, when the model has it.
  override suspend fun programs(channels: List<LiveChannel>, from: Instant, to: Instant): List<LiveProgram> =
    live?.source?.liveProgramsFor(channels, from, to) ?: service.livePrograms(channels.map { it.id }, from, to)

  override suspend fun close(playback: LivePlayback) = service.closeLive(playback)
}

/** The side panels of the live player. */
enum class LiveDrawer {
  /** "Audio & subtitles". */
  tracks,

  /** "Channels". */
  channels,

  // parity: browse.live-versions
  /** "Versions". */
  versions,
}

/** What the live player's views draw. One value, so a tick that changes nothing redraws nothing. */
data class LivePlayerState(
  /** The channel on screen. */
  val channel: LiveChannel,
  // parity: search.live-games
  /** What the viewer opened, as it is in the list: a channel, or a game with every channel that has it. */
  val place: LiveChannel = channel,
  /** What is on in the picture on screen. */
  val program: LiveProgram? = null,
  /** The schedule has said what is on, or that nothing is. */
  val knowsProgram: Boolean = false,
  /** How much of [program] has run, from 0 to 1, in steps a gauge can show. */
  val progress: Float = 0f,
  /** How much of [program] has been broadcast. More than [progress] when the viewer went back. */
  val broadcast: Float = 0f,
  /** How far back the viewer can go, or null when the channel cannot. */
  val rewind: LiveRewind? = null,
  /** This channel has shown a picture. Stays true while it reconnects. */
  val firstFrame: Boolean = false,
  val failed: Boolean = false,
  /** The channel takes long to show its first picture, so the viewer hears about it. */
  val slow: Boolean = false,
  /** The last channel's picture is still on the surface. It stays, dimmed, until the next one shows. */
  val holdsPicture: Boolean = false,
  val reconnecting: Boolean = false,
  val chromeVisible: Boolean = true,
  /** The screen has the shape it keeps. A phone turns when the player opens, and the controls would turn with it. */
  val isSettled: Boolean = false,
  /** The viewer closed the player, and it is on its way out. */
  val isClosing: Boolean = false,
  val seekFeedback: SeekFeedback? = null,
  /** Behind the broadcast, so there is a way back to offer. */
  val isBehind: Boolean = false,
  val canGoBack: Boolean = false,
  val isPlaying: Boolean = false,
  val isBuffering: Boolean = false,
  val videoFit: PlayerVideoFit = PlayerVideoFit.fit,
  val videoFacts: PlayerVideoFacts? = null,
  /** The channel's tracks, in the drawer's order. */
  val audioTracks: List<PlayerTrackRow> = emptyList(),
  val subtitleTracks: List<PlayerTrackRow> = emptyList(),
  val selectedAudioTrackID: Int? = null,
  val selectedSubtitleTrackID: Int? = null,
  /** The open side panel. */
  val drawer: LiveDrawer? = null,
  // parity: browse.live-versions
  /** The server's channels that show this one, best first. For a game on several channels, one of each. */
  val versions: List<LiveChannel> = emptyList(),
  /** The one that plays. */
  val versionID: String = channel.id,
  /** The versions that a check the viewer asked for has not reached. */
  val unchecked: Set<String> = emptySet(),
) {
  /** The picture is up, so the controls that act on it make sense. */
  val live: Boolean get() = firstFrame && !failed
  val loading: Boolean get() = !firstFrame && !failed
  val controlsVisible: Boolean get() = isSettled && (!firstFrame || failed || chromeVisible)

  /** The game, when there is more than one channel to watch it on. */
  val game: LiveGame? get() = place.game?.takeIf { it.isOnSeveral }

  /** "Pistons at Lakers", while the game is on. */
  // each channel has another name for it, and the title must not change with the channel.
  val gameTitle: String? get() = place.game?.takeIf { game -> program?.let(game::isShown) ?: true }?.title

  /** The channel of the game that a version is of. */
  fun channelOf(version: LiveChannel): LiveChannel =
    game?.channels?.firstOrNull { station -> station.versions.any { it.id == version.id } } ?: channel
}

// a model of its own, not a mode of `PlayerModel`: a channel has no resume
// point, length, chapters, segments, next episode or progress reports, and
// those are most of that model.
/**
 * One live TV session: the channel on screen, the engine that plays it, and
 * the way back when the channel breaks. Port of `LivePlayerModel.swift`.
 * Every call happens on the main thread.
 *
 * [scope] ends with the player; [backgroundScope] outlives it, so the
 * server's tuner is given back after the player closes.
 */
class LivePlayerModel(
  request: LiveRequest,
  private val source: LivePlayerSource?,
  private val scope: CoroutineScope,
  private val backgroundScope: CoroutineScope,
  private val makeEngine: () -> PlayerEngine,
  private val uptime: () -> Double,
  private val clock: () -> Instant = Instant::now,
  /** TalkBack is on, so the controls never hide by themselves. */
  private val screenReaderRunning: () -> Boolean = { false },
  private val artwork: (LiveChannel) -> String? = { null },
  /** Whether the viewer wants subtitles on TV, and where a new choice is kept. */
  private var wantsSubtitles: Boolean = false,
  private val onSubtitlesChange: (Boolean) -> Unit = {},
  // parity: browse.live-versions
  /** The model that knows a channel's versions and what they look like. */
  val live: LiveTVModel? = null,
  /** Reads the picture of a stream without playing it. */
  private val measureStream: suspend (LiveStream) -> PlayerVideoFacts? = { null },
  /** Whether the app may look at other versions by itself. */
  private val checksVersions: Boolean = true,
  /** The network is not cellular and the data saver is off, so a look at other streams is cheap. */
  private val mayMeasureAfterClose: () -> Boolean = { false },
  /** Copies the picture on screen. It runs before that picture's stream ends, and the next one waits for it. */
  private val keepPicture: suspend () -> Unit = {},
) {
  val lineup = LiveLineup(request.lineup, source?.let { it::programs })

  // the first frame has the program already, or the channel's name would be the title for a moment.
  private val _state = MutableStateFlow(
    LivePlayerState(channel = request.channel.station, place = request.channel, program = known(request.channel.station)),
  )
  val state: StateFlow<LivePlayerState> = _state.asStateFlow()

  /**
   * The screen has the shape it keeps. The engine waits for this, since its
   * set-up drops frames and a phone may still be turning.
   */
  var isSettled: Boolean
    get() = _state.value.isSettled
    set(value) = _state.update { it.copy(isSettled = value) }

  private val _engine = MutableStateFlow<PlayerEngine?>(null)
  val engine: StateFlow<PlayerEngine?> = _engine.asStateFlow()

  private val _haptics = MutableSharedFlow<HapticFeedback>(extraBufferCapacity = 4)
  val haptics: SharedFlow<HapticFeedback> = _haptics.asSharedFlow()

  private var schedule: List<LiveProgram> = emptyList()
  private var playback: LivePlayback? = null
  private var streamIndex = 0
  private var openJob: Job? = null
  private var loadJob: Job? = null
  private var waitJob: Job? = null
  private var scheduleJob: Job? = null
  private var loop: Job? = null
  private var feedbackJob: Job? = null
  private var lastInteraction = uptime()
  private var recovery = LiveRecovery()
  private var edge = LiveEdge()
  private var stalledSince: Double? = null

  // parity: browse.live-versions
  /** The versions of this channel that did not play. */
  private var broken = emptySet<String>()

  /** The version the viewer chose from the list, until it shows a picture. */
  private var choice: String? = null
  private var versionsJob: Job? = null

  // a new channel and a reconnect both bring new tracks, so the choice is kept as what it was, not as an ID.
  private var audioChoice: PlayerTrack? = null
  private var subtitleChoice: PlayerTrack? = null
  private var audioSource: List<PlayerTrack> = emptyList()
  private var subtitleSource: List<PlayerTrack> = emptyList()

  /** When the stream on screen showed its first picture. */
  private var shownAt = 0.0

  /** The video surface has a picture that no copy was made of yet. */
  private var pictureUp = false
  private var closed = false

  private val channel: LiveChannel get() = _state.value.channel
  private val versionID: String get() = _state.value.versionID

  /** What the app already knows is on a channel now. */
  private fun known(channel: LiveChannel): LiveProgram? =
    lineup.program(on = channel.id, at = clock()) ?: channel.current?.takeIf { it.isAiring(clock()) }

  /** The channel [step] places away in the list the player opened from. */
  fun neighbor(step: Int): LiveChannel? = lineup.neighbor(of = _state.value.place.id, step = step)

  // MARK: Opening

  fun start() {
    if (closed || loop != null) return
    tune(_state.value.place)
    loop = scope.launch {
      while (isActive) {
        tick()
        delay(TICK_MILLIS)
      }
    }
  }

  /** Changes the channel in place. */
  fun tune(next: LiveChannel) {
    if (closed || _state.value.isClosing) return
    val station = next.station
    val isOnSeveral = next.game?.isOnSeveral == true
    val versions = if (isOnSeveral) next.gameVersions { live?.chosenVersion(it) } else station.bestFirst
    broken = emptySet()
    choice = null
    _state.update {
      it.copy(
        channel = station,
        place = next,
        versions = versions,
        versionID = (if (isOnSeveral) null else live?.chosenVersion(station)) ?: versions[0].id,
        // the list can be hours old by now, and an old program must not name the new channel.
        program = known(station), knowsProgram = false,
        firstFrame = false, isBehind = false, canGoBack = false, videoFacts = null,
        rewind = null, drawer = null, unchecked = emptySet(),
        // several quick changes keep the first picture. a slow channel's has faded out, and must not come back.
        holdsPicture = it.live || (it.holdsPicture && !it.slow),
      )
    }
    audioChoice = null
    schedule = emptyList()
    recovery = LiveRecovery()
    streamIndex = 0
    versionsJob?.cancel()
    if (!isOnSeveral) findVersions()
    loadSchedule()
    open()
  }

  // parity: browse.live-versions
  /** Looks for the copies that the list this channel came from does not have. */
  private fun findVersions() {
    versionsJob?.cancel()
    val live = live ?: return
    val asked = channel
    versionsJob = scope.launch {
      val found = runCatchingCancellable { live.versions(asked) }.getOrNull() ?: return@launch
      if (found.isEmpty() || channel.id != asked.id) return@launch
      _state.update { it.copy(versions = found) }
      measureVersions()
    }
  }

  /** Changes to another version of the channel, and closes the list. */
  fun selectVersion(version: LiveChannel) {
    closeDrawer()
    if (version.id == versionID) {
      if (_state.value.failed) retry()
      return
    }
    // a channel for one game says nothing about the channel's versions.
    choice = if (_state.value.game == null) version.id else null
    broken = emptySet()
    change(version.id)
  }

  private fun change(id: String) {
    if (closed || _state.value.isClosing) return
    audioChoice = null
    recovery = LiveRecovery()
    streamIndex = 0
    val station = _state.value.versions.firstOrNull { it.id == id }?.let(_state.value::channelOf) ?: channel
    val moves = station.id != channel.id
    _state.update {
      val next = it.copy(versionID = id, firstFrame = false, holdsPicture = it.live || (it.holdsPicture && !it.slow))
      if (moves) next.copy(channel = station, program = known(station), knowsProgram = false) else next
    }
    if (moves) {
      schedule = emptyList()
      loadSchedule()
    }
    open()
  }

  fun retry() {
    if (closed || _state.value.isClosing) return
    recovery = LiveRecovery()
    streamIndex = 0
    broken = emptySet()
    // a channel that played before starts over, with its loading state.
    _state.update { it.copy(firstFrame = false, holdsPicture = false) }
    pictureUp = false
    open()
  }

  private fun open() {
    openJob?.cancel()
    stalledSince = null
    _state.update { it.copy(failed = false, reconnecting = false, slow = false) }
    waitJob?.cancel()
    waitJob = scope.launch {
      delay(SLOW_AFTER_MILLIS)
      if (_state.value.loading) _state.update { it.copy(slow = true) }
    }
    // the old channel goes quiet at once. a load still on its way would start it again.
    loadJob?.cancel()
    _engine.value?.pause()
    openJob = scope.launch {
      // copied while its stream still holds it.
      if (pictureUp) {
        runCatchingCancellable { keepPicture() }
        pictureUp = false
      }
      // the provider gets its connection back before the next one opens: many plans allow only one.
      _engine.value?.unload()
      release()
      live?.stopMeasuring()
      play()
    }
  }

  /** Tries the channel's streams in turn until one shows a picture. */
  private suspend fun play() {
    val source = source ?: return fail()
    if (playback == null) {
      // the lookup opens a tuner. it runs to its end even when the viewer moves on, so the tuner can be given back.
      val found = withContext(NonCancellable) { runCatchingCancellable { source.playback(versionID) }.getOrNull() }
      if (!currentCoroutineContext().isActive || closed) {
        if (found != null) backgroundScope.launch { runCatchingCancellable { source.close(found) } }
        currentCoroutineContext().ensureActive()
        return
      }
      if (found == null) return missed()
      playback = found
    }
    // the server answers while a phone turns. the engine waits: its set-up would drop the turn's frames.
    _state.first { it.isSettled }
    val streams = playback?.streams.orEmpty().inPlayOrder()
    for (index in streamIndex until streams.size) {
      if (show(streams[index])) {
        streamIndex = index
        return
      }
      currentCoroutineContext().ensureActive()
      if (closed) return
    }
    missed()
  }

  /** No stream showed a picture. A channel that played before gets the rest of its tries first. */
  private fun missed() {
    if (closed) return
    if (!_state.value.reconnecting) return giveUp()
    // the stream that worked last may be the one that broke.
    streamIndex = 0
    reconnect(uptime())
  }

  // parity: browse.live-versions
  /**
   * This version does not play. The copies share one row, so the next one
   * gets its turn before the viewer hears that the channel does not open.
   */
  private fun giveUp() {
    if (closed) return
    broken = broken + versionID
    live?.note(opened = false, versionID)
    openJob?.cancel()
    openJob = scope.launch {
      // a channel from a rail has its other versions only after this.
      versionsJob?.join()
      val next = _state.value.versions.firstOrNull { it.id !in broken }
      if (broken.size >= VERSION_TRIES || next == null) return@launch fail()
      choice = null
      if (_state.value.drawer == LiveDrawer.tracks) _state.update { it.copy(drawer = null) }
      change(next.id)
    }
  }

  /** Loads a stream and waits for its first picture. */
  private suspend fun show(stream: LiveStream): Boolean {
    val engine = _engine.value ?: makeEngine().also {
      it.setVideoFit(_state.value.videoFit)
      _engine.value = it
    }
    // a new load starts at live.
    edge = LiveEdge()
    _state.update { it.copy(isBehind = false, canGoBack = false, rewind = null) }
    val game = _state.value.gameTitle
    val title = game ?: _state.value.program?.name
    val request = PlayerLoadRequest(
      url = stream.url,
      headers = stream.headers,
      nowPlaying = PlayerNowPlaying(
        title = title ?: channel.name,
        subtitle = if (title == null) null else if (game == null) channel.name else channel.feedName,
        artwork = artwork(channel),
      ),
      isLive = true,
    )
    val started = uptime()
    // an open that never answers must not hold up the next stream.
    var began = false
    var failed = false
    val load = scope.launch {
      began = true
      if (runCatchingCancellable { engine.load(request) }.isFailure) failed = true
    }
    loadJob = load
    try {
      while (!closed) {
        val snapshot = engine.snapshot()
        // until the load begins, the engine still reports the last channel's picture.
        // and a picture that still buffers is a frozen one: the loading screen stays until it moves.
        if (began && snapshot.hasFirstFrame && !snapshot.isBuffering) {
          waitJob?.cancel()
          pictureUp = true
          _state.update { it.copy(firstFrame = true, reconnecting = false, slow = false, holdsPicture = false) }
          live?.note(opened = true, versionID)
          shownAt = uptime()
          recovery.played(shownAt)
          choice?.let { chosen -> live?.choose(chosen, of = channel) }
          choice = null
          measureVersions()
          bumpAutoHide()
          sync(snapshot)
          return true
        }
        if (failed || (began && (snapshot.failed || snapshot.liveBroken)) || uptime() - started > FIRST_FRAME_TIMEOUT) break
        delay(POLL_MILLIS)
      }
    } catch (error: Throwable) {
      load.cancel()
      throw error
    }
    load.cancel()
    if (!closed) engine.unload()
    return false
  }

  private fun fail() {
    if (closed) return
    waitJob?.cancel()
    _state.update {
      it.copy(
        reconnecting = false, failed = true, slow = false, holdsPicture = false,
        // the tracks went with the channel. the lists are the way to another channel or version, so they stay.
        drawer = it.drawer.takeIf { drawer -> drawer != LiveDrawer.tracks },
      )
    }
    pictureUp = false
    _engine.value?.unload()
    release()
  }

  /** Gives the server's tuner back. */
  private fun release() {
    val held = playback ?: return
    val source = source ?: return
    playback = null
    backgroundScope.launch { runCatchingCancellable { source.close(held) } }
  }

  /** The sound goes at once. The picture stays until the player has faded out, and [close] ends the session. */
  fun leave() {
    if (closed || _state.value.isClosing) return
    _state.update { it.copy(isClosing = true) }
    openJob?.cancel()
    // the engine plays when a load ends, so one that still runs ends here.
    loadJob?.cancel()
    waitJob?.cancel()
    _engine.value?.pause()
  }

  fun close() {
    if (closed) return
    closed = true
    loop?.cancel()
    openJob?.cancel()
    waitJob?.cancel()
    scheduleJob?.cancel()
    feedbackJob?.cancel()
    versionsJob?.cancel()
    _engine.value?.stop()
    _engine.value = null
    release()
    // the versions of the same provider had to wait until now.
    if (!_state.value.failed) measureAfterClose()
  }

  // MARK: Schedule

  private fun loadSchedule() {
    scheduleJob?.cancel()
    val source = source ?: return
    val asked = channel
    scheduleJob = scope.launch {
      // a server that opens a channel can be too busy to answer the first time.
      for (wait in SCHEDULE_TRIES) {
        delay(wait)
        val now = clock()
        val found = runCatchingCancellable {
          source.programs(listOf(asked), now.minusSeconds(1800), now.plusSeconds(LiveGuideTimeline.chunk.toLong()))
        }.getOrNull() ?: continue
        schedule = found
        updateProgram()
        _state.update { it.copy(knowsProgram = true) }
        return@launch
      }
      // no answer is no schedule, and a title that stays empty looks broken.
      _state.update { it.copy(knowsProgram = true) }
    }
  }

  /** The broadcast time of the picture on screen. */
  private fun playhead(): Instant {
    val behind = if (_state.value.isBehind) _engine.value?.snapshot()?.secondsBehindLive ?: 0.0 else 0.0
    return clock().minusMillis((behind * 1000).toLong())
  }

  private fun updateProgram() {
    // the program of the picture on screen, not of the clock: a viewer
    // ten minutes behind is still watching the last one.
    val playhead = playhead()
    var program = _state.value.program
    if (program?.isAiring(playhead) != true || program.channelID != channel.id) {
      val next = schedule.firstOrNull { it.isAiring(playhead) }
      if (next != null || program?.isAiring(playhead) != true) program = next
      // the last one known has ended; ask for more.
      val last = schedule.lastOrNull()
      if (next == null && last != null && last.end < playhead) {
        schedule = emptyList()
        loadSchedule()
      }
    }
    // a thousandth is less than a pixel of the gauge.
    fun share(time: Instant): Float = program?.progress(time)?.let { Math.round(it * 1000) / 1000f } ?: 0f
    _state.update { it.copy(program = program, progress = share(playhead), broadcast = share(clock())) }
  }

  // MARK: Clock and recovery

  private fun tick() {
    updateProgram()
    val state = _state.value
    val engine = _engine.value ?: return
    if (!state.firstFrame || state.failed || state.reconnecting || state.isClosing) return
    val now = uptime()
    val snapshot = engine.snapshot()
    snapshot.videoFacts?.let { facts -> live?.remember(facts, of = versionID) }

    if (snapshot.isBuffering) {
      stalledSince = stalledSince ?: now
    } else {
      stalledSince = null
      edge.update(distance = snapshot.secondsBehindLive, playing = snapshot.isPlaying, buffering = false, at = now)
      if (snapshot.isPlaying) recovery.played(now)
    }
    sync(snapshot)
    val stalled = stalledSince?.let { now - it > STALL_TIMEOUT } ?: false
    if (snapshot.failed || snapshot.ended || snapshot.liveBroken || stalled) {
      // some providers close a plain stream every 20 seconds and serve the same channel's playlist
      // without a gap. a jump in the stream's clock is no such fault.
      val streams = playback?.streams?.size ?: 0
      if (!snapshot.liveBroken && now - shownAt < STEADY && streams > 1) streamIndex = (streamIndex + 1) % streams
      reconnect(now)
      return
    }
    if (state.chromeVisible && state.drawer == null && snapshot.isPlaying && !snapshot.isBuffering && now - lastInteraction >= AUTO_HIDE && !screenReaderRunning()) {
      setChrome(false)
    }
  }

  private fun sync(snapshot: PlayerEngineSnapshot) {
    applyTracks(snapshot)
    _state.update {
      it.copy(
        rewind = LiveRewind.of(snapshot.liveRange, snapshot.position, snapshot.secondsBehindLive, edge.isBehind, clock()),
        // most ticks bring the same tracks; sorting them again would be waste.
        audioTracks = if (snapshot.audioTracks == audioSource) it.audioTracks else snapshot.audioTracks.rows(),
        subtitleTracks = if (snapshot.subtitleTracks == subtitleSource) it.subtitleTracks else snapshot.subtitleTracks.rows(),
        selectedAudioTrackID = snapshot.selectedAudioTrackID,
        selectedSubtitleTrackID = snapshot.selectedSubtitleTrackID,
        // the player stops as it leaves, and its pause button must not flip on the way out.
        isPlaying = if (it.isClosing) it.isPlaying else snapshot.isPlaying,
        isBuffering = snapshot.isBuffering,
        isBehind = edge.isBehind,
        canGoBack = snapshot.liveRange?.let { range -> snapshot.position - range.start > 3 } ?: false,
        videoFit = snapshot.videoFit,
        videoFacts = facts(snapshot) ?: it.videoFacts,
      )
    }
    audioSource = snapshot.audioTracks
    subtitleSource = snapshot.subtitleTracks
  }

  // parity: browse.live-versions
  /** What the picture on screen is. A count of its frames beats what the stream says. */
  private fun facts(snapshot: PlayerEngineSnapshot): PlayerVideoFacts? {
    val facts = snapshot.videoFacts ?: return null
    return live?.picture(of = versionID)?.updated(facts) ?: facts
  }

  /** Gives new tracks the viewer's choices. Captions appear some seconds into a channel. */
  private fun applyTracks(snapshot: PlayerEngineSnapshot) {
    val engine = _engine.value ?: return
    if (wantsSubtitles && snapshot.selectedSubtitleTrackID == null) {
      val track = snapshot.subtitleTracks.like(subtitleChoice) ?: snapshot.subtitleTracks.rows().firstOrNull()?.track
      if (track != null) engine.selectSubtitleTrack(track.id)
    }
    if (audioChoice != null && snapshot.audioTracks != audioSource) {
      val track = snapshot.audioTracks.like(audioChoice)
      if (track != null && track.id != snapshot.selectedAudioTrackID) engine.selectAudioTrack(track.id)
    }
  }

  private fun List<PlayerTrack>.like(choice: PlayerTrack?): PlayerTrack? {
    if (choice == null) return null
    return firstOrNull { it.copy(id = choice.id) == choice } ?: choice.language?.let { language -> firstOrNull { it.language == language } }
  }

  private fun sync() {
    _engine.value?.let { sync(it.snapshot()) }
  }

  /**
   * The channel broke: opens it again, a little later each time, and says
   * so when it does not come back.
   */
  private fun reconnect(now: Double) {
    _state.update { it.copy(reconnecting = true) }
    stalledSince = null
    openJob?.cancel()
    val wait = recovery.next(now) ?: return giveUp()
    openJob = scope.launch {
      delay((wait * 1000).toLong())
      // a new look-up: a server can hand out addresses that work once.
      release()
      play()
    }
  }

  // MARK: Interaction

  fun bumpAutoHide() {
    lastInteraction = uptime()
  }

  private fun setChrome(visible: Boolean) {
    _state.update { it.copy(chromeVisible = visible) }
  }

  /** TalkBack reached a hidden control. */
  fun showChrome() {
    setChrome(true)
    bumpAutoHide()
  }

  fun surfaceTap() {
    val state = _state.value
    if (!state.live) return
    setChrome(!state.chromeVisible)
    bumpAutoHide()
  }

  fun surfaceDoubleTap(x: Double, width: Double) {
    if (!_state.value.live) return
    when (PlayerTimelineMath.doubleTapZone(x = x, width = width)) {
      PlayerTimelineMath.TapZone.backward -> if (seek(-PlayerTimelineMath.seekStep)) _haptics.tryEmit(HapticFeedback.selection)
      PlayerTimelineMath.TapZone.forward -> if (seek(PlayerTimelineMath.seekStep)) _haptics.tryEmit(HapticFeedback.selection)
      else -> {
        _haptics.tryEmit(HapticFeedback.impact)
        togglePlay()
      }
    }
  }

  fun togglePlay() {
    if (_state.value.isClosing) return
    val engine = _engine.value ?: return
    if (engine.snapshot().isPlaying) engine.pause() else engine.play()
    setChrome(true)
    bumpAutoHide()
    sync()
  }

  fun play(playing: Boolean) {
    if (playing && _state.value.isClosing) return
    val engine = _engine.value ?: return
    if (playing) engine.play() else engine.pause()
    sync()
  }

  /** Moves inside what the viewer has watched. False when there is no room. */
  fun seek(delta: Double): Boolean {
    val engine = _engine.value ?: return false
    val state = _state.value
    val snapshot = engine.snapshot()
    val range = snapshot.liveRange ?: return false
    if (if (delta < 0) !state.canGoBack else !state.isBehind) return false
    bumpAutoHide()
    if (delta > 0 && edge.reachesLive(delta)) {
      goLive()
    } else {
      if (delta < 0) edge.jumpedBack()
      engine.seek(max(range.start, snapshot.position + delta))
      sync()
    }
    flashSeekFeedback(forward = delta > 0)
    return true
  }

  fun goLive() {
    if (_state.value.isClosing) return
    val engine = _engine.value ?: return
    bumpAutoHide()
    edge.returnedToLive()
    engine.seekToLive()
    // back to live from a pause means watching it.
    if (!engine.snapshot().isPlaying) engine.play()
    sync()
  }

  fun cycleVideoFit() {
    val engine = _engine.value ?: return
    val fits = PlayerVideoFit.entries
    engine.setVideoFit(fits[(engine.snapshot().videoFit.ordinal + 1) % fits.size])
    bumpAutoHide()
    sync()
  }

  // MARK: Drawers

  fun openDrawer(drawer: LiveDrawer) {
    // a channel that loads has no tracks yet, but the viewer can always choose another channel.
    if (drawer == LiveDrawer.tracks && !_state.value.live) return
    _state.update { it.copy(drawer = drawer) }
    bumpAutoHide()
    if (drawer == LiveDrawer.versions) measureVersions()
  }

  // parity: browse.live-versions
  /** Looks at every version again because the viewer asked for it. */
  fun checkVersions() {
    val state = _state.value
    // a check needs a channel that plays, or one that gave up.
    if (live == null || live.isChecking.value || state.loading) return
    // the player already says what the one on screen looks like.
    val again = state.versions.map { it.id }.toSet() - if (state.failed) emptySet() else setOf(versionID)
    _state.update { it.copy(unchecked = again) }
    look(state.versions, playing = if (state.failed) null else true, again = again)
  }

  /** Learns what the versions look like while their list is open. */
  private fun measureVersions() {
    val state = _state.value
    if (state.drawer != LiveDrawer.versions || !state.firstFrame || !checksVersions || live?.isChecking?.value != false) return
    // a final can be on forty channels, and each look opens a stream.
    look(state.versions.take(MOST_CHECKS), playing = true)
  }

  /** Then the versions of the provider that played. The ones the viewer asked for get their look on any network. */
  private fun measureAfterClose() {
    val state = _state.value
    val all = state.game == null && checksVersions && mayMeasureAfterClose()
    if (!all && state.unchecked.isEmpty()) return
    val versions = if (all) state.versions else state.versions.filter { it.id in state.unchecked }
    look(versions, playing = false, again = state.unchecked)
  }

  /** [playing] is null when the channel did not open, so no provider is busy. */
  private fun look(versions: List<LiveChannel>, playing: Boolean?, again: Set<String> = emptySet()) {
    val source = source ?: return
    val own = _state.value.versions.firstOrNull { it.id == versionID }
    if (playing != null && own == null) return
    live?.measurePictures(of = versions, besides = own.takeIf { playing != null }, playing = playing ?: true, again = again) { version ->
      val opened = source.playback(version.id)
      try {
        // the server's own copy has another picture. a playlist takes two requests more than a plain stream.
        val streams = opened.streams.filter { !it.isConverted }
        val stream = streams.firstOrNull { !it.isPlaylist } ?: streams.firstOrNull() ?: throw IOException("no stream")
        measureStream(stream)
      } finally {
        // the tuner goes back even when nobody waits for the answer.
        withContext(NonCancellable) { runCatchingCancellable { source.close(opened) } }
        if (currentCoroutineContext().isActive) _state.update { it.copy(unchecked = it.unchecked - version.id) }
      }
    }
  }

  fun closeDrawer() {
    _state.update { it.copy(drawer = null) }
    bumpAutoHide()
  }

  /** Changes to a channel from the list, and closes the list, as a chapter does. */
  fun selectChannel(next: LiveChannel) {
    if (next.id != _state.value.place.id) return tune(next)
    closeDrawer()
    // the channel on screen needs no new start, unless it broke.
    if (_state.value.failed) retry()
  }

  // MARK: Tracks

  fun selectAudio(id: Int) {
    val engine = _engine.value ?: return
    audioChoice = engine.snapshot().audioTracks.firstOrNull { it.id == id } ?: return
    engine.selectAudioTrack(id)
    sync()
  }

  /** Null turns subtitles off. The choice holds for the channels after this one. */
  fun selectSubtitle(id: Int?) {
    val engine = _engine.value ?: return
    if (id != null) subtitleChoice = engine.snapshot().subtitleTracks.firstOrNull { it.id == id } ?: return
    wantsSubtitles = id != null
    onSubtitlesChange(wantsSubtitles)
    engine.selectSubtitleTrack(id)
    sync()
  }

  private fun flashSeekFeedback(forward: Boolean) {
    val step = PlayerTimelineMath.seekStep.toInt()
    val current = _state.value.seekFeedback
    val amount = if (current?.forward == forward) current.amount + step else step
    _state.update { it.copy(seekFeedback = SeekFeedback(forward, amount)) }
    feedbackJob?.cancel()
    feedbackJob = scope.launch {
      delay(FEEDBACK_MILLIS)
      _state.update { it.copy(seekFeedback = null) }
    }
  }

  companion object {
    /** A stream that shows nothing for this long loses its turn to the next one. In seconds. */
    internal const val FIRST_FRAME_TIMEOUT = 20.0

    /** Most channels show in 1 to 4 seconds. After this long, silence looks like a fault. */
    internal const val SLOW_AFTER_MILLIS = 5_000L

    /** A channel that buffers this long is broken, not slow. In seconds. */
    internal const val STALL_TIMEOUT = 20.0

    /** A stream that breaks sooner than this gives its turn to the channel's next one. In seconds. */
    internal const val STEADY = 120.0

    /** Versions of one channel to try before the viewer hears that it does not open. */
    internal const val VERSION_TRIES = 3

    /** Versions to look at without being asked. */
    internal const val MOST_CHECKS = 12
    private const val AUTO_HIDE = 5.0
    private const val TICK_MILLIS = 250L
    private const val POLL_MILLIS = 100L
    private const val FEEDBACK_MILLIS = 750L
    // at once, then 5 and 15 seconds after a failure.
    private val SCHEDULE_TRIES = longArrayOf(0L, 5_000L, 15_000L)
  }
}

/**
 * The plain stream before the playlist. The player records a plain stream as
 * it arrives, which gives half an hour to go back over. A provider's playlist
 * lists only the last few seconds.
 */
internal fun List<LiveStream>.inPlayOrder(): List<LiveStream> =
  sortedBy { it.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true) }
