package app.navigator.ui.components

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOutQuad
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CornerBasedShape
import app.navigator.ui.components.backdrop.backdrops.layerBackdrop
import app.navigator.ui.components.backdrop.backdrops.LayerBackdrop
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// MARK: host

// parity: home.continue-watching-menu
/**
 * The layer above the app's pages where [AnchoredMenu]s and held card
 * menus draw, ported from mobile's `useAnchoredMenuHost` portal and
 * `CardMenuHost`. It also marks the pages as the content those menus blur,
 * but only while one is up, so no full-window blur source runs the rest
 * of the time. One host wraps the tab shell and every pushed page, so the
 * floating tab bar blurs with the page. Read it with [LocalMenuOverlay].
 */
@Stable
class MenuOverlayState internal constructor(internal val blurTarget: BlurTarget) {
  internal val entries = mutableStateListOf<MenuOverlayEntry>()
  internal val card = CardMenuController(this)
  internal var coordinates: LayoutCoordinates? = null

  /**
   * The pages recorded for the anchored menus' liquid glass, while one is
   * open and the Liquid glass setting is on. Null otherwise: they keep the
   * frosted material over [blurTarget].
   */
  internal var glass by mutableStateOf<LayerBackdrop?>(null)

  /** Bumps on a rotation or resize: a measured anchor is stale then, so open menus close (as expo). */
  internal var sizeVersion by mutableIntStateOf(0)
  internal var size: IntSize = IntSize.Zero

  /** [coordinates]'s bounds in the host, in dp. */
  internal fun rectOf(coordinates: LayoutCoordinates?, density: Float): MenuRect? {
    val host = this.coordinates ?: return null
    if (coordinates == null || !coordinates.isAttached || !host.isAttached) return null
    val offset = host.localPositionOf(coordinates, Offset.Zero)
    val rect = MenuRect(offset.x / density, offset.y / density, coordinates.size.width / density, coordinates.size.height / density)
    return rect.takeIf { it.width > 0f && it.height > 0f }
  }
}

/** One anchored menu drawn in the host. */
@Stable
internal class MenuOverlayEntry {
  var content: @Composable () -> Unit by mutableStateOf({})
}

/** The host around the current page, or null in previews. */
val LocalMenuOverlay = staticCompositionLocalOf<MenuOverlayState?> { null }

/**
 * Wrap the app's pages once (`RootView` does). Keep the player outside it:
 * menus never blur moving video.
 */
@Composable
fun MenuOverlayHost(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  val target = rememberBlurTarget()
  val host = remember(target) { MenuOverlayState(target) }
  val request = host.card.request
  val anchoredOpen = host.entries.isNotEmpty()
  // anchored menus bend and blur the page as liquid glass when the setting is on.
  val usesGlass = rememberUsesLiquidGlass()
  val pageGlass = if (usesGlass) rememberGlassBackdrop(NavigatorTheme.palette.background) else null
  SideEffect { host.glass = pageGlass }
  // talkback stays in the menu while it is up, as accessibilityViewIsModal does on mobile.
  val modal = request?.shown == true || anchoredOpen
  Box(
    modifier
      .fillMaxSize()
      .onPlaced { host.coordinates = it }
      .onSizeChanged {
        if (host.size != IntSize.Zero && host.size != it) {
          host.card.drop()
          host.sizeVersion++
        }
        host.size = it
      },
  ) {
    Box(
      Modifier
        .fillMaxSize()
        // the menus sample this content; it records only while one is mounted. held menus always
        // blur it; anchored menus blur it only without liquid glass, which records it below instead.
        .then(if (request != null || (anchoredOpen && pageGlass == null)) Modifier.blurTarget(target) else Modifier)
        .then(if (modal) Modifier.semantics { hideFromAccessibility() } else Modifier),
    ) {
      // a wrapper of its own, so the recording never shares a modifier chain with the blur source.
      Box(Modifier.fillMaxSize().then(if (anchoredOpen && pageGlass != null) Modifier.layerBackdrop(pageGlass) else Modifier)) {
        CompositionLocalProvider(LocalMenuOverlay provides host) { content() }
      }
    }
    request?.let { shown -> key(shown.id) { CardMenuOverlay(shown, host) } }
    host.entries.forEach { entry -> key(entry) { entry.content() } }
  }
}

// MARK: held card menu

/** The held card menu's values from mobile DESIGN.md ("Press and hold"). */
object CardMenuDefaults {
  /** Poster cards shrink to 93% while held. */
  const val posterHoldScale: Float = 0.93f

  /** Continue Watching, episode and other wide cards shrink to 96%. */
  const val wideHoldScale: Float = 0.96f

  /** Even plate padding, for every card but posters. */
  const val platePadding: Float = CardMenuGeometry.LIFT_PADDING

  /** Posters keep 16dp below their caption. */
  const val posterBottomPadding: Float = CardMenuGeometry.POSTER_BOTTOM_PADDING
}

/**
 * A view that lifts in place of the card, for a card that says too little
 * alone or can be longer than the screen. It opens out of the part of the
 * card that shows and closes back into it.
 */
class CardMenuLift(
  val width: Dp,
  /** What the view adds before the card, such as a channel's logo. */
  val lead: Dp,
  /** Where the part of the card that shows begins. More than zero means the page already shows [lead] there. */
  val from: () -> Dp,
  /** Draws the view. `open` goes from 0, on the card, to 1, lifted. */
  val content: @Composable (open: () -> Float) -> Unit,
)

/** A card that can lift: its live press scale, its bounds and a recording of how it draws. */
@Stable
internal class CardMenuSource(val layer: GraphicsLayer) {
  var coordinates: LayoutCoordinates? = null
  val scale = Animatable(1f)
  var label by mutableStateOf("")
  var liftedLabel by mutableStateOf<String?>(null)
  var lifted: (() -> Unit)? = null
  var bottomPadding by mutableFloatStateOf(CardMenuGeometry.LIFT_PADDING)

  /** Null lifts the card itself. */
  var lift by mutableStateOf<CardMenuLift?>(null)
  var rtl = false
  var menu: @Composable () -> Unit by mutableStateOf({})
  var locals by mutableStateOf<CompositionLocalContext?>(null)

  /** True only while this card is pressed or lifted, so idle cards never record into an offscreen layer. */
  var recording by mutableStateOf(false)
}

/** One lift: mounted nearly transparent during the hold, [shown] once it commits. */
@Stable
internal class CardMenuRequest(
  val id: Int,
  val source: CardMenuSource,
  val anchor: MenuRect,
  val card: MenuRect,
  val lift: CardMenuLift?,
  /** [CardMenuLift.from] when the hold began; the page cannot scroll under an open menu. */
  private val from: Float,
) {
  var shown by mutableStateOf(false)

  /** The part of the lifted view that shows. All of it when the card itself lifts. */
  fun span(open: Float): CardMenuSpan {
    val lift = lift ?: return CardMenuSpan(0f, anchor.width)
    // the page already shows the lead beside a card that reaches under it.
    val lead = if (from > 0f) 0f else lift.lead.value
    return CardMenuGeometry.span(anchor.width, lead, shown = lift.lead.value + card.width - from, open = open)
  }

  /** The holding finger's drag onto a row. */
  val drag = MenuDrag()
}

@Stable
internal class CardMenuController(private val host: MenuOverlayState) {
  var request by mutableStateOf<CardMenuRequest?>(null)
    private set
  private var sequence = 0

  /** Measures the untransformed card and mounts its copy, menu and blur, hidden. */
  fun prepare(source: CardMenuSource, density: Float): CardMenuRequest? {
    request?.let { current ->
      if (current.source === source) return current
      if (current.shown) return null
    }
    val card = host.rectOf(source.coordinates, density) ?: return null
    val lift = source.lift
    val from = lift?.from()?.value ?: 0f
    val anchor = lift?.let {
      CardMenuGeometry.lifted(card, host.size.width / density, it.width.value, it.lead.value, from, rtl = source.rtl)
    } ?: card
    return CardMenuRequest(++sequence, source, anchor, card, lift, from).also { request = it }
  }

  /** The hold is complete (or talkback asked): start the lift. */
  fun open(source: CardMenuSource, density: Float) {
    source.recording = true
    prepare(source, density)?.shown = true
  }

  /** The press ended or became a scroll before the hold completed. */
  fun cancel(source: CardMenuSource) {
    val current = request ?: run {
      source.recording = false
      return
    }
    if (current.source === source && !current.shown) {
      request = null
      source.recording = false
    }
  }

  /** The card left the page (a recycled rail cell): its recording is gone too. */
  fun release(source: CardMenuSource) {
    source.recording = false
    if (request?.source === source) request = null
  }

  fun finish(finished: CardMenuRequest) {
    if (request === finished) {
      finished.source.recording = false
      request = null
    }
  }

  fun drop() {
    request?.source?.recording = false
    request = null
  }
}

/**
 * A media card's tap, press-and-hold and menu, the Android card menu of
 * mobile `card-menu.tsx`. Use it in place of [cardButton] on a card with
 * actions.
 *
 * - While held, the card shrinks on one steady decelerating curve to
 *   [holdScale] (posters 93%, wide cards 96%) over the 350ms hold.
 * - 120ms in, a copy of the card, its menu and the page blur mount nearly
 *   transparent, so the lift starts without a hitch. Moving the finger
 *   (a scroll) or lifting it cancels that.
 * - At 350ms the copy lifts onto a frosted plate with an impact haptic
 *   and [menu] hangs below or above it. The finger's rest of the gesture is
 *   taken, so the rail under it does not scroll.
 * - A row, a tap on the lifted card ([liftedAction], the first action) or
 *   a tap outside or Back returns the card to its slot; the row's action
 *   runs once it lands.
 *
 * TalkBack's long press ([onLongClickLabel]) opens the same menu; keep the
 * card's custom actions too. [label] names the card for the menu ("Actions
 * for Severance"). Without a host (previews) it is a plain [cardButton].
 *
 *     Column(Modifier.cardMenuButton(onClick = ::open, label = name, onLongClickLabel = options, menu = {
 *       MenuItem(goTo, icon = Lucide.info, onClick = ::open)
 *       MenuItem(play, icon = Lucide.play, onClick = ::play)
 *     })) { ... }
 */
@Composable
fun Modifier.cardMenuButton(
  onClick: () -> Unit,
  label: String,
  onLongClickLabel: String,
  menu: @Composable () -> Unit,
  onClickLabel: String? = null,
  holdScale: Float = CardMenuDefaults.posterHoldScale,
  pressScale: Float = Motion.cardPressScale,
  bottomPadding: Float = CardMenuDefaults.platePadding,
  lift: CardMenuLift? = null,
  liftedAction: (() -> Unit)? = onClick,
  liftedActionLabel: String? = null,
  onPressBegan: (() -> Unit)? = null,
  haptic: HapticFeedback = HapticFeedback.none,
): Modifier {
  val host = LocalMenuOverlay.current ?: return cardButton(
    onClick = onClick,
    onClickLabel = onClickLabel,
    scale = pressScale,
    onPressBegan = onPressBegan,
    haptic = haptic,
  )
  val controller = host.card
  val haptics = LocalHaptics.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val density = LocalDensity.current.density
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val layer = rememberGraphicsLayer()
  val source = remember(layer) { CardMenuSource(layer) }
  val locals = currentCompositionLocalContext
  SideEffect {
    source.label = label
    source.liftedLabel = liftedActionLabel
    source.lifted = liftedAction
    source.bottomPadding = bottomPadding
    source.lift = lift
    source.rtl = rtl
    source.menu = menu
    source.locals = locals
  }
  DisposableEffect(source) { onDispose { controller.release(source) } }
  val scope = rememberCoroutineScope()
  val holdMillis = CardMenuGeometry.holdMillis(LocalViewConfiguration.current.longPressTimeoutMillis)
  val interaction = remember { MutableInteractionSource() }
  if (onPressBegan != null) {
    val pressed by interaction.collectIsPressedAsState()
    LaunchedEffect(pressed) { if (pressed) onPressBegan() }
  }

  fun press(down: Boolean) {
    scope.launch {
      if (!down) {
        source.scale.animateTo(1f, Motion.pressOut())
      } else if (!reduceMotion) {
        // one decelerating curve for the whole hold; a spring then a second segment reads as a stop and a restart.
        source.scale.animateTo(holdScale, tween(holdMillis.toInt(), easing = EaseOutQuad))
      }
    }
  }

  return this
    .onPlaced { source.coordinates = it }
    // a plain layout step, so the measured bounds sit outside the press scale below.
    .layout { measurable, constraints ->
      val placeable = measurable.measure(constraints)
      layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    .graphicsLayer {
      scaleX = source.scale.value
      scaleY = source.scale.value
    }
    .focusRing(interaction, RoundedCornerShape(Radius.card))
    .menuHoldGesture(
      key = source,
      onPress = {
        source.recording = true
        press(true)
        val prepare = scope.launch {
          delay(CardMenuGeometry.PREPARE_MILLIS)
          controller.prepare(source, density)
        }
        val cancel = { prepare.cancel() }
        cancel
      },
      onFinish = { opened ->
        if (!opened) {
          controller.cancel(source)
          source.recording = false
        }
        press(false)
      },
      onOpen = {
        controller.open(source, density)
        controller.request?.takeIf { it.source === source }?.drag
      },
    )
    .clickable(interactionSource = interaction, indication = null, onClickLabel = onClickLabel, role = Role.Button) {
      haptics.play(haptic)
      onClick()
    }
    .semantics {
      onLongClick(onLongClickLabel) {
        controller.open(source, density)
        true
      }
    }
    // records how the card draws, unscaled, only while pressed or lifted so scrolling and transitions stay cheap.
    .drawWithContent {
      if (source.recording) {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
      } else {
        drawContent()
      }
    }
}

// an exact zero alpha can let android skip a layer; one step warms it during the hold, unseen.
private const val PREPARE_ALPHA = 1f / 255f

/** The lift spring: damping ratio 0.72 at stiffness 420, a small overshoot as the card comes off the page. */
private fun <T> liftSpring() = spring<T>(dampingRatio = 0.72f, stiffness = 420f)

/**
 * The way back has no overshoot: the plate is gone by then, so a card that
 * passes its slot shows as words that shake over the real ones. The fine
 * threshold keeps a card that traveled far from jumping the last bit.
 */
private fun returnSpring() = spring(dampingRatio = 1f, stiffness = 800f, visibilityThreshold = 0.002f)

@Composable
private fun CardMenuOverlay(request: CardMenuRequest, host: MenuOverlayState) {
  val source = request.source
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val haptics = LocalHaptics.current
  val fontScale = LocalDensity.current.fontScale
  val scope = rememberCoroutineScope()
  val progress = remember { Animatable(0f) }
  val dismissal = remember { Animatable(0f) }
  val handoff = remember { Animatable(0f) }
  var start by remember { mutableFloatStateOf(1f) }
  var closing by remember { mutableStateOf(false) }
  val geometry = remember { mutableStateOf<CardMenuLayout?>(null) }
  val shown = request.shown
  val safe = WindowInsets.safeDrawing
  val dark = palette.isDark
  val canBlur = blurAvailable
  // black or white at half strength, so the blurred page frosts through; firmer without a blur behind.
  val plate = (if (dark) Color.Black else Color.White).copy(alpha = if (canBlur) 0.5f else 0.85f)
  val hairline = menuHairline(dark)
  // the scrim does less when the blur pushes the page back, more when it is alone.
  val scrim = Color.Black.copy(alpha = if (canBlur) (if (dark) 0.30f else 0.10f) else (if (dark) 0.62f else 0.36f))
  // the ultra-thin material veil over the heavy blur.
  val veil = if (dark) Color.Black.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.18f)
  val radius = CardMenuGeometry.LIFT_RADIUS.dp
  val shape = RoundedCornerShape(radius)
  val label = source.label
  val liftedLabel = source.liftedLabel?.let { "$it, $label" } ?: label
  // with liquid glass, the menu and the card's plate bend the blurred, dimmed page they float over.
  // the recording is of that backdrop, not the page, so the glass matches what shows around it.
  val glass = if (rememberUsesLiquidGlass() && canBlur) rememberGlassBackdrop(Color.Transparent) else null
  val glassShape = RoundedCornerShape(radius)

  LaunchedEffect(shown) {
    if (!shown) return@LaunchedEffect
    // one frame for the modal semantics to land before the lift starts.
    withFrameNanos { }
    start = if (reduceMotion) 1f else source.scale.value.coerceIn(0.5f, 1f)
    // the system's long press feel as the card lifts, as a launcher icon's menu does.
    haptics.play(HapticFeedback.hold)
    progress.animateTo(1f, if (reduceMotion) tween(140, easing = LinearEasing) else liftSpring())
  }

  fun close(action: (() -> Unit)?) {
    // read the live flag: the menu rows keep the close from the hold, when the request was not shown yet.
    if (closing || !request.shown) return
    closing = true
    scope.launch {
      // freeze the live pose; a new start scale mid-flight would jump the copy.
      progress.stop()
      source.scale.snapTo(1f)
      if (reduceMotion) {
        dismissal.animateTo(1f, tween(110, easing = Motion.standardCurve))
      } else {
        dismissal.animateTo(1f, returnSpring())
        // the copy now sits sharp over the full-size card; only now does it dissolve.
        handoff.animateTo(1f, tween(40, easing = LinearEasing))
      }
      // a new page, stream list or removal waits until the card is back.
      try {
        action?.invoke()
      } finally {
        host.card.finish(request)
      }
    }
  }

  NavigationBackHandler(
    state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
    isBackEnabled = shown && !closing,
    onBackCompleted = { close(null) },
  )

  val prepared = { progress.value == 0f && dismissal.value == 0f }
  val alphas = { CardMenuGeometry.alphas(progress.value, dismissal.value, handoff.value, reduceMotion) }
  val menuAlpha = { if (prepared()) PREPARE_ALPHA else CardMenuGeometry.menuAlpha(progress.value, dismissal.value) }
  // how far a view of its own has opened out of the card. it only fades with reduced motion.
  val open = { if (reduceMotion) 1f else (progress.value * (1 - dismissal.value)).coerceIn(0f, 1f) }
  // rows and the drag highlight are concentric with the 22dp menu: its corner less the 6dp inset.
  val rowRadius = (CardMenuGeometry.LIFT_RADIUS - CardMenuGeometry.MENU_PADDING).dp
  val rows = remember(request) {
    MenuRowContext(select = { action -> close(action) }, inset = CardMenuGeometry.MENU_PADDING.dp, anchored = false, drag = request.drag, rowRadius = rowRadius)
  }
  val dismissLabel = stringResource(R.string.menu_dismiss_actions)
  val menuTitle = stringResource(R.string.menu_actions_for, label)

  Layout(
    content = {
      // the page blur and scrim, faded with one opacity, never an animated radius.
      Box(Modifier.graphicsLayer { alpha = if (prepared()) PREPARE_ALPHA else alphas().backdrop }) {
        // recorded inside the fade, so the glass keeps the full backdrop while it fades in with the menu.
        Box(Modifier.fillMaxSize().then(if (glass != null) Modifier.layerBackdrop(glass) else Modifier)) {
          if (canBlur) Box(Modifier.fillMaxSize().backdropMaterial(host.blurTarget, veil))
          Box(Modifier.fillMaxSize().background(scrim))
        }
      }
      Box(
        if (shown) {
          Modifier
            .clickable(interactionSource = null, indication = null) { close(null) }
            .semantics {
              contentDescription = dismissLabel
              traversalIndex = 1f
            }
        } else {
          Modifier
        },
      )
      Box(
        Modifier
          .graphicsLayer {
            val g = geometry.value ?: return@graphicsLayer
            if (reduceMotion) {
              scaleX = g.scale
              scaleY = g.scale
            } else {
              val pose = CardMenuGeometry.pose(g, start, progress.value, dismissal.value)
              translationX = pose.x * density
              translationY = pose.y * density
              scaleX = pose.scale
              scaleY = pose.scale
            }
          }
          .then(
            if (shown && source.lifted != null) {
              Modifier.clickable(interactionSource = null, indication = null, role = Role.Button, onClickLabel = null) { close(source.lifted) }
                .semantics { contentDescription = liftedLabel }
            } else {
              Modifier
            },
          ),
      ) {
        Box(
          Modifier
            .then(if (request.lift == null) Modifier.fillMaxSize() else Modifier.hugSpan(request, open))
            // the shadow fades on its own, outside the alpha layer, which would clip it to the plate.
            .menuShadow(radius, darkBlur = 30.dp, darkOffsetY = 10.dp, darkAlpha = 0.32f, alpha = { if (prepared()) 0f else alphas().chrome })
            .graphicsLayer { alpha = if (prepared()) 0f else alphas().chrome }
            .menuPlate(glass, glassShape, plate, hairline),
        )
        // the copy keeps the card's own corners; a rounded clip would cut into a caption.
        Box(
          Modifier
            .offset(CardMenuGeometry.LIFT_PADDING.dp, CardMenuGeometry.LIFT_PADDING.dp)
            .size(request.anchor.width.dp, request.anchor.height.dp)
            .graphicsLayer { alpha = if (prepared()) PREPARE_ALPHA else alphas().preview }
            .then(if (request.lift == null) Modifier.drawBehind { drawLayer(source.layer) } else Modifier.liftReveal(request, open)),
        ) {
          val lift = request.lift
          if (lift != null) {
            val captured = source.locals
            if (captured != null) CompositionLocalProvider(captured) { lift.content(open) } else lift.content(open)
          }
        }
      }
      Box(
        Modifier
          .graphicsLayer {
            val g = geometry.value ?: return@graphicsLayer
            if (!reduceMotion) {
              val pose = CardMenuGeometry.pose(g, start, progress.value, dismissal.value)
              val menuPose = CardMenuGeometry.surfacePose(g, pose, progress.value, dismissal.value)
              translationX = menuPose.x * density
              translationY = menuPose.y * density
              scaleX = menuPose.scale
              scaleY = menuPose.scale
              // grow out of the corner nearest the card.
              transformOrigin = TransformOrigin(if (g.alignEnd) 1f else 0f, if (g.opensBelow) 0f else 1f)
            }
          }
          // the pose layer only moves and scales. the shadow fades on its own and the menu body fades in an
          // inner layer, because a layer below full opacity renders offscreen at its own size and clipped the shadow.
          .menuShadow(radius, darkBlur = 32.dp, darkOffsetY = 12.dp, darkAlpha = 0.30f, alpha = menuAlpha)
          .graphicsLayer { alpha = menuAlpha() }
          .menuPlate(glass, glassShape, plate, hairline)
          .verticalScroll(rememberScrollState())
          .padding(vertical = CardMenuGeometry.MENU_PADDING.dp)
          .semantics { paneTitle = menuTitle },
      ) {
        MenuDragColumn(request.drag, menuSelectedFill(dark), rowRadius) {
          val menuContent: @Composable () -> Unit = {
            CompositionLocalProvider(LocalMenuRowContext provides rows) { source.menu() }
          }
          val captured = source.locals
          if (captured != null) CompositionLocalProvider(captured) { menuContent() } else menuContent()
        }
      }
    },
  ) { measurables, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val frame = MenuRect(0f, 0f, width / density, height / density)
    val insets = MenuInsets(
      left = safe.getLeft(this, layoutDirection) / density,
      top = safe.getTop(this) / density,
      right = safe.getRight(this, layoutDirection) / density,
      bottom = safe.getBottom(this) / density,
    )
    val desiredWidth = CardMenuGeometry.menuWidth(fontScale)
    // the same width rule as the layout, so the measured height matches the menu as drawn.
    val menuWidth = max(0f, min(desiredWidth, frame.width - insets.right - insets.left - 24f))
    val menuWidthPx = (menuWidth * density).roundToInt()
    val natural = measurables[3].maxIntrinsicHeight(menuWidthPx) / density
    val g = CardMenuGeometry.layout(frame, insets, request.anchor, desiredWidth, natural, bottomPadding = source.bottomPadding, heldCenterX = request.card.x + request.card.width / 2)
    geometry.value = g
    val full = Constraints.fixed(width, height)
    val backdrop = measurables[0].measure(full)
    val dismiss = measurables[1].measure(full)
    val plateBox = measurables[2].measure(
      Constraints.fixed((g.plate.width * density).roundToInt(), (g.plate.height * density).roundToInt()),
    )
    val menu = measurables[3].measure(
      Constraints(minWidth = menuWidthPx, maxWidth = menuWidthPx, maxHeight = max(0, (g.menuHeight * density).roundToInt())),
    )
    layout(width, height) {
      backdrop.place(0, 0)
      dismiss.place(0, 0)
      plateBox.place((g.plate.x * density).roundToInt(), (g.plate.y * density).roundToInt())
      menu.place((g.menuLeft * density).roundToInt(), (g.menuTop * density).roundToInt())
    }
  }
}

/** The plate keeps its padding around the part of a view that shows, or it waits half empty for the rest. */
private fun Modifier.hugSpan(request: CardMenuRequest, open: () -> Float): Modifier =
  layout { measurable, constraints ->
    // read here, so an opening view lays out its plate alone and composes nothing.
    val span = request.span(open())
    val start = (span.start * density).roundToInt()
    val hidden = ((request.anchor.width - span.end) * density).roundToInt()
    val placeable = measurable.measure(Constraints.fixed(max(0, constraints.maxWidth - start - hidden), constraints.maxHeight))
    layout(constraints.maxWidth, constraints.maxHeight) { placeable.placeRelative(start, 0) }
  }

/** Shows only what lies over the card at first, then the whole view, so nothing covers the page's neighbors on the way back. */
private fun Modifier.liftReveal(request: CardMenuRequest, open: () -> Float): Modifier {
  val path = Path()
  return drawWithContent {
    val span = request.span(open())
    val start = span.start * density
    val end = span.end * density
    val radius = CornerRadius(Radius.large.toPx())
    val rtl = request.source.rtl
    path.rewind()
    path.addRoundRect(RoundRect(if (rtl) size.width - end else start, 0f, if (rtl) size.width - start else end, size.height, radius))
    clipPath(path) { this@drawWithContent.drawContent() }
  }
}

/**
 * A held menu's plate: liquid glass over the recorded backdrop under the
 * [plate] veil when [glass] is set, with the glass rim in place of the
 * hairline; the plate fill and hairline otherwise. No glass shadow: the
 * menu draws [menuShadow] itself, faded on its own.
 */
@Composable
private fun Modifier.menuPlate(glass: LayerBackdrop?, shape: CornerBasedShape, plate: Color, hairline: Color): Modifier =
  if (glass != null) {
    liquidGlass(glass, shape, tint = plate, shadow = false, blurRadius = MenuGlassBlur)
  } else {
    background(plate, shape).border(HairlineWidth, hairline, shape)
  }

/**
 * The floating shadow of every menu (DESIGN.md "Elevation & Depth", `--shadow-floating`). Light mode
 * is wide and faint, `0 20px 48px` at 10.5% black over a tight `0 3px 10px` at 4.5%, so a menu lifts
 * off a white page without a grey halo. Dark mode keeps its deeper single shadow, because a faint one
 * cannot be seen on a dark page.
 */
@Composable
internal fun Modifier.menuShadow(
  corner: Dp,
  darkBlur: Dp = 20.dp,
  darkOffsetY: Dp = 6.dp,
  darkAlpha: Float = 0.24f,
  alpha: () -> Float = { 1f },
): Modifier =
  if (NavigatorTheme.isDark) {
    outsetShadow(corner, blur = darkBlur, offsetY = darkOffsetY, color = Color.Black.copy(alpha = darkAlpha), alpha = alpha)
  } else {
    outsetShadow(corner, blur = 48.dp, offsetY = 20.dp, color = Color.Black.copy(alpha = 0.105f), alpha = alpha)
      .outsetShadow(corner, blur = 10.dp, offsetY = 3.dp, color = Color.Black.copy(alpha = 0.045f), alpha = alpha)
  }

/**
 * A CSS-style outset shadow: drawn only outside the rounded shape, so it
 * never greys a translucent surface from beneath.
 *
 * A fading menu passes its opacity as [alpha] instead of fading the shadow
 * in a graphicsLayer: a layer below full opacity renders offscreen at its
 * own size, which cut the shadow off at the menu's edge and then popped it
 * in whole when the fade ended.
 */
internal fun Modifier.outsetShadow(corner: Dp, blur: Dp, offsetY: Dp, color: Color, alpha: () -> Float = { 1f }): Modifier =
  this.drawBehind {
    val opacity = alpha().coerceIn(0f, 1f)
    if (opacity <= 0f) return@drawBehind
    val radius = corner.toPx()
    val outline = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radius))) }
    clipPath(outline, ClipOp.Difference) {
      drawIntoCanvas { canvas ->
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
          this.color = color.copy(alpha = color.alpha * opacity).toArgb()
          // a css blur is two sigma; BlurMaskFilter's radius is sigma / 0.57735.
          maskFilter = BlurMaskFilter((blur.toPx() / 2f / 0.57735f).coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL)
        }
        val dy = offsetY.toPx()
        canvas.nativeCanvas.drawRoundRect(0f, dy, size.width, size.height + dy, radius, radius, paint)
      }
    }
  }
