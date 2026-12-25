package app.navigator.ui.player

import app.navigator.core.player.PlayerChapter
import app.navigator.core.player.PlayerLayoutMetrics
import app.navigator.core.player.PlayerMetadata
import app.navigator.core.player.PlayerSubtitleStyle
import app.navigator.core.player.PlayerSyncMath
import app.navigator.core.player.PlayerTimelineMath
import app.navigator.core.player.PlayerVideoFit
import app.navigator.player.PlayerDrawer
import app.navigator.player.PlayerTitle
import app.navigator.player.PlayerTrackRow
import app.navigator.player.PlayerUiState
import app.navigator.player.SeekFeedback
import app.navigator.player.UpNextPhase
import app.navigator.player.upNextLine
import app.navigator.ui.player.components.PlayerChromeState
import app.navigator.ui.player.components.PlayerCountdownState
import app.navigator.ui.player.components.PlayerDrawerPanel
import app.navigator.ui.player.components.PlayerFraming
import app.navigator.ui.player.components.PlayerSeekFeedbackState
import app.navigator.ui.player.components.PlayerSkipPromptState
import app.navigator.ui.player.components.PlayerSpeedState
import app.navigator.ui.player.components.PlayerSyncKind
import app.navigator.ui.player.components.PlayerSyncRowState
import app.navigator.ui.player.components.PlayerSyncUnavailable
import app.navigator.ui.player.components.PlayerTimelineState
import app.navigator.ui.player.components.PlayerTimingState
import app.navigator.ui.player.components.PlayerTrackOption
import app.navigator.ui.player.components.PlayerTracksState
import app.navigator.ui.player.components.PlayerUpNextMode
import app.navigator.ui.player.components.PlayerUpNextState
import java.time.Instant
import kotlin.math.max

// pure maps from the model's PlayerUiState to the chrome's inputs, kept out
// of the composables so they test on the jvm without a model or an engine.

/** The title line and artwork, as the chrome and the loading view draw them. */
internal fun PlayerTitle.toMetadata(): PlayerMetadata = PlayerMetadata.build(
  title = title,
  episodeTitle = episodeTitle,
  episodeCode = episodeCode,
  releaseYear = releaseYear,
  artwork = artwork,
  fallbackArtwork = fallbackArtwork,
  logo = logo,
)

internal fun PlayerVideoFit.toFraming(): PlayerFraming = when (this) {
  PlayerVideoFit.fit -> PlayerFraming.fit
  PlayerVideoFit.fill -> PlayerFraming.fill
  PlayerVideoFit.stretch -> PlayerFraming.stretch
}

internal fun PlayerDrawer.toPanel(): PlayerDrawerPanel = when (this) {
  PlayerDrawer.tracks -> PlayerDrawerPanel.tracks
  PlayerDrawer.chapters -> PlayerDrawerPanel.chapters
}

internal fun PlayerDrawerPanel.toDrawer(): PlayerDrawer = when (this) {
  PlayerDrawerPanel.tracks -> PlayerDrawer.tracks
  PlayerDrawerPanel.chapters -> PlayerDrawer.chapters
}

/** Everything the chrome shows that does not tick with the clock. */
internal fun PlayerUiState.chromeState(metadata: PlayerMetadata, upNextCoversTransport: Boolean = false): PlayerChromeState =
  PlayerChromeState(
    metadata = metadata,
    controlsVisible = controlsVisible,
    live = firstFrame && !failed,
    isPlaying = isPlaying,
    ended = ended,
    canSeek = canSeek,
    speedBoost = speedBoost,
    buffering = isBuffering,
    nextEpisodeName = nextEpisode?.name,
    hasChapters = chapters.isNotEmpty(),
    framing = videoFit.toFraming(),
    speed = if (canChangeSpeed) PlayerSpeedState(rate, supportedSpeeds) else null,
    // as swift: the drawer also holds the quality picker, so it opens without tracks.
    // shown while loading, so the row does not shift when the tracks arrive.
    hasTracks = hasTracks || canChangeStreamingQuality || (!firstFrame && !failed),
    subtitlesOn = selectedSubtitleTrackID != null,
    openDrawer = drawer?.toPanel(),
    upNextCoversTransport = upNextCoversTransport,
  )

/** The chapters as the timeline and the drawer take them; an untitled chapter keeps an empty title. */
internal fun PlayerUiState.timelineChapters(): List<PlayerChapter> =
  chapters.map { PlayerChapter(title = it.title?.trim().orEmpty(), time = it.time, imageURL = it.imageURL) }

/** The clock, the bar and its marks. [chapters] is passed in so one list serves the bar and the drawer. */
internal fun PlayerUiState.timelineState(chapters: List<PlayerChapter>): PlayerTimelineState = PlayerTimelineState(
  currentTime = position,
  duration = duration,
  buffered = buffered,
  chapters = chapters,
  segments = timelineSegments,
  canSeek = canSeek,
  showTotalDuration = showTotalDuration,
  previewsEnabled = previewsEnabled,
)

/** The chapter under the playhead, for the drawer's selected row. */
internal fun PlayerUiState.activeChapterIndex(chapters: List<PlayerChapter>): Int? =
  PlayerTimelineMath.activeChapterIndex(chapters, position)

internal fun PlayerTrackRow.toOption(selected: Boolean): PlayerTrackOption = PlayerTrackOption(
  id = id,
  label = display.label,
  detail = display.detail,
  language = display.language,
  flag = display.flag,
  selected = selected,
  format = display.format,
  formatDetail = display.formatDetail,
  captions = track.isCaptions,
)

/** The Audio & subtitles drawer. */
internal fun PlayerUiState.tracksState(): PlayerTracksState = PlayerTracksState(
  audio = audioTracks.map { it.toOption(it.id == selectedAudioTrackID) },
  subtitles = subtitleTracks.map { it.toOption(it.id == selectedSubtitleTrackID) },
  subtitlesOff = selectedSubtitleTrackID == null,
  secondarySubtitles = secondarySubtitleTracks.map { it.toOption(it.id == selectedSecondarySubtitleID) },
  secondaryOff = selectedSecondarySubtitleID == null,
  secondaryFailed = secondarySubtitleFailed,
  timing = timingState(),
)

/**
 * The Timing section, or null when the engine can move neither clock. A
 * row the engine cannot move is left out rather than shown dead.
 */
internal fun PlayerUiState.timingState(): PlayerTimingState? {
  if (!supportsSubtitleDelay && !supportsAudioDelay) return null
  return PlayerTimingState(
    subtitles = if (supportsSubtitleDelay) {
      // the second subtitle follows this delay too, so it counts as subtitles being on.
      syncRow(
        subtitleDelay,
        unavailable = if (selectedSubtitleTrackID == null && selectedSecondarySubtitleID == null) PlayerSyncUnavailable.subtitlesOff else null,
      )
    } else {
      null
    },
    audio = if (supportsAudioDelay) syncRow(audioDelay, unavailable = null) else null,
  )
}

private fun syncRow(seconds: Double, unavailable: PlayerSyncUnavailable?): PlayerSyncRowState {
  val value = PlayerSyncMath.normalize(seconds)
  return PlayerSyncRowState(
    seconds = value,
    canEarlier = unavailable == null && value > -PlayerSyncMath.limit,
    canLater = unavailable == null && value < PlayerSyncMath.limit,
    unavailable = unavailable,
  )
}

/** The offset after one timing step, for the model's setter. */
internal fun PlayerUiState.steppedDelay(kind: PlayerSyncKind, direction: Int, large: Boolean): Double = when (kind) {
  PlayerSyncKind.subtitles -> PlayerSyncMath.stepped(subtitleDelay, direction, large)
  PlayerSyncKind.audio -> PlayerSyncMath.stepped(audioDelay, direction, large)
}

/** The skip pill's content, kept after it hides so it fades with its label. */
internal fun PlayerUiState.skipPromptState(): PlayerSkipPromptState? =
  skipPrompt?.let { PlayerSkipPromptState(it.segment.kind, it.undo) }

/**
 * The Up Next card, or null without a next episode. The model's countdown
 * runs on a monotonic clock, so it is rebased on the wall clock: the time
 * left when this state was made ([PlayerUiState.countdownRemaining]),
 * anchored at [received], when the screen got it.
 */
internal fun PlayerUiState.upNextState(stillSources: List<String>, received: Instant): PlayerUpNextState? {
  val next = nextEpisode ?: return null
  val stillWatching = upNext == UpNextPhase.stillWatching
  val countdown = this.countdown?.takeIf { !stillWatching }
  return PlayerUpNextState(
    mode = when {
      stillWatching -> PlayerUpNextMode.stillWatching
      !autoplay -> PlayerUpNextMode.playNext
      else -> PlayerUpNextMode.upNext
    },
    line = next.upNextLine,
    episodeName = next.name,
    stillSources = stillSources,
    countdown = countdown?.let {
      PlayerCountdownState(total = it.total, remaining = max(0.0, countdownRemaining), anchor = received, running = it.running)
    },
    inCredits = upNextInCredits,
  )
}

/** The double-tap seek flash. */
internal fun SeekFeedback.toState(): PlayerSeekFeedbackState = PlayerSeekFeedbackState(forward = forward, amount = amount)

/** The Up Next card's vertical center from the stage bottom, in dp. */
internal object PlayerContinuationPlacement {
  /**
   * The card's play button sits on the thumb anchor, or just high enough
   * that the card clears the utility circles, as `upNextCenter` in Swift.
   * It never moves with the chrome.
   */
  fun upNextCenter(layout: PlayerLayoutMetrics, cardHeight: Double): Double {
    val chromeTop = layout.subtitleRaisedBottom
    return Math.round(max(layout.skipAnchor.centerFromBottom, chromeTop + PlayerSubtitleStyle.chromeGap + cardHeight / 2)).toDouble()
  }

  /** The card reaches across and up into the center transport, which then steps back. */
  fun coversTransport(layout: PlayerLayoutMetrics, width: Double, height: Double, cardWidth: Double, cardHeight: Double): Boolean {
    if (cardWidth <= 0 || cardHeight <= 0) return false
    val center = upNextCenter(layout, cardHeight)
    val top = center + cardHeight / 2
    val trailingExtent = layout.skipAnchor.trailing + cardWidth
    val halfWidth = layout.playButtonSize / 2 + layout.transportGap + layout.seekButtonSize
    val reachesAcross = width - trailingExtent < width / 2 + halfWidth
    val reachesUp = top > height / 2 - layout.playButtonSize / 2
    return reachesAcross && reachesUp
  }
}
