package app.navigator.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.InMemorySecureStore
import app.navigator.core.MetadataSettings
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.ListFooter
import app.navigator.ui.components.ListHeader
import app.navigator.ui.components.NavigatorButton
import app.navigator.ui.components.NavigatorButtonStyle
import app.navigator.ui.components.NavigatorTextField
import app.navigator.ui.components.groupedSection
import app.navigator.ui.navigation.AppRouter
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.signin.personFacingMessage
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/**
 * One API key (`Route.MetadataCredential`, `tmdb` or `mdblist`), ported
 * from `MetadataCredentialView`: a secure field with Save at the top, and
 * Remove in red once a key is saved. Saving or removing returns to
 * Settings. The key goes only to `MetadataSettings`, which keeps it in the
 * secure store.
 */
@Composable
fun MetadataCredentialScreen(id: String) {
  MetadataCredentialContent(id, LocalAppContainer.current.metadataSettings)
}

@Composable
private fun MetadataCredentialContent(id: String, settings: MetadataSettings) {
  val credential = MetadataCredential.fromRawValue(id)
  if (credential == null) {
    SettingsPage(title = stringResource(R.string.metadata_credential_title)) {
      item(key = "missing") {
        Text(
          stringResource(R.string.metadata_credential_missing),
          modifier = Modifier
            .fillMaxWidth()
            .padding(Spacing.xxl),
          style = TypeRole.caption.style,
          color = NavigatorTheme.palette.mutedForeground,
          textAlign = TextAlign.Center,
        )
      }
    }
    return
  }

  val router = LocalAppRouter.current
  val haptics = LocalHaptics.current
  val resources = LocalResources.current
  val scope = rememberCoroutineScope()
  val preferences by settings.preferences.collectAsStateWithLifecycle()
  val saving by settings.isSaving.collectAsStateWithLifecycle()
  val draft = rememberTextFieldState()
  val focus = remember { FocusRequester() }
  var error by remember { mutableStateOf<String?>(null) }
  val saved = credential.value(preferences) != null
  val value = draft.text.trim().toString()

  val update: (String?) -> Unit = { newValue ->
    if (!settings.isSaving.value) {
      error = null
      scope.launch {
        try {
          settings.save(credential.set(newValue, settings.preferences.value))
          haptics.play(HapticFeedback.selection)
          router.pop()
        } catch (cancel: CancellationException) {
          throw cancel
        } catch (failure: Throwable) {
          error = personFacingMessage(failure) ?: resources.getString(R.string.metadata_save_failed)
        }
      }
    }
  }
  val commit = { if (value.isNotEmpty()) update(value) }

  // an empty key opens the keyboard at once, as the swift page focuses the field.
  LaunchedEffect(Unit) { if (!saved) focus.requestFocus() }

  SettingsPage(
    title = credential.title,
    actions = {
      if (saving) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(Modifier.size(18.dp), color = NavigatorTheme.palette.mutedForeground, strokeWidth = 2.dp)
        }
      } else {
        NavigatorButton(onClick = commit, variant = NavigatorButtonStyle.Variant.link, enabled = value.isNotEmpty()) {
          Text(stringResource(R.string.metadata_save), maxLines = 1)
        }
      }
    },
  ) {
    item(key = "field") {
      Box(Modifier.padding(start = Spacing.l, end = Spacing.l, top = Spacing.xxl)) {
        ListHeader(resources.getString(credential.labelRes), Modifier.padding(start = Spacing.s, bottom = Spacing.s))
      }
    }
    item(key = "input") {
      NavigatorTextField(
        state = draft,
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = Spacing.l)
          .focusRequester(focus),
        placeholder = if (saved) resources.getString(credential.replaceRes) else resources.getString(credential.placeholderRes),
        enabled = !saving,
        secure = true,
        keyboardOptions = KeyboardOptions(
          capitalization = KeyboardCapitalization.None,
          autoCorrectEnabled = false,
          keyboardType = KeyboardType.Password,
          imeAction = ImeAction.Done,
        ),
        onKeyboardAction = { commit() },
      )
    }
    item(key = "footer") {
      val message = error
      ListFooter(
        message ?: if (saved) {
          resources.getString(R.string.metadata_saved_help, resources.getString(credential.helpRes))
        } else {
          resources.getString(credential.helpRes)
        },
        modifier = Modifier
          .padding(horizontal = Spacing.xxl, vertical = Spacing.s)
          .semantics { if (message != null) liveRegion = LiveRegionMode.Polite },
        isError = message != null,
      )
    }
    if (saved) {
      groupedSection(key = "remove") {
        buttonRow(
          key = "remove",
          label = resources.getString(credential.removeRes),
          color = { NavigatorTheme.palette.destructive },
          enabled = !saving,
          centered = false,
          onClick = { update(null) },
        )
      }
    }
  }
}

@Preview(heightDp = 480)
@Composable
private fun MetadataCredentialScreenPreview() {
  NavigatorTheme(darkTheme = false) {
    val settings = remember { MetadataSettings(store = InMemorySecureStore()).apply { restore() } }
    androidx.compose.runtime.CompositionLocalProvider(LocalAppRouter provides AppRouter()) {
      MetadataCredentialContent("tmdb", settings)
    }
  }
}
