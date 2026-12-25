package app.navigator.ui.player.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.StreamingQuality
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.NavigatorTheme

// parity: player.quality-picker
/**
 * The streaming quality choice in the tracks drawer's Video section, as
 * `PlayerQualityPicker.swift` keeps it in the drawer instead of adding a
 * chrome button. On Android it is a disclosure row that opens the
 * qualities in place, as drawer rows (fourteen choices are too many for a
 * menu over the video). A choice reopens the stream at the same position.
 *
 * [label] names a quality ("Original", "8 Mbps").
 */
@Composable
fun ColumnScope.PlayerQualityPicker(
  quality: StreamingQuality,
  label: (StreamingQuality) -> String,
  onSelect: (StreamingQuality) -> Unit,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val haptics = LocalHaptics.current
  val sizes = LocalPlayerDrawerSizes.current
  var expanded by rememberSaveable { mutableStateOf(false) }
  val title = stringResource(R.string.settings_streaming_quality)
  val current = label(quality)
  val stateLabel = stringResource(if (expanded) R.string.player_expanded else R.string.player_collapsed)
  val shape = RoundedCornerShape(PlayerDrawerMetrics.rowRadius)
  val chevron by animateFloatAsState(
    targetValue = if (expanded) 180f else 0f,
    animationSpec = PlayerMotion.ease(if (reduceMotion) 0 else 200),
    label = "quality chevron",
  )
  Row(
    Modifier
      .fillMaxWidth()
      .heightIn(min = sizes.rowHeight.dp)
      .clip(shape)
      .clickable(interactionSource = null, indication = ripple(bounded = true, color = Color.White), role = Role.Button) {
        haptics.play(HapticFeedback.selection)
        expanded = !expanded
      }
      .semantics(mergeDescendants = true) {
        contentDescription = "$title, $current"
        stateDescription = stateLabel
      }
      .padding(horizontal = sizes.rowPadding.dp, vertical = sizes.rowPaddingVertical.dp),
    horizontalArrangement = Arrangement.spacedBy(sizes.rowSpacing.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(title, Modifier.weight(1f), style = PlayerType.drawerRow(sizes), color = PlayerColors.drawerRow, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(current, style = PlayerType.drawerDetail(sizes), color = PlayerColors.drawerDetail, maxLines = 1)
    Box(Modifier.width(sizes.leadingWidth.dp), contentAlignment = Alignment.Center) {
      PlayerIconView(PlayerIcon.chevronDown, Modifier.graphicsLayer { rotationZ = chevron }, size = sizes.checkSize.dp, color = PlayerColors.drawerIcon)
    }
  }
  AnimatedVisibility(
    visible = expanded,
    enter = if (reduceMotion) fadeIn(PlayerMotion.ease(150)) else fadeIn(PlayerMotion.ease(200)) + expandVertically(PlayerMotion.ease(200)),
    exit = if (reduceMotion) fadeOut(PlayerMotion.ease(120)) else fadeOut(PlayerMotion.ease(150)) + shrinkVertically(PlayerMotion.ease(150)),
  ) {
    Column(Modifier.selectableGroup().padding(start = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      for (choice in StreamingQuality.entries) {
        PlayerDrawerRow(
          label = label(choice),
          selected = choice == quality,
          onClick = {
            expanded = false
            if (choice != quality) onSelect(choice)
          },
        )
      }
    }
  }
}
