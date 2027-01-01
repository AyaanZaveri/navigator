package app.navigator.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import app.navigator.ui.components.backdrop.Backdrop
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import kotlin.math.roundToInt

/** expo's android anchored menu surface: 20dp corners around 14dp rows. */
private val AnchoredMenuRadius = 20.dp

/**
 * The shared Android menu that opens at its trigger
 * (`mobile/components/ui/anchored-menu.tsx`), in place of a Material
 * `DropdownMenu`. Call it inside the trigger's `Box`, like a dropdown:
 *
 *     Box {
 *       SeasonLabel(onClick = { open = true })
 *       AnchoredMenu(expanded = open, onDismissRequest = { open = false }, title = chooseSeason) {
 *         seasons.forEach { MenuChoice(it.name, selected = it.number == season, onClick = { choose(it.number) }) }
 *       }
 *     }
 *
 * - A 240dp menu (up to 320dp at large text sizes) 4dp below the trigger,
 *   or above it when there is more room there, 8dp inside the safe window.
 *   It aligns with the trigger's leading edge and scrolls past 340dp.
 * - The layered material: the page blurred under an 80% theme tint on
 *   Android 12 and later, the popover surface with a hairline before; 20dp
 *   corners, a soft shadow, 6dp padding and 48dp rows with 14dp ripples
 *   ([MenuChoice], [MenuItem], [MenuNote], [MenuDivider]).
 * - It grows from 94% out of its leading top corner (bottom when above)
 *   over 190ms on the ease-out curve and closes in 130ms; with reduce
 *   motion it fades only. A selection haptic plays as it opens.
 * - The page stays undimmed. A tap outside, Back or a row closes it, and
 *   TalkBack stays inside it while it is open.
 *
 * Rows run their action at once and then ask to close, so [onDismissRequest]
 * runs after every choice.
 */
@Composable
internal fun AnchoredMenu(
  expanded: Boolean,
  onDismissRequest: () -> Unit,
  modifier: Modifier = Modifier,
  title: String? = null,
  variant: AnchoredMenuVariant = AnchoredMenuVariant.Standard,
  drag: MenuDrag? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  val host = LocalMenuOverlay.current
  val haptics = LocalHaptics.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val density = LocalDensity.current.density
  val trigger = remember { arrayOfNulls<LayoutCoordinates>(1) }
  // reads the bounds of the box this menu sits in: the trigger.
  Box(Modifier.size(0.dp).onPlaced { trigger[0] = it.parentLayoutCoordinates })
  val menuTitle = title ?: stringResource(R.string.menu_options)

  if (host == null) {
    // previews have no overlay host: a plain popup with the solid surface.
    if (expanded) FallbackMenu(onDismissRequest, modifier, menuTitle, variant, drag, content)
    return
  }

  val reveal = remember { Animatable(0f) }
  var anchor by remember { mutableStateOf<MenuRect?>(null) }
  val dismiss by rememberUpdatedState(onDismissRequest)
  LaunchedEffect(expanded) {
    if (expanded) {
      val rect = host.rectOf(trigger[0], density) ?: return@LaunchedEffect dismiss()
      if (anchor == null) haptics.play(HapticFeedback.selection)
      anchor = rect
      reveal.animateTo(1f, Motion.easeOut(190))
    } else if (anchor != null) {
      reveal.animateTo(0f, Motion.easeOut(130))
      anchor = null
    }
  }
  // a rotated or resized window leaves the measured trigger behind.
  val version = host.sizeVersion
  LaunchedEffect(version) { if (version > 0 && expanded) dismiss() }

  val entry = remember { MenuOverlayEntry() }
  val locals = currentCompositionLocalContext
  val shownAnchor = anchor
  SideEffect {
    entry.content = {
      CompositionLocalProvider(locals) {
        if (shownAnchor != null) {
          AnchoredMenuOverlay(
            anchor = shownAnchor,
            reveal = { reveal.value },
            expanded = expanded,
            reduceMotion = reduceMotion,
            onDismissRequest = dismiss,
            title = menuTitle,
            variant = variant,
            host = host,
            modifier = modifier,
            drag = drag,
            content = content,
          )
        }
      }
    }
  }
  DisposableEffect(host, shownAnchor != null) {
    if (shownAnchor != null) host.entries.add(entry)
    onDispose { host.entries.remove(entry) }
  }
}

@Composable
private fun AnchoredMenuOverlay(
  anchor: MenuRect,
  reveal: () -> Float,
  expanded: Boolean,
  reduceMotion: Boolean,
  onDismissRequest: () -> Unit,
  title: String,
  variant: AnchoredMenuVariant,
  host: MenuOverlayState,
  modifier: Modifier,
  drag: MenuDrag?,
  content: @Composable ColumnScope.() -> Unit,
) {
  val fontScale = LocalDensity.current.fontScale
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val safe = WindowInsets.safeDrawing
  var placed by remember { mutableStateOf<AnchoredMenuLayout?>(null) }
  val rows = remember(onDismissRequest, expanded, drag) {
    MenuRowContext(select = { action -> action(); onDismissRequest() }, inset = 0.dp, anchored = true, drag = drag.takeIf { expanded })
  }
  NavigationBackHandler(
    state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
    isBackEnabled = expanded,
    onBackCompleted = onDismissRequest,
  )
  val dismissLabel = stringResource(R.string.menu_dismiss_options)
  Layout(
    content = {
      // a tap outside closes the menu; the page is not dimmed.
      Box(
        Modifier
          .clickable(interactionSource = null, indication = null, enabled = expanded, onClick = onDismissRequest)
          .semantics {
            contentDescription = dismissLabel
            traversalIndex = 1f
          },
      )
      MenuSurface(
        // scale only: the surface fades its shadow and body itself (see [MenuSurface]).
        modifier = Modifier.graphicsLayer {
          val layout = placed
          if (!reduceMotion && layout != null) {
            val scale = 0.94f + 0.06f * reveal()
            scaleX = scale
            scaleY = scale
            val originX = when {
              variant != AnchoredMenuVariant.Standard -> layout.anchorCenterX / layout.width
              rtl -> 1f
              else -> 0f
            }
            transformOrigin = TransformOrigin(originX, if (layout.opensBelow) 0f else 1f)
          }
        },
        target = host.blurTarget,
        glass = host.glass,
        title = title,
        rows = rows,
        menuModifier = modifier,
        alpha = reveal,
        content = content,
      )
    },
  ) { measurables, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val insets = MenuInsets(
      left = safe.getLeft(this, layoutDirection) / density,
      top = safe.getTop(this) / density,
      right = safe.getRight(this, layoutDirection) / density,
      bottom = safe.getBottom(this) / density,
    )
    val frameWidth = width / density
    val menuWidth = AnchoredMenuGeometry.menuWidth(frameWidth, insets, fontScale, variant)
    val menuWidthPx = (menuWidth * density).roundToInt()
    val natural = measurables[1].maxIntrinsicHeight(menuWidthPx) / density
    val layout = AnchoredMenuGeometry.layout(frameWidth, height / density, insets, anchor, natural, fontScale, rtl, variant)
    placed = layout
    val dismiss = measurables[0].measure(Constraints.fixed(width, height))
    val menu = measurables[1].measure(
      Constraints(minWidth = menuWidthPx, maxWidth = menuWidthPx, maxHeight = (layout.maxHeight * density).roundToInt().coerceAtLeast(1)),
    )
    layout(width, height) {
      dismiss.place(0, 0)
      menu.place((layout.left * density).roundToInt(), (layout.top * density).roundToInt())
    }
  }
}

/**
 * The menu's material, padding and rows. [target] null draws the solid surface.
 *
 * [alpha] fades the shadow and the body separately. One graphicsLayer alpha
 * around both rendered offscreen at the menu's size, so the shadow was cut
 * off at the edge while the menu faded in and then popped in at full opacity.
 */
@Composable
private fun MenuSurface(
  modifier: Modifier,
  target: BlurTarget?,
  glass: Backdrop? = null,
  title: String,
  rows: MenuRowContext,
  menuModifier: Modifier,
  alpha: () -> Float = { 1f },
  content: @Composable ColumnScope.() -> Unit,
) {
  val palette = NavigatorTheme.palette
  val shape: Shape = RoundedCornerShape(AnchoredMenuRadius)
  val blurs = target != null && blurAvailable
  Column(
    modifier
      .menuShadow(AnchoredMenuRadius, alpha = alpha)
      .graphicsLayer { this.alpha = alpha() }
      .then(
        if (glass != null) {
          // liquid glass over the recorded page, under the same theme tint; its rim replaces the hairline.
          Modifier.liquidGlass(glass, RoundedCornerShape(AnchoredMenuRadius), tint = palette.materialTint, shadow = false, blurRadius = MenuGlassBlur)
        } else {
          Modifier
            .layeredMaterial(
              shape = shape,
              target = target,
              materialTint = palette.materialTint,
              tint = null,
              fallback = GlassFallback.Surface,
              fallbackSurface = palette.popover,
              fallbackBorder = palette.border,
            )
            // the hairline also rims the blurred material, as expo's solidOutline.
            .then(if (blurs) Modifier.border(HairlineWidth, palette.border, shape) else Modifier)
        },
      )
      .verticalScroll(rememberScrollState())
      .padding(6.dp)
      .semantics { paneTitle = title }
      .selectableGroup()
      .then(menuModifier),
  ) {
    CompositionLocalProvider(LocalMenuRowContext provides rows) {
      MenuDragColumn(rows.drag, menuSelectedFill(palette.isDark), content = content)
    }
  }
}

/** The menu in a popup, for previews and any screen outside the overlay host. */
@Composable
private fun FallbackMenu(
  onDismissRequest: () -> Unit,
  modifier: Modifier,
  title: String,
  variant: AnchoredMenuVariant,
  drag: MenuDrag?,
  content: @Composable ColumnScope.() -> Unit,
) {
  val density = LocalDensity.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val provider = remember(density, rtl, variant) {
    object : PopupPositionProvider {
      override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val d = density.density
        val anchor = MenuRect(anchorBounds.left / d, anchorBounds.top / d, anchorBounds.width / d, anchorBounds.height / d)
        val layout = AnchoredMenuGeometry.layout(windowSize.width / d, windowSize.height / d, MenuInsets(), anchor, popupContentSize.height / d, density.fontScale, rtl, variant)
        return IntOffset((layout.left * d).roundToInt(), (layout.top * d).roundToInt())
      }
    }
  }
  val rows = remember(onDismissRequest, drag) { MenuRowContext(select = { action -> action(); onDismissRequest() }, inset = 0.dp, anchored = true, drag = drag) }
  Popup(popupPositionProvider = provider, onDismissRequest = onDismissRequest, properties = PopupProperties(focusable = drag?.isTracking != true)) {
    MenuSurface(
      modifier = Modifier.width(AnchoredMenuGeometry.menuWidth(Float.MAX_VALUE, MenuInsets(), density.fontScale, variant).dp),
      target = null,
      title = title,
      rows = rows,
      menuModifier = modifier,
      content = content,
    )
  }
}
