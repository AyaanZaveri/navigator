package app.navigator.ui.player.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.HapticFeedback
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.ControlMetrics

/**
 * A round control over video, as the mobile `PlayerChromeButton` on
 * Android: a static translucent circle with a bounded ripple, no border and
 * no press scale (mobile DESIGN.md, Touch actions and Video player). The
 * video is never sampled or blurred behind it.
 *
 * While [visible] is false the control fades out and stops taking touches,
 * so a tap reaches the video's gesture layer under it. It stays in the
 * semantics tree, so TalkBack can still reach and activate it; activation
 * then calls [onWake] (to bring the chrome back) and [onClick].
 *
 * [on] marks a setting this control toggles as on, such as subtitles:
 * white fill with a black glyph. Draw the glyph in [glyphColor].
 */
@Composable
fun PlayerChromeButton(
  contentDescription: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  size: Dp = 36.dp,
  visible: Boolean = true,
  on: Boolean = false,
  enabled: Boolean = true,
  stateDescription: String? = null,
  onWake: () -> Unit = {},
  content: @Composable BoxScope.() -> Unit,
) {
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val alpha by animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (visible) PlayerMotion.chromeIn else PlayerMotion.chromeOut),
    label = "chrome button",
  )
  val fill by animateColorAsState(
    targetValue = if (on) Color.White else PlayerColors.controlFill,
    animationSpec = PlayerMotion.ease(200),
    label = "chrome button fill",
  )
  val activate = {
    haptics.play(HapticFeedback.selection)
    onClick()
  }
  Box(
    modifier = modifier
      .sizeIn(minWidth = maxOf(ControlMetrics.minHeight, size), minHeight = maxOf(ControlMetrics.minHeight, size))
      .then(
        if (visible) {
          // the 48dp target takes the touch; the ripple draws in the circle.
          Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = activate,
          )
        } else {
          Modifier.semantics {
            role = Role.Button
            if (!enabled) disabled()
            onClick {
              onWake()
              if (enabled) onClick()
              true
            }
          }
        },
      )
      .semantics {
        this.contentDescription = contentDescription
        stateDescription?.let { this.stateDescription = it }
      },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .size(size)
        .graphicsLayer { this.alpha = alpha }
        .clip(CircleShape)
        .background(fill)
        .indication(interaction, ripple(bounded = true, color = if (on) Color.Black else Color.White)),
      contentAlignment = Alignment.Center,
    ) {
      Box(Modifier.graphicsLayer { this.alpha = if (enabled) 1f else 0.45f }, contentAlignment = Alignment.Center, content = content)
    }
  }
}

/** Black on the white fill of a control that is on, white otherwise. */
fun glyphColor(on: Boolean): Color = if (on) Color.Black else Color.White

/**
 * A capsule control over video: the skip pill and the error Retry. The
 * visible capsule is [height] tall inside a target at least 8dp taller and
 * never under 48dp. Same rules as [PlayerChromeButton].
 */
@Composable
fun PlayerChromePill(
  contentDescription: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  height: Dp = 40.dp,
  visible: Boolean = true,
  fadeInMillis: Int = PlayerMotion.chromeIn,
  onWake: () -> Unit = {},
  content: @Composable RowScope.() -> Unit,
) {
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val alpha by animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (visible) fadeInMillis else PlayerMotion.chromeOut),
    label = "chrome pill",
  )
  Box(
    modifier = modifier
      .defaultMinSize(minWidth = ControlMetrics.minHeight, minHeight = maxOf(ControlMetrics.minHeight, height + 8.dp))
      .then(
        if (visible) {
          Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button) {
            haptics.play(HapticFeedback.selection)
            onClick()
          }
        } else {
          Modifier.semantics {
            role = Role.Button
            onClick {
              onWake()
              onClick()
              true
            }
          }
        },
      )
      .semantics { this.contentDescription = contentDescription },
    contentAlignment = Alignment.Center,
  ) {
    Row(
      modifier = Modifier
        .height(height)
        .graphicsLayer { this.alpha = alpha }
        .clip(CircleShape)
        // a faint white lift over the control fill, the swift prominent tint.
        .background(PlayerColors.controlFill)
        .background(Color.White.copy(alpha = 0.08f))
        .indication(interaction, ripple(bounded = true, color = Color.White))
        .padding(horizontal = 16.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
      content = content,
    )
  }
}

/**
 * A small status capsule, such as "2× speed" or "Buffering…": a static
 * fill, 12dp by 6dp padding. Decorative layout only; give it semantics
 * where it is used.
 */
@Composable
fun PlayerStatusPill(
  modifier: Modifier = Modifier,
  visible: Boolean = true,
  content: @Composable RowScope.() -> Unit,
) {
  val alpha by animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (visible) PlayerMotion.pillIn else PlayerMotion.pillOut),
    label = "status pill",
  )
  Row(
    modifier = modifier
      .graphicsLayer { this.alpha = alpha }
      .clip(CircleShape)
      .background(PlayerColors.statusFill)
      .padding(horizontal = 12.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalAlignment = Alignment.CenterVertically,
    content = content,
  )
}

/** The status pill text: 13sp semibold with tabular figures. */
@Composable
fun PlayerStatusText(text: String, modifier: Modifier = Modifier) {
  Text(text, modifier = modifier, style = PlayerType.status, color = Color.White, maxLines = 1)
}
