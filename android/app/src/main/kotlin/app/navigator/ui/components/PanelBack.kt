package app.navigator.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * How far the back gesture has shrunk a sheet or a drawer. The panel and
 * everything on it scale as one object, so the finger moves the panel itself
 * and not only the rows inside it. [FloatingSheet], [FloatingDrawer] and the
 * player's drawer share it.
 */
@Stable
internal class PanelBack {
  /** The eased share of the shrink, 0 to 1. */
  var progress by mutableFloatStateOf(0f)
    private set
  private var job: Job? = null

  fun preview(gesture: Float) {
    // a second swipe can start while the panel still grows back from the first.
    job?.cancel()
    progress = PanelBackEasing.transform(gesture)
  }

  /** The gesture was abandoned: grow back to full size. */
  fun cancel(scope: CoroutineScope) {
    job?.cancel()
    job = scope.launch {
      animate(progress, 0f, animationSpec = Motion.easeOut(200)) { value, _ -> progress = value }
    }
  }

  fun reset() {
    job?.cancel()
    progress = 0f
  }
}

/** Previews the close on [back] while the back gesture is held, and calls [onBack] when it completes. Reduce motion has no preview. */
@Composable
internal fun PanelBackHandler(back: PanelBack, enabled: Boolean, onBack: () -> Unit) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val scope = rememberCoroutineScope()
  PredictiveBackHandler(enabled = enabled) { progress ->
    try {
      progress.collect { event -> if (!reduceMotion) back.preview(event.progress) }
      onBack()
    } catch (cancel: CancellationException) {
      // this coroutine is cancelled, so the return to full size runs in the panel's scope.
      back.cancel(scope)
      throw cancel
    }
  }
}

/** The shrink of a panel on the trailing edge: smaller, and a little toward the edge it leaves by. Set [GraphicsLayerScope.translationX] before it. */
internal fun GraphicsLayerScope.shrinkTowardTrailingEdge(back: PanelBack, rtl: Boolean) {
  translationX += (if (rtl) -1f else 1f) * back.progress * DrawerBackShift.toPx()
  transformOrigin = TransformOrigin(if (rtl) 0f else 1f, 0.5f)
  val shrink = 1f - DrawerBackShrink * back.progress
  scaleX = shrink
  scaleY = shrink
}

/** Material's predictive back easing for sheets. */
private val PanelBackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

private val DrawerBackShift = 16.dp
private const val DrawerBackShrink = 0.06f
