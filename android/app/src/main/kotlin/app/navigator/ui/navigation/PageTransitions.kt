package app.navigator.ui.navigation

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.TransformOrigin
import androidx.navigationevent.NavigationEvent
import app.navigator.ui.theme.Motion

/**
 * Page transitions from mobile DESIGN.md ("Native navigation"): Material
 * Shared Axis Z for pushes and pops, and the Android 14 predictive back
 * preview that shrinks the current page toward the opposite edge.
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
   * The Android 14 predictive back preview. System Back progress shrinks the
   * current page toward the edge opposite the swipe and reveals the previous
   * page in place; cancelling restores it. The page fades only in the last
   * part, so it stays readable for the whole gesture and leaves cleanly once
   * the person commits.
   */
  fun predictivePop(swipeEdge: Int, reduceMotion: Boolean): ContentTransform {
    val pivotX = when (swipeEdge) {
      NavigationEvent.EDGE_RIGHT -> 0f
      else -> 1f
    }
    val fade = fadeOut(
      keyframes {
        durationMillis = duration
        1f at (duration * 0.7f).toInt()
        0f at duration
      },
    )
    val exit = if (reduceMotion) fade else fade + scaleOut(tween(duration), targetScale = 0.9f, transformOrigin = TransformOrigin(pivotX, 0.5f))
    return EnterTransition.None togetherWith exit
  }
}
