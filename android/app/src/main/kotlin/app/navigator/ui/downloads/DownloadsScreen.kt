package app.navigator.ui.downloads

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
 * The Downloads tab root. Out of scope for the first screen agents: the tab
 * shows, and this screen keeps its title until the downloads driver
 * (`DownloadManager.shared` plus WorkManager) is ported.
 *
 * Build later: the port of `apple/Navigator/Downloads/DownloadsScreen.swift`.
 */
@Composable
fun DownloadsScreen() {
  val metrics = rememberLayoutMetrics()
  Column(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background)
      .statusBarsPadding()
      .padding(horizontal = metrics.gutter, vertical = Spacing.l),
  ) {
    Text(
      stringResource(R.string.downloads_title),
      modifier = Modifier.semantics { heading() },
      style = TypeRole.largeTitle.style,
      color = NavigatorTheme.palette.foreground,
    )
  }
}

@Preview
@Composable
private fun DownloadsScreenPreview() {
  NavigatorTheme(darkTheme = false) { DownloadsScreen() }
}
