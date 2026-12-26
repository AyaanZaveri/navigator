package app.navigator.ui.player.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.player.PlayerTimelineMath
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.MenuDrag
import app.navigator.ui.components.MenuDragColumn
import app.navigator.ui.components.glassShadow
import app.navigator.ui.components.menuDragOnHold
import app.navigator.ui.components.menuDragRow
import app.navigator.ui.theme.NavigatorTheme
import kotlin.math.abs
import kotlin.math.max

// parity: player.speed
/**
 * The playback speed control: a chrome circle with a gauge, or the rate
 * when it is not 1x, that opens a compact glass menu of plain rates
 * (`0.5×` to `2×`, `1×` without a "Normal" label).
 *
 * On Android the 144dp menu centers over the measured button, sits as
 * close above it as the window permits, keeps 48dp rows and scrolls only
 * when the window is too short (mobile DESIGN.md, Video player). The menu
 * blurs the video under a dark veil ([videoGlass]), or is opaque where it
 * cannot. Back, a tap outside or a choice
 * closes it. [open] is hoisted so the integration can keep the chrome up
 * while it shows. A held press lets the viewer slide onto a rate and release
 * to select it in one gesture.
 */
@Composable
fun PlayerSpeedMenu(
  state: PlayerSpeedState,
  open: Boolean,
  onOpenChange: (Boolean) -> Unit,
  onSelect: (Double) -> Unit,
  modifier: Modifier = Modifier,
  size: Dp = 36.dp,
  iconSize: Dp = 18.dp,
  visible: Boolean = true,
  onWake: () -> Unit = {},
) {
  val normal = abs(state.rate - 1) < 0.001
  val label = PlayerTimelineMath.speedLabel(state.rate)
  val drag = remember { MenuDrag() }
  val haptics = LocalHaptics.current
  Box(modifier) {
    PlayerChromeButton(
      contentDescription = stringResource(R.string.player_speed),
      stateDescription = label,
      onClick = { onOpenChange(!open) },
      modifier = Modifier.menuDragOnHold(drag, enabled = visible) {
        if (!open) {
          haptics.play(HapticFeedback.selection)
          onOpenChange(true)
        }
      },
      // on while the menu shows or the rate is not 1x, as expo.
      on = open || !normal,
      size = size,
      visible = visible,
      onWake = onWake,
    ) {
      if (normal) {
        PlayerIconView(PlayerIcon.gauge, size = iconSize)
      } else {
        Text(label, style = PlayerType.speedBadge, color = Color.White, maxLines = 1, softWrap = false)
      }
    }
    PlayerSpeedMenuPopup(
      open = open,
      drag = drag,
      rate = state.rate,
      speeds = state.speeds,
      onDismiss = { onOpenChange(false) },
      onSelect = { rate ->
        onSelect(rate)
        onOpenChange(false)
      },
    )
  }
}

/** The menu's width and row height on Android. */
object PlayerSpeedMenuMetrics {
  val width: Dp = 144.dp
  val rowHeight: Dp = 48.dp

  /** The expo android anchored menu: 20dp corners and 4dp padding. */
  val radius: Dp = 20.dp
  val padding: Dp = 4.dp

  /** Rows and the drag highlight are concentric with the menu: its corner less its padding. */
  val rowRadius: Dp = radius - padding

  /** Room between the 48dp target and the menu: 10dp from the 36dp circle. */
  val gap: Dp = 4.dp

  /** The menu keeps this margin from the window edges. */
  val margin: Dp = 8.dp

  /** Clear room around the menu inside its popup, whose window would cut the shadow off at the menu's edge. */
  val shadowRoom: Dp = 40.dp

  /**
   * Where the menu goes: centered on the anchor, above it when it fits,
   * else below it, else pinned inside the window. Kept apart from the
   * popup so it tests on the JVM.
   */
  fun position(anchor: IntRect, window: IntSize, menu: IntSize, gapPx: Int, marginPx: Int): IntOffset {
    val maxX = max(marginPx, window.width - marginPx - menu.width)
    val x = (anchor.center.x - menu.width / 2).coerceIn(marginPx, maxX)
    val above = anchor.top - gapPx - menu.height
    val below = anchor.bottom + gapPx
    val y = when {
      above >= marginPx -> above
      below + menu.height <= window.height - marginPx -> below
      else -> max(marginPx, window.height - marginPx - menu.height)
    }
    return IntOffset(x, y)
  }
}

@Composable
private fun PlayerSpeedMenuPopup(
  open: Boolean,
  drag: MenuDrag,
  rate: Double,
  speeds: List<Double>,
  onDismiss: () -> Unit,
  onSelect: (Double) -> Unit,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val haptics = LocalHaptics.current
  val visibility = remember { MutableTransitionState(false) }
  visibility.targetState = open
  if (!visibility.currentState && !visibility.targetState) return

  val title = stringResource(R.string.player_speed)
  val provider = rememberSpeedMenuPosition()
  val dismiss by rememberUpdatedState(onDismiss)
  Popup(
    popupPositionProvider = provider,
    onDismissRequest = onDismiss,
    // The button owns the original touch until release. A regular tap opens a focusable menu.
    // the shadow's room reaches past the screen's edge, so the window must not be pushed back inside it.
    properties = PopupProperties(focusable = !drag.isTracking, clippingEnabled = false),
  ) {
    // grows from the button below it over 190ms from 0.94 and closes in 130ms, the
    // expo android anchored menu; a fade alone with reduce motion.
    val origin = TransformOrigin(0.5f, 1f)
    AnimatedVisibility(
      visibleState = visibility,
      enter = if (reduceMotion) fadeIn(PlayerMotion.ease(190)) else fadeIn(PlayerMotion.ease(190)) + scaleIn(PlayerMotion.ease(190), initialScale = 0.94f, transformOrigin = origin),
      exit = if (reduceMotion) fadeOut(PlayerMotion.ease(130)) else fadeOut(PlayerMotion.ease(130)) + scaleOut(PlayerMotion.ease(130), targetScale = 0.94f, transformOrigin = origin),
    ) {
      val shape = RoundedCornerShape(PlayerSpeedMenuMetrics.radius)
      val rowShape = RoundedCornerShape(PlayerSpeedMenuMetrics.rowRadius)
      Box(
        Modifier
          // a tap in the shadow's room lands in this popup, so it closes the menu here, as a tap outside does.
          .pointerInput(Unit) { detectTapGestures { dismiss() } }
          .padding(PlayerSpeedMenuMetrics.shadowRoom)
          .width(PlayerSpeedMenuMetrics.width)
          .glassShadow(PlayerSpeedMenuMetrics.radius)
          .clip(shape)
          // the popup is its own window; the glass maps by screen position, so it still lines up.
          .videoGlass(veil = PlayerColors.menuGlass, fallback = PlayerColors.menuFill)
          .verticalScroll(rememberScrollState())
          .padding(PlayerSpeedMenuMetrics.padding)
          .semantics { paneTitle = title }
          .selectableGroup(),
      ) {
        // the only fill is the highlight under the finger; the chosen speed shows a check, as an ios menu does.
        MenuDragColumn(drag, fill = PlayerColors.menuSelectedFill, radius = PlayerSpeedMenuMetrics.rowRadius) {
          for (speed in speeds) {
            val selected = abs(speed - rate) < 0.001
            Row(
              Modifier
                .fillMaxWidth()
                .heightIn(min = PlayerSpeedMenuMetrics.rowHeight)
                .menuDragRow(drag, enabled = open) { onSelect(speed) }
                .clip(rowShape)
                .selectable(
                  selected = selected,
                  role = Role.RadioButton,
                  interactionSource = null,
                  indication = ripple(bounded = true, color = Color.White),
                ) {
                  haptics.play(HapticFeedback.selection)
                  onSelect(speed)
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                PlayerTimelineMath.speedLabel(speed),
                modifier = Modifier.weight(1f),
                style = PlayerType.speedRow,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              // the check alone marks the choice, so a drag never stacks a second pill on the chosen row.
              Box(Modifier.width(18.dp), contentAlignment = Alignment.Center) {
                if (selected) PlayerIconView(PlayerIcon.check, size = 16.dp)
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun rememberSpeedMenuPosition(): PopupPositionProvider {
  val density = androidx.compose.ui.platform.LocalDensity.current
  return remember(density) {
    val gap = with(density) { PlayerSpeedMenuMetrics.gap.roundToPx() }
    val margin = with(density) { PlayerSpeedMenuMetrics.margin.roundToPx() }
    val room = with(density) { PlayerSpeedMenuMetrics.shadowRoom.roundToPx() }
    object : PopupPositionProvider {
      override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        // the menu finds its place by the button without the room around it.
        val menu = IntSize(popupContentSize.width - room * 2, popupContentSize.height - room * 2)
        return PlayerSpeedMenuMetrics.position(anchorBounds, windowSize, menu, gap, margin) - IntOffset(room, room)
      }
    }
  }
}
