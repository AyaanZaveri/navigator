package app.navigator.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.zIndex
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
import app.navigator.ui.player.turnsForPlayer
import app.navigator.ui.theme.Motion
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

  val playback by router.playback.request.collectAsStateWithLifecycle()
  val live by router.playback.live.collectAsStateWithLifecycle()
  // the player that closed last. it goes once the page has faded in over it.
  var closed by remember { mutableStateOf<ClosedPlayer?>(null) }
  val leaving = closed?.takeIf { it.request === playback || it.request === live }
  LaunchedEffect(closed) {
    val player = closed ?: return@LaunchedEffect
    player.pageOpacity.animateTo(1f, Motion.systemEaseIn(200))
    // a player that opened meanwhile stays.
    if (router.playback.request.value === player.request) router.playback.dismiss()
    if (router.playback.live.value === player.request) router.playback.dismissLive()
  }
  // a phone turns back to portrait as the player closes, and the system dissolves its last picture into the page.
  val fadesPlayer by rememberUpdatedState(!NavigatorTheme.reduceMotion && !turnsForPlayer(LocalConfiguration.current))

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
      AppModel.Phase.signedOut, AppModel.Phase.signedIn -> MenuOverlayHost(
        if (leaving != null) {
          Modifier.zIndex(1f).graphicsLayer { alpha = leaving.pageOpacity.value }.background(NavigatorTheme.palette.background)
        } else {
          Modifier
        },
      ) { MainTabView(router) }
    }
    // the player covers the tabs, so the page under it keeps its state for when it closes.
    playback?.let { request ->
      androidx.compose.runtime.key(request.id) {
        PlayerScreen(request = request, onDismiss = { if (fadesPlayer) closed = ClosedPlayer(request) else router.playback.dismiss() })
      }
    }
    live?.let { request ->
      // a new request is a new visit; the player changes channel by itself.
      androidx.compose.runtime.key(request) {
        LivePlayerScreen(request = request, onDismiss = { if (fadesPlayer) closed = ClosedPlayer(request) else router.playback.dismissLive() })
      }
    }
  }
}

/**
 * A player that closed, and the opacity of the page that takes its place.
 *
 * The Swift players fade out over the page in 200ms. Here the page fades in over the player, which looks the same:
 * the video's surface sits behind the window, so a fade of the player itself would show the page through it at once.
 *
 * Every close is its own object. Playing one title twice makes two equal requests, and state that compares them
 * would miss the second close.
 */
private class ClosedPlayer(val request: Any) {
  val pageOpacity = Animatable(0f)
}
