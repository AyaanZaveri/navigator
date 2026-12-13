package app.navigator.ui.title

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.Route
import app.navigator.ui.components.BackControl
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.navigation.TitleArtwork
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics

/**
 * A title page for `Route.Movie`, `Route.Series`, `Route.Episode` (the show
 * with that episode selected) and `Route.CatalogTitle`. Screen slot for the
 * Title agent.
 *
 * Build: the port of `apple/Navigator/Title/` (`TitleScreen.swift`,
 * `TitleModel.swift`, `TitleSections.swift`, `EpisodeRail.swift`,
 * `CatalogTitleView.swift`): the full-bleed backdrop drawn from [artwork] on
 * the first frame, the wordmark, facts (`MetadataLine`, `DetailChip`), Play
 * (`PillButton` with `PlayActionLabel`), synopsis, seasons and episode rail,
 * and cast. Put `BackControl` and a `HeaderSurface` in a floating header; the
 * header uses a static tint, never a live blur of the scroll surface.
 *
 * Contract: the page opens above the tabs, so it reserves only the
 * navigation bar inset at the end. Back pops with `LocalAppRouter.current.pop()`;
 * system Back and the predictive gesture already pop. Play opens
 * `Route.Player` through the router.
 */
@Composable
fun TitleScreen(route: Route, artwork: TitleArtwork? = null) {
  val router = LocalAppRouter.current
  val metrics = rememberLayoutMetrics()
  val name = when (route) {
    is Route.CatalogTitle -> route.entry.title.name
    else -> route.item?.name.orEmpty()
  }
  TitleScreenContent(name = name, onBack = { router.pop() }, gutter = metrics.gutter)
}

@Composable
private fun TitleScreenContent(name: String, onBack: () -> Unit, gutter: androidx.compose.ui.unit.Dp) {
  Column(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background)
      .statusBarsPadding()
      .padding(horizontal = gutter - Spacing.xs, vertical = Spacing.s),
  ) {
    BackControl(onBack = onBack, collapsed = true)
    Text(
      name,
      modifier = Modifier
        .padding(horizontal = Spacing.xs, vertical = Spacing.l)
        .semantics { heading() },
      style = TypeRole.detailWordmarkFallback.style,
      color = NavigatorTheme.palette.foreground,
    )
  }
}

@Preview
@Composable
private fun TitleScreenPreview() {
  val item = MediaItem(id = "preview", kind = MediaKind.movie, name = "The Long Night")
  NavigatorTheme(darkTheme = true) {
    TitleScreenContent(name = item.name, onBack = {}, gutter = Spacing.l)
  }
}
