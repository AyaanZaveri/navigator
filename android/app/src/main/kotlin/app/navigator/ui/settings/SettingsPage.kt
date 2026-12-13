package app.navigator.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import app.navigator.ui.components.BackControl
import app.navigator.ui.components.GroupedList
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics

/**
 * A page pushed from Settings: the Back control and an inline title (the
 * Swift pages use `.inline` navigation titles), an optional [actions] slot
 * at the trailing edge (Save), then a grouped list that clears the system
 * navigation bar.
 */
@Composable
internal fun SettingsPage(
  title: String,
  modifier: Modifier = Modifier,
  actions: @Composable RowScope.() -> Unit = {},
  content: LazyListScope.() -> Unit,
) {
  val router = LocalAppRouter.current
  val metrics = rememberLayoutMetrics()
  val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  Column(
    modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.groupedBackground)
      .statusBarsPadding(),
  ) {
    Row(
      Modifier
        .fillMaxWidth()
        .heightIn(min = ControlMetrics.minHeight)
        .padding(horizontal = metrics.gutter - Spacing.xs, vertical = Spacing.xs),
      horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      BackControl(onBack = { router.pop() }, collapsed = true)
      Text(
        title,
        modifier = Modifier
          .weight(1f)
          .semantics { heading() },
        style = TypeRole.navigationTitle.style,
        color = NavigatorTheme.palette.foreground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      actions()
    }
    GroupedList(
      modifier = Modifier.weight(1f),
      contentPadding = PaddingValues(bottom = metrics.endClearance(bottomInset)),
      content = content,
    )
  }
}
