package app.navigator.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import app.navigator.R
import app.navigator.ui.components.BackControl
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics

/**
 * The editor for one metadata key (`Route.MetadataCredential`, `tmdb` or
 * `mdblist`). Screen slot for the Settings agent: port
 * `MetadataCredentialView` from `MetadataSettingsSection.swift`.
 */
@Composable
fun MetadataCredentialScreen(id: String) {
  val router = LocalAppRouter.current
  val metrics = rememberLayoutMetrics()
  Column(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.groupedBackground)
      .statusBarsPadding()
      .padding(horizontal = metrics.gutter - Spacing.xs, vertical = Spacing.s),
  ) {
    BackControl(onBack = { router.pop() }, collapsed = true)
    Text(
      stringResource(R.string.metadata_credential_title),
      modifier = Modifier
        .padding(horizontal = Spacing.xs, vertical = Spacing.l)
        .semantics { heading() },
      style = TypeRole.largeTitle.style,
      color = NavigatorTheme.palette.foreground,
    )
  }
}

@Preview
@Composable
private fun MetadataCredentialScreenPreview() {
  NavigatorTheme(darkTheme = false) {
    androidx.compose.runtime.CompositionLocalProvider(LocalAppRouter provides app.navigator.ui.navigation.AppRouter()) { MetadataCredentialScreen("tmdb") }
  }
}
