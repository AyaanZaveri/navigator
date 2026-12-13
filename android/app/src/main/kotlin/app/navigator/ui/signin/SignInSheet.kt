package app.navigator.ui.signin

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.ui.components.HairlineWidth
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.rememberLayoutMetrics
import kotlinx.coroutines.launch

/**
 * Presents [SignInScreen] while [visible]: a content-sized bottom sheet on
 * phones (440dp at most, draggable) and a centered dialog up to 520dp wide
 * on roomy windows, as mobile shows a drawer or a form dialog. The backdrop,
 * Back and a downward drag dismiss it; there is no close button.
 *
 *     var showsSignIn by rememberSaveable { mutableStateOf(false) }
 *     SignInSheet(visible = showsSignIn, onDismiss = { showsSignIn = false })
 *
 * [onDismiss] runs when the person closes it and once sign-in succeeds. It
 * also closes on its own if a session appears some other way.
 */
@Composable
fun SignInSheet(visible: Boolean, onDismiss: () -> Unit) {
  if (!visible) return
  val dismiss by rememberUpdatedState(onDismiss)
  // a session that appears while the form is open (quick connect on another path, a
  // restore) means there is nothing left to sign in to.
  val service by LocalAppContainer.current.appModel.service.collectAsStateWithLifecycle()
  val signedIn = service != null

  if (rememberLayoutMetrics().isRoomy) {
    LaunchedEffect(signedIn) { if (signedIn) dismiss() }
    SignInDialog(onDismiss = { dismiss() })
  } else {
    SignInBottomSheet(signedIn = signedIn, onDismiss = { dismiss() })
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SignInBottomSheet(signedIn: Boolean, onDismiss: () -> Unit) {
  val palette = NavigatorTheme.palette
  // the form is content-sized, so it opens fully expanded with no half step.
  @Suppress("DEPRECATION")
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val scope = rememberCoroutineScope()
  var closing by remember { mutableStateOf(false) }
  // slide the sheet away first, then drop it from composition. success and the session
  // appearing both land here, so it closes once.
  val close = {
    if (!closing) {
      closing = true
      scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }
  }
  LaunchedEffect(signedIn) { if (signedIn) close() }
  val label = stringResource(R.string.signin_dialog_label)
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    sheetMaxWidth = 440.dp,
    containerColor = palette.card,
    contentColor = palette.foreground,
    // mobile's drawer backdrop: 26% black, so the page stays readable behind the form.
    scrimColor = Color.Black.copy(alpha = 0.26f),
    dragHandle = { BottomSheetDefaults.DragHandle(color = palette.mutedForeground.copy(alpha = 0.4f)) },
    // one bottom inset, which includes the keyboard, so the last control stays above it.
    contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom) },
  ) {
    Box(
      Modifier
        .fillMaxWidth()
        .semantics { paneTitle = label }
        // the form scrolls only when large text or the keyboard leaves too little room.
        .verticalScroll(rememberScrollState()),
    ) {
      SignInScreen(onDismiss = close, presentation = SignInPresentation.sheet)
    }
  }
}

@Composable
private fun SignInDialog(onDismiss: () -> Unit) {
  val palette = NavigatorTheme.palette
  val shape = RoundedCornerShape(28.dp)
  val label = stringResource(R.string.signin_dialog_label)
  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
  ) {
    // the drawer's 26% backdrop, lighter than the platform dialog dim.
    (LocalView.current.parent as? DialogWindowProvider)?.window?.setDimAmount(0.26f)
    Box(
      Modifier
        .safeDrawingPadding()
        .imePadding()
        .padding(Spacing.xxl),
      contentAlignment = Alignment.Center,
    ) {
      Box(
        Modifier
          .widthIn(max = 520.dp)
          .fillMaxWidth()
          .clip(shape)
          .background(palette.card, shape)
          .border(HairlineWidth, palette.border, shape)
          .semantics { paneTitle = label }
          .verticalScroll(rememberScrollState()),
      ) {
        SignInScreen(onDismiss = onDismiss, presentation = SignInPresentation.dialog)
      }
    }
  }
}
