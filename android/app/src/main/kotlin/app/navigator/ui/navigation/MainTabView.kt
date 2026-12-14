package app.navigator.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Row
import app.navigator.LocalAppContainer
import app.navigator.ui.ask.AskLauncherButton
import app.navigator.ui.ask.AskNavigatorHost
import app.navigator.ui.ask.AskNavigatorState
import app.navigator.ui.ask.LocalAskContextTracker
import app.navigator.ui.ask.LocalAskNavigator
import app.navigator.ui.theme.Motion
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.scene.rememberSceneState
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.navigation3.scene.rememberNavigationEventState as rememberSceneEventState
import app.navigator.ui.components.LocalBlurTarget
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.rememberLayoutMetrics

/**
 * The shell, ported from `MainTabView.swift`: Home, Search, Downloads and
 * Settings, each with its own back stack, under a floating tab bar.
 *
 * One Navigation 3 display shows the shell and the pages pushed on the
 * selected tab. Pushed pages open above the tabs and cover the tab bar, as
 * title pages open on the root stack in the Android mobile app; the tab
 * screens keep their state underneath. Pushes and pops use Material Shared
 * Axis Z, and Android 14 predictive back previews the pop as the Expo
 * Android app does ([PredictiveBackPreview]).
 */
@Composable
fun MainTabView(router: AppRouter = LocalAppRouter.current) {
  val tab by router.tab.collectAsStateWithLifecycle()
  val stacks by router.stacks.collectAsStateWithLifecycle()
  val reduceMotion = NavigatorTheme.reduceMotion
  val backStack: List<Any> = remember(tab, stacks) { listOf<Any>(ShellRoot) + stacks[tab].orEmpty() }

  // the root of search, downloads or settings goes back to home; home's root leaves the app.
  val tabBackState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
  NavigationBackHandler(
    state = tabBackState,
    isBackEnabled = backStack.size == 1 && tab != AppTab.home,
    onBackCompleted = { router.goBack() },
  )

  val previews = remember { PagePreviews() }
  val leaving = rememberLeavingPages()
  val onBack: () -> Unit = {
    // a completed gesture carries the previewed page on out instead of restarting a pop.
    previews.commit(router.stacks.value[router.tab.value]?.lastOrNull()?.id)
    router.pop()
  }
  val entries = rememberDecoratedNavEntries(
    backStack = backStack,
    entryDecorators = listOf(
      rememberSaveableStateHolderNavEntryDecorator(),
      // each pushed page owns its viewmodels, cleared when it pops.
      rememberViewModelStoreNavEntryDecorator(),
    ),
    entryProvider = { key ->
      when (key) {
        is RoutePush -> NavEntry(key, contentKey = key.id) {
          PageTransitions.PredictiveBackPage(previews.rememberFor(key.id, leaving), reduceMotion) { RouteDestination(key) }
        }
        else -> NavEntry(key, contentKey = ShellRoot.toString()) { TabsHost(router) }
      }
    },
  )
  val sceneState = rememberSceneState(entries, listOf(SinglePaneSceneStrategy()), onBack = onBack)
  // ask navigator floats over every page; title pages report what they show to its tracker.
  val ask = remember { AskNavigatorState() }
  val askBlur = rememberBlurTarget()
  val navigationState = rememberSceneEventState(sceneState)
  // a back gesture reaches navigation 3 only once the push or pop on screen has settled.
  SettledBackHandler(
    sceneState = sceneState,
    navigationState = navigationState,
    settled = { previews.settled((backStack.lastOrNull() as? RoutePush)?.id) },
    onBack = onBack,
  )
  CompositionLocalProvider(LocalAskNavigator provides ask, LocalAskContextTracker provides ask.tracker) {
    Box(Modifier.fillMaxSize()) {
      Box(
        Modifier
          .fillMaxSize()
          // the overlay's glass samples the pages; they record only while it is up, as the menus do.
          .then(if (ask.isPresented) Modifier.blurTarget(askBlur) else Modifier)
          // talkback stays in the overlay while it is up.
          .then(if (ask.isPresented) Modifier.semantics { hideFromAccessibility() } else Modifier),
      ) {
        NavDisplay(
          sceneState = sceneState,
          navigationEventState = navigationState,
          modifier = Modifier.fillMaxSize(),
          transitionSpec = { PageTransitions.push(reduceMotion) },
          popTransitionSpec = { PageTransitions.pop(reduceMotion) },
          predictivePopTransitionSpec = { PageTransitions.predictivePop() },
        )
        // a page a gesture took away finishes leaving here, after navigation 3 has dropped it.
        leaving.Overlay(reduceMotion)
      }
      // above the tab bar and pushed pages; the player draws above the whole shell in RootView.
      AskNavigatorHost(ask, askBlur, router)
    }
  }
}

/**
 * The predictive back preview of each pushed page on screen, so the pop
 * that a completed gesture starts can tell the page it was previewing,
 * and each page's transition, so back can wait for it to settle.
 */
private class PagePreviews {
  private val byID = mutableMapOf<String, PredictiveBackPreview>()
  private val transitions = mutableStateMapOf<String, Transition<EnterExitState>>()

  @Composable
  fun rememberFor(id: String, leaving: LeavingPages): PredictiveBackPreview {
    val preview = remember(id) { PredictiveBackPreview(holdMillis = PredictiveBackMotion.pageHoldMillis) }
    leaving.attach(preview)
    val transition = LocalNavAnimatedContentScope.current.transition
    DisposableEffect(id, preview, transition) {
      byID[id] = preview
      transitions[id] = transition
      onDispose {
        if (byID[id] === preview) byID.remove(id)
        if (transitions[id] === transition) transitions.remove(id)
      }
    }
    return preview
  }

  /** True when page [id] is on screen and no push or pop is moving it. */
  fun settled(id: String?): Boolean {
    val transition = transitions[id ?: return false] ?: return false
    return transition.currentState == EnterExitState.Visible && transition.targetState == EnterExitState.Visible
  }

  fun commit(id: String?) {
    byID[id ?: return]?.commit()
  }
}

/** The back stack entry under every pushed page: the tab screens and the tab bar. */
private data object ShellRoot

/**
 * The selected tab's root screen under the floating tab bar. Each tab keeps
 * its saved state (scroll position, fields) while another tab shows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TabsHost(router: AppRouter) {
  val reduceMotion = NavigatorTheme.reduceMotion
  // read here, not captured by the entry: the entry is reused while only the tab changes.
  val tab by router.tab.collectAsStateWithLifecycle()
  val palette = NavigatorTheme.palette
  val metrics = rememberLayoutMetrics()
  val density = LocalDensity.current
  val focusManager = LocalFocusManager.current
  val holder = rememberSaveableStateHolder()
  val blurTarget = rememberBlurTarget()
  val navInset = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
  val clearance = FloatingTabBarMetrics.clearance(navInset)
  // the bar would ride up on the keyboard; search needs that room for results.
  val keyboardVisible = WindowInsets.isImeVisible
  val tabs = AppTab.entries
  // ask navigator's round button beside the bar, as ios puts it at the bar's trailing end.
  val container = LocalAppContainer.current
  val ask = LocalAskNavigator.current
  val askEnabled by container.appSettings.askNavigatorEnabled.collectAsStateWithLifecycle()
  val askAvailability by container.askEngines.availability.collectAsStateWithLifecycle()
  val showsAsk = ask != null && askEnabled && askAvailability.showsLauncher
  val itemWidth by animateDpAsState(
    FloatingTabBarMetrics.itemWidth(tabs.size, metrics.width, launcher = showsAsk),
    if (reduceMotion) snap() else Motion.segment(),
    label = "tab item width",
  )
  // keep visited tabs composed so switching back to Home never remounts the hero or cards.
  var visited by remember { mutableStateOf(setOf(tab)) }
  if (tab !in visited) visited = visited + tab
  val mounted = remember(visited) { tabs.filter { it in visited } }
  LaunchedEffect(tab) { focusManager.clearFocus() }

  Box(Modifier.fillMaxSize().background(palette.background)) {
    // the bar blurs this content, so it must stay outside it.
    Box(Modifier.fillMaxSize().blurTarget(blurTarget)) {
      CompositionLocalProvider(
        LocalTabBarClearance provides clearance,
        LocalBlurTarget provides blurTarget,
      ) {
        val activeIndex = mounted.indexOf(tab)
        Layout(
          content = {
            for (entry in mounted) {
              key(entry) {
                val active = entry == tab
                Box(
                  Modifier
                    .fillMaxSize()
                    .then(if (active) Modifier else Modifier.semantics { hideFromAccessibility() }),
                ) {
                  holder.SaveableStateProvider(entry.name) { TabRoot(entry) }
                }
              }
            }
          },
          modifier = Modifier.fillMaxSize(),
        ) { measurables, constraints ->
          val fixed = Constraints.fixed(constraints.maxWidth, constraints.maxHeight)
          val placeables = measurables.map { it.measure(fixed) }
          layout(constraints.maxWidth, constraints.maxHeight) {
            placeables.getOrNull(activeIndex)?.place(0, 0)
          }
        }
      }
    }
    AnimatedVisibility(
      visible = !keyboardVisible,
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .padding(bottom = FloatingTabBarMetrics.offset(navInset)),
      enter = fadeIn(),
      exit = fadeOut(),
    ) {
      // one centered group: the bar, then the button
      Row(verticalAlignment = Alignment.CenterVertically) {
        FloatingTabBar(
          tabs = tabs,
          selected = tab,
          onSelect = router::select,
          blurTarget = blurTarget,
          itemWidth = itemWidth,
        )
        AnimatedVisibility(
          visible = showsAsk,
          enter = fadeIn(Motion.reveal()) + if (reduceMotion) EnterTransition.None else scaleIn(Motion.segment(), initialScale = 0.96f),
          exit = fadeOut(Motion.layerDissolve()) + if (reduceMotion) ExitTransition.None else scaleOut(Motion.segment(), targetScale = 0.96f),
        ) {
          AskLauncherButton(
            onClick = { ask?.open() },
            blurTarget = blurTarget,
            modifier = Modifier.padding(start = FloatingTabBarMetrics.launcherGap),
          )
        }
      }
    }
  }
}
