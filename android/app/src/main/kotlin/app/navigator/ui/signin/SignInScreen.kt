package app.navigator.ui.signin

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.core.QuickConnect
import app.navigator.core.QuickConnectCode
import app.navigator.core.ResolvedServer
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.JellyfinMark
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.NavigatorFieldStyle
import app.navigator.ui.components.NavigatorTextField
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.drop

/** Where the sign-in form is shown. It changes only its margins. */
enum class SignInPresentation {
  /** The phone bottom sheet. */
  sheet,

  /** The centered dialog on roomy windows. */
  dialog,
}

// parity: account.password-sign-in
/**
 * The Jellyfin mark and heading over the sign-in form, ported from
 * `SignInView.swift` (`mobile/components/details/jellyfin-sign-in.tsx`).
 * Calls [onDismiss] once signed in, by password or Quick Connect.
 *
 * It is the content of a sheet, not a page: present it with [SignInSheet],
 * which picks a bottom sheet on phones and a dialog on roomy windows and
 * makes the form scroll above the keyboard.
 */
@Composable
fun SignInScreen(
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
  presentation: SignInPresentation = SignInPresentation.sheet,
) {
  val model = LocalAppContainer.current.appModel
  val backend = remember(model) { AppModelSignInBackend(model) }
  SignInContent(backend = backend, onSignedIn = onDismiss, modifier = modifier, presentation = presentation)
}

/** [SignInScreen] on any [backend], for previews. */
@Composable
internal fun SignInContent(
  backend: SignInBackend,
  onSignedIn: () -> Unit,
  modifier: Modifier = Modifier,
  presentation: SignInPresentation = SignInPresentation.sheet,
) {
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  val signedIn by rememberUpdatedState(onSignedIn)
  val controller = remember(backend, scope, haptics) {
    SignInController(
      backend,
      scope,
      onSignedIn = {
        // the password and quick connect paths both land here, once the server accepts.
        haptics.play(HapticFeedback.success)
        signedIn()
      },
    )
  }
  val state by controller.state.collectAsStateWithLifecycleCompat(controller)
  LaunchedEffect(state.error) { if (state.error != null) haptics.play(HapticFeedback.failure) }

  // android has no sheet toolbar for back, so system back leaves the code step first.
  BackHandler(enabled = state.usingQuickConnect) { controller.showPasswordForm() }

  // the dialog's form fills the card inside 32dp margins; the sheet uses 20dp, as on mobile.
  val side = if (presentation == SignInPresentation.dialog) Spacing.xxxl else Spacing.xl
  // a step that ends on the thin status line sits lower, so the line does not float.
  val bottom = when {
    presentation == SignInPresentation.dialog -> if (state.usingQuickConnect) Spacing.xxxl else Spacing.xxl
    state.usingQuickConnect -> Spacing.m
    else -> Spacing.xl
  }
  Column(
    modifier
      .fillMaxWidth()
      // the sheet's 24dp handle plus 12dp here matches mobile's gorhom handle and 12-point inset.
      .padding(start = side, end = side, top = if (presentation == SignInPresentation.dialog) 28.dp else Spacing.m, bottom = bottom),
    horizontalAlignment = Alignment.CenterHorizontally,
    // the gap from the heading to the code's top or the address field's top.
    verticalArrangement = Arrangement.spacedBy(Spacing.xxxl),
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
      JellyfinMark(size = 44.dp)
      Text(
        stringResource(R.string.signin_title),
        modifier = Modifier.semantics { heading() },
        style = TypeRole.sheetHeading.style,
        color = NavigatorTheme.palette.foreground,
        textAlign = TextAlign.Center,
      )
    }
    SignInForm(controller, state)
  }
}

/**
 * The fields and buttons, from `SignInForm` in `SignInView.swift`. A
 * missing address or username turns its field red, shakes it once and
 * focuses it; a failed request shows one centered line above the button.
 */
@Composable
private fun SignInForm(controller: SignInController, state: SignInController.State) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val rise = with(LocalDensity.current) { 12.dp.roundToPx() }
  // one place for both steps, so the outgoing one fades where it stands while the incoming one rises in.
  AnimatedContent(
    targetState = state.usingQuickConnect && state.quickConnectServer != null,
    transitionSpec = {
      val enter = fadeIn(Motion.easeOut(300)) +
        if (reduceMotion) fadeIn(tween(0)) else slideInVertically(Motion.easeOut(300)) { rise }
      enter togetherWith fadeOut(Motion.easeOut(150))
    },
    contentAlignment = Alignment.TopCenter,
    label = "sign in step",
  ) { quickConnect ->
    if (quickConnect) {
      QuickConnectPanel(controller)
    } else {
      PasswordForm(controller, state)
    }
  }
}

@Composable
private fun PasswordForm(controller: SignInController, state: SignInController.State) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val focusManager = LocalFocusManager.current
  val address = rememberTextFieldState()
  val username = rememberTextFieldState()
  val password = rememberTextFieldState()
  val requesters = remember { SignInController.Field.entries.associateWith { FocusRequester() } }
  var focused by remember { mutableStateOf<SignInController.Field?>(null) }

  // edits clear the stale error; a changed address looks for quick connect again.
  LaunchedEffect(controller) {
    snapshotFlow { address.text.toString() }.drop(1).collect {
      controller.edited(SignInController.Field.address)
      controller.addressChanged(it)
    }
  }
  LaunchedEffect(controller) { snapshotFlow { username.text.toString() }.drop(1).collect { controller.edited(SignInController.Field.username) } }
  LaunchedEffect(controller) { snapshotFlow { password.text.toString() }.drop(1).collect { controller.edited(SignInController.Field.password) } }

  val submit: () -> Unit = {
    val missing = controller.submit(address.text.toString(), username.text.toString(), password.text.toString())
    if (missing != null) {
      // the empty field shakes; the failure haptic lets the hand feel it too.
      haptics.play(HapticFeedback.failure)
      requesters.getValue(missing).requestFocus()
    } else {
      haptics.play(HapticFeedback.impact)
      focusManager.clearFocus()
    }
  }

  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xxl)) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
      SignInField(
        state = address,
        field = SignInController.Field.address,
        icon = Lucide.server,
        placeholder = stringResource(R.string.signin_server_placeholder),
        missingMessage = stringResource(R.string.signin_missing_address),
        controllerState = state,
        focused = focused,
        onFocus = { focused = it },
        requester = requesters.getValue(SignInController.Field.address),
        keyboardOptions = KeyboardOptions(
          capitalization = KeyboardCapitalization.None,
          autoCorrectEnabled = false,
          keyboardType = KeyboardType.Uri,
          imeAction = ImeAction.Next,
        ),
        onImeAction = { requesters.getValue(SignInController.Field.username).requestFocus() },
      )
      SignInField(
        state = username,
        field = SignInController.Field.username,
        icon = Lucide.user,
        placeholder = stringResource(R.string.signin_username_placeholder),
        missingMessage = stringResource(R.string.signin_missing_username),
        controllerState = state,
        focused = focused,
        onFocus = { focused = it },
        requester = requesters.getValue(SignInController.Field.username),
        keyboardOptions = KeyboardOptions(
          capitalization = KeyboardCapitalization.None,
          autoCorrectEnabled = false,
          keyboardType = KeyboardType.Email,
          imeAction = ImeAction.Next,
        ),
        contentType = ContentType.Username,
        onImeAction = { requesters.getValue(SignInController.Field.password).requestFocus() },
      )
      SignInField(
        state = password,
        field = SignInController.Field.password,
        icon = Lucide.lock,
        placeholder = stringResource(R.string.signin_password_placeholder),
        missingMessage = null,
        controllerState = state,
        focused = focused,
        onFocus = { focused = it },
        requester = requesters.getValue(SignInController.Field.password),
        keyboardOptions = KeyboardOptions(
          autoCorrectEnabled = false,
          keyboardType = KeyboardType.Password,
          imeAction = ImeAction.Go,
        ),
        contentType = ContentType.Password,
        secure = true,
        onImeAction = submit,
      )
    }

    state.error?.let { error ->
      Text(
        error.message ?: stringResource(R.string.signin_generic_error),
        modifier = Modifier
          .fillMaxWidth()
          // talkback reads the failure as soon as it appears, as the swift announcement does.
          .semantics { liveRegion = LiveRegionMode.Polite },
        style = TypeRole.notice.style,
        // the form sits on the translucent sheet, where plain destructive can dip below 4.5:1.
        color = palette.glassDestructive,
        textAlign = TextAlign.Center,
      )
    }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
      val inProgress = stringResource(R.string.signin_in_progress)
      PillButton(
        onClick = submit,
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = SignInControlHeight)
          .semantics { if (state.working) contentDescription = inProgress }
          .testTag("sign-in-submit"),
        enabled = !state.working,
      ) {
        if (state.working) {
          CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
        }
        Text(stringResource(R.string.signin_submit), maxLines = 1)
      }

      val reduceMotion = NavigatorTheme.reduceMotion
      AnimatedVisibility(
        visible = state.quickConnectServer != null,
        enter = fadeIn(Motion.easeOut(300)) + if (reduceMotion) fadeIn(tween(0)) else expandVertically(Motion.easeOut(300)),
        exit = fadeOut(Motion.easeOut(150)) + if (reduceMotion) fadeOut(tween(0)) else shrinkVertically(Motion.easeOut(150)),
      ) {
        PillButton(
          onClick = {
            focusManager.clearFocus()
            controller.showQuickConnect()
          },
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = SignInControlHeight),
          kind = PillKind.secondary,
          enabled = !state.working,
          haptic = HapticFeedback.selection,
        ) {
          Text(stringResource(R.string.signin_use_quick_connect), maxLines = 1)
        }
      }
    }
  }
}

/**
 * One sign-in capsule with its leading Lucide icon. The icon turns to the
 * foreground color while focused and red while missing; the field itself is
 * never tinted for focus, as mobile DESIGN.md asks.
 */
@Composable
private fun SignInField(
  state: TextFieldState,
  field: SignInController.Field,
  icon: Lucide,
  placeholder: String,
  missingMessage: String?,
  controllerState: SignInController.State,
  focused: SignInController.Field?,
  onFocus: (SignInController.Field?) -> Unit,
  requester: FocusRequester,
  keyboardOptions: KeyboardOptions,
  onImeAction: () -> Unit,
  contentType: ContentType? = null,
  secure: Boolean = false,
) {
  val palette = NavigatorTheme.palette
  val missing = controllerState.missing == field
  val shake = rememberShake(trigger = if (missing) controllerState.shakes else 0)
  NavigatorTextField(
    state = state,
    modifier = Modifier
      .fillMaxWidth()
      .offset { IntOffset(shake.value.dp.roundToPx(), 0) }
      .focusRequester(requester)
      .onFocusChanged { if (it.isFocused) onFocus(field) else if (focused == field) onFocus(null) }
      // sign-in-address, sign-in-username and sign-in-password, as the swift fields, for ui tests.
      .testTag("sign-in-${field.name}")
      .semantics {
        if (contentType != null) this.contentType = contentType
        if (missing && missingMessage != null) error(missingMessage)
      },
    placeholder = placeholder,
    style = NavigatorFieldStyle.capsule,
    isError = missing,
    secure = secure,
    keyboardOptions = keyboardOptions,
    onKeyboardAction = { onImeAction() },
    leading = {
      LucideIcon(
        icon,
        size = 18.dp,
        strokeWidth = 2f,
        tint = when {
          missing -> palette.destructive
          focused == field -> palette.foreground
          else -> palette.mutedForeground
        },
      )
    },
  )
}

/**
 * A short, damped shake (about 275ms), the cue for a field that needs input.
 * Nothing moves with reduce motion; the red tint and focus still show.
 */
@Composable
private fun rememberShake(trigger: Int): Animatable<Float, *> {
  val offset = remember { Animatable(0f) }
  val reduceMotion = NavigatorTheme.reduceMotion
  LaunchedEffect(trigger) {
    if (trigger == 0 || reduceMotion) return@LaunchedEffect
    for (x in listOf(-8f, 7f, -5f, 3f, 0f)) offset.animateTo(x, tween(55))
  }
  return offset
}

/**
 * Quick Connect sign-in: a code to enter on a device that is already
 * signed in, then polling until that device approves it. Leaving the panel
 * (back, or the sheet closing) cancels polling. An error shows its message
 * and a way to get a new code.
 */
@Composable
private fun QuickConnectPanel(controller: SignInController) {
  val palette = NavigatorTheme.palette
  val status by controller.quickConnect.collectAsStateWithLifecycleCompat(controller)
  val shown = status.code != null && status.error == null
  val failed = status.error != null
  val haptics = LocalHaptics.current
  LaunchedEffect(failed) { if (failed) haptics.play(HapticFeedback.failure) }

  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xxl)) {
    // the code block keeps its height from the first frame, so the sheet does not shrink
    // and grow again. an error takes its place.
    Box(contentAlignment = Alignment.Center) {
      CodeView(status.code?.code ?: "000000", shown = shown, failed = failed)
      status.error?.let { error ->
        Text(
          error.message ?: stringResource(R.string.quick_connect_generic_error),
          modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
          style = TypeRole.notice.style,
          color = palette.glassDestructive,
          textAlign = TextAlign.Center,
        )
      }
    }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
      if (failed) {
        PillButton(
          onClick = controller::retryQuickConnect,
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = SignInControlHeight),
          haptic = HapticFeedback.impact,
        ) { Text(stringResource(R.string.quick_connect_retry), maxLines = 1) }
      }
      // android sheets have no toolbar back button, so the way back stays in the form.
      PillButton(
        onClick = controller::showPasswordForm,
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = SignInControlHeight),
        kind = PillKind.secondary,
        haptic = HapticFeedback.selection,
      ) { Text(stringResource(R.string.quick_connect_use_password), maxLines = 1) }
    }
  }
}

/**
 * The code, its hint and the status line, laid out before the code arrives
 * to hold the sheet's height. The status line stays in place from the first
 * frame ("Getting a code", then "Waiting for approval"); the code and hint
 * rise in above it.
 */
@Composable
private fun CodeView(digits: String, shown: Boolean, failed: Boolean) {
  val palette = NavigatorTheme.palette
  val codeLabel = stringResource(R.string.quick_connect_code_label, QuickConnect.spokenCode(digits))
  Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(
      digits,
      modifier = Modifier
        .reveal(shown, delayMillis = 0)
        .semantics {
          // spaced digits, so talkback reads "1 2 3" and not "one hundred twenty-three".
          contentDescription = codeLabel
          liveRegion = LiveRegionMode.Polite
          if (!shown) hideFromAccessibility()
        },
      style = TypeRole.code.style.copy(fontFeatureSettings = "tnum"),
      color = palette.foreground,
      maxLines = 1,
    )
    Text(
      stringResource(R.string.quick_connect_hint),
      modifier = Modifier
        .padding(top = Spacing.l)
        .widthIn(max = 320.dp)
        .reveal(shown, delayMillis = 100)
        .semantics { if (!shown) hideFromAccessibility() },
      style = TypeRole.caption.style,
      // the glass muted token keeps small text at 4.5:1 over the sheet.
      color = palette.glassMutedForeground,
      textAlign = TextAlign.Center,
    )
    val statusAlpha by animateFloatAsState(if (failed) 0f else 1f, Motion.easeOut(150), label = "status")
    Row(
      Modifier
        .padding(top = Spacing.xxl)
        .alpha(statusAlpha)
        .semantics(mergeDescendants = true) { if (failed) hideFromAccessibility() },
      horizontalArrangement = Arrangement.spacedBy(Spacing.s),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      CircularProgressIndicator(Modifier.size(14.dp), color = palette.glassMutedForeground, strokeWidth = 1.5.dp)
      AnimatedContent(
        targetState = shown,
        transitionSpec = { fadeIn(Motion.easeOut(200)) togetherWith fadeOut(Motion.easeOut(200)) },
        label = "status text",
      ) { ready ->
        Text(
          stringResource(if (ready) R.string.quick_connect_waiting else R.string.quick_connect_getting_code),
          style = TypeRole.caption.style,
          color = palette.glassMutedForeground,
        )
      }
    }
  }
}

/**
 * The sheet's entrance for content that arrives late: opacity, a 4dp blur
 * and a 12dp rise over 300ms, ease-out, leaving with a 150ms fade. With
 * reduce motion it only fades.
 */
@Composable
private fun Modifier.reveal(shown: Boolean, delayMillis: Int): Modifier {
  val reduceMotion = NavigatorTheme.reduceMotion
  val progress by animateFloatAsState(
    targetValue = if (shown) 1f else 0f,
    animationSpec = if (shown) tween(300, delayMillis = delayMillis, easing = Motion.easeOutCurve) else tween(150, easing = Motion.easeOutCurve),
    label = "reveal",
  )
  val move = !reduceMotion && progress < 1f
  return this
    .graphicsLayer {
      alpha = progress
      translationY = if (move) (1f - progress) * 12.dp.toPx() else 0f
    }
    .then(if (move && progress > 0f) Modifier.blur((4f * (1f - progress)).dp) else Modifier)
}

/** Sign in and Quick Connect pills are 52dp, the sign-in sheet's control height. */
internal val SignInControlHeight = 52.dp

/** `collectAsStateWithLifecycle`, falling back to a plain read in previews without a lifecycle owner. */
@Composable
private fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateWithLifecycleCompat(key: Any): androidx.compose.runtime.State<T> =
  if (LocalInspectionMode.current) {
    remember(key) { mutableStateOf(value) }
  } else {
    collectAsStateWithLifecycle()
  }

// MARK: Previews

private class PreviewBackend(private val quickConnect: Boolean, private val code: String? = null) : SignInBackend {
  override suspend fun signIn(address: String, username: String, password: String) = awaitCancellation()

  override suspend fun resolveServer(address: String) = ResolvedServer("https://demo.jellyfin.org", "Demo")

  override suspend fun isQuickConnectEnabled(server: ResolvedServer) = quickConnect

  override suspend fun initiateQuickConnect(server: ResolvedServer) =
    code?.let { QuickConnectCode(it, "secret") } ?: awaitCancellation()

  override suspend fun signIn(code: QuickConnectCode, server: ResolvedServer) = awaitCancellation()
}

@Preview(showBackground = true, widthDp = 400)
@Composable
private fun SignInScreenPreview() {
  NavigatorTheme(darkTheme = false) { SignInContent(PreviewBackend(quickConnect = false), onSignedIn = {}) }
}

@Preview(showBackground = true, widthDp = 520, backgroundColor = 0xFF171717)
@Composable
private fun SignInDialogDarkPreview() {
  NavigatorTheme(darkTheme = true) {
    SignInContent(PreviewBackend(quickConnect = true), onSignedIn = {}, presentation = SignInPresentation.dialog)
  }
}

@Preview(showBackground = true, widthDp = 400)
@Composable
private fun QuickConnectCodePreview() {
  NavigatorTheme(darkTheme = false) {
    Column(Modifier.padding(Spacing.xl)) { CodeView("482913", shown = true, failed = false) }
  }
}
