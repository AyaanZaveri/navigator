package app.navigator.ui.navigation

import androidx.compose.animation.core.Animatable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import app.navigator.core.HapticFeedback
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.focusRing
import app.navigator.ui.components.tabBarMaterial
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Geometry for the floating tab bar, from `mobile/lib/floating-tab-bar.ts`. */
object FloatingTabBarMetrics {
  val height: Dp = 64.dp
  val padding: Dp = 6.dp

  /** The widest an item grows. Narrow phones shrink items so four tabs fit. */
  val itemWidth: Dp = 88.dp

  /** Space between tabs. */
  val gap: Dp = 4.dp

  /** Space between the bar and Ask Navigator's round button beside it. */
  val launcherGap: Dp = 8.dp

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

  /**
   * Item width for [count] tabs in a window [windowWidth] wide, keeping
   * 16dp side margins. With the [launcher] beside the bar, its circle and
   * gap come out of the same room, so the group still fits.
   */
  fun itemWidth(count: Int, windowWidth: Dp, launcher: Boolean = false): Dp {
    val beside = if (launcher) height + launcherGap else 0.dp
    val room = windowWidth - minOffset * 2 - padding * 2 - gap * (count - 1) - beside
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
 * - It sits 8dp above the navigation inset (at least 16dp from the edge)
 *   and frosts the tab screens behind it on Android 12 and later, under a
 *   light theme veil. Older versions get a near-opaque plate.
 * - A hairline border and no elevation: a shadow would show through.
 * - 88dp items with 4dp gaps; each shows a 20dp Lucide icon above a
 *   Sunghyun Sans Medium label.
 * - One indicator glides to the selected tab on the Search filter's spring
 *   (240ms, critically damped). The glide and a selection haptic start on
 *   the tap, before the tab switch. It also follows tab changes from outside
 *   the bar, and is placed without motion on first composition.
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
  val selectedIndex = tabs.indexOf(selected).coerceAtLeast(0)
  // placed at the selected tab without motion on first composition.
  val position = remember { Animatable(selectedIndex.toFloat()) }
  val step = itemWidth + FloatingTabBarMetrics.gap

  fun glide(index: Int) {
    scope.launch {
      if (reduceMotion) position.snapTo(index.toFloat()) else position.animateTo(index.toFloat(), Motion.segment())
    }
  }

  // follows selection changes that do not come from the bar (Back to Home, a deep link).
  LaunchedEffect(selectedIndex) {
    if (position.targetValue != selectedIndex.toFloat()) glide(selectedIndex)
  }

  val shape = CircleShape
  Box(
    modifier
      .height(FloatingTabBarMetrics.height)
      .tabBarMaterial(shape, blurTarget, tint = palette.tabBarTint, solid = palette.tabBarSolid)
      .border(0.5.dp, palette.tabBarBorder, shape)
      .padding(FloatingTabBarMetrics.padding),
  ) {
    // separate from the items, so rapid taps retarget the spring without layout changes.
    Box(
      Modifier
        .offset {
          val x = with(density) { (step * position.value).toPx() }.roundToInt()
          IntOffset(if (rtl) -x else x, 0)
        }
        .width(itemWidth)
        .fillMaxHeightCompat()
        .background(palette.tabBarIndicator, CircleShape),
    )
    Row(
      Modifier.selectableGroup(),
      horizontalArrangement = Arrangement.spacedBy(FloatingTabBarMetrics.gap),
    ) {
      tabs.forEachIndexed { index, tab ->
        FloatingTabItem(
          tab = tab,
          selected = tab == selected,
          width = itemWidth,
          onClick = {
            if (tab != selected) {
              // glide and tick before the switch: mounting a heavy tab costs frames.
              haptics.play(HapticFeedback.selection)
              glide(index)
            }
            onSelect(tab)
          },
        )
      }
    }
  }
}

@Composable
private fun FloatingTabItem(tab: AppTab, selected: Boolean, width: Dp, onClick: () -> Unit) {
  val palette = NavigatorTheme.palette
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val color = if (selected) palette.foreground else palette.mutedForeground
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

/** The item and indicator fill the bar's inner height. */
private fun Modifier.fillMaxHeightCompat(): Modifier =
  this.height(FloatingTabBarMetrics.height - FloatingTabBarMetrics.padding * 2)

/** The bar's bottom offset for the current navigation inset. */
@Composable
internal fun tabBarBottomOffset(): Dp {
  val inset = with(LocalDensity.current) { WindowInsets.navigationBars.getBottom(this).toDp() }
  return FloatingTabBarMetrics.offset(inset)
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
      FloatingTabBar(
        tabs = AppTab.entries,
        selected = AppTab.search,
        onSelect = {},
        blurTarget = null,
        itemWidth = FloatingTabBarMetrics.itemWidth(AppTab.entries.size, 400.dp),
      )
    }
  }
}

@Preview
@Composable
private fun FloatingTabBarLightPreview() {
  NavigatorTheme(darkTheme = false) {
    Box(Modifier.size(width = 420.dp, height = 120.dp).background(NavigatorTheme.palette.background), contentAlignment = Alignment.Center) {
      FloatingTabBar(
        tabs = AppTab.entries,
        selected = AppTab.home,
        onSelect = {},
        blurTarget = null,
        itemWidth = FloatingTabBarMetrics.itemWidth(AppTab.entries.size, 420.dp),
      )
    }
  }
}
