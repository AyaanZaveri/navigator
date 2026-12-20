package app.navigator.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.ui.components.AnchoredMenu
import app.navigator.ui.components.DisclosureChevron
import app.navigator.ui.components.GroupedSectionScope
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.MenuChoice
import app.navigator.ui.components.MenuDrag
import app.navigator.ui.components.menuDragOnHold
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing

// row builders for the settings lists, on top of `groupedSection`. each mirrors a swiftui
// control in a grouped form: Toggle, Picker(.menu), NavigationLink, LabeledContent, Button.

/**
 * Which menu row is open. One list has at most one open menu, as one
 * SwiftUI menu picker opens at a time.
 */
@Stable
class SettingsMenuState {
  internal val drag = MenuDrag()
  var openKey: String? by mutableStateOf(null)
    private set

  fun open(key: String) {
    openKey = key
  }

  fun close() {
    openKey = null
  }
}

/**
 * A row with a label and a switch. The whole row toggles, and TalkBack
 * reads it as one switch with its state. A disabled row (loading, saving)
 * keeps the switch visible but dimmed.
 */
internal fun GroupedSectionScope.toggleRow(
  key: String,
  label: String,
  checked: Boolean,
  onChange: (Boolean) -> Unit,
  enabled: Boolean = true,
  leading: (@Composable () -> Unit)? = null,
  rowModifier: @Composable () -> Modifier = { Modifier },
  itemModifier: LazyItemScope.() -> Modifier = { Modifier },
) {
  row(
    key = key,
    onClick = if (enabled) ({ onChange(!checked) }) else null,
    role = Role.Switch,
    modifier = rowModifier,
    itemModifier = itemModifier,
    // the haptic names the state the switch moves to.
    haptic = if (checked) HapticFeedback.toggleOff else HapticFeedback.toggleOn,
  ) {
    RowContent(merge = !enabled) {
      leading?.invoke()
      Text(label, Modifier.weight(1f))
      Switch(
        checked = checked,
        // the row handles the click, so the switch and row never toggle twice.
        onCheckedChange = null,
        enabled = enabled,
        colors = SwitchDefaults.colors(uncheckedBorderColor = Color.Transparent),
        modifier = Modifier.semantics {
          toggleableState = ToggleableState(checked)
          if (!enabled) disabled()
        },
      )
    }
  }
}

/**
 * A menu picker row: the label, then the current value and an up-down
 * chevron that open a menu of [options] with a check on the selected one.
 * [onSelect] runs only for a different choice.
 */
internal fun <T> GroupedSectionScope.pickerRow(
  key: String,
  label: String,
  options: List<T>,
  selected: T,
  optionLabel: (T) -> String,
  menu: SettingsMenuState,
  onSelect: (T) -> Unit,
  enabled: Boolean = true,
) {
  row(
    key = key,
    onClick = if (enabled) ({ menu.open(key) }) else null,
    role = Role.DropdownList,
    modifier = { Modifier.menuDragOnHold(menu.drag, enabled) { menu.open(key) } },
  ) {
    RowContent(merge = !enabled) {
      Text(label, Modifier.weight(1f))
      // the value fills its share and hugs the trailing edge; a non-filling weight left it mid-row.
      Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
        Box {
          Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
            Text(
              optionLabel(selected),
              modifier = Modifier.weight(1f, fill = false),
              color = NavigatorTheme.palette.mutedForeground,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              textAlign = TextAlign.End,
            )
            LucideIcon(Lucide.chevronsUpDown, size = 16.dp, tint = NavigatorTheme.palette.mutedForeground)
          }
          // the shared anchored menu at the value, with a check and fill on the current choice.
          AnchoredMenu(expanded = menu.openKey == key, onDismissRequest = menu::close, title = label, drag = menu.drag) {
            options.forEach { option ->
              val isSelected = option == selected
              MenuChoice(optionLabel(option), selected = isSelected, onClick = { if (!isSelected) onSelect(option) })
            }
          }
        }
      }
    }
  }
}

/** A row that opens another page, with an optional muted [value] before the chevron. */
internal fun GroupedSectionScope.navigationRow(
  key: String,
  label: String,
  onClick: () -> Unit,
  value: String? = null,
  leading: (@Composable () -> Unit)? = null,
) {
  row(key = key, onClick = onClick) {
    leading?.invoke()
    Text(label, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    value?.let { Text(it, color = NavigatorTheme.palette.mutedForeground, maxLines = 1) }
    DisclosureChevron()
  }
}

/** A read-only label and value, as `LabeledContent`. */
internal fun GroupedSectionScope.valueRow(key: String, label: String, value: String) {
  row(key = key) {
    RowContent(merge = true) {
      Text(label, Modifier.weight(1f))
      Text(value, color = NavigatorTheme.palette.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

/**
 * A whole-row button with centered text, such as Sign out (in red) or
 * Authorize. Shows a spinner while [working].
 */
internal fun GroupedSectionScope.buttonRow(
  key: String,
  label: String,
  onClick: () -> Unit,
  color: @Composable () -> Color = { NavigatorTheme.palette.primary },
  enabled: Boolean = true,
  working: Boolean = false,
  centered: Boolean = true,
) {
  row(key = key, onClick = if (enabled && !working) onClick else null) {
    RowContent(merge = !enabled || working, centered = centered) {
      val tint = color()
      if (working) CircularProgressIndicator(Modifier.size(16.dp), color = tint, strokeWidth = 2.dp)
      Text(label, color = if (enabled) tint else tint.copy(alpha = 0.5f), maxLines = 1)
    }
  }
}

/**
 * Lays out a row's content. Without a click the row does not merge its
 * children for TalkBack, so [merge] does it here, keeping label and state
 * one stop.
 */
@Composable
private fun RowScope.RowContent(merge: Boolean, centered: Boolean = false, content: @Composable RowScope.() -> Unit) {
  Row(
    Modifier
      .weight(1f)
      .then(if (merge) Modifier.semantics(mergeDescendants = true) { } else Modifier),
    horizontalArrangement = if (centered) Arrangement.spacedBy(Spacing.s, Alignment.CenterHorizontally) else Arrangement.spacedBy(Spacing.m),
    verticalAlignment = Alignment.CenterVertically,
    content = content,
  )
}
