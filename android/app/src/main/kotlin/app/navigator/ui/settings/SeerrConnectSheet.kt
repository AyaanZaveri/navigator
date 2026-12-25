package app.navigator.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.core.SeerrAccount
import app.navigator.core.SeerrCredentials
import app.navigator.core.SeerrError
import app.navigator.core.SeerrMethod
import app.navigator.core.runCatchingCancellable
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.FloatingSheet
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.NavigatorFieldStyle
import app.navigator.ui.components.NavigatorTextField
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.Segment
import app.navigator.ui.components.SegmentedControl
import app.navigator.ui.components.SeerrMark
import app.navigator.ui.components.rememberFloatingSheetState
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Connects Seerr over the same floating sheet as Jellyfin's sign-in: the
 * backdrop, Back (with the predictive preview) and a downward drag dismiss
 * it. [jellyfinUser] fills the username, since most Seerr servers sign in
 * with the Jellyfin account.
 */
@Composable
internal fun SeerrConnectSheet(visible: Boolean, jellyfinUser: String?, onDismiss: () -> Unit) {
  if (!visible) return
  val container = LocalAppContainer.current
  val dismiss by rememberUpdatedState(onDismiss)
  val sheet = rememberFloatingSheetState()
  val scope = rememberCoroutineScope()
  var closing by remember { mutableStateOf(false) }
  // slide the sheet away first, then drop it from composition.
  val close = {
    if (!closing) {
      closing = true
      scope.launch { sheet.hide() }.invokeOnCompletion { dismiss() }
    }
  }
  FloatingSheet(
    onDismissRequest = { dismiss() },
    state = sheet,
    paneTitle = stringResource(R.string.seerr_dialog_label),
  ) {
    Box(
      Modifier
        .weight(1f, fill = false)
        .fillMaxWidth()
        // the form scrolls only when large text or the keyboard leaves too little room.
        .verticalScroll(rememberScrollState()),
    ) {
      SeerrConnectForm(account = container.seerr, jellyfinUser = jellyfinUser, onConnected = close)
    }
  }
}

/** The form's request state, apart from the composable so it can run on plain scopes. */
internal class SeerrConnectController(
  private val account: SeerrAccount,
  private val scope: CoroutineScope,
  /** The line for a failure that carries no text of its own, such as an unexpected exception. */
  private val fallbackError: String,
  private val onConnected: () -> Unit,
) {
  data class State(val working: Boolean = false, val error: String? = null)

  private val _state = MutableStateFlow(State())
  val state: StateFlow<State> = _state.asStateFlow()

  /** An edit clears the stale error. */
  fun edited() {
    if (_state.value.error != null) _state.update { it.copy(error = null) }
  }

  fun submit(address: String, credentials: SeerrCredentials) {
    if (_state.value.working) return
    _state.value = State(working = true)
    scope.launch {
      val result = runCatchingCancellable { account.connect(address, credentials) }
      result
        .onSuccess {
          _state.value = State()
          onConnected()
        }
        .onFailure { error ->
          // a refusal carries the text to show; anything else is a failure to reach the server.
          val message = (error as? SeerrError.Refused)?.message
          _state.value = State(error = message ?: fallbackError)
        }
    }
  }
}

/** The mark and heading over the connect form, as the sign-in sheet's. */
@Composable
private fun SeerrConnectForm(account: SeerrAccount, jellyfinUser: String?, onConnected: () -> Unit) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val focusManager = LocalFocusManager.current
  val scope = rememberCoroutineScope()
  val done by rememberUpdatedState(onConnected)
  val fallbackError = stringResource(R.string.seerr_generic_error)
  val controller = remember(account, scope) {
    SeerrConnectController(account, scope, fallbackError, onConnected = {
      haptics.play(HapticFeedback.success)
      done()
    })
  }
  val state by controller.state.collectAsStateWithLifecycle()
  var method by rememberSaveable { mutableStateOf(SeerrMethod.account) }
  val address = rememberTextFieldState()
  val username = rememberTextFieldState(jellyfinUser.orEmpty())
  val password = rememberTextFieldState()
  val apiKey = rememberTextFieldState()
  val submit = {
    focusManager.clearFocus()
    haptics.play(HapticFeedback.impact)
    controller.submit(
      address.text.toString(),
      if (method == SeerrMethod.key) {
        SeerrCredentials.Key(apiKey.text.toString())
      } else {
        SeerrCredentials.Account(username.text.toString(), password.text.toString())
      },
    )
  }
  val segments = listOf(
    stringResource(R.string.seerr_method_account).let { Segment(SeerrMethod.account, it, it, "seerr-method-account") },
    stringResource(R.string.seerr_method_key).let { Segment(SeerrMethod.key, it, it, "seerr-method-key") },
  )

  Column(
    Modifier
      .fillMaxWidth()
      // the sheet's 24dp handle plus 12dp here, as the sign-in form.
      .padding(start = Spacing.xl, end = Spacing.xl, top = Spacing.m, bottom = Spacing.xl),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(Spacing.xxxl),
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
      SeerrMark(size = 44.dp)
      Text(
        stringResource(R.string.seerr_dialog_label),
        modifier = Modifier.semantics { heading() },
        style = TypeRole.sheetHeading.style,
        color = palette.foreground,
        textAlign = TextAlign.Center,
      )
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xxl)) {
      Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        SegmentedControl(
          segments = segments,
          selected = method,
          onSelect = {
            method = it
            controller.edited()
          },
          accessibilityLabel = stringResource(R.string.seerr_connect_with),
          modifier = Modifier.fillMaxWidth(),
          tag = "seerr-method",
        )
        SeerrField(
          state = address,
          icon = Lucide.server,
          placeholder = stringResource(R.string.seerr_server_placeholder),
          tag = "seerr-address",
          keyboardType = KeyboardType.Uri,
          imeAction = ImeAction.Next,
          enabled = !state.working,
          onEdit = controller::edited,
        )
        if (method == SeerrMethod.account) {
          SeerrField(
            state = username,
            icon = Lucide.user,
            placeholder = stringResource(R.string.seerr_username_placeholder),
            tag = "seerr-username",
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next,
            contentType = ContentType.Username,
            enabled = !state.working,
            onEdit = controller::edited,
          )
          SeerrField(
            state = password,
            icon = Lucide.lock,
            placeholder = stringResource(R.string.seerr_password_placeholder),
            tag = "seerr-password",
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Go,
            contentType = ContentType.Password,
            secure = true,
            enabled = !state.working,
            onEdit = controller::edited,
            onGo = submit,
          )
        } else {
          SeerrField(
            state = apiKey,
            icon = Lucide.lock,
            placeholder = stringResource(R.string.seerr_key_placeholder),
            tag = "seerr-api-key",
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Go,
            secure = true,
            enabled = !state.working,
            onEdit = controller::edited,
            onGo = submit,
          )
          Text(
            stringResource(R.string.seerr_key_hint),
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.l),
            style = TypeRole.footnote.style,
            color = palette.glassMutedForeground,
          )
        }
      }

      state.error?.let { error ->
        Text(
          error,
          modifier = Modifier
            .fillMaxWidth()
            // talkback reads the failure as soon as it appears.
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("seerr-error"),
          style = TypeRole.notice.style,
          // the form sits on the translucent sheet, where plain destructive can dip below 4.5:1.
          color = palette.glassDestructive,
          textAlign = TextAlign.Center,
        )
      }

      val inProgress = stringResource(R.string.seerr_in_progress)
      PillButton(
        onClick = submit,
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 52.dp)
          .semantics { if (state.working) contentDescription = inProgress }
          .testTag("seerr-submit"),
        enabled = !state.working,
      ) {
        if (state.working) {
          CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
        }
        Text(stringResource(R.string.seerr_submit), maxLines = 1)
      }
    }
  }
}

/** One capsule field with its leading Lucide icon, as the sign-in form's. */
@Composable
private fun SeerrField(
  state: TextFieldState,
  icon: Lucide,
  placeholder: String,
  tag: String,
  keyboardType: KeyboardType,
  imeAction: ImeAction,
  enabled: Boolean,
  onEdit: () -> Unit,
  contentType: ContentType? = null,
  secure: Boolean = false,
  onGo: (() -> Unit)? = null,
) {
  val palette = NavigatorTheme.palette
  LaunchedEffect(state) {
    snapshotFlow { state.text.toString() }.collect { onEdit() }
  }
  NavigatorTextField(
    state = state,
    modifier = Modifier
      .fillMaxWidth()
      .testTag(tag)
      .semantics { if (contentType != null) this.contentType = contentType },
    placeholder = placeholder,
    style = NavigatorFieldStyle.capsule,
    enabled = enabled,
    secure = secure,
    keyboardOptions = KeyboardOptions(
      capitalization = KeyboardCapitalization.None,
      autoCorrectEnabled = false,
      keyboardType = keyboardType,
      imeAction = imeAction,
    ),
    onKeyboardAction = { onGo?.invoke() },
    leading = { LucideIcon(icon, size = 18.dp, strokeWidth = 2f, tint = palette.mutedForeground) },
  )
}
