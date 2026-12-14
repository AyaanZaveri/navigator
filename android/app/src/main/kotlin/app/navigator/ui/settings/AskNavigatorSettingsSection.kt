package app.navigator.ui.settings

import android.content.res.Resources
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.AppContainer
import app.navigator.R
import app.navigator.ask.AskAvailability
import app.navigator.core.HapticFeedback
import app.navigator.ui.components.groupedSection

/** What the Ask Navigator section shows, collected from the app container. */
internal data class AskSettingsState(
  val enabled: Boolean,
  val availability: AskAvailability,
)

/** What the section's control does. */
internal data class AskSettingsActions(
  val setEnabled: (Boolean) -> Unit,
)

@Composable
internal fun collectAskSettings(container: AppContainer): AskSettingsState {
  val enabled by container.appSettings.askNavigatorEnabled.collectAsStateWithLifecycle()
  val availability by container.askEngines.availability.collectAsStateWithLifecycle()
  return AskSettingsState(enabled, availability)
}

internal fun askSettingsActions(container: AppContainer): AskSettingsActions = AskSettingsActions(
  setEnabled = container.appSettings::setAskNavigatorEnabled,
)

/**
 * The Ask Navigator toggle, ported from `SettingsView.swift`. Hidden on
 * phones without a Gemini Nano that calls functions, and while the check
 * is still going, as iOS hides it without Apple Intelligence.
 */
internal fun LazyListScope.askNavigatorSettingsSection(
  resources: Resources,
  state: AskSettingsState,
  actions: AskSettingsActions,
) {
  if (!state.availability.showsLauncher) return
  groupedSection(key = "ask-navigator", footer = resources.getString(R.string.settings_ask_footer)) {
    row(
      key = "ask-toggle",
      onClick = { actions.setEnabled(!state.enabled) },
      role = Role.Switch,
      haptic = if (state.enabled) HapticFeedback.toggleOff else HapticFeedback.toggleOn,
    ) {
      Text(resources.getString(R.string.settings_ask_navigator), Modifier.weight(1f))
      Switch(
        checked = state.enabled,
        // the row handles the click, so the switch and row never toggle twice.
        onCheckedChange = null,
        colors = SwitchDefaults.colors(uncheckedBorderColor = Color.Transparent),
        modifier = Modifier
          .testTag("settings-ask-navigator")
          .semantics { toggleableState = ToggleableState(state.enabled) },
      )
    }
  }
}
