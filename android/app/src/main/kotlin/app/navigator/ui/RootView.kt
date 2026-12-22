package app.navigator.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.core.AppModel
import app.navigator.platform.SplashReveal
import app.navigator.ui.components.MenuOverlayHost
import app.navigator.ui.navigation.AppTab
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.navigation.MainTabView
import app.navigator.ui.player.LivePlayerScreen
import app.navigator.ui.player.PlayerScreen
import app.navigator.ui.theme.NavigatorTheme

/**
 * The app's root, ported from `RootView` in `NavigatorApp.swift`. It
 * restores the saved session once, shows the page background while
 * launching, and the tabs once the session is known. Signed out, the tabs
 * still show: Home and Settings offer sign in, as on mobile.
 */
@Composable
fun RootView() {
  val model = LocalAppContainer.current.appModel
  val router = LocalAppRouter.current
  val phase by model.phase.collectAsStateWithLifecycle()

  LaunchedEffect(model) { model.restore() }
  LaunchedEffect(phase) {
    // the launch splash opens once the tabs have drawn (swift's SplashReveal(ready:)), not on the
    // empty launching frame, so their first heavy frames run behind the still mark.
    if (phase == AppModel.Phase.launching) return@LaunchedEffect
    withFrameNanos { }
    withFrameNanos { }
    SplashReveal.contentReady()
  }
  LaunchedEffect(phase) {
    // stay on the current tab (settings, where sign out is) and drop the pages above every tab.
    if (phase == AppModel.Phase.signedOut) AppTab.entries.forEach { router.popToRoot(it) }
  }

  Box(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background)
      // test tags reach UiAutomator and Maestro as resource ids, as the swift accessibility identifiers do.
      .semantics { testTagsAsResourceId = true },
  ) {
    when (phase) {
      AppModel.Phase.launching -> Unit
      // menus draw above every page and blur them; the player stays outside, so they never blur video.
      AppModel.Phase.signedOut, AppModel.Phase.signedIn -> MenuOverlayHost { MainTabView(router) }
    }
    // the player covers the tabs, so the page under it keeps its state for when it closes.
    val playback by router.playback.request.collectAsStateWithLifecycle()
    playback?.let { request ->
      androidx.compose.runtime.key(request.id) {
        PlayerScreen(request = request, onDismiss = router.playback::dismiss)
      }
    }
    val live by router.playback.live.collectAsStateWithLifecycle()
    live?.let { request ->
      // a new request is a new visit; the player changes channel by itself.
      androidx.compose.runtime.key(request) {
        LivePlayerScreen(request = request, onDismiss = router.playback::dismissLive)
      }
    }
  }
}
