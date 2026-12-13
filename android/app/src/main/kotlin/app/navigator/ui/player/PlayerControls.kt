package app.navigator.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.player.PlayerDrawer
import app.navigator.player.PlayerModel
import app.navigator.player.PlayerTrackRow
import app.navigator.player.PlayerUiState
import app.navigator.player.UpNextPhase
import app.navigator.player.upNextLine
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.GlassIconButton
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.theme.FixedPalette
import app.navigator.ui.theme.TypeRole
import kotlin.math.max

// fades are opacity only: no travel, so reduce motion needs no other branch.
private const val FADE_IN_MILLIS = 200
private const val FADE_OUT_MILLIS = 160

private val Glass = Color.White.copy(alpha = 0.16f)
private val Ink = Color.White
private val MutedInk = Color.White.copy(alpha = 0.7f)

/**
 * A minimal control layer over the video: close, play and pause, back and
 * forward 10, a seek bar, the audio and subtitle menu, the skip pill and the
 * up next card. The chrome agent's components replace it with the full
 * design; this keeps the engine usable and testable until then.
 */
@Composable
internal fun PlayerControls(state: PlayerUiState, model: PlayerModel, onClose: () -> Unit) {
  Box(Modifier.fillMaxSize()) {
    // taps, double taps and the 2x hold land on the bare surface, behind the controls.
    Box(
      Modifier
        .fillMaxSize()
        .pointerInput(model) {
          detectTapGestures(
            onTap = { model.surfaceTap() },
            onDoubleTap = { offset -> model.surfaceDoubleTap(offset.x.toDouble(), size.width.toDouble()) },
            // any release ends a 2x hold, even one the gesture lost.
            onPress = {
              tryAwaitRelease()
              model.endSpeedBoost()
            },
            onLongPress = { model.beginSpeedBoost() },
          )
        },
    )

    Fade(state.loading) { PlayerLoading(state) }

    if (state.failed) {
      PlayerFailure(onRetry = model::retry, onClose = onClose)
      return@Box
    }

    Fade(state.controlsVisible) {
      Box(
        Modifier
          .fillMaxSize()
          .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent, Color.Black.copy(alpha = 0.6f)))),
      )
    }

    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
      Fade(state.controlsVisible, Modifier.align(Alignment.TopStart)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          GlassIconButton(icon = Lucide.x, contentDescription = stringResource(R.string.player_close), onClick = onClose, fill = Glass, tint = Ink)
          Spacer(Modifier.width(8.dp))
          Text(
            text = state.title.title.ifEmpty { stringResource(R.string.player_title_fallback) },
            style = TypeRole.bodyMedium.style,
            color = Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).semantics { heading() },
          )
        }
      }

      Fade(state.controlsVisible && state.hasTracks, Modifier.align(Alignment.TopEnd)) {
        GlassIconButton(
          icon = if (state.selectedSubtitleTrackID != null) Lucide.captions else Lucide.captionsOff,
          contentDescription = stringResource(R.string.player_tracks),
          onClick = { model.toggleDrawer(PlayerDrawer.tracks) },
          fill = Glass,
          tint = Ink,
          haptic = HapticFeedback.selection,
        )
      }

      Fade(state.controlsVisible && state.firstFrame, Modifier.align(Alignment.Center)) {
        CenterControls(state, model)
      }

      Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.End) {
        val prompt = state.skipPrompt
        Fade(state.skipPillVisible && prompt != null) {
          if (prompt != null) {
            PlayerPill(
              label = if (prompt.undo) stringResource(R.string.player_skip_undo) else skipLabel(prompt.segment.kind),
              onClick = model::activateSkipPrompt,
            )
          }
        }
        Fade(state.upNextVisible) { UpNextCard(state, model) }
        Spacer(Modifier.height(8.dp))
        Fade(state.controlsVisible && state.firstFrame) { SeekBar(state, model) }
      }
    }

    Fade(state.drawer == PlayerDrawer.tracks, Modifier.align(Alignment.CenterEnd)) {
      TrackPanel(state, model)
    }

    Fade(state.speedBoost, Modifier.align(Alignment.TopCenter).padding(top = 24.dp)) {
      PlayerPill(label = stringResource(R.string.player_speed_boost), onClick = null)
    }
  }
}

@Composable
private fun Fade(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  AnimatedVisibility(
    visible = visible,
    modifier = modifier,
    enter = fadeIn(tween(FADE_IN_MILLIS)),
    exit = fadeOut(tween(FADE_OUT_MILLIS)),
  ) { content() }
}

/** The loading backdrop: the title's artwork under a scrim, with a thin indeterminate bar. */
@Composable
private fun PlayerLoading(state: PlayerUiState) {
  Box(Modifier.fillMaxSize().background(Color.Black)) {
    val sources = listOfNotNull(state.title.artwork, state.title.fallbackArtwork)
    if (sources.isNotEmpty()) {
      ArtworkImage(sources = sources, modifier = Modifier.fillMaxSize(), placeholder = Color.Black, symbol = false, outline = false)
    }
    Box(Modifier.fillMaxSize().background(FixedPalette.scrim.copy(alpha = 0.6f)))
    LinearProgressIndicator(
      modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp),
      color = Ink,
      trackColor = Color.Transparent,
    )
  }
}

@Composable
private fun PlayerFailure(onRetry: () -> Unit, onClose: () -> Unit) {
  Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
    GlassIconButton(
      icon = Lucide.x,
      contentDescription = stringResource(R.string.player_close),
      onClick = onClose,
      fill = Glass,
      tint = Ink,
      modifier = Modifier.align(Alignment.TopStart),
    )
    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
      Text(stringResource(R.string.player_failed), style = TypeRole.body.style, color = Ink)
      Spacer(Modifier.height(16.dp))
      PlayerPill(label = stringResource(R.string.player_retry), onClick = onRetry)
    }
  }
}

@Composable
private fun CenterControls(state: PlayerUiState, model: PlayerModel) {
  Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
    GlassIconButton(
      icon = Lucide.seek10Backward,
      contentDescription = stringResource(R.string.player_seek_back),
      onClick = { model.seekBy(-PlayerModel.SEEK_STEP) },
      enabled = state.canSeek,
      fill = Glass,
      tint = Ink,
    )
    val label = when {
      state.ended -> R.string.player_replay
      state.isPlaying -> R.string.player_pause
      else -> R.string.player_play
    }
    GlassIconButton(
      icon = when {
        state.ended -> Lucide.rotateCcw
        state.isPlaying -> Lucide.pause
        else -> Lucide.play
      },
      contentDescription = stringResource(label),
      onClick = model::togglePlay,
      filled = !state.ended,
      fill = Glass,
      tint = Ink,
    )
    GlassIconButton(
      icon = Lucide.seek10Forward,
      contentDescription = stringResource(R.string.player_seek_forward),
      onClick = { model.seekBy(PlayerModel.SEEK_STEP) },
      enabled = state.canSeek,
      fill = Glass,
      tint = Ink,
    )
  }
}

/** Elapsed time, the bar and the time left (or the total, after a tap). */
@Composable
private fun SeekBar(state: PlayerUiState, model: PlayerModel) {
  val duration = max(state.duration, 0.0)
  val position = (state.scrubTime ?: state.position).coerceIn(0.0, max(duration, 0.0))
  var dragging by remember { mutableStateOf(false) }
  val spoken = stringResource(R.string.player_time_of, clock(position), clock(duration))
  val name = stringResource(R.string.player_position)
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(clock(position), style = TypeRole.cardSubtitle.style, color = Ink, modifier = Modifier.widthIn(min = 44.dp))
    Slider(
      value = if (duration > 0) (position / duration).toFloat() else 0f,
      onValueChange = { fraction ->
        val time = fraction * duration
        if (!dragging) {
          dragging = true
          model.beginScrub(time)
        } else {
          model.scrub(time)
        }
      },
      onValueChangeFinished = {
        dragging = false
        model.endScrub(commit = model.state.value.scrubTime)
      },
      enabled = state.canSeek && duration > 0,
      colors = SliderDefaults.colors(thumbColor = Ink, activeTrackColor = Ink, inactiveTrackColor = Ink.copy(alpha = 0.3f)),
      modifier = Modifier
        .weight(1f)
        .padding(horizontal = 8.dp)
        .semantics {
          contentDescription = name
          stateDescription = spoken
        },
    )
    val remaining = if (state.showTotalDuration) duration else max(duration - position, 0.0)
    Text(
      text = if (state.showTotalDuration) clock(remaining) else "−" + clock(remaining),
      style = TypeRole.cardSubtitle.style,
      color = Ink,
      modifier = Modifier
        .widthIn(min = 44.dp)
        .heightIn(min = 48.dp)
        .clickable(role = Role.Button, onClick = model::toggleTimeDisplay)
        .padding(top = 14.dp),
    )
  }
}

/** The audio and subtitle lists, one row per track and Off for subtitles. */
@Composable
private fun TrackPanel(state: PlayerUiState, model: PlayerModel) {
  Column(
    Modifier
      .fillMaxHeight()
      .widthIn(max = 360.dp)
      .fillMaxWidth(0.45f)
      .background(Color.Black.copy(alpha = 0.85f))
      .windowInsetsPadding(WindowInsets.safeDrawing)
      .padding(16.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        stringResource(R.string.player_tracks),
        style = TypeRole.headline.style,
        color = Ink,
        modifier = Modifier.weight(1f).semantics { heading() },
      )
      GlassIconButton(icon = Lucide.x, contentDescription = stringResource(R.string.player_cancel), onClick = model::closeDrawer, fill = Glass, tint = Ink, compact = true)
    }
    LazyColumn(Modifier.fillMaxWidth()) {
      if (state.audioTracks.isNotEmpty()) {
        item(key = "audio-heading") { PanelHeading(stringResource(R.string.player_audio)) }
        items(state.audioTracks, key = { "audio-${it.id}" }) { row ->
          TrackRow(row.display.label, row.display.detail, state.selectedAudioTrackID == row.id) { model.selectAudio(row.id) }
        }
      }
      item(key = "subtitle-heading") { PanelHeading(stringResource(R.string.player_subtitles)) }
      item(key = "subtitle-off") {
        TrackRow(stringResource(R.string.player_track_off), null, state.selectedSubtitleTrackID == null) { model.selectSubtitle(null) }
      }
      items(state.subtitleTracks, key = { "subtitle-${it.id}" }) { row: PlayerTrackRow ->
        TrackRow(row.display.label, row.display.detail, state.selectedSubtitleTrackID == row.id) { model.selectSubtitle(row.id) }
      }
    }
  }
}

@Composable
private fun PanelHeading(text: String) {
  Text(
    text,
    style = TypeRole.control.style,
    color = MutedInk,
    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
  )
}

@Composable
private fun TrackRow(title: String, detail: String?, selected: Boolean, onClick: () -> Unit) {
  Row(
    Modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp)
      .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
      .padding(vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(title, style = TypeRole.bodyMedium.style, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (!detail.isNullOrEmpty()) {
        Text(detail, style = TypeRole.cardSubtitle.style, color = MutedInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
    // the check is a second cue beside the radio state, not color alone.
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
      if (selected) LucideIcon(Lucide.check, size = 20.dp, tint = Ink)
    }
  }
}

/** The up next card: the episode, a countdown when it runs, Play next, and the still watching choice. */
@Composable
private fun UpNextCard(state: PlayerUiState, model: PlayerModel) {
  val next = state.nextEpisode
  Column(
    Modifier
      .widthIn(max = 360.dp)
      .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(16.dp))
      .padding(16.dp),
  ) {
    if (state.upNext == UpNextPhase.stillWatching) {
      Text(stringResource(R.string.player_still_watching), style = TypeRole.bodyMedium.style, color = Ink)
      Spacer(Modifier.height(12.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PlayerPill(stringResource(R.string.player_continue), onClick = model::playNext)
        PlayerPill(stringResource(R.string.player_stop), onClick = model::stopWatching)
      }
      return@Column
    }
    if (next != null) {
      val countdown = state.countdown
      val heading = if (countdown?.running == true) {
        stringResource(R.string.player_up_next_in, kotlin.math.ceil(state.countdownRemaining).toInt().coerceAtLeast(0))
      } else {
        stringResource(R.string.player_up_next_title)
      }
      Text(heading, style = TypeRole.control.style, color = MutedInk)
      Text(next.upNextLine, style = TypeRole.bodyMedium.style, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Spacer(Modifier.height(12.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PlayerPill(stringResource(R.string.player_play_next_episode), onClick = model::playNext)
        if (state.upNext != UpNextPhase.ended) {
          PlayerPill(stringResource(R.string.player_watch_credits), onClick = model::dismissUpNext)
        }
      }
    }
  }
}

@Composable
private fun PlayerPill(label: String, onClick: (() -> Unit)?) {
  val base = Modifier
    .heightIn(min = 48.dp)
    .background(Glass, CircleShape)
  Box(
    if (onClick != null) base.clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp) else base.padding(horizontal = 20.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(label, style = TypeRole.control.style, color = Ink, maxLines = 1)
  }
}

/** `1:02:03` or `2:03`, as the Swift clock. */
private fun clock(seconds: Double): String {
  val total = if (seconds.isFinite()) seconds.toLong().coerceAtLeast(0) else 0
  val h = total / 3600
  val m = (total % 3600) / 60
  val s = total % 60
  return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
