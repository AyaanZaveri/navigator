package app.navigator.ui.navigation

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.IntOffset
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import app.navigator.ui.theme.Motion

/**
 * True while a pushed page is still sliding into place. Full-page Haze blur
 * sources wait until this turns false so the horizontal slide does not
 * re-record and re-blur the entire page on every frame.
 */
internal val LocalPageTransitioning = compositionLocalOf { false }

/**
 * Page transitions: a horizontal push and pop, as iOS's navigation stack,
 * and the Android 14 predictive back preview of the Expo Android app,
 * which shrinks the current page and moves it with the finger over the
 * still page behind.
 *
 * A push slides the new page in from the trailing edge over the old one,
 * which drifts a quarter of its width the other way; a pop reverses it.
 * Every way back (a pop, a back gesture thrown off the edge) then moves
 * along the same axis. The fade-through of material's shared axis z read
 * as a blink between pages that share artwork, such as the Home hero and
 * its title page. Compose scales the durations by the system animator
 * setting. Reduce motion crossfades instead.
 */
internal object PageTransitions {
  private const val duration = Motion.pageTransitionMillis

  /** A full-width slide runs longer than a fade, as full-screen mobile motion does. */
  private const val slideMillis = 380

  // a strong ease-out: the page arrives fast and settles, like a spring without overshoot.
  private val slideEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

  private fun slideSpec() = tween<IntOffset>(slideMillis, easing = slideEasing)

  /** How far the page underneath drifts, as a fraction of its width. */
  private const val parallax = 4

  // the fade-through split of material's shared axis: out over 35%, in over the remaining 65%.
  private const val fadeOutMillis = (duration * 0.35f).toInt()
  private const val fadeInMillis = duration - fadeOutMillis

  private fun fadeInSpec() = tween<Float>(fadeInMillis, delayMillis = fadeOutMillis, easing = LinearOutSlowInEasing)

  private fun fadeOutSpec() = tween<Float>(fadeOutMillis, easing = FastOutLinearInEasing)

  /** A push: the new page slides in from the trailing edge, the old one drifts a quarter width back. */
  fun push(reduceMotion: Boolean): ContentTransform =
    if (reduceMotion) {
      fadeIn(fadeInSpec()) togetherWith fadeOut(fadeOutSpec())
    } else {
      slideInHorizontally(slideSpec()) { it } togetherWith slideOutHorizontally(slideSpec()) { -it / parallax }
    }

  /** A pop: the current page slides out to the trailing edge, above the previous one sliding back. */
  fun pop(reduceMotion: Boolean): ContentTransform =
    if (reduceMotion) {
      fadeIn(fadeInSpec()) togetherWith fadeOut(fadeOutSpec())
    } else {
      (slideInHorizontally(slideSpec()) { -it / parallax } togetherWith slideOutHorizontally(slideSpec()) { it })
        // the leaving page stays on top while it slides away.
        .apply { targetContentZIndex = -1f }
    }

  /**
   * A page shown over another without a navigation entry of its own (the
   * stream page over its title page). It moves like a pushed page: in from
   * the trailing edge and, when it closes, back out to it, over the still
   * page below. That page is not part of the transition, so it does not
   * drift. Reduce motion crossfades instead.
   */
  fun overlay(reduceMotion: Boolean, closing: Boolean): ContentTransform =
    when {
      reduceMotion -> fadeIn(fadeInSpec()) togetherWith fadeOut(fadeOutSpec())
      // the leaving page stays on top while it slides away.
      closing -> (EnterTransition.None togetherWith slideOutHorizontally(slideSpec()) { it }).apply { targetContentZIndex = -1f }
      else -> slideInHorizontally(slideSpec()) { it } togetherWith ExitTransition.None
    }

  /**
   * The Android 14 predictive back pop. Nothing here moves: the page behind
   * stays still, and [PredictiveBackPage] draws the outgoing page from the
   * gesture itself, as the Expo Android app does. The exit only keeps the
   * page composed while its commit plays (see
   * [PredictiveBackMotion.pageHoldMillis]).
   */
  fun predictivePop(): ContentTransform =
    // a back right after a push catches both pages mid-slide. with no slide here the seekable
    // gesture eased them from those offsets to rest with the finger, so the page behind drifted
    // and the leaving page jumped back at the end. snapping both offsets to zero puts the pages
    // at rest as the gesture starts, so it plays as from a settled page.
    slideInHorizontally(snap()) { 0 } togetherWith
      (PredictiveBackMotion.hold(PredictiveBackMotion.pageHoldMillis) + slideOutHorizontally(snap()) { 0 })

  /**
   * A pushed page under the predictive back preview of
   * `mobile/native/predictive-back`. While Navigation 3 previews a pop of
   * this page, it shrinks to 90% and moves with the finger with rounded
   * corners. A cancel settles it back; a commit, which the owner reports
   * through [PredictiveBackPreview.commit], carries it on out.
   */
  @Composable
  fun PredictiveBackPage(preview: PredictiveBackPreview, reduceMotion: Boolean, content: @Composable () -> Unit) {
    // only the page navigation 3 is popping follows the gesture, not the page under the stream page.
    val transition = LocalNavAnimatedContentScope.current.transition
    val entering = transition.currentState == EnterExitState.PreEnter && transition.targetState == EnterExitState.Visible
    CompositionLocalProvider(LocalPageTransitioning provides entering) {
      PredictiveBackContent(preview, transition, reduceMotion) { content() }
    }
  }
}
