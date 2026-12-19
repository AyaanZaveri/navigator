package app.navigator.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** Values for [FloatingDrawer], from the player's side drawer. */
object FloatingDrawerDefaults {
  /** The gap between the panel and the screen edges. */
  val Margin: Dp = 8.dp

  val CornerRadius: Dp = 24.dp

  /** The widest the panel grows. */
  val MaxWidth: Dp = 400.dp

  /** The dim over the page. The page stays readable, so live changes show behind the panel. */
  val ScrimColor: Color = Color.Black.copy(alpha = 0.32f)
}

/**
 * A floating panel on the trailing edge for tablets, where a bottom sheet
 * would stretch across a wide window. It is the player drawer's shape: an 8dp
 * margin from every screen edge, 24dp corners and a slide in from the trailing
 * edge. It opens as it enters composition, over a light dim that leaves the
 * page readable, so changes made in the panel show behind it.
 *
 * Tap outside, swipe toward the edge, system Back (with a small shrink
 * preview) or TalkBack's dismiss action slides it away, then calls
 * [onDismissRequest]; remove the drawer there. With reduce motion it fades.
 *
 *     if (showsDrawer) FloatingDrawer(onDismissRequest = { showsDrawer = false }, paneTitle = title) { ... }
 */
@Composable
fun FloatingDrawer(
  onDismissRequest: () -> Unit,
  modifier: Modifier = Modifier,
  paneTitle: String? = null,
  maxWidth: Dp = FloatingDrawerDefaults.MaxWidth,
  blurTarget: BlurTarget? = LocalBlurTarget.current,
  content: @Composable ColumnScope.() -> Unit,
) {
  val palette = NavigatorTheme.palette
  SheetWindow(lightBars = !palette.isDark) {
    // the window composes as a child of this one, so the theme and text color carry over.
    DrawerScaffold(onDismissRequest, modifier, paneTitle, maxWidth, blurTarget, content)
  }
}

@Composable
private fun DrawerScaffold(
  onDismissRequest: () -> Unit,
  modifier: Modifier,
  paneTitle: String?,
  maxWidth: Dp,
  blurTarget: BlurTarget?,
  content: @Composable ColumnScope.() -> Unit,
) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val density = LocalDensity.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val scope = rememberCoroutineScope()
  val dismissRequest by rememberUpdatedState(onDismissRequest)
  val closeLabel = stringResource(R.string.sheet_close)
  val shape = RoundedCornerShape(FloatingDrawerDefaults.CornerRadius)
  // 0 hidden, 1 shown: the slide and the dim both follow it.
  val visibility = remember { Animatable(0f) }
  // a swipe toward the edge, in px, and the back gesture's share, 0 to 1.
  var drag by remember { mutableFloatStateOf(0f) }
  var backProgress by remember { mutableFloatStateOf(0f) }
  var closing by remember { mutableStateOf(false) }
  var panelWidth by remember { mutableFloatStateOf(1f) }

  LaunchedEffect(Unit) { visibility.animateTo(1f, Motion.easeOut(DrawerOpenMillis)) }
  val dismiss: () -> Unit = {
    if (!closing) {
      closing = true
      scope.launch {
        visibility.animateTo(0f, Motion.easeOut(DrawerCloseMillis))
        dismissRequest()
      }
    }
  }

  // back previews the close with a small shrink toward the edge; letting go finishes it.
  PredictiveBackHandler(enabled = !closing) { progress ->
    try {
      progress.collect { event -> backProgress = if (reduceMotion) 0f else BackEasing.transform(event.progress) }
      dismiss()
    } catch (cancel: CancellationException) {
      backProgress = 0f
      throw cancel
    }
  }

  BoxWithConstraints(Modifier.fillMaxSize()) {
    val room = constraints.maxWidth.toFloat()
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val sign = if (rtl) -1f else 1f
    Box(
      Modifier
        .fillMaxSize()
        .graphicsLayer { alpha = visibility.value * (1f - (drag / panelWidth).coerceIn(0f, 1f)) }
        .background(FloatingDrawerDefaults.ScrimColor)
        .pointerInput(Unit) { detectTapGestures { dismiss() } }
        .semantics {
          // read after the panel, as a way out for talkback.
          traversalIndex = 1f
          contentDescription = closeLabel
          onClick(label = closeLabel) {
            dismiss()
            true
          }
        },
    )
    val frosted = blurTarget != null && blurAvailable
    Column(
      modifier
        .align(Alignment.CenterEnd)
        .windowInsetsPadding(safe)
        .padding(FloatingDrawerDefaults.Margin)
        .width(maxWidth.coerceAtMost(with(density) { room.toDp() } - FloatingDrawerDefaults.Margin * 2))
        .fillMaxHeight()
        .graphicsLayer {
          panelWidth = size.width
          val travel = size.width + FloatingDrawerDefaults.Margin.toPx() * 2
          if (reduceMotion) {
            alpha = visibility.value
          } else {
            translationX = sign * ((1f - visibility.value) * travel + drag.coerceAtLeast(0f) + backProgress * BackShift.toPx())
            transformOrigin = TransformOrigin(if (rtl) 0f else 1f, 0.5f)
            val shrink = 1f - BackShrink * backProgress
            scaleX = shrink
            scaleY = shrink
          }
        }
        .shadow(8.dp, shape, clip = false, ambientColor = ShadowColor, spotColor = ShadowColor)
        .glassSurface(shape, target = blurTarget)
        .then(if (frosted) Modifier.border(HairlineWidth, palette.border, shape) else Modifier)
        .draggable(
          state = rememberDraggableState { delta -> if (!closing) drag = (drag + sign * delta).coerceAtLeast(0f) },
          orientation = Orientation.Horizontal,
          onDragStopped = { velocity ->
            val fling = sign * velocity > with(density) { DismissVelocity.toPx() }
            if (drag > panelWidth * DismissShare || fling) {
              dismiss()
            } else {
              Animatable(drag).animateTo(0f, Motion.easeOut(160)) { drag = value }
            }
          },
        )
        .semantics {
          isTraversalGroup = true
          if (paneTitle != null) this.paneTitle = paneTitle
          dismiss(label = closeLabel) {
            dismiss()
            true
          }
        },
    ) {
      // a close button inside slides the panel away like a swipe does.
      CompositionLocalProvider(LocalSheetDismiss provides dismiss) { content() }
    }
  }
}

private const val DrawerOpenMillis = 240
private const val DrawerCloseMillis = 180

/** A swipe past this share of the width closes the drawer, or a fling faster than [DismissVelocity]. */
private const val DismissShare = 0.28f
private val DismissVelocity = 650.dp

private val BackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)
private val BackShift = 16.dp
private const val BackShrink = 0.06f
private val ShadowColor = Color.Black.copy(alpha = 0.18f)
