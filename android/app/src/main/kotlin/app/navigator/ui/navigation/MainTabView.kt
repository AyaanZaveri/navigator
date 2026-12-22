package app.navigator.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import app.navigator.LocalAppContainer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.scene.rememberNavigationEventState as rememberSceneEventState
import androidx.navigation3.scene.rememberSceneState
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.navigator.ui.ask.AskNavigatorHost
import app.navigator.ui.ask.AskNavigatorState
import app.navigator.ui.ask.LocalAskContextTracker
import app.navigator.ui.ask.LocalAskNavigator
import app.navigator.core.LiquidGlassPolicy
import app.navigator.ui.components.LocalBlurTarget
import app.navigator.ui.components.LocalGlassBackdrop
import app.navigator.ui.components.backdrop.backdrops.layerBackdrop
import app.navigator.ui.components.liquidGlassAvailable
import app.navigator.ui.components.rememberGlassBackdrop
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.rememberLayoutMetrics

// parity: platform.tab-shell
/**
 * The shell, ported from `MainTabView.swift`: Home, Library, Downloads
 * and Search, each with its own back stack, under a floating tab bar. Settings
 * is a page the account button pushes on the selected tab's stack.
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
  // TabsHost stays composed behind NavDisplay so starting predictive back never rebuilds Home from scratch.
  var shellMounted by remember { mutableStateOf(true) }
  var shellEntryTransition by remember { mutableStateOf<Transition<EnterExitState>?>(null) }
  val shellOffsetX = remember { mutableFloatStateOf(0f) }
  val containerX = remember { mutableFloatStateOf(0f) }
  // During pushes, pops, and predictive back, TabsHost is static behind the moving page: draw one cached
  // GPU layer instead of re-running FloatingTabBar and HeroCarousel Haze blurs on every animation frame.
  val shellLayer = rememberGraphicsLayer()
  var shellRecorded by remember { mutableStateOf(false) }
  val dark = NavigatorTheme.palette.isDark
  val container = LocalAppContainer.current
  val watchRevision by container.appModel.watchProgressRevision.collectAsStateWithLifecycle()
  val titleRevision by container.metadataSettings.titleRevision.collectAsStateWithLifecycle()
  LaunchedEffect(tab, dark, watchRevision, titleRevision) { shellRecorded = false }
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
        else -> NavEntry(key, contentKey = ShellRoot.toString()) {
          // tracks when Navigation 3 shows or slides the tab shell, while the real TabsHost stays warm behind it.
          val entryTransition = LocalNavAnimatedContentScope.current.transition
          DisposableEffect(entryTransition) {
            shellMounted = true
            shellEntryTransition = entryTransition
            onDispose {
              shellMounted = false
              if (shellEntryTransition === entryTransition) shellEntryTransition = null
              shellOffsetX.floatValue = 0f
            }
          }
          Box(
            Modifier
              .fillMaxSize()
              .onPlaced { coordinates ->
                shellOffsetX.floatValue = coordinates.positionInRoot().x - containerX.floatValue
              },
          )
        }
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
          .onPlaced { containerX.floatValue = it.positionInRoot().x }
          // the overlay's glass samples the pages; they record only while it is up, as the menus do.
          .then(if (ask.isPresented) Modifier.blurTarget(askBlur) else Modifier)
          // talkback stays in the overlay while it is up.
          .then(if (ask.isPresented) Modifier.semantics { hideFromAccessibility() } else Modifier),
      ) {
        val topPushId = (backStack.lastOrNull() as? RoutePush)?.id
        // keep TabsHost composed and measured, but place it only when visible or transitioning.
        Layout(
          content = {
            Box(
              Modifier
                .fillMaxSize()
                .then(if (backStack.size > 1) Modifier.semantics { hideFromAccessibility() } else Modifier)
                .drawWithContent {
                  val entryTransition = shellEntryTransition
                  val shellAnimating = entryTransition != null &&
                    (entryTransition.currentState != EnterExitState.Visible || entryTransition.targetState != EnterExitState.Visible)
                  val transitioning = backStack.size > 1 ||
                    leaving.leaving != null ||
                    shellAnimating
                  if (transitioning) {
                    val targetSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                    if (!shellRecorded || shellLayer.size != targetSize) {
                      shellLayer.compositingStrategy = LayerCompositingStrategy.Offscreen
                      shellLayer.record { this@drawWithContent.drawContent() }
                      shellRecorded = true
                    }
                    drawLayer(shellLayer)
                  } else {
                    if (shellRecorded) {
                      shellRecorded = false
                      shellLayer.compositingStrategy = LayerCompositingStrategy.Auto
                    }
                    drawContent()
                  }
                },
            ) {
              TabsHost(router)
            }
          },
          modifier = Modifier.fillMaxSize(),
        ) { measurables, constraints ->
          val fixed = Constraints.fixed(constraints.maxWidth, constraints.maxHeight)
          val placeable = measurables.first().measure(fixed)
          layout(constraints.maxWidth, constraints.maxHeight) {
            val visible = shellMounted || backStack.size == 1 || (backStack.size == 2 && previews.isActive(topPushId))
            if (visible) {
              // a plain offset, read in placement, not a layer block. the shell's layer block shared compose's
              // layer scope with blocks on the page above it, so its translationX (and full-screen size) leaked into
              // the title page's logo layer, and the logo drew far left after a library open.
              placeable.place(shellOffsetX.floatValue.roundToInt(), 0)
            }
          }
        }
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
  private val byID = mutableStateMapOf<String, PredictiveBackPreview>()
  private val transitions = mutableStateMapOf<String, Transition<EnterExitState>>()

  @Composable
  fun rememberFor(id: String, leaving: LeavingPages): PredictiveBackPreview {
    // BackGate holds Navigation 3 at mid-progress (250ms slack on commit and cancel),
    // so both the 120ms commit and 180ms cancel always run their full curves.
    val preview = remember(id) { PredictiveBackPreview() }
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
    return isPageSettled(transition.currentState, transition.targetState)
  }

  /** True while page [id] is actively shrinking, settling back, or leaving via predictive back. */
  fun isActive(id: String?): Boolean = byID[id ?: return false]?.isActive == true

  fun commit(id: String?) {
    byID[id ?: return]?.commit()
  }
}

/**
 * True when a pushed page is settled on screen and ready for a predictive back
 * gesture. Navigation 3's cancel snapTo leaves the child transition at
 * `PostExit -> Visible` (with `isRunning` stuck true); checking
 * `target == Visible && current != PreEnter` waits for push/pop enters while
 * letting later back gestures run after a cancelled swipe.
 */
internal fun isPageSettled(current: EnterExitState, target: EnterExitState): Boolean =
  target == EnterExitState.Visible && current != EnterExitState.PreEnter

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
  // the page the tab bar's liquid glass bends. only the bar reads it: a glass surface inside the recorded
  // content would sample itself.
  // parity: settings.liquid-glass
  val glassEnabled by LocalAppContainer.current.appSettings.liquidGlassEnabled.collectAsStateWithLifecycle()
  val usesGlass = LiquidGlassPolicy.usesNativeGlass(systemSupportsGlass = liquidGlassAvailable, reduceTransparency = false, enabledInSettings = glassEnabled)
  val glass = if (usesGlass) rememberGlassBackdrop(palette.background) else null
  val navInset = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
  val clearance = FloatingTabBarMetrics.clearance(navInset)
  // the bar would ride up on the keyboard; search needs that room for results.
  val keyboardVisible = WindowInsets.isImeVisible
  // parity: browse.live-tv
  val liveTV by LocalAppContainer.current.appModel.liveTV.collectAsStateWithLifecycle()
  val hasLiveTV = liveTV?.isAvailable?.collectAsStateWithLifecycle()?.value == true
  val tabs = remember(hasLiveTV) { AppTab.entries.filter { it != AppTab.liveTV || hasLiveTV } }
  LaunchedEffect(hasLiveTV) {
    // signing out, or a server whose tuner is gone, takes the tab away.
    if (!hasLiveTV && router.tab.value == AppTab.liveTV) {
      router.popToRoot(AppTab.liveTV)
      router.select(AppTab.home)
    }
  }
  // the pill holds the places; search is its own circle beside it, as on iOS 26.
  // no ask button beside the bar: ask is an action, not a place, so it lives
  // in the account pill and on title pages.
  val places = tabs.filter { it != AppTab.search }
  val itemWidth by animateDpAsState(
    FloatingTabBarMetrics.itemWidth(places.size, metrics.width),
    if (reduceMotion) snap() else Motion.segment(),
    label = "tab item width",
  )
  // keep visited tabs composed so switching back to Home never remounts the hero or cards.
  var visited by remember { mutableStateOf(setOf(tab)) }
  if (tab !in visited) visited = visited + tab
  val mounted = remember(visited, tabs) { tabs.filter { it in visited } }
  LaunchedEffect(tab) { focusManager.clearFocus() }

  Box(Modifier.fillMaxSize().background(palette.background)) {
    // the bar blurs this content, so it must stay outside it.
    Box(Modifier.fillMaxSize().blurTarget(blurTarget).then(if (glass != null) Modifier.layerBackdrop(glass) else Modifier)) {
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
    CompositionLocalProvider(LocalGlassBackdrop provides glass) {
    AnimatedVisibility(
      visible = !keyboardVisible,
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .padding(bottom = FloatingTabBarMetrics.offset(navInset)),
      enter = fadeIn(),
      exit = fadeOut(),
    ) {
      // a new bar when glass turns on or off. swapping haze in for the glass on the live bar hung the app:
      // haze reads the bar's position while compose rebuilds its modifiers, and that walk never ended.
      key(glass != null) {
      Row(horizontalArrangement = Arrangement.spacedBy(FloatingTabBarMetrics.groupGap), verticalAlignment = Alignment.CenterVertically) {
        FloatingTabBar(
          tabs = places,
          selected = tab,
          onSelect = router::select,
          blurTarget = blurTarget,
          itemWidth = itemWidth,
        )
        FloatingSearchButton(
          tab = AppTab.search,
          selected = tab == AppTab.search,
          onSelect = router::select,
          blurTarget = blurTarget,
        )
      }
      }
    }
    }
  }
}
