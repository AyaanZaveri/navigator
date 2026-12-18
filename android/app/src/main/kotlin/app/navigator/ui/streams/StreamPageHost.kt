package app.navigator.ui.streams

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.JellyfinMediaSource
import app.navigator.core.Lucide
import app.navigator.ui.components.GlassIconButton
import app.navigator.ui.components.glassRim
import app.navigator.ui.navigation.PredictiveBackMotion
import app.navigator.ui.navigation.PredictiveBackPreview
import app.navigator.ui.navigation.rememberLeavingPages
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing

/**
 * Shows the stream page over the title page, the Android form of
 * `TabBarHiddenWhileShown.swift` and the title page's
 * `navigationDestination(isPresented:)`.
 *
 * Swift pushes the page and hides the tab bar while it shows. On Android
 * the title page that owns [request] is already a pushed page, which covers
 * the floating tab bar, so the bar never shows over the stream page and
 * nothing has to hide it or put it back.
 *
 * mobile DESIGN.md keeps the title page and its rail position underneath a
 * same-window selector, with the Android depth motion: 280ms of scale and
 * opacity from 90% in and back to 90% out. The leaving page keeps its
 * results until the motion ends. Reduce motion keeps only the fade.
 *
 * On Android 14 and later the back gesture previews the close as Expo's
 * stream overlay does: the page shrinks and moves with the finger over the
 * still title page ([PredictiveBackPreview]), and a commit throws it off
 * the edge from there, as a title page leaves, instead of playing the
 * exit above.
 */
@Composable
fun StreamPageHost(
  request: StreamRequest?,
  onClose: () -> Unit,
  onChoose: (StreamRequest, JellyfinMediaSource) -> Unit,
  modifier: Modifier = Modifier,
  onDownload: ((StreamRequest, JellyfinMediaSource) -> Unit)? = null,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  // each shown page's back preview, so a gesture's close can skip the page's own exit.
  val previews = remember { mutableMapOf<String, PredictiveBackPreview>() }
  val leaving = rememberLeavingPages()
  Box(modifier) {
    AnimatedContent(
      targetState = request,
      modifier = Modifier.fillMaxSize(),
      transitionSpec = {
        val dismissed = initialState?.let { previews[it.id] }?.isDismissing == true
        // the back preview already carried the page out; a second exit would restart it from full size.
        if (dismissed && targetState == null) StreamPageMotion.afterBackPreview() else StreamPageMotion.transition(reduceMotion)
      },
      contentKey = { it?.id },
      label = "stream page",
    ) { shown ->
      if (shown != null) {
        val backPreview = remember { PredictiveBackPreview() }
        leaving.attach(backPreview)
        DisposableEffect(shown.id, backPreview) {
          previews[shown.id] = backPreview
          onDispose { if (previews[shown.id] === backPreview) previews.remove(shown.id) }
        }
        StreamScreen(
          request = shown,
          onClose = onClose,
          onChoose = onChoose,
          onDownload = onDownload,
          // a leaving page no longer takes back, so a second press reaches the title page.
          active = transition.targetState == EnterExitState.Visible,
          backPreview = backPreview,
        )
      }
    }
    // a page a gesture took away is thrown off the edge here, after it has gone.
    leaving.Overlay(reduceMotion)
  }
}

/** The stream page's depth motion (mobile DESIGN.md, "Stream selector"). */
internal object StreamPageMotion {
  const val restingScale: Float = 0.9f

  fun transition(reduceMotion: Boolean): ContentTransform {
    val fade = tween<Float>(Motion.pageTransitionMillis, easing = FastOutSlowInEasing)
    if (reduceMotion) return fadeIn(fade) togetherWith fadeOut(fade)
    val scale = tween<Float>(Motion.pageTransitionMillis, easing = FastOutSlowInEasing)
    return (fadeIn(fade) + scaleIn(scale, initialScale = restingScale)) togetherWith
      (fadeOut(fade) + scaleOut(scale, targetScale = restingScale))
  }

  /**
   * The close after a committed back gesture. The page's last frame is
   * thrown off the edge above it (or, with no frame, the back preview fades
   * it out where the finger left it); this only keeps it composed meanwhile.
   */
  fun afterBackPreview(): ContentTransform =
    EnterTransition.None togetherWith PredictiveBackMotion.hold(PredictiveBackMotion.commitMillis + 32)
}

/**
 * The chevron beside Play that opens the stream page for the version
 * choice (`chooserButton` in `TitleSections.swift`). It shows a spinner
 * while the versions load and ignores taps until they arrive.
 */
@Composable
fun StreamChooserButton(onClick: () -> Unit, enabled: Boolean, isChoosing: Boolean, modifier: Modifier = Modifier) {
  val label = stringResource(R.string.streams_choose_version)
  if (!isChoosing) {
    GlassIconButton(
      icon = Lucide.chevronDown,
      contentDescription = label,
      onClick = onClick,
      enabled = enabled,
      haptic = HapticFeedback.selection,
      modifier = modifier.testTag("title-streams"),
    )
    return
  }
  val loading = stringResource(R.string.streams_loading)
  Box(
    modifier
      .size(ControlMetrics.minHeight)
      .semantics {
        contentDescription = label
        stateDescription = loading
      }
      .testTag("title-streams"),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(ControlMetrics.minHeight)
        .clip(CircleShape)
        .background(NavigatorTheme.palette.secondary, CircleShape)
        .glassRim(CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      CircularProgressIndicator(Modifier.size(18.dp), color = NavigatorTheme.palette.foreground, strokeWidth = 2.dp)
    }
  }
}

@Preview
@Composable
private fun StreamChooserButtonPreview() {
  NavigatorTheme(darkTheme = true) {
    Row(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
    ) {
      StreamChooserButton(onClick = {}, enabled = true, isChoosing = false)
      StreamChooserButton(onClick = {}, enabled = true, isChoosing = true)
    }
  }
}
