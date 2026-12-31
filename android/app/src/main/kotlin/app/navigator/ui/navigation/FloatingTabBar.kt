package app.navigator.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import app.navigator.ui.components.FlatSelectionPill
import app.navigator.ui.components.GlassPillMotion
import app.navigator.ui.components.GlassSelectionPill
import app.navigator.ui.components.LocalGlassBackdrop
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.PILL_GROW_HEIGHT
import app.navigator.ui.components.liquidGlass
import app.navigator.ui.components.focusRing
import app.navigator.ui.components.pillPlacement
import app.navigator.ui.components.tabBarMaterial
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import app.navigator.ui.components.backdrop.backdrops.LayerBackdrop
import app.navigator.ui.components.backdrop.backdrops.layerBackdrop
import app.navigator.ui.components.backdrop.backdrops.rememberLayerBackdrop
import kotlin.math.roundToInt

/** Geometry for the floating tab bar, from `mobile/lib/floating-tab-bar.ts`. */
object FloatingTabBarMetrics {
  val height: Dp = 64.dp
  val padding: Dp = 6.dp

  /** The widest an item grows. Narrow phones shrink items so three places and the search circle fit. */
  val itemWidth: Dp = 100.dp

  /** The search circle is as tall as the bar, so the two read as one pair. */
  val searchSize: Dp = height

  /** Space between the bar and the search circle. */
  val groupGap: Dp = 8.dp

  /** Space between tabs. */
  val gap: Dp = 4.dp

  /** Space between the bar and the system navigation inset. */
  val margin: Dp = 8.dp

  /** Lowest distance from the screen edge, for devices without an inset. */
  val minOffset: Dp = 16.dp

  /** Space between the last content and the top of the bar. */
  val contentGap: Dp = 16.dp

  /** The bar's distance from the bottom edge. */
  fun offset(bottomInset: Dp): Dp = max(bottomInset + margin, minOffset)

  /** The room a tab screen reserves at the end of its content. */
  fun clearance(bottomInset: Dp): Dp = offset(bottomInset) + height + contentGap

  /** Item width for [count] tabs in a window [windowWidth] wide, beside the search circle, keeping 16dp side margins. */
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
 * The floating, pill-shaped tab bar from mobile DESIGN.md ("Native
 * navigation"). Android draws its own bar because the Material navigation
 * bar cannot float:
 *
 * - It sits 8dp above the navigation inset (at least 16dp from the edge).
 *   On Android 13 and later it is liquid glass ([tabBarSurface]). On
 *   Android 12 it frosts the tab screens behind it under a light theme
 *   veil, with a hairline border. Older versions get a near-opaque plate.
 * - The pill holds the places (Home, Library, Downloads): items up to 100dp
 *   with 4dp gaps; each shows a 20dp Lucide icon above a Sunghyun Sans
 *   Medium label. Search is its own circle beside it ([FloatingSearchButton]).
 * - One indicator travels to the selected tab ([GlassPillMotion]). Where
 *   liquid glass draws, a tap or a horizontal drag lifts it into a glass
 *   lens that stands past the bar, squashes as it speeds up and brakes, and
 *   settles flat on landing ([GlassSelectionPill]). The travel and a
 *   selection haptic start on the tap, before the tab switch. It also follows tab changes from outside
 *   the bar, and is placed without motion on first composition. While Search
 *   is selected the indicator fades out where it stands, and it fades back in
 *   at the chosen place, so it never crosses the gap to the circle.
 * - No ripple: it filled the item like a second indicator. A pressed tab
 *   dims to 70%.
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
  // the indicator's travel, lift and squash; placed at the selected tab without motion on first composition.
  val pill = remember { GlassPillMotion(scope, selectedIndex.coerceAtLeast(0)) }
  pill.reduceMotion = reduceMotion
  // the indicator's opacity: 0 while the selection is outside the pill.
  val shown = remember { Animatable(if (selectedIndex >= 0) 1f else 0f) }
  // where the page is recorded (android 13 and later), the pill lifts into a lens that bends the bar's glass
  // and the tabs; elsewhere the flat fill makes the same travel at its rest size.
  val page = LocalGlassBackdrop.current
  val glass = page != null
  val barGlass = rememberLayerBackdrop()
  val tabRow = rememberLayerBackdrop()

  val stepPx = with(density) { (itemWidth + FloatingTabBarMetrics.gap).toPx() }
  val currentStepPx by rememberUpdatedState(stepPx)
  pill.stepDp = stepPx / density.density
  val padPx = with(density) { FloatingTabBarMetrics.padding.toPx() }
  val rowWidthPx = with(density) { (itemWidth * tabs.size + FloatingTabBarMetrics.gap * (tabs.size - 1)).toPx() }
  val rowHeightPx = with(density) { (FloatingTabBarMetrics.height - FloatingTabBarMetrics.padding * 2).toPx() }
  val restSize = Size(with(density) { itemWidth.toPx() }, rowHeightPx)
  // lifted, the pill stands PILL_GROW_HEIGHT taller than the whole bar and keeps the cell's proportions.
  val liftedHeightPx = rowHeightPx + padPx * 2 + with(density) { PILL_GROW_HEIGHT.toPx() }
  val liftedSize = if (glass) Size(liftedHeightPx * restSize.width / rowHeightPx, liftedHeightPx) else restSize
  val pillCenter: (Float) -> Offset = { position ->
    val x = position * stepPx + restSize.width / 2f
    Offset(if (rtl) rowWidthPx - x else x, rowHeightPx / 2f)
  }

  // follows selection changes that do not come from the bar (Back to Home, a deep link, Search).
  LaunchedEffect(selectedIndex) {
    if (selectedIndex < 0) {
      // fades where it stands: a glide to the circle would cross the gap between the two.
      if (reduceMotion) shown.snapTo(0f) else shown.animateTo(0f, Motion.easeOut(150))
    } else if (shown.targetValue < 0.5f) {
      // coming back from Search: appear at the chosen place, no travel from the old one.
      pill.snapTo(selectedIndex)
      if (reduceMotion) shown.snapTo(1f) else shown.animateTo(1f, Motion.easeOut(150))
    } else {
      pill.animateTo(selectedIndex)
    }
  }

  val shape = CircleShape
  // unclipped: the lifted pill stands past the bar's edges, so it draws here, over the bar.
  Box(modifier) {
    Box(
      Modifier
        .height(FloatingTabBarMetrics.height)
        .tabBarSurface(shape, blurTarget, exported = barGlass)
        .padding(FloatingTabBarMetrics.padding),
    ) {
      if (!glass || pill.isFlat) {
        // separate from the items, so rapid taps retarget the spring without layout changes.
        FlatSelectionPill(
          color = palette.tabBarIndicator,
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
          // a horizontal drag picks the pill up and carries it across the tabs, as on ios 26.
          .pointerInput(tabs.size) {
            var total = 0f
            var from = 0
            var step = 0f
            var direction = 1f
            var lastTick = 0
            var holding = false
            fun over(): Float = (from + total / step).coerceIn(0f, (tabs.size - 1).toFloat())
            detectHorizontalDragGestures(
              onDragStart = {
                step = currentStepPx
                holding = currentIndex >= 0 && step > 0f
                if (!holding) return@detectHorizontalDragGestures
                direction = if (rtl) -1f else 1f
                total = 0f
                from = currentIndex
                lastTick = from
                pill.startDrag()
              },
              onDragCancel = {
                if (holding) pill.release(currentIndex)
                holding = false
              },
              onDragEnd = {
                if (!holding) return@detectHorizontalDragGestures
                holding = false
                val next = over().roundToInt()
                pill.release(next)
                if (next != currentIndex) onSelect(tabs[next])
              },
              onHorizontalDrag = { change, delta ->
                if (!holding) return@detectHorizontalDragGestures
                change.consume()
                total += delta * direction
                val position = over()
                pill.dragTo(position)
                val nearest = position.roundToInt()
                if (nearest != lastTick) {
                  haptics.play(HapticFeedback.selection)
                  lastTick = nearest
                }
              },
            )
          },
        horizontalArrangement = Arrangement.spacedBy(FloatingTabBarMetrics.gap),
      ) {
        tabs.forEachIndexed { index, tab ->
          FloatingTabItem(
            tab = tab,
            selected = tab == selected,
            width = itemWidth,
            onClick = {
              if (tab != selected) {
                // travel and tick before the switch: mounting a heavy tab costs frames.
                haptics.play(HapticFeedback.selection)
                // out of Search the indicator is hidden and appears in place, so it does not travel.
                if (shown.targetValue > 0.5f) pill.animateTo(index)
              }
              onSelect(tab)
            },
          )
        }
      }
    }
    if (page != null && selectedIndex >= 0 && !pill.isFlat) {
      GlassSelectionPill(
        motion = pill,
        fillColor = palette.tabBarIndicator,
        barGlass = barGlass,
        tabRow = tabRow,
        page = page,
        modifier = Modifier
          .matchParentSize()
          .pillPlacement(center = { pillCenter(pill.position) + Offset(padPx, padPx) }, size = { pill.liveSize(restSize, liftedSize) }),
      )
    }
  }
}

/**
 * Search in its own circle beside the bar, as iOS 26 and Apple's apps split Search from the places. It is
 * as tall as the bar and has the same material and hairline border, so the two read as a pair. Selected,
 * it shows the bar's indicator fill, fading in over 150ms ease-out (a spring is for movement; an
 * opacity change has none to show). The whole 64dp circle is the target, read by TalkBack as the "Search"
 * tab, selected or not. A pressed circle dims to 70%, as the bar's items do.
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
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val fill by animateFloatAsState(if (selected) 1f else 0f, if (reduceMotion) snap() else Motion.easeOut(150), label = "search circle fill")
  val label = stringResource(tab.title)
  Box(
    modifier
      .size(FloatingTabBarMetrics.searchSize)
      .alpha(if (pressed && !selected) Motion.pressedOpacity else 1f)
      .tabBarSurface(CircleShape, blurTarget)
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
    Box(Modifier.fillMaxSize().alpha(fill).background(palette.tabBarIndicator, CircleShape))
    LucideIcon(tab.icon, size = 22.dp, strokeWidth = 2f, tint = if (selected) palette.foreground else unselectedTabColor())
  }
}

@Composable
private fun FloatingTabItem(tab: AppTab, selected: Boolean, width: Dp, onClick: () -> Unit) {
  val palette = NavigatorTheme.palette
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val color = if (selected) palette.foreground else unselectedTabColor()
  val density = LocalDensity.current
  // labels grow with the font size up to 1.2x, as mobile's maxFontSizeMultiplier, so four tabs still fit.
  val labelStyle = TypeRole.tabLabel.style.let { style ->
    if (density.fontScale <= 1.2f) style else style.copy(fontSize = style.fontSize * (1.2f / density.fontScale), lineHeight = style.lineHeight * (1.2f / density.fontScale))
  }
  Column(
    Modifier
      .width(width)
      .fillMaxHeightCompat()
      .alpha(if (pressed && !selected) Motion.pressedOpacity else 1f)
      .focusRing(interaction, CircleShape)
      .selectable(selected = selected, interactionSource = interaction, indication = null, role = Role.Tab, onClick = onClick)
      .testTag(tab.testTag),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
  ) {
    LucideIcon(tab.icon, size = 20.dp, strokeWidth = 2f, tint = color)
    Text(stringResource(tab.title), style = labelStyle, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/**
 * The bar's and the search circle's surface. With [LocalGlassBackdrop] (Android 13 and later) it is liquid
 * glass that bends the page at its rim, as the iOS 26 bar does, with the glass rim in place of a border.
 * Elsewhere it is the frosted Haze material (or the solid plate below Android 12) with a hairline border.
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

/** Unselected labels and icons: darker on light glass, whose veil is thinner than the frosted bar's. */
@Composable
private fun unselectedTabColor(): Color =
  if (LocalGlassBackdrop.current != null) NavigatorTheme.palette.tabBarGlassLabel else NavigatorTheme.palette.mutedForeground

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
