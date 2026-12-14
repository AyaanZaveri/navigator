package app.navigator.ui.settings

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.AppContainer
import app.navigator.R
import app.navigator.ask.AskAvailability
import app.navigator.ask.AskEngineKind
import app.navigator.ask.AskOpenModelInfo
import app.navigator.ui.components.NavigatorButton
import app.navigator.ui.components.NavigatorButtonStyle
import app.navigator.ui.components.groupedSection
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.TypeRole

/** What the Ask Navigator section shows, collected from the app container. */
internal data class AskSettingsState(
  val enabled: Boolean,
  val availability: AskAvailability,
  val openModel: AskOpenModelInfo?,
)

/** What the section's controls do. */
internal data class AskSettingsActions(
  val setEnabled: (Boolean) -> Unit,
  val download: () -> Unit,
  val cancelDownload: () -> Unit,
  val delete: () -> Unit,
)

@Composable
internal fun collectAskSettings(container: AppContainer): AskSettingsState {
  val enabled by container.appSettings.askNavigatorEnabled.collectAsStateWithLifecycle()
  val availability by container.askEngines.availability.collectAsStateWithLifecycle()
  val openModel by container.askEngines.openModel.collectAsStateWithLifecycle()
  return AskSettingsState(enabled, availability, openModel)
}

internal fun askSettingsActions(container: AppContainer): AskSettingsActions = AskSettingsActions(
  setEnabled = container.appSettings::setAskNavigatorEnabled,
  download = container.askEngines::downloadModel,
  cancelDownload = container.askEngines::cancelDownload,
  delete = container.askEngines::deleteModel,
)

/**
 * The Ask Navigator toggle, ported from `SettingsView.swift`, with a footer
 * that names the model it runs on. Hidden on devices that cannot run a
 * model, and while the check is still going. Android can also download an
 * open model, so the section lists it with Download, Cancel or Delete.
 * [onDeleteRequest] asks for confirmation before [AskSettingsActions.delete].
 */
internal fun LazyListScope.askNavigatorSettingsSection(
  resources: Resources,
  state: AskSettingsState,
  actions: AskSettingsActions,
  formatBytes: (Long) -> String,
  onDeleteRequest: () -> Unit,
) {
  if (state.availability is AskAvailability.Unsupported || state.availability is AskAvailability.Checking) return
  val model = state.openModel
  val engineName = askEngineName(state.availability, model) ?: resources.getString(R.string.settings_ask_gemini_nano)
  groupedSection(key = "ask-navigator", footer = resources.getString(R.string.settings_ask_footer, engineName)) {
    row(key = "ask-toggle", onClick = { actions.setEnabled(!state.enabled) }, role = Role.Switch) {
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
    if (model != null) {
      val downloading = state.availability as? AskAvailability.ModelDownloading
      val detail = when {
        downloading != null -> resources.getString(R.string.settings_ask_model_downloading, formatBytes(downloading.downloadedBytes), formatBytes(downloading.totalBytes))
        model.downloaded -> resources.getString(R.string.settings_ask_model_downloaded, formatBytes(model.bytes))
        else -> resources.getString(R.string.settings_ask_model_not_downloaded, formatBytes(model.bytes))
      }
      row(key = "ask-model") {
        Column(
          Modifier
            .weight(1f)
            .semantics(mergeDescendants = true) { },
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Text(model.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
          // the amount changes while it downloads, so its digits keep one width
          Text(detail, style = TypeRole.rowDetail.style.copy(fontFeatureSettings = "tnum"), color = NavigatorTheme.palette.mutedForeground)
        }
        when {
          downloading != null -> AskModelButton(resources.getString(R.string.settings_ask_model_cancel), NavigatorButtonStyle.Variant.secondary, "settings-ask-model-cancel", actions.cancelDownload)
          model.downloaded -> AskModelButton(resources.getString(R.string.settings_ask_model_delete), NavigatorButtonStyle.Variant.destructive, "settings-ask-model-delete", onDeleteRequest)
          else -> AskModelButton(resources.getString(R.string.settings_ask_model_download), NavigatorButtonStyle.Variant.secondary, "settings-ask-model-download", actions.download)
        }
      }
    }
  }
}

/** The name of the model Ask Navigator runs on now, or null for Gemini Nano. */
internal fun askEngineName(availability: AskAvailability, model: AskOpenModelInfo?): String? = when (availability) {
  is AskAvailability.Available -> if (availability.engine == AskEngineKind.openModel) model?.name else null
  is AskAvailability.ModelNeeded -> availability.modelName
  is AskAvailability.ModelDownloading -> availability.modelName
  AskAvailability.Preparing, AskAvailability.Checking, AskAvailability.Unsupported -> null
}

@Composable
private fun AskModelButton(label: String, variant: NavigatorButtonStyle.Variant, tag: String, onClick: () -> Unit) {
  NavigatorButton(onClick = onClick, modifier = Modifier.testTag(tag), variant = variant, size = NavigatorButtonStyle.Size.compact) {
    Text(label, maxLines = 1)
  }
}

/** Confirms deleting the downloaded model, which turns Ask Navigator off until it downloads again. */
@Composable
internal fun AskModelDeleteDialog(model: AskOpenModelInfo, formatBytes: (Long) -> String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    confirmButton = {
      TextButton(onClick = onConfirm, modifier = Modifier.testTag("settings-ask-model-delete-confirm")) {
        Text(stringResource(R.string.settings_ask_delete_confirm), color = NavigatorTheme.palette.destructive)
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_ask_delete_cancel)) } },
    title = { Text(stringResource(R.string.settings_ask_delete_title, model.name)) },
    text = { Text(stringResource(R.string.settings_ask_delete_message, formatBytes(model.bytes))) },
  )
}
