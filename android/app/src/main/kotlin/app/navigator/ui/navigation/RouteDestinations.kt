package app.navigator.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.navigator.core.Route
import app.navigator.ui.downloads.DownloadedTitleScreen
import app.navigator.ui.downloads.DownloadsScreen
import app.navigator.ui.home.HomeScreen
import app.navigator.ui.library.CollectionScreen
import app.navigator.ui.library.LibraryScreen
import app.navigator.ui.search.SearchScreen
import app.navigator.ui.live.LiveTVScreen
import app.navigator.ui.settings.AuthorizeDeviceScreen
import app.navigator.ui.settings.LicenseScreen
import app.navigator.ui.settings.LicensesScreen
import app.navigator.ui.settings.MetadataCredentialScreen
import app.navigator.ui.settings.SettingsScreen
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.title.TitleScreen

// The nav graph: which composable draws each tab root and each route. Screen
// agents build inside their own packages (ui/home, ui/title, ...) and keep the
// entry point signatures used here, so this file rarely changes.

/** The root screen of each tab. */
@Composable
internal fun TabRoot(tab: AppTab) {
  when (tab) {
    AppTab.home -> HomeScreen()
    AppTab.liveTV -> LiveTVScreen()
    AppTab.library -> LibraryScreen()
    AppTab.downloads -> DownloadsScreen()
    AppTab.search -> SearchScreen()
  }
}

/**
 * The screen for a pushed route, ported from `RouteDestination` in
 * `Navigation.swift`. The page is opaque in the page background, so the
 * tab screen and tab bar never show through it or around it during a
 * transition.
 */
@Composable
internal fun RouteDestination(push: RoutePush) {
  Box(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background),
  ) {
    when (val route = push.route) {
      // the show's page with the season shown and the episode set for play, and catalog
      // titles that need no library, all draw in the title screen.
      is Route.Movie, is Route.Series, is Route.Episode, is Route.CatalogTitle -> TitleScreen(route, artwork = push.artwork)
      is Route.Collection -> CollectionScreen(route)
      Route.Settings -> SettingsScreen()
      Route.Licenses -> LicensesScreen()
      is Route.License -> LicenseScreen(route.id)
      is Route.MetadataCredential -> MetadataCredentialScreen(route.id)
      Route.AuthorizeDevice -> AuthorizeDeviceScreen()
      is Route.DownloadedTitle -> DownloadedTitleScreen(route.id)
      // the router presents the player full screen; it is never pushed.
      is Route.Player -> Unit
    }
  }
}
