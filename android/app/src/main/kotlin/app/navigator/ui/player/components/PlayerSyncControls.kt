package app.navigator.ui.player.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.NavigatorTheme
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Hold-to-repeat timing for the minus and plus buttons, from `PlayerSyncControls.swift`. */
object PlayerSyncRepeat {
  /** A held button starts repeating after this long. */
  const val startMillis: Long = 400

  /** Small steps repeat this often. */
  const val smallIntervalMillis: Long = 80

  /** After `PlayerSyncMath.fastAfter` (1.5 s) the steps grow to whole seconds and slow down. */
  const val fastAfterMillis: Long = 1500
  const val largeIntervalMillis: Long = 250

  /** Whether a repeat that started [heldMillis] ago moves in whole seconds. */
  fun large(heldMillis: Long): Boolean = heldMillis > fastAfterMillis

  /** The wait before the next repeat. */
  fun interval(large: Boolean): Long = if (large) largeIntervalMillis else smallIntervalMillis
}

/** The value as the drawer shows it: `+0.5 s`, `0.0 s`, `−1.2 s`, the typographic minus. */
@Composable
internal fun syncLabel(seconds: Double): String {
  val digits = String.format(Locale.ROOT, "%.1f", abs(seconds))
  return when {
    seconds > 0 -> stringResource(R.string.player_timing_value_positive, digits)
    seconds < 0 -> stringResource(R.string.player_timing_value_negative, digits)
    else -> stringResource(R.string.player_timing_value_zero, digits)
  }
}

/**
 * The Timing section at the end of the Audio & subtitles drawer: subtitle
 * timing and audio delay, each with minus and plus in 0.1 second steps,
 * and Reset when either is moved. The integration applies each step with
 * `PlayerSyncMath.stepped` and passes the normalized values back.
 */
@Composable
fun PlayerTimingSection(
  state: PlayerTimingState,
  onStep: (kind: PlayerSyncKind, direction: Int, large: Boolean) -> Unit,
  onReset: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (state.subtitles == null && state.audio == null) return
  val haptics = LocalHaptics.current
  val sizes = LocalPlayerDrawerSizes.current
  val resettable = (state.subtitles?.seconds ?: 0.0) != 0.0 || (state.audio?.seconds ?: 0.0) != 0.0
  val resetAlpha by animateFloatAsState(
    targetValue = if (resettable) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (resettable) 180 else 120),
    label = "timing reset",
  )
  val resetLabel = stringResource(R.string.player_timing_reset_label)
  Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(Modifier.padding(start = sizes.rowPadding.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(
        stringResource(R.string.player_timing),
        modifier = Modifier.semantics { heading() },
        style = PlayerType.drawerSection(sizes),
        color = PlayerColors.drawerSection,
      )
      Spacer(Modifier.weight(1f))
      // a 48dp target around the small label. it takes no height in this line, so the header sits as close to
      // its rows as every other section's does. it stays laid out, so the header never jumps.
      Box(
        Modifier
          .layout { measurable, constraints ->
            val target = measurable.measure(constraints)
            layout(target.width, 0) { target.place(0, -target.height / 2) }
          }
          .heightIn(min = 48.dp)
          .graphicsLayer { alpha = resetAlpha }
          .then(
            if (resettable) {
              Modifier.clickable(interactionSource = null, indication = null, role = Role.Button) {
                haptics.play(HapticFeedback.selection)
                onReset()
              }.semantics { contentDescription = resetLabel }
            } else {
              Modifier
            },
          )
          .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(stringResource(R.string.player_timing_reset), style = PlayerType.drawerSection(sizes), color = Color.White.copy(alpha = 0.78f))
      }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      state.subtitles?.let { PlayerSyncRow(PlayerSyncKind.subtitles, it, onStep) }
      state.audio?.let { PlayerSyncRow(PlayerSyncKind.audio, it, onStep) }
    }
  }
}

/**
 * One timing row: the label and what the value means, then minus, the
 * value and plus. A held button repeats, and after 1.5 seconds moves in
 * whole seconds, so a large offset does not take hundreds of presses.
 */
@Composable
fun PlayerSyncRow(
  kind: PlayerSyncKind,
  state: PlayerSyncRowState,
  onStep: (kind: PlayerSyncKind, direction: Int, large: Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  val enabled = state.unavailable == null
  val sizes = LocalPlayerDrawerSizes.current
  val audio = kind == PlayerSyncKind.audio
  val meaning = when {
    state.unavailable == PlayerSyncUnavailable.subtitlesOff -> stringResource(R.string.player_timing_subtitles_off)
    state.unavailable == PlayerSyncUnavailable.unsupported -> stringResource(R.string.player_timing_unavailable)
    state.seconds == 0.0 -> stringResource(R.string.player_timing_original)
    audio -> stringResource(if (state.seconds > 0) R.string.player_timing_audio_later else R.string.player_timing_audio_earlier)
    else -> stringResource(if (state.seconds > 0) R.string.player_timing_subtitles_later else R.string.player_timing_subtitles_earlier)
  }
  val amount = String.format(Locale.ROOT, "%.1f", abs(state.seconds))
  val spoken = when {
    state.seconds == 0.0 -> stringResource(R.string.player_timing_original)
    audio -> stringResource(if (state.seconds > 0) R.string.player_timing_audio_spoken_later else R.string.player_timing_audio_spoken_earlier, amount)
    else -> stringResource(if (state.seconds > 0) R.string.player_timing_subtitles_spoken_later else R.string.player_timing_subtitles_spoken_earlier, amount)
  }
  Row(
    modifier
      .fillMaxWidth()
      .heightIn(min = sizes.rowHeight.dp)
      .padding(start = sizes.rowPadding.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
    horizontalArrangement = Arrangement.spacedBy(sizes.rowSpacing.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        stringResource(if (audio) R.string.player_audio else R.string.player_subtitles),
        style = PlayerType.drawerRow(sizes),
        color = PlayerColors.drawerRow,
      )
      Text(meaning, style = PlayerType.drawerDetail(sizes), color = PlayerColors.drawerDetail, maxLines = 1)
    }
    Row(
      Modifier.graphicsLayer { alpha = if (enabled) 1f else 0.45f },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      PlayerSyncStepButton(kind, -1, state.seconds, enabled && state.canEarlier, onStep)
      Text(
        syncLabel(state.seconds),
        // wide enough for −30.0 s, so the buttons never move while the value changes.
        modifier = Modifier
          .width(sizes.stepValueWidth.dp)
          .semantics { contentDescription = spoken },
        style = PlayerType.drawerDetail(sizes),
        color = if (state.seconds == 0.0) PlayerColors.drawerDetail else Color.White,
        textAlign = TextAlign.Center,
        maxLines = 1,
      )
      PlayerSyncStepButton(kind, 1, state.seconds, enabled && state.canLater, onStep)
    }
  }
}

/**
 * Minus or plus. A tap moves 0.1 seconds on release. A hold starts
 * repeating after 0.4 seconds, and its release then does nothing more. A
 * faint circle brightens while pressed: the drawer's own feedback, no
 * ripple on a list control.
 */
@Composable
private fun PlayerSyncStepButton(
  kind: PlayerSyncKind,
  direction: Int,
  seconds: Double,
  canStep: Boolean,
  onStep: (kind: PlayerSyncKind, direction: Int, large: Boolean) -> Unit,
) {
  val haptics = LocalHaptics.current
  val sizes = LocalPlayerDrawerSizes.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val scope = rememberCoroutineScope()
  val latestCanStep by rememberUpdatedState(canStep)
  val latestSeconds by rememberUpdatedState(seconds)
  val step by rememberUpdatedState(onStep)
  var pressed by remember { mutableStateOf(false) }
  val scale by animateFloatAsState(
    // the project's 0.97 press scale, not swift's 0.94 (DESIGN.md wins on press feedback).
    targetValue = if (pressed && !reduceMotion) app.navigator.ui.theme.Motion.cardPressScale else 1f,
    animationSpec = PlayerMotion.ease(if (pressed) 100 else 150),
    label = "step press",
  )
  val label = stringResource(
    when (kind) {
      PlayerSyncKind.subtitles -> if (direction < 0) R.string.player_timing_subtitles_step_earlier else R.string.player_timing_subtitles_step_later
      PlayerSyncKind.audio -> if (direction < 0) R.string.player_timing_audio_step_earlier else R.string.player_timing_audio_step_later
    },
  )
  Box(
    Modifier
      // android's targets stay at 48dp or more.
      .size(maxOf(48.0, sizes.stepTargetSize).dp)
      .semantics {
        contentDescription = label
        role = Role.Button
        if (!canStep) disabled()
        onClick {
          if (latestCanStep) step(kind, direction, false)
          latestCanStep
        }
      }
      .pointerInput(kind, direction) {
        awaitEachGesture {
          awaitFirstDown()
          if (!latestCanStep) return@awaitEachGesture
          pressed = true
          var repeated = false
          val repeat: Job = scope.launch {
            delay(PlayerSyncRepeat.startMillis)
            val started = System.currentTimeMillis()
            while (latestCanStep) {
              val large = PlayerSyncRepeat.large(System.currentTimeMillis() - started)
              val before = latestSeconds.toLong()
              repeated = true
              step(kind, direction, large)
              delay(PlayerSyncRepeat.interval(large))
              // ticks only on whole seconds, so a fast repeat does not buzz continuously.
              if (large || latestSeconds.toLong() != before) haptics.play(HapticFeedback.selection)
            }
          }
          val up = waitForUpOrCancellation()
          repeat.cancel()
          pressed = false
          if (up != null && !repeated && latestCanStep) {
            haptics.play(HapticFeedback.selection)
            step(kind, direction, false)
          }
        }
      },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(sizes.stepCircleSize.dp)
        .graphicsLayer {
          scaleX = scale
          scaleY = scale
          alpha = if (canStep) 1f else 0.4f
        }
        .clip(CircleShape)
        .background(Color.White.copy(alpha = if (pressed) 0.2f else 0.1f)),
      contentAlignment = Alignment.Center,
    ) {
      PlayerIconView(if (direction < 0) PlayerIcon.minus else PlayerIcon.plus, size = sizes.stepIconSize.dp)
    }
  }
}
