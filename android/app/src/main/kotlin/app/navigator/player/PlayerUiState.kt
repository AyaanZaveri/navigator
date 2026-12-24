package app.navigator.player

import app.navigator.core.HapticFeedback
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.SkipSegment
import app.navigator.core.StreamingQuality
import app.navigator.core.player.PlayerTrackDisplay
import app.navigator.core.player.PlayerTrackLanguage
import app.navigator.core.player.PlayerVideoFit

/** The two right-side panels. */
enum class PlayerDrawer {
  /** "Audio & subtitles". */
  tracks,

  /** "Chapters". */
  chapters,
}

/** The transient pill after a double tap: "10" back or forward, adding up on repeats. */
data class SeekFeedback(val forward: Boolean, val amount: Int)

/** The names and artwork the loading screen and the chrome show. */
data class PlayerTitle(
  /** The show for an episode, else the movie. */
  val title: String,
  val episodeTitle: String? = null,
  val episodeCode: String? = null,
  val releaseYear: Int? = null,
  /** The full-bleed loading backdrop. */
  val artwork: String? = null,
  val fallbackArtwork: String? = null,
  val logo: String? = null,
) {
  /** `S1 E2 · Episode title` for an episode, the year for a movie. */
  val metadataLine: String?
    get() {
      // as PlayerMetadata.swift: the code and a distinct episode name, else the year.
      val code = episodeCode?.trim()?.ifEmpty { null }
      if (code != null) {
        val name = episodeTitle?.trim()?.ifEmpty { null }?.takeIf { it != title }
        return listOfNotNull(code, name).joinToString(" · ")
      }
      return releaseYear?.takeIf { it > 0 }?.toString()
    }

  companion object {
    fun from(item: MediaItem, artwork: String?, fallbackArtwork: String?, logo: String?): PlayerTitle {
      val episode = item.kind == MediaKind.episode
      val show = (if (episode) item.seriesName ?: item.name else item.name).trim()
      return PlayerTitle(
        // the chrome turns an empty title into its "Playback" string.
        title = show,
        episodeTitle = if (episode) item.name else null,
        episodeCode = item.episodeCode,
        releaseYear = if (episode) null else item.year,
        artwork = artwork,
        fallbackArtwork = fallbackArtwork,
        logo = logo,
      )
    }
  }
}

/** One row of the track drawer: the engine's track and how it reads. */
data class PlayerTrackRow(
  val track: PlayerTrack,
  val display: PlayerTrackDisplay,
) {
  val id: Int get() = track.id
}

/** The engine's tracks in the drawer's order. */
internal fun List<PlayerTrack>.rows(): List<PlayerTrackRow> =
  PlayerTrackLanguage.sorted(mapIndexed { index, track -> PlayerTrackRow(track, track.display(index)) }) { it.display }

/**
 * A chapter on the timeline and in the Chapters drawer. Server chapters
 * carry an image. A null title reads "Chapter N" with [index] + 1.
 */
data class PlayerChapterItem(
  val index: Int,
  val title: String?,
  /** Start in seconds on the playback clock. */
  val time: Double,
  val imageURL: String? = null,
)

/**
 * Everything the player chrome draws, as one value. The chrome reads it
 * with `collectAsStateWithLifecycle()` and calls `PlayerModel` actions.
 */
data class PlayerUiState(
  val title: PlayerTitle,

  // Playback
  /** The video's first frame is on screen; the loading view fades out. */
  val firstFrame: Boolean = false,
  /** The server or the engine could not open the stream. Close and Retry stay. */
  val failed: Boolean = false,
  val ended: Boolean = false,
  val isPlaying: Boolean = false,
  val isBuffering: Boolean = false,
  /** The clock the labels and the bar show: the scrub position, then a pending seek, then the engine. */
  val position: Double = 0.0,
  val duration: Double = 0.0,
  /** The end of the buffered range, in seconds. */
  val buffered: Double = 0.0,
  val canSeek: Boolean = false,
  /** The clock moved a second past the first frame. */
  val progressed: Boolean = false,

  // Chrome
  /** The person's own show or hide choice; [controlsVisible] is what to draw. */
  val chromeVisible: Boolean = true,
  /** Close, the bottom row and the timeline. */
  val controlsVisible: Boolean = true,
  /** The title and utility row; hidden while scrubbing. */
  val secondaryVisible: Boolean = true,
  /** Back 10, play and forward 10. */
  val centerVisible: Boolean = false,
  val drawer: PlayerDrawer? = null,
  val scrubbing: Boolean = false,
  val scrubTime: Double? = null,
  /** True while an origin preview reader or engine thumbnail extractor is available. */
  val previewsEnabled: Boolean = false,
  val seekFeedback: SeekFeedback? = null,
  /** Show the total duration instead of the time left. */
  val showTotalDuration: Boolean = false,

  // Speed and framing
  val speedBoost: Boolean = false,
  val rate: Double = 1.0,
  val supportedSpeeds: List<Double> = listOf(1.0),
  val canChangeSpeed: Boolean = false,
  val speedMenuOpen: Boolean = false,
  val videoFit: PlayerVideoFit = PlayerVideoFit.fit,

  // Tracks, in the web order
  val audioTracks: List<PlayerTrackRow> = emptyList(),
  val subtitleTracks: List<PlayerTrackRow> = emptyList(),
  val selectedAudioTrackID: Int? = null,
  /** Null when subtitles are off. */
  val selectedSubtitleTrackID: Int? = null,
  val hasTracks: Boolean = false,
  /**
   * The text tracks that can be the second subtitle: not the main one, no
   * pictures. Row ids are the server's stream indices.
   */
  val secondarySubtitleTracks: List<PlayerTrackRow> = emptyList(),
  /** Null when the second subtitle is off. */
  val selectedSecondarySubtitleID: Int? = null,
  /** The chosen second subtitle could not load. */
  val secondarySubtitleFailed: Boolean = false,
  /** The second subtitle's line at the playback clock, empty when none shows. */
  val secondarySubtitleText: String = "",
  val subtitleDelay: Double = 0.0,
  val supportsSubtitleDelay: Boolean = false,
  val audioDelay: Double = 0.0,
  val supportsAudioDelay: Boolean = false,

  // Chapters and segments
  val chapters: List<PlayerChapterItem> = emptyList(),
  /** Segments drawn on the timeline: those the player acts on. */
  val timelineSegments: List<SkipSegment> = emptyList(),

  // Skip pill
  val skipPrompt: SkipPrompt? = null,
  /** Draw the pill. It keeps [skipPrompt] after it hides, so it can fade with its label. */
  val skipPillVisible: Boolean = false,

  // Up next
  val nextEpisode: MediaItem? = null,
  val upNext: UpNextPhase = UpNextPhase.hidden,
  val upNextVisible: Boolean = false,
  val countdown: PlayerCountdown? = null,
  /** Seconds left on [countdown] when this state was made. */
  val countdownRemaining: Double = 0.0,
  /** The server's autoplay setting. Off: the card never counts down. */
  val autoplay: Boolean = true,
  /** End credits are playing under the offered card: dismiss reads "Watch credits", not "Cancel". */
  val upNextInCredits: Boolean = false,

  // Quality
  val streamingQuality: StreamingQuality = StreamingQuality.original,
  /** Only for a stream the server can convert. Downloads play their file. */
  val canChangeStreamingQuality: Boolean = false,

  /** Keep the screen on. */
  val keepScreenOn: Boolean = false,
) {
  /** Nothing is on screen yet and nothing failed: show the loading artwork. */
  val loading: Boolean get() = !firstFrame && !failed
}

/** One-off things the screen turns into feedback: haptics and TalkBack announcements. */
sealed interface PlayerEvent {
  /** A selection tick, as `PlayerHaptics.selection()`. */
  data object SelectionHaptic : PlayerEvent

  /** Any other haptic the model decides on, such as the 2x hold and its release. */
  data class Haptic(val feedback: HapticFeedback) : PlayerEvent

  /** "Intro skipped", after an auto-skip. */
  data class SegmentSkipped(val kind: SkipSegment.Kind) : PlayerEvent

  /** "Skip intro available". */
  data class SkipAvailable(val kind: SkipSegment.Kind) : PlayerEvent

  /** "Up next: S1 E3 · Title". */
  data class UpNext(val item: MediaItem) : PlayerEvent

  /** "Still watching?". */
  data object StillWatchingPrompt : PlayerEvent
}
