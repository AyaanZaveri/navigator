package app.navigator.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.QuickConnect
import app.navigator.core.QuickConnectError
import app.navigator.core.authorizeQuickConnect
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.ListFooter
import app.navigator.ui.components.ListHeader
import app.navigator.ui.components.NavigatorTextField
import app.navigator.ui.components.groupedSection
import app.navigator.ui.navigation.AppRouter
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.signin.personFacingMessage
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Approves another device's Quick Connect code for the signed-in user,
 * the logic behind [AuthorizeDeviceScreen].
 */
class AuthorizeDeviceModel(
  private val authorize: suspend (code: String) -> Unit,
  private val scope: CoroutineScope,
) {
  sealed interface Outcome {
    data object Authorized : Outcome

    /** [message] is null when the failure has no person-facing text. */
    data class Failed(val message: String?) : Outcome
  }

  data class State(val working: Boolean = false, val outcome: Outcome? = null)

  private val _state = MutableStateFlow(State())
  val state: StateFlow<State> = _state.asStateFlow()

  /** The person typed again: an old result no longer applies. */
  fun edited(code: String) {
    if (code.isNotEmpty() && _state.value.outcome != null) _state.update { it.copy(outcome = null) }
  }

  /**
   * Sends [code] when it is complete. Returns true when the request started.
   * [onAuthorized] runs after the server approves, to clear the field.
   */
  fun submit(code: String, onAuthorized: () -> Unit = {}): Boolean {
    if (_state.value.working) return false
    if (!QuickConnect.isComplete(code)) {
      _state.value = State(outcome = Outcome.Failed(QuickConnectError.IncompleteCode.message))
      return false
    }
    _state.value = State(working = true)
    val submitted = QuickConnect.normalizedCode(code)
    scope.launch {
      try {
        authorize(submitted)
        onAuthorized()
        _state.value = State(outcome = Outcome.Authorized)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Throwable) {
        _state.value = State(outcome = Outcome.Failed(personFacingMessage(error)))
      }
    }
    return true
  }
}

/** Keeps only the digits of a code, at most six, so a pasted "123 456" still works. */
private val CodeDigits = InputTransformation {
  val digits = QuickConnect.normalizedCode(asCharSequence().toString())
  if (digits != asCharSequence().toString()) replace(0, length, digits)
}

// parity: account.authorize-device
/**
 * The Quick Connect form that approves another device's code
 * (`Route.AuthorizeDevice`), ported from `AuthorizeDeviceView.swift`: the
 * code field, then Authorize. The footer explains the field, or shows the
 * result.
 */
@Composable
fun AuthorizeDeviceScreen() {
  val model = LocalAppContainer.current.appModel
  val service by model.service.collectAsStateWithLifecycle()
  AuthorizeDeviceContent(authorize = { code -> checkNotNull(service).authorizeQuickConnect(code) })
}

@Composable
private fun AuthorizeDeviceContent(authorize: suspend (String) -> Unit) {
  val haptics = LocalHaptics.current
  val resources = LocalResources.current
  val scope = rememberCoroutineScope()
  val latestAuthorize by androidx.compose.runtime.rememberUpdatedState(authorize)
  val model = remember(scope) { AuthorizeDeviceModel({ latestAuthorize(it) }, scope) }
  val state by model.state.collectAsStateWithLifecycleOrValue(model.state)
  val code = rememberTextFieldState()
  val focus = remember { FocusRequester() }

  LaunchedEffect(model) { snapshotFlow { code.text.toString() }.drop(1).collect(model::edited) }
  // the outcome lands after the server replies; the submit already played its press.
  LaunchedEffect(state.outcome) {
    when (state.outcome) {
      AuthorizeDeviceModel.Outcome.Authorized -> haptics.play(HapticFeedback.success)
      is AuthorizeDeviceModel.Outcome.Failed -> haptics.play(HapticFeedback.failure)
      else -> Unit
    }
  }
  // the field is the page's only input, so it takes focus at once, as in the swift page.
  LaunchedEffect(Unit) { focus.requestFocus() }

  val submit = {
    if (model.submit(code.text.toString(), onAuthorized = { code.clearText() })) haptics.play(HapticFeedback.impact)
  }

  SettingsPage(title = stringResource(R.string.authorize_device_page_title)) {
    item(key = "header") {
      Box(Modifier.padding(start = Spacing.l, end = Spacing.l, top = Spacing.xxl)) {
        ListHeader(resources.getString(R.string.authorize_device_header), Modifier.padding(start = Spacing.s, bottom = Spacing.s))
      }
    }
    item(key = "input") {
      NavigatorTextField(
        state = code,
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = Spacing.l)
          .focusRequester(focus),
        placeholder = resources.getString(R.string.authorize_device_placeholder),
        label = resources.getString(R.string.authorize_device_label),
        enabled = !state.working,
        inputTransformation = CodeDigits,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        onKeyboardAction = { submit() },
      )
    }
    item(key = "footer") {
      val outcome = state.outcome
      ListFooter(
        when (outcome) {
          AuthorizeDeviceModel.Outcome.Authorized -> resources.getString(R.string.authorize_device_success)
          is AuthorizeDeviceModel.Outcome.Failed -> outcome.message ?: resources.getString(R.string.authorize_device_failed)
          null -> resources.getString(R.string.authorize_device_footer)
        },
        modifier = Modifier
          .padding(horizontal = Spacing.xxl, vertical = Spacing.s)
          // the result is read out when it appears, as the swift announcement does.
          .semantics { if (outcome != null) liveRegion = LiveRegionMode.Polite },
        isError = outcome is AuthorizeDeviceModel.Outcome.Failed,
      )
    }
    groupedSection(key = "authorize") {
      buttonRow(
        key = "authorize",
        label = resources.getString(R.string.authorize_device_submit),
        working = state.working,
        onClick = submit,
      )
    }
  }
}

@Composable
private fun <T> StateFlow<T>.collectAsStateWithLifecycleOrValue(key: Any): androidx.compose.runtime.State<T> =
  if (LocalInspectionMode.current) remember(key) { androidx.compose.runtime.mutableStateOf(value) } else collectAsStateWithLifecycle()

@Preview(heightDp = 480)
@Composable
private fun AuthorizeDeviceScreenPreview() {
  NavigatorTheme(darkTheme = false) {
    androidx.compose.runtime.CompositionLocalProvider(LocalAppRouter provides AppRouter()) {
      AuthorizeDeviceContent(authorize = {})
    }
  }
}
