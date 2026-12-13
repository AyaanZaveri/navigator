package app.navigator.ui.home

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
 * The Home tab root. Screen slot for the Home agent.
 *
 * Build: the port of `apple/Navigator/HomeView.swift`, `HeroCarousel.swift`
 * and `HeroMotion.swift`: the full-bleed hero carousel with page dots under
 * the status bar, Continue Watching and poster rails (`LazyRow` with keys),
 * driven by `AppModel.homeStore` (`LocalAppContainer.current.appModel`).
 * Signed out, offer sign in once: present `SignInScreen` in a bottom sheet
 * on phones, a dialog when `LayoutMetrics.isRoomy`.
 *
 * Contract: draw edge to edge (the hero runs under the status bar), reserve
 * `LocalTabBarClearance.current` at the end of the scroll content, open
 * titles with `LocalAppRouter.current.open(Route.title(item), artwork = ...)`,
 * and scroll to the top on `router.reselections` for `AppTab.home`.
 */
@Composable
fun HomeScreen() {
  val metrics = rememberLayoutMetrics()
  Column(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background)
      .statusBarsPadding()
      .padding(horizontal = metrics.gutter, vertical = Spacing.l),
  ) {
    Text(
      stringResource(R.string.home_title),
      modifier = Modifier.semantics { heading() },
      style = TypeRole.largeTitle.style,
      color = NavigatorTheme.palette.foreground,
    )
  }
}

@Preview
@Composable
private fun HomeScreenPreview() {
  NavigatorTheme(darkTheme = true) { HomeScreen() }
}
