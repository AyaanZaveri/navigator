package app.navigator.ui.search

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
 * The Search tab root. Screen slot for a later agent.
 *
 * Build: the port of `apple/Navigator/Screens/SearchView.swift` on
 * `SearchStore` from `:core`: the search field (`NavigatorTextField`), the
 * type filter with the gliding segment (`Motion.segment()`), and results in
 * a `LazyVerticalGrid` with keys. Reserve `LocalTabBarClearance.current` at
 * the end and apply `imePadding()`; the tab bar hides while the keyboard is
 * open.
 */
@Composable
fun SearchScreen() {
  val metrics = rememberLayoutMetrics()
  Column(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background)
      .statusBarsPadding()
      .padding(horizontal = metrics.gutter, vertical = Spacing.l),
  ) {
    Text(
      stringResource(R.string.search_title),
      modifier = Modifier.semantics { heading() },
      style = TypeRole.largeTitle.style,
      color = NavigatorTheme.palette.foreground,
    )
  }
}

@Preview
@Composable
private fun SearchScreenPreview() {
  NavigatorTheme(darkTheme = false) { SearchScreen() }
}
