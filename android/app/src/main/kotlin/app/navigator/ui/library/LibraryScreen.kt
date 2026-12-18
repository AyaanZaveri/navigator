package app.navigator.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.navigator.R
import app.navigator.ui.components.AccountButton
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/** The Library tab root. */
@Composable
fun LibraryScreen() {
  val palette = NavigatorTheme.palette
  Column(Modifier.fillMaxSize().background(palette.background).statusBarsPadding()) {
    Row(
      Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l - Spacing.xs, top = Spacing.m),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(stringResource(R.string.tab_library), Modifier.semantics { heading() }, style = TypeRole.largeTitle.style, color = palette.foreground)
      AccountButton()
    }
  }
}
