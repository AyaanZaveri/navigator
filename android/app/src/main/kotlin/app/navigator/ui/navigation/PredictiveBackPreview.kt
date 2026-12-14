package app.navigator.ui.navigation

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

// parity: platform.predictive-back
/**
 * The numbers of the Expo Android back preview (`BackPreview` in
 * `mobile/native/predictive-back/NavigatorPredictiveBackModule.kt`).
 *
 * The outgoing page shrinks from its center to 90% in step with the system
 * back progress and moves with the finger, away from the swipe edge, by 5%
 * of its width less 8dp. Its corners round to 24dp as soon as the gesture
 * starts. The page behind stays still, at full size and with no scrim.
 * The gesture progress feeds the pose through material's standard
 * decelerate, as the android guidance asks, so the page squishes as soon
 * as the swipe starts instead of only when it is pulled far.
 * Cancelling settles the page back in 180ms. Committing snaps on from the
 * held pose to 90% and full travel while it fades out, in 120ms. Both use
 * cubic-bezier(0.1, 0.1, 0, 1), the system back curve.
 */
internal object PredictiveBackMotion {
  const val previewScale: Float = 0.9f
  val cornerRadius = 24.dp
  const val commitMillis: Int = 120

  /**
   * How long a committed gesture takes to throw the page off the screen.
   * Longer than [commitMillis]: the page crosses the whole width, not a fade.
   */
  const val throwMillis: Int = 240
  const val cancelMillis: Int = 180

  // the expo preview's PathInterpolator(0.1f, 0.1f, 0f, 1f): it answers at once, then settles.
  val settle: Easing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

  /**
   * How long Navigation 3 keeps a predictively popped page. Navigation 3
   * seeks the pop transition to the gesture progress and then plays the
   * rest of it, so a commit at progress p keeps the page for (1 - p) of
   * this and a cancel keeps the page behind for p of it. Long enough that
   * the 120ms commit and 180ms cancel fit for ordinary releases.
   */
  const val pageHoldMillis: Int = 500

  // one frame of slack: navigation 3 seeks to the progress a frame after the event.
  private const val frameMillis = 16

  // material's standard decelerate, PathInterpolator(0, 0, 0, 1): most of the squish lands early in the swipe.
  val follow: Easing = CubicBezierEasing(0f, 0f, 0f, 1f)

  /**
   * The dim over the page behind at full progress. The page behind is
   * often as dark as the page itself, so without it the shrinking edges
   * barely show; x dims the page behind the same way, more strongly.
   */
  const val scrimAlpha: Float = 0.35f

  /** The page's scale at [progress]. */
  fun scale(progress: Float): Float = 1f - (1f - previewScale) * progress.coerceIn(0f, 1f)

  /**
   * The page's full travel for a gesture from [edge]: toward the finger,
   * 5% of [width] less [inset] (8dp), never negative.
   */
  fun travel(width: Float, inset: Float, edge: Int): Float {
    val direction = when (edge) {
      NavigationEvent.EDGE_LEFT -> 1f
      NavigationEvent.EDGE_RIGHT -> -1f
      else -> 0f
    }
    return (width * 0.05f - inset).coerceAtLeast(0f) * direction
  }

  /**
   * Where a committed page lands: past the screen edge it was moving
   * toward, as X throws a page off. A gesture with no edge goes right.
   */
  fun thrownOffset(width: Float, edge: Int): Float = if (edge == NavigationEvent.EDGE_RIGHT) -width else width

  /**
   * The commit's length from [progress]. With a [holdMillis] it ends before
   * Navigation 3 removes the page, so the fade always finishes on screen.
   */
  fun commitMillis(progress: Float, holdMillis: Int?): Int {
    if (holdMillis == null) return commitMillis
    val left = ((1f - progress.coerceIn(0f, 1f)) * holdMillis).roundToInt() - frameMillis
    return left.coerceIn(0, commitMillis)
  }

  /**
   * The cancel's length from [progress]. With a [holdMillis] it ends before
   * Navigation 3 drops the page behind, so no empty edge ever shows.
   */
  fun cancelMillis(progress: Float, holdMillis: Int?): Int {
    if (holdMillis == null) return cancelMillis
    val left = (progress.coerceIn(0f, 1f) * holdMillis).roundToInt() - frameMillis
    return left.coerceIn(0, cancelMillis)
  }

  /**
   * An exit that changes nothing on screen for [millis]. The preview draws
   * the page itself; this only keeps it composed while the commit plays.
   */
  fun hold(millis: Int): ExitTransition = fadeOut(tween(millis, easing = LinearEasing), targetAlpha = 1f)
}

/**
 * One page's predictive back preview. [follow] reads the gesture, the
 * owner calls [commit] when back completes, and [PredictiveBackPose] draws
 * the result.
 *
 * Everything here follows the gesture's own progress, never the page's
 * transition, because a new transition target during a seek restarts it.
 * [holdMillis] is how long the page stays composed after a release (see
 * [PredictiveBackMotion.pageHoldMillis]); null when the owner holds it for
 * the full commit.
 */
@Stable
internal class PredictiveBackPreview(private val holdMillis: Int? = null) {
  enum class Phase { idle, preview, commit, cancel, gone }

  var phase by mutableStateOf(Phase.idle)
    private set

  /** The edge the current gesture started from. */
  var edge by mutableIntStateOf(NavigationEvent.EDGE_NONE)
    private set

  private var gestureProgress by mutableFloatStateOf(0f)
  internal val progress = Animatable(0f)
  internal val alpha = Animatable(1f)

  /**
   * Where the page records what it draws while it previews, owned by the
   * screen that hosts the page, so the last frame outlives the page.
   */
  var snapshot: GraphicsLayer? = null

  /** True once a frame is in [snapshot]. */
  var recorded = false

  /** True once the host draws the leaving page from [snapshot]; the page then draws nothing. */
  var handedOff by mutableStateOf(false)

  /**
   * The host that throws the page off the edge when a gesture commits
   * ([LeavingPages.attach]). With none, a commit fades the page in place.
   */
  internal var leavingHost: LeavingPages? = null

  /** True once a committed gesture is taking the page away. */
  val isDismissing: Boolean get() = phase == Phase.commit || phase == Phase.gone

  /** True while the page is shrinking, settling back, or leaving. */
  val isActive: Boolean get() = phase != Phase.idle

  /** Moves the preview with a gesture event. */
  fun track(event: NavigationEvent) {
    if (isDismissing) return
    edge = event.swipeEdge
    gestureProgress = event.progress.coerceIn(0f, 1f)
    phase = Phase.preview
  }

  /** Back completed: continue the held pose out. A plain back press leaves it alone. */
  fun commit() {
    if (phase != Phase.preview) return
    // every previewed surface leaves the way a title page does: thrown off the edge from its last frame.
    leavingHost?.take(this)
    phase = Phase.commit
  }

  /** The gesture ended without going back: settle the page in place. */
  fun cancel() {
    if (phase == Phase.preview) phase = Phase.cancel
  }

  /** Shows the page at rest again. */
  fun reset() {
    phase = Phase.idle
    handedOff = false
    recorded = false
  }

  /**
   * Gives the page's last frame and pose to the host for its exit, when a
   * gesture is previewing it. Null when there is nothing to hand off.
   */
  fun handOff(): LeavingPage? {
    val layer = snapshot?.takeIf { phase == Phase.preview && recorded } ?: return null
    snapshot = null
    handedOff = true
    return LeavingPage(layer, edge, progress.value)
  }

  /**
   * Follows [gestures] while [eligible] says back would take this page
   * away. A gesture that ends with no [commit] is a cancel.
   */
  suspend fun follow(gestures: Flow<NavigationEventTransitionState>, eligible: () -> Boolean) {
    combine(gestures, snapshotFlow(eligible)) { gesture, ok -> gesture to ok }.collectLatest { (gesture, ok) ->
      when {
        gesture is NavigationEventTransitionState.InProgress -> if (ok) track(gesture.latestEvent)
        phase == Phase.preview -> {
          // the owner's back callback can land a frame after the gesture ends; give it that frame.
          withFrameNanos {}
          cancel()
        }
        // a page that comes back after a dismissal shows at rest.
        !ok && isDismissing -> reset()
      }
    }
  }

  /** Runs the preview's motion for as long as the page is composed. */
  suspend fun animate() {
    snapshotFlow { phase }.collectLatest { now ->
      when (now) {
        // eased so a short pull already shows; navigation 3's timing below keeps the raw progress.
        Phase.preview -> snapshotFlow { gestureProgress }.collect { progress.snapTo(PredictiveBackMotion.follow.transform(it)) }
        Phase.commit -> {
          val millis = PredictiveBackMotion.commitMillis(gestureProgress, holdMillis)
          coroutineScope {
            launch { progress.animateTo(1f, tween(millis, easing = PredictiveBackMotion.settle)) }
            launch { alpha.animateTo(0f, tween(millis, easing = PredictiveBackMotion.settle)) }
          }
          phase = Phase.gone
        }
        Phase.cancel -> {
          val millis = PredictiveBackMotion.cancelMillis(gestureProgress, holdMillis)
          progress.animateTo(0f, tween(millis, easing = PredictiveBackMotion.settle))
          phase = Phase.idle
        }
        Phase.idle -> {
          recorded = false
          progress.snapTo(0f)
          alpha.snapTo(1f)
        }
        Phase.gone -> Unit
      }
    }
  }
}

/**
 * Draws [content] in the pose of [preview]. Reduce motion keeps the page
 * full size, still and square, and only fades it out on a commit.
 */
@Composable
internal fun PredictiveBackPose(
  preview: PredictiveBackPreview,
  reduceMotion: Boolean,
  modifier: Modifier = Modifier,
  exiting: () -> Boolean = { false },
  content: @Composable () -> Unit,
) {
  LaunchedEffect(preview) { preview.animate() }
  Box(
    modifier
      // the dim sits behind the page at full size, over the page behind.
      // kept on its own node so progress updates never invalidate the page's draw pass.
      .drawBehind {
        if (reduceMotion || preview.handedOff || preview.phase == PredictiveBackPreview.Phase.idle) return@drawBehind
        drawRect(Color.Black, alpha = PredictiveBackMotion.scrimAlpha * preview.progress.value * preview.alpha.value)
      },
    propagateMinConstraints = true,
  ) {
    Box(
      Modifier
        .fillMaxSize()
        .graphicsLayer {
          val travel = if (reduceMotion) 0f else preview.progress.value
          val scale = PredictiveBackMotion.scale(travel)
          scaleX = scale
          scaleY = scale
          translationX = PredictiveBackMotion.travel(size.width, 8.dp.toPx(), preview.edge) * travel
          alpha = preview.alpha.value
          // the corners round as the gesture starts, as on expo, and stay round while the page leaves.
          val rounded = !reduceMotion && preview.phase != PredictiveBackPreview.Phase.idle
          shape = RoundedCornerShape(PredictiveBackMotion.cornerRadius)
          clip = rounded
        }
        .drawWithContent {
          // the host draws the leaving page from its last frame.
          if (preview.handedOff) return@drawWithContent
          val layer = preview.snapshot
          val cached = layer != null &&
            (exiting() || preview.phase == PredictiveBackPreview.Phase.preview || preview.phase == PredictiveBackPreview.Phase.cancel)
          if (cached) {
            // rasterize once into a cached offscreen layer when a back gesture or pop starts,
            // so dragging, settling, and throwing off the edge only blit one GPU texture.
            val targetSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
            if (!preview.recorded || layer.size != targetSize) {
              layer.compositingStrategy = LayerCompositingStrategy.Offscreen
              layer.record { this@drawWithContent.drawContent() }
              preview.recorded = true
            }
            drawLayer(layer)
          } else {
            if (preview.recorded) {
              preview.recorded = false
              layer?.compositingStrategy = LayerCompositingStrategy.Auto
            }
            drawContent()
          }
        },
      propagateMinConstraints = true,
    ) {
      // a page that finished leaving draws nothing, so taps reach the page under it.
      if (preview.phase != PredictiveBackPreview.Phase.gone) content()
    }
  }
}

/**
 * A surface under the predictive back preview that hides when back takes
 * it away: it follows the gesture while [transition] is leaving (a pop or
 * close that the gesture seeks), and draws in the pose of [preview].
 */
@Composable
internal fun PredictiveBackContent(
  preview: PredictiveBackPreview,
  transition: Transition<EnterExitState>,
  reduceMotion: Boolean,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit,
) {
  val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
  val gestures = remember(dispatcher) { dispatcher?.transitionState ?: MutableStateFlow(NavigationEventTransitionState.Idle) }
  LaunchedEffect(preview, gestures, transition) {
    // the dispatcher reports every gesture; only the surface that is leaving follows it.
    preview.follow(gestures) { transition.targetState == EnterExitState.PostExit }
  }
  PredictiveBackPose(
    preview = preview,
    reduceMotion = reduceMotion,
    modifier = modifier,
    exiting = { transition.targetState == EnterExitState.PostExit },
    content = content,
  )
}

/**
 * Where committed back gestures finish. A previewed surface that is
 * [attach]ed hands its last frame here on a commit, and [Overlay] throws
 * it off the edge (see [LeavingPageOverlay]) after the surface itself has
 * gone. Title pages, the stream page and the phone filter pane all leave
 * this way, so every predictive back in the app ends the same.
 */
@Stable
internal class LeavingPages(private val graphics: GraphicsContext) {
  /** The surface leaving after a completed gesture, drawn above the rest. */
  var leaving by mutableStateOf<LeavingPage?>(null)
    private set

  /** Records [preview]'s frames into a layer this host owns, so the last one outlives the surface. */
  @Composable
  fun attach(preview: PredictiveBackPreview) {
    DisposableEffect(preview) {
      preview.snapshot = graphics.createGraphicsLayer()
      preview.leavingHost = this@LeavingPages
      onDispose {
        if (preview.leavingHost === this@LeavingPages) preview.leavingHost = null
        // a handed off layer belongs to the exit now, which releases it.
        preview.snapshot?.let(graphics::releaseGraphicsLayer)
        preview.snapshot = null
      }
    }
  }

  internal fun take(preview: PredictiveBackPreview) {
    val page = preview.handOff() ?: return
    leaving?.let(::finished)
    leaving = page
  }

  fun finished(page: LeavingPage) {
    if (leaving === page) leaving = null
    graphics.releaseGraphicsLayer(page.layer)
  }

  /** Draws the leaving surface. Place it above the surfaces, filling their bounds. */
  @Composable
  fun Overlay(reduceMotion: Boolean) {
    leaving?.let { LeavingPageOverlay(it, reduceMotion, ::finished) }
  }
}

/** A [LeavingPages] for this composition. */
@Composable
internal fun rememberLeavingPages(): LeavingPages {
  val graphics = LocalGraphicsContext.current
  val pages = remember(graphics) { LeavingPages(graphics) }
  // a surface still leaving when the host goes away releases its frame.
  DisposableEffect(pages) { onDispose { pages.leaving?.let(pages::finished) } }
  return pages
}

/** A page that a gesture took away: its last frame, the edge and the progress at release. */
internal class LeavingPage(val layer: GraphicsLayer, val edge: Int, val progress: Float)

/**
 * Draws [page] leaving after Navigation 3 has removed it. From its pose
 * at release it keeps its scale and corners and is thrown off the edge it
 * was moving toward, in 240ms on the system back curve, as X does: the
 * page leaves along the same axis a pop and a push use, and never fades
 * or blinks out. Reduce motion only fades it. [onFinished] runs when it
 * is gone.
 */
@Composable
internal fun LeavingPageOverlay(page: LeavingPage, reduceMotion: Boolean, onFinished: (LeavingPage) -> Unit) {
  val time = remember(page) { Animatable(0f) }
  LaunchedEffect(page) {
    val millis = if (reduceMotion) PredictiveBackMotion.commitMillis else PredictiveBackMotion.throwMillis
    time.animateTo(1f, tween(millis, easing = PredictiveBackMotion.settle))
    onFinished(page)
  }
  Spacer(
    Modifier
      .fillMaxSize()
      // the dim behind the page lifts as the page leaves.
      .drawBehind {
        if (!reduceMotion) drawRect(Color.Black, alpha = PredictiveBackMotion.scrimAlpha * page.progress * (1f - time.value))
      }
      .graphicsLayer {
        val t = time.value
        shape = RoundedCornerShape(PredictiveBackMotion.cornerRadius)
        clip = !reduceMotion
        if (reduceMotion) {
          alpha = 1f - t
          return@graphicsLayer
        }
        val scale = PredictiveBackMotion.scale(page.progress)
        scaleX = scale
        scaleY = scale
        val start = PredictiveBackMotion.travel(size.width, 8.dp.toPx(), page.edge) * page.progress
        translationX = start + (PredictiveBackMotion.thrownOffset(size.width, page.edge) - start) * t
      }
      .drawBehind { drawLayer(page.layer) },
  )
}
