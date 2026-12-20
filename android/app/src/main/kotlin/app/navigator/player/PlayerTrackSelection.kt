package app.navigator.player

import app.navigator.core.PlaybackClient
import app.navigator.core.PlaybackMethod
import app.navigator.core.PlaybackSession
import app.navigator.core.PlaybackStream
import app.navigator.core.RememberedTrackChoice
import app.navigator.core.RememberedTracks
import app.navigator.core.TrackOption
import app.navigator.core.TrackPreferenceStore
import app.navigator.core.TrackPreferences
import app.navigator.core.TrackSelection

// parity: player.remembered-tracks
/**
 * One engine load's initial selection and the indices to send back to
 * Jellyfin, ported from `PlayerTrackSelection.swift`. `now` is the model's
 * monotonic clock in seconds.
 */
class PlayerTrackSelection(private val now: () -> Double) {
  data class Report(
    val audio: Int? = null,
    val subtitle: Int? = null,
  )

  private inner class Pending(val id: Int?) {
    val until: Double = now() + 5

    fun waiting(actual: Int?): Boolean = id != actual && now() < until
  }

  private data class Mapping(val tracks: List<PlayerTrack>, val options: List<TrackOption>)

  private var preferences = TrackPreferences()
  private var store: TrackPreferenceStore? = null
  private var seriesID: String? = null
  private var remembered = RememberedTracks()
  private var audioPicked = false
  private var subtitlesPicked = false
  private var audioMapping: Mapping? = null
  private var subtitleMapping: Mapping? = null
  private var pendingAudio: Pending? = null
  private var pendingSubtitle: Pending? = null
  var ready: Boolean = false
  var lastReport: Report? = null

  fun reset(store: TrackPreferenceStore?, seriesID: String?, fresh: TrackPreferences?, carry: RememberedTracks? = null) {
    this.store = store
    if (fresh != null) store?.cache(fresh)
    preferences = fresh ?: store?.preferences ?: TrackPreferences()
    this.seriesID = seriesID
    var recalled = store?.remembered(seriesID) ?: RememberedTracks()
    if (carry != null) {
      recalled = recalled.copy(audio = carry.audio ?: recalled.audio, subtitle = carry.subtitle ?: recalled.subtitle)
    }
    remembered = recalled
    audioPicked = false
    subtitlesPicked = false
    audioMapping = null
    subtitleMapping = null
    pendingAudio = null
    pendingSubtitle = null
    ready = false
    lastReport = null
  }

  private fun mapped(engine: PlayerEngineSnapshot, session: PlaybackSession, kind: PlaybackStream.Kind): List<TrackOption> {
    val audio = kind == PlaybackStream.Kind.audio
    val tracks = if (audio) engine.audioTracks else engine.subtitleTracks
    val cached = if (audio) audioMapping else subtitleMapping
    if (cached != null && cached.tracks == tracks) return cached.options
    val streams = if (audio) session.audioStreams else session.subtitleStreams
    val sourceIndex = if (audio) session.trackDefaults?.audioIndex else session.trackDefaults?.subtitleIndex
    val options = TrackSelection.map(
      tracks.map { it.selectionOption },
      streams,
      transcodedIndex = if (session.method == PlaybackMethod.directPlay) null else sourceIndex,
    )
    if (audio) audioMapping = Mapping(tracks, options) else subtitleMapping = Mapping(tracks, options)
    return options
  }

  fun apply(engine: PlayerEngine, session: PlaybackSession) {
    var state = engine.snapshot()
    if (!ready || state.failed || (audioPicked && subtitlesPicked)) return
    val audio = mapped(state, session, PlaybackStream.Kind.audio)
    if (!audioPicked && audio.isNotEmpty()) {
      audioPicked = true
      val choice = TrackSelection.audio(audio, preferences, server = session.trackDefaults, remembered = remembered.audio)
      if (choice != null && choice.id != state.selectedAudioTrackID) {
        pendingAudio = Pending(choice.id)
        engine.selectAudioTrack(choice.id)
        state = engine.snapshot()
      }
    }
    // an audio change can rebuild the pipeline. wait for that pick to land
    // before selecting subtitles, including smart mode.
    if (subtitlesPicked || state.subtitleTracks.isEmpty()) return
    if (!(audioPicked || session.audioStreams.isEmpty() || engine.client == PlaybackClient.avPlayer)) return
    if (pendingAudio?.waiting(state.selectedAudioTrackID) == true) return
    if (pendingAudio != null && state.status == PlayerStatus.Loading) return
    subtitlesPicked = true
    val subtitles = mapped(state, session, PlaybackStream.Kind.subtitle)
    val selected = mapped(state, session, PlaybackStream.Kind.audio).firstOrNull { it.id == state.selectedAudioTrackID }
      ?: session.audioStreams.firstOrNull { it.index == session.trackDefaults?.audioIndex }?.let {
        TrackOption(id = it.index, language = it.language, serverIndex = it.index)
      }
    val choice = TrackSelection.subtitle(
      subtitles, audio = selected, preferences = preferences,
      server = session.trackDefaults, remembered = remembered.subtitle,
    )
    if (choice?.id != state.selectedSubtitleTrackID) {
      pendingSubtitle = Pending(choice?.id)
      engine.selectSubtitleTrack(choice?.id)
    }
  }

  fun selectAudio(id: Int, engine: PlayerEngine, session: PlaybackSession) {
    val option = mapped(engine.snapshot(), session, PlaybackStream.Kind.audio).firstOrNull { it.id == id } ?: return
    audioPicked = true
    pendingAudio = Pending(id)
    store?.remember(RememberedTrackChoice(option), PlaybackStream.Kind.audio, seriesID)
    engine.selectAudioTrack(id)
  }

  fun selectSubtitle(id: Int?, engine: PlayerEngine, session: PlaybackSession) {
    val choice: RememberedTrackChoice? = if (id != null) {
      val option = mapped(engine.snapshot(), session, PlaybackStream.Kind.subtitle).firstOrNull { it.id == id } ?: return
      RememberedTrackChoice(option)
    } else {
      RememberedTrackChoice.Off
    }
    subtitlesPicked = true
    pendingSubtitle = Pending(id)
    store?.remember(choice, PlaybackStream.Kind.subtitle, seriesID)
    engine.selectSubtitleTrack(id)
  }

  /** The server stream index of the main subtitle on screen, or null when off or not mapped. */
  fun subtitleServerIndex(state: PlayerEngineSnapshot, session: PlaybackSession): Int? {
    val selected = state.selectedSubtitleTrackID ?: return null
    return mapped(state, session, PlaybackStream.Kind.subtitle).firstOrNull { it.id == selected }?.serverIndex
  }

  /**
   * The tracks playing now, as languages, so a reload of the same item
   * (such as a quality change) can pick them again.
   */
  fun current(engine: PlayerEngine, session: PlaybackSession): RememberedTracks {
    val state = engine.snapshot()
    val audio = mapped(state, session, PlaybackStream.Kind.audio).firstOrNull { it.id == state.selectedAudioTrackID }
    val selectedSubtitle = state.selectedSubtitleTrackID
    val subtitle: RememberedTrackChoice? = if (selectedSubtitle != null) {
      mapped(state, session, PlaybackStream.Kind.subtitle).firstOrNull { it.id == selectedSubtitle }?.let { RememberedTrackChoice(it) }
    } else {
      if (state.subtitleTracks.isEmpty()) null else RememberedTrackChoice.Off
    }
    return RememberedTracks(audio = audio?.let { RememberedTrackChoice(it) }, subtitle = subtitle)
  }

  fun report(engine: PlayerEngine, session: PlaybackSession): Report {
    val state = engine.snapshot()
    if (!ready || state.status == PlayerStatus.Loading) return Report()
    if (pendingAudio?.waiting(state.selectedAudioTrackID) == false) pendingAudio = null
    if (pendingSubtitle?.waiting(state.selectedSubtitleTrackID) == false) pendingSubtitle = null
    val audio = mapped(state, session, PlaybackStream.Kind.audio)
    val subtitles = mapped(state, session, PlaybackStream.Kind.subtitle)
    val audioIndex: Int? = if (audioPicked && pendingAudio?.waiting(state.selectedAudioTrackID) != true) {
      audio.firstOrNull { it.id == state.selectedAudioTrackID }?.serverIndex
        // a single muxed hls audio stream may have no track group of its own.
        ?: if (session.method != PlaybackMethod.directPlay && audio.isEmpty()) session.trackDefaults?.audioIndex else null
    } else if (audio.isEmpty() && session.method != PlaybackMethod.directPlay) {
      session.trackDefaults?.audioIndex
    } else {
      null
    }
    val selectedSubtitle = state.selectedSubtitleTrackID
    val subtitleIndex: Int? = when {
      pendingSubtitle?.waiting(state.selectedSubtitleTrackID) == true ||
        (!subtitlesPicked && subtitles.isNotEmpty()) ||
        pendingAudio?.waiting(state.selectedAudioTrackID) == true -> null
      selectedSubtitle != null -> subtitles.firstOrNull { it.id == selectedSubtitle }?.serverIndex
      // jellyfin's explicit "off", not an absent report.
      (subtitlesPicked && subtitles.isNotEmpty()) || session.subtitleStreams.isEmpty() -> -1
      // no exposed track (unsupported embedded subtitles or burn-in).
      else -> null
    }
    return Report(audio = audioIndex, subtitle = subtitleIndex)
  }
}
