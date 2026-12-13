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
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics

/**
 * The Settings tab root. Screen slot for the Sign-in and Settings agent.
 *
 * Build: the port of `apple/Navigator/Screens/SettingsView.swift` with
 * `GroupedList` and `groupedSection` from `ui.components`: account, appearance
 * (`AppSettings.setAppearance`, applied app-wide at once), haptics, playback,
 * subtitles, metadata, about and sign out. Signed out, present `SignInScreen`
 * in a bottom sheet on phones, a dialog when `LayoutMetrics.isRoomy`. Open
 * sub-pages with `router.open(Route.Licenses)` and the other settings routes;
 * their slots live in this package. Reserve `LocalTabBarClearance.current`
 * at the end of the list.
 */
@Composable
fun SettingsScreen() {
  val metrics = rememberLayoutMetrics()
  Column(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.groupedBackground)
      .statusBarsPadding()
      .padding(horizontal = metrics.gutter, vertical = Spacing.l),
  ) {
    Text(
      stringResource(R.string.settings_title),
      modifier = Modifier.semantics { heading() },
      style = TypeRole.largeTitle.style,
      color = NavigatorTheme.palette.foreground,
    )
  }
}

@Preview
@Composable
private fun SettingsScreenPreview() {
  NavigatorTheme(darkTheme = false) { SettingsScreen() }
}
