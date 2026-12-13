package app.navigator.ui.signin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.ui.components.NavigatorMark
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/**
 * The Jellyfin sign-in form. Screen slot for the Sign-in agent.
 *
 * Build: the port of `apple/Navigator/SignInView.swift`: server address,
 * user name and password (`NavigatorTextField`, `NavigatorFieldStyle.capsule`),
 * Quick Connect, inline errors, and `AppModel.signIn` from
 * `LocalAppContainer.current.appModel`. Call [onDismiss] once signed in or
 * cancelled.
 *
 * It is the content of a sheet, not a pushed page: Home and Settings present
 * it in a `ModalBottomSheet` on phones and a `Dialog` when
 * `LayoutMetrics.isRoomy`, as mobile shows a drawer or a dialog. The
 * container applies `imePadding()` so the keyboard never hides a field.
 */
@Composable
fun SignInScreen(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
  Column(
    modifier
      .fillMaxWidth()
      .background(NavigatorTheme.palette.background)
      .padding(horizontal = Spacing.xxl, vertical = Spacing.xxl),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(Spacing.l),
  ) {
    NavigatorMark(size = 48.dp)
    Text(
      stringResource(R.string.signin_title),
      modifier = Modifier.semantics { heading() },
      style = TypeRole.sheetHeading.style,
      color = NavigatorTheme.palette.foreground,
    )
  }
}



@Preview
@Composable
private fun SignInScreenPreview() {
  NavigatorTheme(darkTheme = false) { SignInScreen(onDismiss = {}) }
}
