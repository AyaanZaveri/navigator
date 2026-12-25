package app.navigator.ui.player.components

import androidx.compose.runtime.Immutable
import app.navigator.core.SkipSegment
import app.navigator.core.player.PlayerChapter
import app.navigator.core.player.PlayerMetadata
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// plain inputs for the chrome. the integration maps PlayerModel state onto
// these, so the composables never depend on the model or the engine.

/** Which drawer is open: the swift `PlayerModel.Drawer`. */
enum class PlayerDrawerPanel {
  tracks,
  chapters,
}

/**
 * Everything the assembled chrome shows that does not tick with the clock.
 * The clock lives in [PlayerTimelineState], so a position change does not
 * recompose the top bar, transport or menus.
 */
@Immutable
data class PlayerChromeState(
  val metadata: PlayerMetadata,
  /** The model's `controlsVisible`: the chrome is up (always true while loading, paused or failed). */
  val controlsVisible: Boolean,
  /** The first frame shows and playback has not failed. Transport, timeline and utilities show only then. */
  val live: Boolean,
  val isPlaying: Boolean,
  val ended: Boolean,
  val canSeek: Boolean,
  /** The 2x hold is active. */
  val speedBoost: Boolean = false,
  val buffering: Boolean = false,
  /** The name of the next episode, for the skip-forward control. Null hides it. */
  val nextEpisodeName: String? = null,
  val hasChapters: Boolean = false,
  /** The current framing. Null hides the framing control (an engine without it). */
  val framing: PlayerFraming? = null,
  /** Null hides the speed control. */
  val speed: PlayerSpeedState? = null,
  /** Audio or subtitle tracks, or a quality choice, exist. */
  val hasTracks: Boolean = false,
  val subtitlesOn: Boolean = false,
  val openDrawer: PlayerDrawerPanel? = null,
  /** The Up Next card covers the forward button on a landscape phone: the transport steps back. */
  val upNextCoversTransport: Boolean = false,
)

/** The speed control's rate and choices. */
@Immutable
data class PlayerSpeedState(
  val rate: Double,
  val speeds: List<Double>,
)

/** The timeline and the clock labels. Changes with every clock tick. */
@Immutable
data class PlayerTimelineState(
  /** The model's `displayTime`: the scrub position, a pending seek, or the engine clock. */
  val currentTime: Double,
  val duration: Double,
  /** Buffered position in seconds. */
  val buffered: Double = 0.0,
  val chapters: List<PlayerChapter> = emptyList(),
  /** Skip segments (intro, credits) drawn faintly under the fill. */
  val segments: List<SkipSegment> = emptyList(),
  val canSeek: Boolean = true,
  /** The trailing label shows the total instead of the time left. */
  val showTotalDuration: Boolean = false,
  /**
   * The engine can extract scrub previews. Then the scrub shows the frame
   * slot (gray until a frame arrives); without previews it shows a small
   * time bubble instead.
   */
  val previewsEnabled: Boolean = false,
)

/** One audio or subtitle choice, already named by `PlayerTrackLanguage.display`. */
@Immutable
data class PlayerTrackOption(
  val id: Int,
  /** The full language name, or the track's own name: "English". */
  val label: String,
  /** The track's own name and a readable codec: "SDH · SRT". */
  val detail: String? = null,
  /** The canonical language code, or null when unknown (a help icon). */
  val language: String? = null,
  /** The flag region code, such as "GB". Null draws a globe for a known language. */
  val flag: String? = null,
  val selected: Boolean = false,
  /** The audio format logo key (`dd+`, `atmos`, `dts-x`), drawn in place of the codec words. */
  val format: String? = null,
  /** The detail left beside the logo, such as "Commentary · 5.1". [detail] stays the spoken text. */
  val formatDetail: String? = null,
  /** A broadcaster's captions, which seldom say their language. */
  val captions: Boolean = false,
) {
  internal val leading: PlayerDrawerLeading
    get() = if (captions && language == null) PlayerDrawerLeading.Icon(PlayerIcon.captions) else PlayerDrawerLeading.Language(language, flag)
}

/** The Audio & subtitles drawer. Lists come sorted, as `PlayerTrackLanguage.sorted`. */
@Immutable
data class PlayerTracksState(
  val audio: List<PlayerTrackOption> = emptyList(),
  val subtitles: List<PlayerTrackOption> = emptyList(),
  /** Subtitles are off: the Off row is selected. */
  val subtitlesOff: Boolean = true,
  /** The text tracks that can be the second subtitle. Empty hides the section. */
  val secondarySubtitles: List<PlayerTrackOption> = emptyList(),
  /** The second subtitle is off: the Off row is selected. */
  val secondaryOff: Boolean = true,
  /** The chosen second subtitle could not load. */
  val secondaryFailed: Boolean = false,
  val timing: PlayerTimingState? = null,
)

/** Which timing row a step belongs to. */
enum class PlayerSyncKind {
  subtitles,
  audio,
}

/** Why a timing row is dimmed. */
enum class PlayerSyncUnavailable {
  subtitlesOff,
  unsupported,
}

/** One timing row: the offset (already `PlayerSyncMath.normalize`d) and whether each step can move. */
@Immutable
data class PlayerSyncRowState(
  val seconds: Double,
  val canEarlier: Boolean,
  val canLater: Boolean,
  val unavailable: PlayerSyncUnavailable? = null,
)

/** The Timing section at the end of the tracks drawer. A null row is not shown. */
@Immutable
data class PlayerTimingState(
  val subtitles: PlayerSyncRowState? = null,
  val audio: PlayerSyncRowState? = null,
)

/** The skip pill's content: a segment to skip, or "Undo" after an auto-skip. */
@Immutable
data class PlayerSkipPromptState(
  val kind: SkipSegment.Kind,
  val undo: Boolean,
)

/** What the Up Next card offers. */
enum class PlayerUpNextMode {
  /** "Up next" with a countdown. */
  upNext,

  /** "Play next": autoplay is off, so it never moves on by itself. */
  playNext,

  /** The ask-if-still-watching prompt: Continue or Stop, no countdown. */
  stillWatching,
}

/**
 * A countdown that can pause: `PlayerCountdown` in the Swift app.
 * [remaining] is the time left at [anchor].
 */
@Immutable
data class PlayerCountdownState(
  val total: Double,
  val remaining: Double,
  val anchor: Instant,
  val running: Boolean,
) {
  fun remaining(at: Instant): Double =
    if (running) remaining - (at.toEpochMilli() - anchor.toEpochMilli()) / 1000.0 else remaining

  /** 1 when full, draining to 0. Same rule as `PlayerContinuationMath.countdownFraction`. */
  fun fraction(at: Instant): Double {
    val left = remaining(at)
    if (total <= 0 || !left.isFinite()) return 0.0
    return min(1.0, max(0.0, left / total))
  }

  /** Whole seconds to show: 10, 9, ... 1. Same rule as `PlayerContinuationMath.countdownSeconds`. */
  fun seconds(at: Instant): Int {
    val left = remaining(at)
    if (!left.isFinite() || left <= 0) return 0
    return ceil(left).toInt()
  }
}

/** The Up Next card. */
@Immutable
data class PlayerUpNextState(
  val mode: PlayerUpNextMode,
  /** "S1 E3 · Title", or the name alone. */
  val line: String,
  /** The next episode's name, for the play button's label. */
  val episodeName: String,
  /** Still image URLs, tried in order. */
  val stillSources: List<String> = emptyList(),
  /** Null with no countdown (autoplay off, or still watching). */
  val countdown: PlayerCountdownState? = null,
  /** The end credits are playing: the dismiss button reads "Watch credits", otherwise "Cancel". */
  val inCredits: Boolean = false,
)

/** One double-tap seek flash: the swift `PlayerModel.SeekFeedback`. */
@Immutable
data class PlayerSeekFeedbackState(
  val forward: Boolean,
  /** The running total in seconds: 10, 20, 30 while taps continue. */
  val amount: Int,
)
