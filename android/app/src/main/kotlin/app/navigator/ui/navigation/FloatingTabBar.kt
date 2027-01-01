package app.navigator.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import app.navigator.core.HapticFeedback
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.LocalGlassBackdrop
import app.navigator.ui.components.backdrop.backdrops.LayerBackdrop
import app.navigator.ui.components.backdrop.backdrops.layerBackdrop
import app.navigator.ui.components.backdrop.backdrops.rememberLayerBackdrop
import app.navigator.ui.components.focusRing
import app.navigator.ui.components.liquidGlass
import app.navigator.ui.components.tabBarMaterial
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.textShadow
import kotlin.math.abs
import kotlin.math.roundToInt

/** Geometry for the floating tab bar, calibrated to iOS 26/27 (62pt bar, 4pt concentric inset). */
// parity: platform.tab-shell
object FloatingTabBarMetrics {
  val height: Dp = 62.dp
  val padding: Dp = 4.dp

  /** The widest an item grows. Narrow phones shrink items so places and the search circle fit. */
  val itemWidth: Dp = 96.dp

  /** The search circle is as tall as the bar, so the two read as one pair. */
  val searchSize: Dp = height

  /** Space between the bar and the search circle. */
  val groupGap: Dp = 8.dp

  /** Space between tabs inside the pill. */
  val gap: Dp = 2.dp

  /** Space between the bar and the system navigation inset. */
  val margin: Dp = 8.dp

  /** Lowest distance from the screen edge, for devices without an inset. */
  val minOffset: Dp = 18.dp

  /** Space between the last content and the top of the bar. */
  val contentGap: Dp = 16.dp

  /** The bar's distance from the bottom edge. */
  fun offset(bottomInset: Dp): Dp = max(bottomInset + margin, minOffset)

  /** The room a tab screen reserves at the end of its content. */
  fun clearance(bottomInset: Dp): Dp = offset(bottomInset) + height + contentGap

  /** Item width for [count] tabs in a window [windowWidth] wide, beside the search circle. */
  fun itemWidth(count: Int, windowWidth: Dp): Dp {
    val room = windowWidth - minOffset * 2 - searchSize - groupGap - padding * 2 - gap * (count - 1)
    return min(itemWidth, room / count)
  }
}

/**
 * The bottom space a tab screen reserves so its last row scrolls clear of
 * the floating tab bar, including the navigation bar inset. Zero on pushed
 * pages, which open above the tabs.
 *
 *     LazyColumn(contentPadding = PaddingValues(bottom = LocalTabBarClearance.current)) { ... }
 */
val LocalTabBarClearance = staticCompositionLocalOf { 0.dp }

/**
 * The floating, pill-shaped tab bar calibrated to iOS 26/27:
 *
 * - 62dp tall with a 4dp concentric inner inset (54dp capsule) and an 8dp gap
 *   to the matching 62dp Search circle.
 * - On Android 13+ with Liquid Glass on, the bar renders adaptive dark/light
 *   glass with edge refraction and a continuous specular rim. Elsewhere it uses
 *   the frosted Haze blur (or a solid plate below Android 12) with a concentric
 *   hairline border and the exact same layout, spacing, and filled/outline
 *   tab icons.
 * - Touching down on the selected tab immediately lifts the indicator into a
 *   clear glass droplet lens; dragging glides across tabs with gel deformation,
 *   magnified optical refraction, and elastic rubber-banding at the ends.
 */
@Composable
fun FloatingTabBar(
  tabs: List<AppTab>,
  selected: AppTab,
  onSelect: (AppTab) -> Unit,
  blurTarget: BlurTarget?,
  itemWidth: Dp,
  modifier: Modifier = Modifier,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val reduceMotion = NavigatorTheme.reduceMotion
  val scope = rememberCoroutineScope()
  // -1 while a tab outside the pill is selected (Search).
  val selectedIndex = tabs.indexOf(selected)
  val currentIndex by rememberUpdatedState(selectedIndex)
  val currentTabs by rememberUpdatedState(tabs)
  val currentOnSelect by rememberUpdatedState(onSelect)
  val pill = remember { GlassPillMotion(scope, selectedIndex.coerceAtLeast(0)) }
  pill.reduceMotion = reduceMotion
  val shown = remember { Animatable(if (selectedIndex >= 0) 1f else 0f) }
  val glass = LocalGlassBackdrop.current != null
  val barGlass = rememberLayerBackdrop()
  val tabRow = rememberLayerBackdrop()

  val itemWidthPx = with(density) { itemWidth.toPx() }
  val stepPx = with(density) { (itemWidth + FloatingTabBarMetrics.gap).toPx() }
  val currentStepPx by rememberUpdatedState(stepPx)
  val currentItemWidthPx by rememberUpdatedState(itemWidthPx)
  pill.stepDp = stepPx / density.density
  val padPx = with(density) { FloatingTabBarMetrics.padding.toPx() }
  val rowWidthPx = with(density) { (itemWidth * tabs.size + FloatingTabBarMetrics.gap * (tabs.size - 1)).toPx() }
  val currentRowWidthPx by rememberUpdatedState(rowWidthPx)
  val rowHeightPx = with(density) { (FloatingTabBarMetrics.height - FloatingTabBarMetrics.padding * 2).toPx() }
  val restSize = Size(itemWidthPx, rowHeightPx)
  // Lifted, the pill stands PILL_GROW_HEIGHT taller than the bar and slightly wider.
  val liftedHeightPx = rowHeightPx + padPx * 2 + with(density) { PILL_GROW_HEIGHT.toPx() }
  val liftedWidthPx = (restSize.width + with(density) { 14.dp.toPx() }).coerceAtLeast(liftedHeightPx * 1.15f)
  val liftedSize = if (glass) Size(liftedWidthPx, liftedHeightPx) else restSize
  val pillCenter: (Float) -> Offset = { position ->
    val x = position * stepPx + restSize.width / 2f
    Offset(if (rtl) rowWidthPx - x else x, rowHeightPx / 2f)
  }
  val maxOverdragPx = with(density) { 6.dp.toPx() }

  // Follows selection changes from outside the bar (Back to Home, deep link, Search).
  LaunchedEffect(selectedIndex) {
    if (selectedIndex < 0) {
      if (reduceMotion) shown.snapTo(0f) else shown.animateTo(0f, Motion.easeOut(150))
    } else if (shown.targetValue < 0.5f) {
      pill.snapTo(selectedIndex)
      if (reduceMotion) shown.snapTo(1f) else shown.animateTo(1f, Motion.easeOut(150))
    } else {
      pill.animateTo(selectedIndex)
    }
  }

  val shape = CircleShape
  // Unclipped: the lifted pill stands 5dp proud of the bar's edges, and the whole
  // bar translates/expands subtly during interactive drag.
  Box(
    modifier.graphicsLayer {
      if (!reduceMotion && glass) {
        val barScale = 1f + 0.022f * pill.material
        scaleX = barScale
        scaleY = barScale
        translationX = pill.overdrag * maxOverdragPx * (if (rtl) -1f else 1f)
      }
    },
  ) {
    Box(
      Modifier
        .height(FloatingTabBarMetrics.height)
        .tabBarSurface(shape, blurTarget, exported = barGlass)
        .padding(FloatingTabBarMetrics.padding),
    ) {
      if (!glass || pill.isFlat) {
        FlatSelectionPill(
          color = palette.tabBarIndicator,
          isDark = palette.isDark,
          glass = glass,
          modifier = Modifier
            .matchParentSize()
            .alpha(shown.value)
            .pillPlacement(center = { pillCenter(pill.position) }, size = { pill.liveSize(restSize, liftedSize) }),
        )
      }
      Row(
        Modifier
          .selectableGroup()
          .layerBackdrop(tabRow)
          // Unified iOS-style touch & drag gesture: pressing the selected tab lifts the
          // glass droplet immediately; dragging glides smoothly across tabs with elastic
          // end-stop rubber-banding; quick taps fall through to the tab item's click.
          .pointerInput(tabs.size, rtl, glass) {
            val touchSlop = viewConfiguration.touchSlop
            fun xToUnclampedStep(x: Float): Float {
              val step = currentStepPx
              if (step <= 0f) return 0f
              val logicalX = if (rtl) currentRowWidthPx - x else x
              return (logicalX - currentItemWidthPx / 2f) / step
            }
            awaitEachGesture {
              val down = awaitFirstDown(requireUnconsumed = false)
              val activeIdx = currentIndex
              if (activeIdx < 0 || currentStepPx <= 0f) return@awaitEachGesture
              val maxIdx = (currentTabs.size - 1).coerceAtLeast(0).toFloat()
              val downStep = xToUnclampedStep(down.position.x).roundToInt().coerceIn(0, currentTabs.size - 1)
              val startedOnSelected = downStep == activeIdx

              // Touching down on the selected tab immediately lifts the glass lens, as on iOS 26/27.
              var engaged = false
              var dragged = false
              var lastTick = activeIdx
              if (glass && startedOnSelected) {
                engaged = true
                pill.startDrag(activeIdx.toFloat())
              }

              while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                  if (dragged) {
                    val unclamped = xToUnclampedStep(change.position.x)
                    val target = unclamped.roundToInt().coerceIn(0, currentTabs.size - 1)
                    pill.release(target)
                    if (target != currentIndex) {
                      currentOnSelect(currentTabs[target])
                    }
                  } else if (engaged) {
                    // Released on the already-selected tab without dragging: deflate in place.
                    pill.release(activeIdx)
                  }
                  break
                }
                val dx = change.position.x - down.position.x
                val dy = change.position.y - down.position.y
                if (!dragged && abs(dx) > touchSlop && abs(dx) >= abs(dy)) {
                  dragged = true
                  if (!engaged) {
                    engaged = true
                    pill.startDrag(activeIdx.toFloat())
                  }
                }
                if (dragged) {
                  change.consume()
                  val unclamped = xToUnclampedStep(change.position.x)
                  val clamped = unclamped.coerceIn(0f, maxIdx)
                  val over = when {
                    unclamped < 0f -> unclamped
                    unclamped > maxIdx -> unclamped - maxIdx
                    else -> 0f
                  }
                  pill.dragTo(clamped, over)
                  val nearest = clamped.roundToInt()
                  if (nearest != lastTick) {
                    haptics.play(HapticFeedback.selection)
                    lastTick = nearest
                  }
                }
              }
            }
          },
        horizontalArrangement = Arrangement.spacedBy(FloatingTabBarMetrics.gap),
      ) {
        tabs.forEachIndexed { index, tab ->
          FloatingTabItem(
            tab = tab,
            selected = tab == selected,
            width = itemWidth,
            glass = glass,
            onClick = {
              if (tab != selected) {
                haptics.play(HapticFeedback.selection)
                if (shown.targetValue > 0.5f) pill.animateTo(index)
              }
              onSelect(tab)
            },
          )
        }
      }
    }
    if (glass && selectedIndex >= 0 && !pill.isFlat) {
      GlassSelectionPill(
        motion = pill,
        fillColor = palette.tabBarIndicator,
        isDark = palette.isDark,
        barGlass = barGlass,
        tabRow = tabRow,
        modifier = Modifier
          .matchParentSize()
          .pillPlacement(
            center = { pillCenter(pill.position) + Offset(padPx, padPx) },
            size = { pill.liveSize(restSize, liftedSize) },
          ),
      )
    }
  }
}

/**
 * Search in its own 62dp circle beside the bar, matching iOS 26/27. In liquid
 * glass mode a press inflates the circle slightly with an internal specular
 * glow; in frosted/solid mode it presses cleanly to 0.96.
 */
@Composable
fun FloatingSearchButton(
  tab: AppTab,
  selected: Boolean,
  onSelect: (AppTab) -> Unit,
  blurTarget: BlurTarget?,
  modifier: Modifier = Modifier,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val glass = LocalGlassBackdrop.current != null
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val fill by animateFloatAsState(
    if (selected) 1f else 0f,
    if (reduceMotion) snap() else Motion.easeOut(150),
    label = "search circle fill",
  )
  val pressScale by animateFloatAsState(
    targetValue = when {
      reduceMotion -> 1f
      pressed && glass -> 1.07f
      pressed -> 0.96f
      else -> 1f
    },
    animationSpec = when {
      reduceMotion -> snap()
      pressed && glass -> spring(dampingRatio = 0.55f, stiffness = 750f)
      glass -> spring(dampingRatio = 0.70f, stiffness = 550f)
      else -> Motion.easeOut(150)
    },
    label = "search circle scale",
  )
  val pressGlow by animateFloatAsState(
    targetValue = if (pressed && glass) 1f else 0f,
    animationSpec = if (reduceMotion) snap() else Motion.easeOut(if (pressed) 90 else 220),
    label = "search circle glow",
  )
  val label = stringResource(tab.title)
  Box(
    modifier
      .size(FloatingTabBarMetrics.searchSize)
      .graphicsLayer {
        scaleX = pressScale
        scaleY = pressScale
      }
      .tabBarSurface(CircleShape, blurTarget)
      .drawWithContent {
        drawContent()
        if (pressGlow > 0.01f) {
          drawCircle(
            brush = Brush.radialGradient(
              0f to Color.White.copy(alpha = (if (palette.isDark) 0.14f else 0.20f) * pressGlow),
              1f to Color.Transparent,
              center = Offset(size.width / 2f, size.height * 0.45f),
              radius = size.maxDimension * 0.65f,
            ),
            blendMode = BlendMode.Plus,
          )
        }
      }
      .focusRing(interaction, CircleShape)
      .selectable(
        selected = selected,
        interactionSource = interaction,
        indication = null,
        role = Role.Tab,
        onClick = {
          if (!selected) haptics.play(HapticFeedback.selection)
          onSelect(tab)
        },
      )
      .semantics { contentDescription = label }
      .testTag(tab.testTag)
      .padding(FloatingTabBarMetrics.padding),
    contentAlignment = Alignment.Center,
  ) {
    if (fill > 0.005f) {
      FlatSelectionPill(
        color = palette.tabBarIndicator,
        isDark = palette.isDark,
        glass = glass,
        modifier = Modifier.fillMaxSize().alpha(fill),
      )
    }
    TabBarIcon(
      tab = tab,
      selected = selected,
      tint = if (selected) palette.foreground else unselectedTabColor(glass),
      size = 23.dp,
    )
  }
}

@Composable
private fun FloatingTabItem(
  tab: AppTab,
  selected: Boolean,
  width: Dp,
  glass: Boolean,
  onClick: () -> Unit,
) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val color = if (selected) palette.foreground else unselectedTabColor(glass)
  val pressScale by animateFloatAsState(
    targetValue = if (!reduceMotion && pressed && !selected) 0.94f else 1f,
    animationSpec = if (reduceMotion) snap() else Motion.easeOut(120),
    label = "tab item press",
  )
  val density = LocalDensity.current
  // Labels grow with the font size up to 1.2x, so four tabs still fit cleanly.
  val baseStyle = TypeRole.tabLabel.style.let { style ->
    if (density.fontScale <= 1.2f) {
      style
    } else {
      style.copy(
        fontSize = style.fontSize * (1.2f / density.fontScale),
        lineHeight = style.lineHeight * (1.2f / density.fontScale),
      )
    }
  }
  val labelStyle = if (glass && palette.isDark) {
    baseStyle.copy(shadow = textShadow(alpha = 0.28f, radius = 1.5.dp, offsetY = 0.5.dp))
  } else {
    baseStyle
  }
  Column(
    Modifier
      .width(width)
      .fillMaxHeightCompat()
      .graphicsLayer {
        scaleX = pressScale
        scaleY = pressScale
      }
      .focusRing(interaction, CircleShape)
      .selectable(
        selected = selected,
        interactionSource = interaction,
        indication = null,
        role = Role.Tab,
        onClick = onClick,
      )
      .testTag(tab.testTag),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
  ) {
    TabBarIcon(tab = tab, selected = selected, tint = color, size = 22.dp)
    Text(
      stringResource(tab.title),
      style = labelStyle,
      color = color,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/**
 * The bar's and the search circle's surface. With [LocalGlassBackdrop] (Android 13+)
 * it renders adaptive liquid glass with edge refraction and a continuous specular rim.
 * Elsewhere it uses the frosted Haze material (or a solid plate below Android 12)
 * with a concentric hairline border.
 */
@Composable
private fun Modifier.tabBarSurface(shape: CornerBasedShape, blurTarget: BlurTarget?, exported: LayerBackdrop? = null): Modifier {
  val palette = NavigatorTheme.palette
  val glass = LocalGlassBackdrop.current
  return if (glass != null) {
    liquidGlass(glass, shape, tint = palette.tabBarGlassTint, exported = exported)
  } else {
    tabBarMaterial(shape, blurTarget, tint = palette.tabBarTint, solid = palette.tabBarSolid)
      .border(0.5.dp, palette.tabBarBorder, shape)
  }
}

/** Unselected labels and icons: crisp near-white in dark mode (matching iOS) and readable dark ink in light mode. */
@Composable
private fun unselectedTabColor(glass: Boolean): Color {
  val palette = NavigatorTheme.palette
  return when {
    glass -> palette.tabBarGlassLabel
    palette.isDark -> Color(0xCCFFFFFF)
    else -> Color(0xFF4A4A4A)
  }
}

/** The item and indicator fill the bar's inner height. */
private fun Modifier.fillMaxHeightCompat(): Modifier =
  this.height(FloatingTabBarMetrics.height - FloatingTabBarMetrics.padding * 2)

/** The bar's bottom offset for the current navigation inset. */
@Composable
internal fun tabBarBottomOffset(): Dp {
  val inset = with(LocalDensity.current) { WindowInsets.navigationBars.getBottom(this).toDp() }
  return FloatingTabBarMetrics.offset(inset)
}

private val previewPlaces = listOf(AppTab.home, AppTab.library, AppTab.downloads)

@Composable
private fun PreviewBar(selected: AppTab, width: Dp) {
  Row(horizontalArrangement = Arrangement.spacedBy(FloatingTabBarMetrics.groupGap)) {
    FloatingTabBar(
      tabs = previewPlaces,
      selected = selected,
      onSelect = {},
      blurTarget = null,
      itemWidth = FloatingTabBarMetrics.itemWidth(previewPlaces.size, width),
    )
    FloatingSearchButton(AppTab.search, selected = selected == AppTab.search, onSelect = {}, blurTarget = null)
  }
}

@Preview
@Composable
private fun FloatingTabBarPreview() {
  NavigatorTheme(darkTheme = true) {
    Box(
      Modifier
        .background(NavigatorTheme.palette.muted)
        .padding(Spacing.l),
    ) {
      PreviewBar(AppTab.search, 400.dp)
    }
  }
}

@Preview
@Composable
private fun FloatingTabBarLightPreview() {
  NavigatorTheme(darkTheme = false) {
    Box(Modifier.size(width = 420.dp, height = 120.dp).background(NavigatorTheme.palette.background), contentAlignment = Alignment.Center) {
      PreviewBar(AppTab.home, 420.dp)
    }
  }
}
