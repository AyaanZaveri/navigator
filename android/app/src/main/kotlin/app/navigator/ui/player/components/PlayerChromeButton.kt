package app.navigator.ui.player.components

import androidx.compose.animation.core.animateFloatAsState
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
 * Android: a glass circle with a bounded ripple, no border and no press
 * scale (mobile DESIGN.md, Touch actions and Video player). On Android 12
 * and later it blurs a small live copy of the video under a dark veil
 * ([videoGlass]); elsewhere it draws the static translucent fill.
 *
 * While [visible] is false the control fades out and stops taking touches,
 * so a tap reaches the video's gesture layer under it. It stays in the
 * semantics tree, so TalkBack can still reach and activate it; activation
 * then calls [onWake] (to bring the chrome back) and [onClick].
 *
 * [on] marks a control whose panel is open or whose setting is moved off
 * its default (subtitles on, a speed other than 1x, a framing other than
 * fit): a lighter veil under the white glyph (a 24% white fill without
 * blur, as the Expo Android player). A disabled control dims as a whole,
 * fill included.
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
  haptic: HapticFeedback = HapticFeedback.selection,
  content: @Composable BoxScope.() -> Unit,
) {
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val alpha by animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (visible) PlayerMotion.chromeIn else PlayerMotion.chromeOut),
    label = "chrome button",
  )
  // the fill switches at once, as on expo: the glyph and panel carry the change.
  val fill = if (on) PlayerColors.controlActiveFill else PlayerColors.controlFill
  val glass = if (on) PlayerColors.controlActiveGlass else PlayerColors.controlGlass
  val activate = {
    haptics.play(haptic)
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
        .graphicsLayer { this.alpha = alpha * (if (enabled) 1f else 0.45f) }
        .clip(CircleShape)
        .videoGlass(veil = glass, fallback = fill)
        .indication(interaction, ripple(bounded = true, color = Color.White)),
      contentAlignment = Alignment.Center,
      content = content,
    )
  }
}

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
            // both pills commit an action (skip, undo, retry), so they press like Play.
            haptics.play(HapticFeedback.impact)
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
        .videoGlass(veil = PlayerColors.controlGlass, fallback = PlayerColors.controlFill)
        .indication(interaction, ripple(bounded = true, color = Color.White))
        .padding(horizontal = 14.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
      content = content,
    )
  }
}

/** The air above and below the text of a compact [PlayerStatusPill]. */
val PlayerStatusPillCompactPadding = 3.dp

/**
 * A small status capsule, such as "2× speed" or "Buffering…": video glass
 * (or a static fill), 12dp by 6dp padding. Decorative layout only; give it semantics
 * where it is used.
 */
@Composable
fun PlayerStatusPill(
  modifier: Modifier = Modifier,
  visible: Boolean = true,
  /** For a fact beside text, such as the picture quality: less air around it. */
  compact: Boolean = false,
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
      .videoGlass(veil = PlayerColors.statusGlass, fallback = PlayerColors.statusFill)
      .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) PlayerStatusPillCompactPadding else 6.dp),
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
