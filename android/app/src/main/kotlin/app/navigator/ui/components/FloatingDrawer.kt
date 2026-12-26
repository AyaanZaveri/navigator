package app.navigator.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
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
}

/**
 * A floating panel on the trailing edge for tablets, where a bottom sheet
 * would stretch across a wide window. It is the player drawer's shape: an 8dp
 * margin from every screen edge, 24dp corners and a slide in from the trailing
 * edge on the same springs. It opens as it enters composition. Nothing dims
 * the page, because the page beside the panel is the preview of each change
 * made in it; a soft shadow lifts the panel instead (`LibraryFiltersDrawer`
 * in the swift app).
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
  val layoutDirection = LocalLayoutDirection.current
  val rtl = layoutDirection == LayoutDirection.Rtl
  val scope = rememberCoroutineScope()
  val dismissRequest by rememberUpdatedState(onDismissRequest)
  val closeLabel = stringResource(R.string.sheet_close)
  val shape = RoundedCornerShape(FloatingDrawerDefaults.CornerRadius)
  val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout)

  BoxWithConstraints(Modifier.fillMaxSize()) {
    val sign = if (rtl) -1f else 1f
    val width = maxWidth.coerceAtMost(with(density) { constraints.maxWidth.toDp() } - FloatingDrawerDefaults.Margin * 2)
    val panelWidth = with(density) { width.toPx() }
    val edgeInset = if (rtl) safe.getLeft(density, layoutDirection) else safe.getRight(density, layoutDirection)
    // a closed panel waits past the edge with its shadow.
    val travel by rememberUpdatedState(panelWidth + edgeInset + with(density) { (FloatingDrawerDefaults.Margin + HiddenRoom).toPx() })
    // how far the panel is from its place, in px toward the edge. the slide and a swipe share it, so a
    // release goes on from where the finger left it, at the finger's speed.
    val offset = remember { Animatable(if (reduceMotion) 0f else travel) }
    // reduce motion fades the panel in place instead.
    val fade = remember { Animatable(if (reduceMotion) 0f else 1f) }
    // the back gesture's share, 0 to 1.
    var backProgress by remember { mutableFloatStateOf(0f) }
    var closing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
      if (reduceMotion) fade.animateTo(1f, Motion.systemEaseOut(FadeInMillis)) else offset.animateTo(0f, Motion.drawerOpen())
    }
    // null keeps the speed the panel has: a tap can close it while it still slides in.
    val close: (velocity: Float?) -> Unit = { velocity ->
      if (!closing) {
        closing = true
        scope.launch {
          if (reduceMotion) {
            fade.animateTo(0f, Motion.systemEaseOut(FadeOutMillis))
          } else {
            val slack = with(density) { HiddenSlack.toPx() }
            offset.animateTo(travel, Motion.panelClose(slack), initialVelocity = velocity?.coerceAtLeast(0f) ?: offset.velocity)
          }
          dismissRequest()
        }
      }
    }
    val dismiss: () -> Unit = { close(null) }

    // back previews the close with a small shrink toward the edge; letting go finishes it.
    PredictiveBackHandler(enabled = !closing) { progress ->
      try {
        progress.collect { event -> backProgress = if (reduceMotion) 0f else BackEasing.transform(event.progress) }
        dismiss()
      } catch (cancel: CancellationException) {
        // this coroutine is cancelled, so the return to full size runs in the drawer's scope.
        scope.launch { animate(backProgress, 0f, animationSpec = Motion.easeOut(200)) { value, _ -> backProgress = value } }
        throw cancel
      }
    }

    // clear, not dimmed. it takes the tap outside.
    Box(
      Modifier
        .fillMaxSize()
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
        .width(width)
        .fillMaxHeight()
        .graphicsLayer {
          translationX = sign * (offset.value + backProgress * BackShift.toPx())
          transformOrigin = TransformOrigin(if (rtl) 0f else 1f, 0.5f)
          val shrink = 1f - BackShrink * backProgress
          scaleX = shrink
          scaleY = shrink
        }
        // the shadow fades on its own, because a layer below full opacity would cut it off at the panel's edge.
        .outsetShadow(FloatingDrawerDefaults.CornerRadius, blur = ShadowSigma * 2, offsetY = ShadowOffsetY, color = ShadowColor, alpha = { fade.value })
        .graphicsLayer { alpha = fade.value }
        .glassSurface(shape, target = blurTarget)
        .then(if (frosted) Modifier.border(HairlineWidth, palette.border, shape) else Modifier)
        .draggable(
          state = rememberDraggableState { delta ->
            if (!closing) scope.launch { offset.snapTo((offset.value + sign * delta).coerceAtLeast(0f)) }
          },
          orientation = Orientation.Horizontal,
          onDragStopped = { velocity ->
            val speed = sign * velocity
            if (offset.value > panelWidth * DismissShare || speed > with(density) { DismissVelocity.toPx() }) {
              close(speed)
            } else {
              offset.animateTo(0f, Motion.drawerReturn(), initialVelocity = speed)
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

/** How far past the screen's edge a closed panel waits, so its shadow is out of sight too, and the end of that way a close skips. */
private val HiddenRoom = 56.dp
private val HiddenSlack = 8.dp

/** Reduce motion. */
private const val FadeInMillis = 200
private const val FadeOutMillis = 150

/** A swipe past this share of the width closes the drawer, or a fling faster than [DismissVelocity]. */
private const val DismissShare = 0.28f
private val DismissVelocity = 650.dp

private val BackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)
private val BackShift = 16.dp
private const val BackShrink = 0.06f

/**
 * The swift panel's own shadow. It is wider and stronger than [GlassShadow], because nothing dims the page around
 * the panel. The glass on iOS adds a little more, but the panel of a short library stands over plain white, where
 * more than this reads as a gray halo.
 */
private val ShadowColor = Color.Black.copy(alpha = 0.25f)
private val ShadowSigma = 27.dp
private val ShadowOffsetY = 10.dp
