package app.navigator.ui.navigation

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.navigator.ui.theme.Motion
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Page transitions from mobile DESIGN.md ("Native navigation"): Material
 * Shared Axis Z for pushes and pops, and the Android 14 predictive back
 * preview of the Expo Android app, which shrinks the current page and moves
 * it with the finger over the still page behind.
 *
 * Shared Axis Z follows `MaterialSharedAxis(Z)`: the outgoing page fades out
 * over the first 35% while the incoming one fades in over the rest, and both
 * scale on the depth axis (0.8 to 1 in, 1 to 1.1 out on a push; reversed on
 * a pop). Compose scales the durations by the system animator setting.
 * Reduce motion keeps the fade and drops the scale.
 */
internal object PageTransitions {
  private const val duration = Motion.pageTransitionMillis

  // the fade-through split of material's shared axis: out over 35%, in over the remaining 65%.
  private const val fadeOutMillis = (duration * 0.35f).toInt()
  private const val fadeInMillis = duration - fadeOutMillis

  private fun fadeInSpec() = tween<Float>(fadeInMillis, delayMillis = fadeOutMillis, easing = LinearOutSlowInEasing)

  private fun fadeOutSpec() = tween<Float>(fadeOutMillis, easing = FastOutLinearInEasing)

  private fun scaleSpec() = tween<Float>(duration, easing = FastOutSlowInEasing)

  /** A push: the new page grows in from 80%, the old one grows past the screen to 110%. */
  fun push(reduceMotion: Boolean): ContentTransform =
    if (reduceMotion) {
      fadeIn(fadeInSpec()) togetherWith fadeOut(fadeOutSpec())
    } else {
      (fadeIn(fadeInSpec()) + scaleIn(scaleSpec(), initialScale = 0.8f)) togetherWith
        (fadeOut(fadeOutSpec()) + scaleOut(scaleSpec(), targetScale = 1.1f))
    }

  /** A pop: the previous page settles in from 110%, the current one shrinks away to 80%. */
  fun pop(reduceMotion: Boolean): ContentTransform =
    if (reduceMotion) {
      fadeIn(fadeInSpec()) togetherWith fadeOut(fadeOutSpec())
    } else {
      (fadeIn(fadeInSpec()) + scaleIn(scaleSpec(), initialScale = 1.1f)) togetherWith
        (fadeOut(fadeOutSpec()) + scaleOut(scaleSpec(), targetScale = 0.8f))
    }

  /**
   * The Android 14 predictive back pop. Nothing here moves: the page behind
   * stays still, and [PredictiveBackPage] draws the outgoing page from the
   * gesture itself, as the Expo Android app does. The exit only keeps the
   * page composed while its commit plays (see
   * [PredictiveBackMotion.pageHoldMillis]).
   */
  fun predictivePop(): ContentTransform =
    EnterTransition.None togetherWith PredictiveBackMotion.hold(PredictiveBackMotion.pageHoldMillis)

  /**
   * A pushed page under the predictive back preview of
   * `mobile/native/predictive-back`. While Navigation 3 previews a pop of
   * this page, it shrinks to 90% and moves with the finger with rounded
   * corners. A cancel settles it back; a commit, which the owner reports
   * through [PredictiveBackPreview.commit], carries it on out.
   */
  @Composable
  fun PredictiveBackPage(preview: PredictiveBackPreview, reduceMotion: Boolean, content: @Composable () -> Unit) {
    val transition = LocalNavAnimatedContentScope.current.transition
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val gestures = remember(dispatcher) { dispatcher?.transitionState ?: MutableStateFlow(NavigationEventTransitionState.Idle) }
    LaunchedEffect(preview, gestures, transition) {
      // the dispatcher reports every gesture, also the stream page's; only the page navigation 3 is popping follows it.
      preview.follow(gestures) { transition.targetState == EnterExitState.PostExit }
    }
    PredictiveBackPose(preview, reduceMotion) { content() }
  }
}
