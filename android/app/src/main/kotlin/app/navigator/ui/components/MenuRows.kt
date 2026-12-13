package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.TypeRole

/**
 * The menu a row is in. [AnchoredMenu] runs a row's action at once and
 * closes; the held card menu closes first and runs the action once the
 * card is back in its slot, so a new page never changes the view under
 * the returning card.
 */
@Immutable
internal class MenuRowContext(
  val select: (action: () -> Unit) -> Unit,
  /** The card menu insets its rows 6dp so the destructive rule can span the menu. */
  val inset: Dp,
  /** Anchored menus use expo's 22sp-based row; card menus size subtitle rows taller. */
  val anchored: Boolean,
  /** The held card menu's drag to select; null where a menu opens on a tap. */
  val drag: MenuDrag? = null,
)

/**
 * Drag to select in a held card menu, as in an iOS context menu: the
 * finger that held the card stays down, slides onto a row, which lights
 * up with a selection tick, and lifting it there runs the row. Lifting it
 * anywhere else leaves the menu open for a tap. Rows and the finger are
 * compared in root coordinates, so the menu's lift pose is included.
 */
@Stable
internal class MenuDrag {
  class Target(
    val bounds: Rect,
    val localBounds: Rect = bounds,
    val enabled: Boolean,
    val select: () -> Unit,
  )

  private val targets = mutableMapOf<Any, Target>()

  /** The inner menu container's coordinates, which [Target.localBounds] are measured in. */
  var containerCoordinates: LayoutCoordinates? = null

  /** The row under the finger, or null. */
  var highlighted by mutableStateOf<Any?>(null)
    private set

  /** The highlighted row's bounds inside the menu container, or null when nothing is highlighted. */
  var highlightedLocalBounds by mutableStateOf<Rect?>(null)
    private set

  fun register(key: Any, target: Target) {
    targets[key] = target
    if (highlighted === key) {
      if (target.enabled) {
        highlightedLocalBounds = target.localBounds
      } else {
        highlighted = null
        highlightedLocalBounds = null
      }
    }
  }

  fun unregister(key: Any) {
    targets.remove(key)
    if (highlighted === key) {
      highlighted = null
      highlightedLocalBounds = null
    }
  }

  private fun hit(position: Offset): Map.Entry<Any, Target>? =
    targets.entries.firstOrNull { it.value.enabled && it.value.bounds.contains(position) }

  fun move(position: Offset) {
    val entry = hit(position)
    highlighted = entry?.key
    highlightedLocalBounds = entry?.value?.localBounds
  }

  /** The finger lifted: runs the row under it, if any. */
  fun release(position: Offset) {
    val target = hit(position)?.value
    highlighted = null
    highlightedLocalBounds = null
    target?.select?.invoke()
  }
}

internal val LocalMenuRowContext = staticCompositionLocalOf<MenuRowContext?> { null }

/** Expo's androidSelectedFill: 10% white in dark mode, 6% black in light. */
internal fun menuSelectedFill(dark: Boolean): Color =
  if (dark) Color.White.copy(alpha = 0x1A / 255f) else Color.Black.copy(alpha = 0x0F / 255f)

/** The android row radius in both menus (mobile DESIGN.md: 14dp rows in a 20dp or 22dp surface). */
internal val MenuRowRadius: Dp = 14.dp

/** A row's minimum height: 48dp, growing with system text size as expo's metrics do. */
@Composable
private fun rowMinHeight(subtitle: Boolean, anchored: Boolean): Dp {
  val fontScale = LocalDensity.current.fontScale
  return if (anchored) AnchoredMenuGeometry.rowHeight(fontScale).dp else CardMenuGeometry.rowHeight(fontScale, subtitle).dp
}

/**
 * An action row in an [AnchoredMenu] or a held card menu: a Lucide icon,
 * the label at 15/20 and an optional muted subtitle, with a bounded
 * ripple on the 14dp row. [destructive] colors it red. [iconContent]
 * replaces the Lucide icon (the downloads trash glyph).
 *
 * Menu icons are always outline glyphs at 20dp with Lucide's 2dp stroke,
 * as in the expo android menus and material menus: a filled play beside
 * outline circles read heavier and larger than its neighbors. Each icon
 * takes the meaning of the swift menu's SF Symbol.
 *
 *     MenuItem(stringResource(R.string.media_card_play), icon = Lucide.play, onClick = ::play)
 */
@Composable
fun MenuItem(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  icon: Lucide? = null,
  subtitle: String? = null,
  destructive: Boolean = false,
  enabled: Boolean = true,
  iconContent: (@Composable (tint: Color) -> Unit)? = null,
) {
  val palette = NavigatorTheme.palette
  val context = LocalMenuRowContext.current
  val color = if (destructive) palette.destructive else palette.foreground
  val drag = context?.drag
  val key = remember { Any() }
  val action by rememberUpdatedState(onClick)
  if (drag != null) DisposableEffect(drag, key) { onDispose { drag.unregister(key) } }
  Box(Modifier.padding(horizontal = context?.inset ?: 0.dp)) {
    Row(
      modifier
        .fillMaxWidth()
        .heightIn(min = rowMinHeight(subtitle != null, context?.anchored ?: false))
        .then(
          if (drag != null) {
            Modifier.onGloballyPositioned { coordinates ->
              if (!coordinates.isAttached) return@onGloballyPositioned
              val container = drag.containerCoordinates
              val localBounds = if (container != null && container.isAttached) {
                container.localBoundingBoxOf(coordinates, clipBounds = false)
              } else {
                Rect.Zero
              }
              drag.register(
                key,
                MenuDrag.Target(
                  bounds = coordinates.boundsInRoot(),
                  localBounds = localBounds,
                  enabled = enabled,
                ) { context.select { action() } },
              )
            }
          } else {
            Modifier
          },
        )
        .clip(RoundedCornerShape(MenuRowRadius))
        .clickable(
          enabled = enabled,
          role = Role.Button,
          interactionSource = null,
          // the menus' state layer: a bounded ripple, never a scale (android/docs/app-architecture.md).
          indication = ripple(bounded = true, color = palette.foreground),
        ) { context?.select?.invoke(onClick) ?: onClick() }
        .alpha(if (enabled) 1f else 0.5f)
        .padding(horizontal = 12.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      when {
        iconContent != null -> iconContent(color)
        icon != null -> LucideIcon(icon, size = ControlMetrics.iconSize, tint = color)
      }
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text, style = TypeRole.notice.style, color = color)
        subtitle?.let { Text(it, style = TypeRole.footnote.style, color = palette.mutedForeground) }
      }
    }
  }
}

/**
 * A single-choice row in an [AnchoredMenu]: the label and a 16dp check on
 * the selected row, which also keeps a translucent fill, so the choice
 * never rests on color alone. A selection haptic plays as it closes.
 */
@Composable
fun MenuChoice(
  text: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val context = LocalMenuRowContext.current
  val selectedFill = menuSelectedFill(palette.isDark)
  Row(
    modifier
      .padding(horizontal = context?.inset ?: 0.dp)
      .fillMaxWidth()
      .heightIn(min = rowMinHeight(subtitle = false, anchored = true))
      .clip(RoundedCornerShape(MenuRowRadius))
      .background(if (selected) selectedFill else Color.Transparent)
      .selectable(
        selected = selected,
        role = Role.RadioButton,
        interactionSource = null,
        indication = ripple(bounded = true, color = palette.foreground),
      ) {
        val choose = {
          haptics.play(HapticFeedback.selection)
          onClick()
        }
        context?.select?.invoke(choose) ?: choose()
      }
      .padding(horizontal = 12.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text, Modifier.weight(1f), style = TypeRole.notice.style, color = palette.foreground)
    Box(Modifier.width(18.dp), contentAlignment = Alignment.Center) {
      if (selected) LucideIcon(Lucide.check, size = 16.dp, tint = palette.foreground)
    }
  }
}

/** A quiet line of information at the top of a menu, read but not pressable. */
@Composable
fun MenuNote(text: String, modifier: Modifier = Modifier) {
  val context = LocalMenuRowContext.current
  Box(
    modifier
      .padding(horizontal = context?.inset ?: 0.dp)
      .fillMaxWidth()
      .heightIn(min = 40.dp)
      .padding(horizontal = 12.dp, vertical = 8.dp),
    contentAlignment = Alignment.CenterStart,
  ) {
    Text(text, style = TypeRole.footnote.style.copy(fontFeatureSettings = "tnum"), color = NavigatorTheme.palette.mutedForeground)
  }
}

/**
 * The thin rule between groups: a hairline across the menu's interior in
 * a 17dp band, as before the destructive action in an iOS menu group.
 */
@Composable
fun MenuDivider() {
  val palette = NavigatorTheme.palette
  Box(
    Modifier
      .fillMaxWidth()
      .height(CardMenuGeometry.SEPARATOR.dp)
      .clearAndSetSemantics { },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .fillMaxWidth()
        .height(HairlineWidth)
        .background(menuHairline(palette.isDark)),
    )
  }
}

/** The plate and menu rim: 10% white in dark mode, 6% black in light. */
internal fun menuHairline(dark: Boolean): Color = if (dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)
