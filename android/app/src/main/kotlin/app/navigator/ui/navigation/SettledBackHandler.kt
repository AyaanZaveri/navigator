package app.navigator.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.navigation3.scene.SceneInfo
import androidx.navigation3.scene.SceneState
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.NavigationEventState
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.flow.combine
import androidx.navigation3.scene.NavigationBackHandler as SceneBackHandler

/**
 * Takes the back gesture for a Navigation 3 display and passes it on only
 * once the page transition on screen has [settled].
 *
 * Navigation 3 1.2 seeks its predictive pop from wherever the scene
 * transition is. A gesture that starts while a push (or a pop) still runs
 * interrupts that transition halfway: the seek then has nothing to move
 * between, the page jumps to the push's parallax offset, the page behind
 * shifts, and a cancel plays the push again. So the gesture reaches
 * Navigation 3 here instead, through a private dispatcher, starting from
 * the frame the transition settles. The finger's progress at that frame
 * carries over, so the preview picks up where the finger already is.
 * A gesture that ends before the transition settles is a plain back.
 *
 * This handler sits where Navigation 3's own handler would, before the
 * pages, so handlers inside a page (the stream page, menus) still
 * outrank it.
 */
@Composable
internal fun <T : Any> SettledBackHandler(
  sceneState: SceneState<T>,
  navigationState: NavigationEventState<SceneInfo<T>>,
  settled: () -> Boolean,
  onBack: () -> Unit,
) {
  val gate = remember { BackGate() }
  DisposableEffect(gate) { onDispose { gate.dispose() } }
  val currentOnBack by rememberUpdatedState(onBack)
  // the latest check, since the back stack it reads changes after the effect below starts.
  val currentSettled by rememberUpdatedState(settled)

  // navigation 3 hears only what the gate passes on.
  CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides gate) {
    SceneBackHandler(sceneState, navigationState, onBackCompleted = { currentOnBack() })
  }

  val gesture = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
  NavigationBackHandler(
    state = gesture,
    isBackEnabled = sceneState.currentScene.previousEntries.isNotEmpty(),
    onBackCancelled = gate::cancel,
    onBackCompleted = { gate.complete(currentOnBack) },
  )
  LaunchedEffect(gate, gesture) {
    combine(snapshotFlow { gesture.transitionState }, snapshotFlow { currentSettled() }) { _, ready -> ready }
      // the live state, not the emitted one: an emission can land after the gesture ended.
      .collect { ready -> gate.forward(gesture.transitionState, ready) }
  }
}

/** A private dispatcher that replays the real gesture once it may start. */
private class BackGate : NavigationEventDispatcherOwner {
  override val navigationEventDispatcher = NavigationEventDispatcher()
  private val input = DirectNavigationEventInput().also(navigationEventDispatcher::addInput)

  /** True once the current gesture has started on the private dispatcher. */
  private var forwarded = false

  fun forward(state: NavigationEventTransitionState, ready: Boolean) {
    if (state !is NavigationEventTransitionState.InProgress) return
    if (forwarded || !ready) return
    forwarded = true
    // PageTransitions.predictivePop() holds both pages still while PredictiveBackPreview drives
    // all motion from the real dispatcher's StateFlow. Sending one mid-range start event puts
    // Navigation 3 into predictive pop (giving both commit and cancel a 250ms hold) without
    // recomposing NavDisplay and restarting SeekableTransitionState.seekTo on every touch frame.
    val event = state.latestEvent
    input.backStarted(
      NavigationEvent(
        touchX = event.touchX,
        touchY = event.touchY,
        progress = MID_PROGRESS,
        swipeEdge = event.swipeEdge,
        frameTimeMillis = event.frameTimeMillis,
      ),
    )
  }

  private companion object {
    const val MID_PROGRESS = 0.5f
  }

  fun complete(onBack: () -> Unit) {
    // a gesture navigation 3 never saw ends as a plain back, with the regular pop.
    if (forwarded) input.backCompleted() else onBack()
    forwarded = false
  }

  fun cancel() {
    if (forwarded) input.backCancelled()
    forwarded = false
  }

  fun dispose() = navigationEventDispatcher.dispose()
}
