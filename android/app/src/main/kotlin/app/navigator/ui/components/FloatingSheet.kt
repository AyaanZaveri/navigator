package app.navigator.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Values shared by every [FloatingSheet], from the Expo app's detached sheets. */
object FloatingSheetDefaults {
  /** The widest a sheet grows; wider windows centre it (Expo's 440-point sign-in sheet). */
  val MaxWidth: Dp = FloatingSheetMath.defaultMaxWidth.dp

  /** The gap kept above the software keyboard. */
  val KeyboardGap: Dp = FloatingSheetMath.defaultKeyboardGap.dp

  /** All four corners (Expo's 28-point drawer radius). */
  val CornerRadius: Dp = 28.dp

  /** Space content leaves after its last control (mobile DESIGN.md: about 16 points). */
  val ContentBottomPadding: Dp = 16.dp

  /** The backdrop's dim, the mobile drawer's 26% black, over the blurred page. */
  val ScrimColor: Color = Color.Black.copy(alpha = 0.26f)
}

/**
 * Controls a [FloatingSheet]. The sheet opens as it enters composition; call
 * [hide] to slide it away before removing it yourself, as after a success:
 *
 *     val sheet = rememberFloatingSheetState()
 *     scope.launch { sheet.hide() }.invokeOnCompletion { showsSheet = false }
 */
@Stable
class FloatingSheetState internal constructor() {
  // pixels below the resting place; huge until the first measure puts it just off screen.
  internal var offset by mutableFloatStateOf(Offscreen)
  // finger travel spent pulling up past rest, and the stretch it produces.
  internal var pull by mutableFloatStateOf(0f)
  internal var stretch by mutableFloatStateOf(0f)
  // reduce motion fades the sheet in and out instead of sliding it the whole way.
  internal var visibility by mutableFloatStateOf(1f)
  internal var backProgress by mutableFloatStateOf(0f)
  internal var height by mutableFloatStateOf(0f)
  internal var bottomGap by mutableFloatStateOf(0f)
  internal var closing by mutableStateOf(false)
    private set
  // snapshot state, so the drag modifier learns when a catch should skip the touch slop.
  internal var animating by mutableStateOf(false)
    private set

  internal var reduceMotion = false
  internal var stretchLimit = 0f
  internal var flingVelocity = 0f
  internal var shadowAllowance = 0f
  internal var reducedSlide = 0f
  internal var onDismissed: () -> Unit = {}
  internal lateinit var scope: CoroutineScope
  private var job: Job? = null

  /** Where the sheet sits once it has fully left the screen. */
  internal val hiddenOffset: Float
    get() = height + bottomGap + shadowAllowance

  /** True when the sheet is away from rest or still moving, so a release must settle it. */
  internal val isDisplaced: Boolean
    get() = offset != 0f || pull > 0f || stretch > 0f

  /** Slides the sheet away (or fades it, with reduce motion). Remove it from composition afterwards. */
  suspend fun hide() {
    closing = true
    startMotion { animateOut(0f) }.join()
  }

  /** A finger touched the sheet: stop any motion so it can be caught mid-flight. */
  internal fun stop() {
    job?.cancel()
    job = null
    animating = false
    closing = false
    backProgress = 0f
  }

  /** A predictive back gesture was abandoned: grow back to full size. */
  internal fun cancelBack() {
    scope.launch {
      animate(backProgress, 0f, animationSpec = Motion.easeOut(200)) { value, _ -> backProgress = value }
    }
  }

  /** Moves the sheet by a finger [delta] and returns the part it used. */
  internal fun dragBy(delta: Float): Float {
    val step = FloatingSheetMath.drag(FloatingSheetMath.DragPosition(offset, pull), delta, stretchEnabled = !reduceMotion)
    apply(step.position)
    return step.consumed
  }

  /** Takes the part of a nested scroll the sheet must use before the content scrolls. */
  internal fun preScroll(delta: Float): Float {
    val step = FloatingSheetMath.preScroll(FloatingSheetMath.DragPosition(offset, pull), delta)
    apply(step.position)
    return step.consumed
  }

  private fun apply(position: FloatingSheetMath.DragPosition) {
    offset = position.offset
    pull = position.pull
    stretch = FloatingSheetMath.rubberBand(pull, stretchLimit)
  }

  /** The finger lifted with [velocity] pixels per second (positive is down). */
  internal fun release(velocity: Float) {
    when (FloatingSheetMath.release(offset, velocity, height, flingVelocity)) {
      FloatingSheetMath.Release.dismiss -> dismiss(velocity)
      FloatingSheetMath.Release.rest -> startMotion { settle(velocity) }
    }
  }

  /** Closes the sheet for the person (scrim, back, drag, TalkBack), then reports it. */
  internal fun dismiss(velocity: Float = 0f) {
    if (closing) return
    closing = true
    startMotion {
      animateOut(velocity)
      onDismissed()
    }
  }

  internal fun open() {
    startMotion {
      snapshotFlow { height }.first { it > 0f }
      if (reduceMotion) {
        offset = 0f
        visibility = 0f
        animate(0f, 1f, animationSpec = Motion.easeOut(200)) { value, _ -> visibility = value }
      } else {
        offset = hiddenOffset
        // the drawer's spring, with no overshoot: nothing pushed it.
        animate(offset, 0f, animationSpec = Motion.spring(0.42f)) { value, _ -> offset = value }
      }
    }
  }

  private suspend fun settle(velocity: Float) = coroutineScope {
    if (offset != 0f) {
      launch {
        // a drag pushed the sheet, so it springs back with a little give; reduce motion glides.
        val spec: AnimationSpec<Float> = if (reduceMotion) Motion.easeOut(200) else Motion.spring(0.4f, bounce = 0.15f)
        animate(offset, 0f, initialVelocity = if (reduceMotion) 0f else velocity, animationSpec = spec) { value, _ ->
          offset = value
        }
      }
    }
    if (stretch > 0f) {
      launch {
        // the stretch relaxes at the speed the finger left it; it never squashes past rest.
        val stretchVelocity = -velocity * FloatingSheetMath.rubberBandSlope(pull, stretchLimit)
        animate(stretch, 0f, initialVelocity = stretchVelocity, animationSpec = Motion.spring(0.35f)) { value, _ ->
          stretch = value.coerceAtLeast(0f)
          pull = FloatingSheetMath.rubberBandDistance(stretch, stretchLimit)
        }
        pull = 0f
      }
    }
  }

  private suspend fun animateOut(velocity: Float) {
    pull = 0f
    if (stretch > 0f) stretch = 0f
    if (reduceMotion) {
      animate(visibility, 0f, animationSpec = Motion.easeOut(150)) { value, _ -> visibility = value }
      return
    }
    // leave at the finger's speed; a tap on the backdrop starts from rest. the last part is only the shadow's room.
    animate(offset, hiddenOffset, initialVelocity = velocity, animationSpec = Motion.panelClose(slack = shadowAllowance / 2f)) { value, _ ->
      offset = value
    }
  }

  /** Runs one motion, replacing whatever was moving the sheet. */
  private fun startMotion(block: suspend CoroutineScope.() -> Unit): Job {
    job?.cancel()
    val next = scope.launch {
      animating = true
      try {
        block()
      } finally {
        // a newer motion may already own the flag.
        if (job == coroutineContext[Job]) animating = false
      }
    }
    job = next
    return next
  }

  private companion object {
    const val Offscreen = 100_000f
  }
}

/**
 * Closes the [FloatingSheet] or [FloatingDrawer] around the caller with its
 * exit motion, then calls its dismiss request. Null outside one. Use it for a
 * Done or Show button, so the panel slides away instead of vanishing:
 *
 *     val close = LocalSheetDismiss.current ?: onDismiss
 */
val LocalSheetDismiss = staticCompositionLocalOf<(() -> Unit)?> { null }

/** A new [FloatingSheetState]. */
@Composable
fun rememberFloatingSheetState(): FloatingSheetState = remember { FloatingSheetState() }

/**
 * Navigator's bottom sheet: a detached panel that floats above the
 * navigation bar with all four corners rounded, as the Expo app's Gorhom
 * drawers do. It opens as it enters composition.
 *
 * - **Floating.** 12dp side margins, at most [maxWidth] wide and centred,
 *   the navigation bar inset used once with an 8dp floor, and
 *   [keyboardGap] above the keyboard. It grows to its content and stops
 *   below the status bar; taller content must scroll.
 * - **Drag.** The sheet follows the finger 1:1 down, closes on a flick or
 *   past 40% of its height, and springs back with a little give otherwise.
 *   A pull up stretches it against a rubber band. Nested scrolling content
 *   scrolls first and hands the rest of the drag to the sheet.
 * - **Material.** On Android 12 and later the page behind blurs under the
 *   26% backdrop, and the sheet itself uses the shared layered material
 *   ([glassSurface]); older versions use the solid card and the plain dim.
 * - **Dismiss.** Back (with the predictive back preview), the backdrop, a
 *   drag, or TalkBack's dismiss action. Each slides the sheet away, then
 *   calls [onDismissRequest]; remove the sheet there.
 * - **Reduce motion.** No stretch or overshoot; it fades in and out with a
 *   short slide.
 *
 * Content goes in a column under the drag handle. Leave
 * [FloatingSheetDefaults.ContentBottomPadding] after the last control, and
 * give scrolling content `Modifier.weight(1f, fill = false)` so it shrinks
 * before the sheet passes the status bar:
 *
 *     if (showsSheet) {
 *       FloatingSheet(onDismissRequest = { showsSheet = false }, paneTitle = title) {
 *         LazyColumn(Modifier.weight(1f, fill = false)) { ... }
 *       }
 *     }
 *
 * [blurTarget] is the content behind the sheet, the tab screens by default.
 * A pushed page that wants its own blur provides one with
 * [rememberBlurTarget] and [blurTarget].
 *
 * [backdrop] is art for the top of the sheet, from edge to edge under the
 * drag handle and the content. It takes no room, and the sheet's corners
 * clip it.
 */
@Composable
fun FloatingSheet(
  onDismissRequest: () -> Unit,
  modifier: Modifier = Modifier,
  state: FloatingSheetState = rememberFloatingSheetState(),
  paneTitle: String? = null,
  maxWidth: Dp = FloatingSheetDefaults.MaxWidth,
  keyboardGap: Dp = FloatingSheetDefaults.KeyboardGap,
  blurTarget: BlurTarget? = LocalBlurTarget.current,
  backdrop: (@Composable () -> Unit)? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val density = LocalDensity.current
  val scope = rememberCoroutineScope()
  val dismissRequest by rememberUpdatedState(onDismissRequest)
  state.scope = scope
  state.reduceMotion = reduceMotion
  state.onDismissed = { dismissRequest() }
  with(density) {
    state.stretchLimit = StretchLimit.toPx()
    state.flingVelocity = FlingVelocity.toPx()
    state.shadowAllowance = ShadowElevation.toPx() * 2f
    state.reducedSlide = ReducedSlide.toPx()
  }
  LaunchedEffect(state) { state.open() }

  SheetWindow(lightBars = !palette.isDark) {
    // the window composes as a child of this one, so the theme and text color carry over.
    SheetScaffold(state, modifier, paneTitle, maxWidth, keyboardGap, blurTarget, backdrop, content)
  }
}

@Composable
private fun SheetScaffold(
  state: FloatingSheetState,
  modifier: Modifier,
  paneTitle: String?,
  maxWidth: Dp,
  keyboardGap: Dp,
  blurTarget: BlurTarget?,
  backdrop: (@Composable () -> Unit)?,
  content: @Composable ColumnScope.() -> Unit,
) {
  val palette = NavigatorTheme.palette
  val density = LocalDensity.current
  val closeLabel = stringResource(R.string.sheet_close)
  val handleLabel = stringResource(R.string.sheet_drag_handle)
  val shape = RoundedCornerShape(FloatingSheetDefaults.CornerRadius)

  // back previews the close with Material's sheet shrink; letting go finishes it.
  PredictiveBackHandler(enabled = !state.closing) { progress ->
    try {
      progress.collect { event ->
        state.backProgress = if (state.reduceMotion) 0f else PredictiveBackEasing.transform(event.progress)
      }
      state.dismiss()
    } catch (cancel: CancellationException) {
      // this coroutine is cancelled, so the return to full size runs in the sheet's scope.
      state.cancelBack()
      throw cancel
    }
  }

  BoxWithConstraints(Modifier.fillMaxSize()) {
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val frame = with(density) {
      FloatingSheetMath.frame(
        windowWidth = constraints.maxWidth.toDp().value,
        windowHeight = constraints.maxHeight.toDp().value,
        insets = FloatingSheetMath.Insets(
          left = safe.getLeft(this, LayoutDirection.Ltr).toDp().value,
          top = safe.getTop(this).toDp().value,
          right = safe.getRight(this, LayoutDirection.Ltr).toDp().value,
          bottom = safe.getBottom(this).toDp().value,
        ),
        imeBottom = WindowInsets.ime.getBottom(this).toDp().value,
        maxWidth = maxWidth.value,
        keyboardGap = keyboardGap.value,
      )
    }
    val bottomGap = with(density) { frame.bottom.dp.toPx() }
    SideEffect { state.bottomGap = bottomGap }

    // the backdrop: the blurred, dimmed page. it fades with the sheet's travel.
    Box(
      Modifier
        .fillMaxSize()
        .graphicsLayer {
          alpha = state.visibility * FloatingSheetMath.scrimAlpha(state.offset, state.hiddenOffset)
        }
        .scrimMaterial(blurTarget, FloatingSheetDefaults.ScrimColor)
        .pointerInput(state) { detectTapGestures { state.dismiss() } }
        .semantics {
          // read after the sheet, as a way out for talkback.
          traversalIndex = 1f
          contentDescription = closeLabel
          onClick(label = closeLabel) {
            state.dismiss()
            true
          }
        },
    )

    val connection = remember(state) { SheetScrollConnection(state) }
    val dragState = rememberDraggableState { delta -> state.dragBy(delta) }
    val frosted = blurTarget != null && blurAvailable
    Column(
      modifier
        .align(Alignment.BottomCenter)
        // centred in the safe area: uneven side insets (a landscape cutout) shift it.
        .absoluteOffset {
          IntOffset(
            x = ((frame.left - frame.right) / 2f).dp.roundToPx(),
            y = -frame.bottom.dp.roundToPx(),
          )
        }
        .width(frame.width.dp)
        .heightIn(max = frame.maxHeight.dp)
        .onSizeChanged { state.height = it.height.toFloat() }
        .graphicsLayer {
          val scaleBackX = FloatingSheetMath.backScale(size.width, state.backProgress, BackShrinkX.toPx())
          val scaleBackY = FloatingSheetMath.backScale(size.height, state.backProgress, BackShrinkY.toPx())
          transformOrigin = TransformOrigin(0.5f, 1f)
          scaleX = scaleBackX
          scaleY = scaleBackY * FloatingSheetMath.stretchScale(size.height, state.stretch)
          translationY = state.offset + (1f - state.visibility) * state.reducedSlide
          alpha = if (state.reduceMotion) state.visibility else 1f
        }
        .shadow(ShadowElevation, shape, clip = false, ambientColor = ShadowColor, spotColor = ShadowColor)
        .glassSurface(shape, target = blurTarget)
        .then(if (frosted) Modifier.border(HairlineWidth, palette.border, shape) else Modifier)
        .nestedScroll(connection)
        .draggable(
          state = dragState,
          orientation = Orientation.Vertical,
          // catching a moving sheet takes it at once, without the touch slop.
          startDragImmediately = state.animating,
          onDragStarted = { state.stop() },
          onDragStopped = { velocity -> state.release(velocity) },
        )
        .semantics {
          isTraversalGroup = true
          if (paneTitle != null) this.paneTitle = paneTitle
          dismiss(label = closeLabel) {
            state.dismiss()
            true
          }
        },
    ) {
      // the content keeps its proportions while the surface stretches or shrinks.
      Box(
        Modifier.graphicsLayer {
          val scaleBackX = FloatingSheetMath.backScale(size.width, state.backProgress, BackShrinkX.toPx())
          val sheetScaleY = FloatingSheetMath.backScale(state.height, state.backProgress, BackShrinkY.toPx()) *
            FloatingSheetMath.stretchScale(state.height, state.stretch)
          transformOrigin = TransformOrigin(0.5f, 0f)
          scaleY = if (sheetScaleY > 0f) scaleBackX / sheetScaleY else 1f
        },
      ) {
        // the size of the content, so that tall art never makes the sheet taller.
        backdrop?.let { Box(Modifier.matchParentSize()) { it() } }
        Column {
          DragHandle(
            label = handleLabel,
            closeLabel = closeLabel,
            onClose = { state.dismiss() },
          )
          // a done button inside slides the sheet away like a drag does, instead of cutting it.
          CompositionLocalProvider(LocalSheetDismiss provides { state.dismiss() }) { content() }
        }
      }
    }
  }
}

/** The grab bar: drawn 32 by 4dp, centred in a full-width 24dp strip, as Gorhom's handle. */
@Composable
private fun DragHandle(label: String, closeLabel: String, onClose: () -> Unit) {
  val palette = NavigatorTheme.palette
  Box(
    Modifier
      .fillMaxWidth()
      .height(24.dp)
      .semantics {
        contentDescription = label
        onClick(label = closeLabel) {
          onClose()
          true
        }
      },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(width = 32.dp, height = 4.dp)
        .background(palette.mutedForeground, CircleShape),
    )
  }
}

/**
 * Hands the sheet the drags its scrolling content cannot use: content
 * scrolls first, then the leftover lowers or stretches the sheet. Flings
 * never move the sheet; a fling's leftover stays with the content's own
 * overscroll.
 */
private class SheetScrollConnection(private val state: FloatingSheetState) : NestedScrollConnection {
  override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
    if (source != NestedScrollSource.UserInput) return Offset.Zero
    if (state.animating && available.y != 0f) state.stop()
    return Offset(0f, state.preScroll(available.y))
  }

  override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
    if (source != NestedScrollSource.UserInput || available.y == 0f) return Offset.Zero
    if (state.animating) state.stop()
    return Offset(0f, state.dragBy(available.y))
  }

  override suspend fun onPreFling(available: Velocity): Velocity {
    if (!state.isDisplaced || state.closing) return Velocity.Zero
    state.release(available.y)
    return available
  }
}

/** Material's predictive back easing for sheets. */
private val PredictiveBackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

/** Material's predictive back shrink: up to 48dp narrower and 24dp shorter. */
private val BackShrinkX = 48.dp
private val BackShrinkY = 24.dp

/** The furthest a pull up can stretch the sheet; the band makes each pixel harder to gain. */
private val StretchLimit = 56.dp

/** A release faster than this, in dp per second, counts as a flick. */
private val FlingVelocity = 500.dp

/** Expo's drawer shadow: elevation 8 at 18% black. */
private val ShadowElevation = 8.dp
private val ShadowColor = Color.Black.copy(alpha = 0.18f)

/** Reduce motion slides only this far while it fades. */
private val ReducedSlide = 24.dp
