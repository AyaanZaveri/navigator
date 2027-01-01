package app.navigator.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Dp
import app.navigator.ui.theme.NavigatorTheme

/**
 * Drag to select in a menu, as in an iOS context menu: the
 * finger that held the trigger stays down, slides onto a row, which lights
 * up with a selection tick, and lifting it there runs the row. Lifting it
 * anywhere else leaves the menu open for a tap. Rows and the finger are
 * compared in screen coordinates, including menus in separate popup windows.
 */
@Stable
internal class MenuDrag {
  class Target(
    private val screenBounds: () -> Rect,
    val localBounds: Rect,
    private val isEnabled: () -> Boolean,
    val select: () -> Unit,
  ) {
    constructor(bounds: Rect, localBounds: Rect = bounds, enabled: Boolean, select: () -> Unit) :
      this({ bounds }, localBounds, { enabled }, select)

    val bounds: Rect get() = screenBounds()
    val enabled: Boolean get() = isEnabled()
  }

  private val targets = mutableMapOf<Any, Target>()
  val hasTargets: Boolean get() = targets.isNotEmpty()

  /** The inner menu container's coordinates, which [Target.localBounds] are measured in. */
  var containerCoordinates: LayoutCoordinates? = null

  var isTracking by mutableStateOf(false)

  /** The row under the finger, or null. */
  var highlighted by mutableStateOf<Any?>(null)
    private set

  /** The visual highlight stays in place while the finger crosses a divider. */
  var highlightedLocalBounds by mutableStateOf<Rect?>(null)
    private set
  private var visualTarget: Any? = null

  fun register(key: Any, target: Target) {
    targets[key] = target
    if (visualTarget === key) {
      if (target.enabled) {
        highlightedLocalBounds = target.localBounds
      } else {
        highlighted = null
        highlightedLocalBounds = null
        visualTarget = null
      }
    }
  }

  fun unregister(key: Any) {
    targets.remove(key)
    if (visualTarget === key) {
      highlighted = null
      highlightedLocalBounds = null
      visualTarget = null
    }
  }

  private fun hit(position: Offset): Map.Entry<Any, Target>? =
    targets.entries.firstOrNull { it.value.enabled && it.value.bounds.contains(position) }

  fun move(position: Offset) {
    val entry = hit(position)
    highlighted = entry?.key
    if (entry != null || !isBetweenRows(position)) {
      visualTarget = entry?.key
      highlightedLocalBounds = entry?.value?.localBounds
    }
  }

  private fun isBetweenRows(position: Offset): Boolean {
    var above = false
    var below = false
    for (target in targets.values) {
      val bounds = target.bounds
      if (bounds.isEmpty || position.x < bounds.left || position.x >= bounds.right) continue
      if (bounds.contains(position)) return false
      if (target.enabled) {
        above = above || bounds.bottom <= position.y
        below = below || bounds.top > position.y
      }
    }
    return above && below
  }

  fun cancel() {
    isTracking = false
    highlighted = null
    highlightedLocalBounds = null
    visualTarget = null
  }

  /** The finger lifted: runs the row under it, if any. */
  fun release(position: Offset) {
    val target = hit(position)?.value
    cancel()
    target?.select?.invoke()
  }
}

/** Keep the trigger's original pointer stream after opening the menu. Short taps still go to the button. */
@Composable
internal fun Modifier.menuDragOnHold(drag: MenuDrag, enabled: Boolean = true, onOpen: () -> Unit): Modifier {
  if (!enabled) return this
  return menuHoldGesture(drag) {
    onOpen()
    drag
  }
}

/** Track the same pointer from the closed trigger through release on an open menu. */
@Composable
internal fun Modifier.menuHoldGesture(
  key: Any,
  onPress: () -> (() -> Unit)? = { null },
  onFinish: (opened: Boolean) -> Unit = {},
  onOpen: () -> MenuDrag?,
): Modifier {
  val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
  val press by rememberUpdatedState(onPress)
  val finish by rememberUpdatedState(onFinish)
  val open by rememberUpdatedState(onOpen)
  return onGloballyPositioned { coordinates[0] = it }.pointerInput(key) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      var cancelPreparation = press()
      var opened = false
      var drag: MenuDrag? = null
      try {
        val cancelled = withTimeoutOrNull(CardMenuGeometry.holdMillis(viewConfiguration.longPressTimeoutMillis)) {
          while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null || !change.pressed || change.isConsumed || event.changes.count { it.pressed } > 1 ||
              (change.position - down.position).getDistance() > viewConfiguration.touchSlop
            ) break
          }
          true
        }
        if (cancelled != null) return@awaitEachGesture
        cancelPreparation?.invoke()
        cancelPreparation = null
        opened = true
        drag = open()
        drag?.isTracking = true

        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Initial)
          event.changes.forEach { it.consume() }
          val change = event.changes.firstOrNull { it.id == down.id } ?: break
          val pressedCount = event.changes.count { it.pressed }
          if (pressedCount > 1) break
          val area = coordinates[0]?.takeIf { it.isAttached }
          if (area != null && drag?.isTracking == true) {
            val position = area.localToScreen(change.position)
            if (position.isValid()) {
              if (change.pressed) drag.move(position)
              else if (pressedCount == 0) drag.release(position)
            }
          }
          if (!change.pressed) break
        }
      } finally {
        drag?.cancel()
        cancelPreparation?.invoke()
        finish(opened)
      }
    }
  }
}

@Composable
internal fun Modifier.menuDragRow(drag: MenuDrag?, enabled: Boolean = true, onSelect: () -> Unit): Modifier {
  if (drag == null) return this
  val key = remember { Any() }
  val select by rememberUpdatedState(onSelect)
  val rowEnabled by rememberUpdatedState(enabled)
  DisposableEffect(drag, key) { onDispose { drag.unregister(key) } }
  return onGloballyPositioned { coordinates ->
    val container = drag.containerCoordinates?.takeIf { it.isAttached } ?: return@onGloballyPositioned
    drag.register(
      key,
      MenuDrag.Target(
        screenBounds = {
          if (!coordinates.isAttached) Rect.Zero else {
            val screenOrigin = coordinates.localToScreen(Offset.Zero)
            if (screenOrigin.isValid()) coordinates.boundsInWindow().translate(screenOrigin - coordinates.localToWindow(Offset.Zero)) else Rect.Zero
          }
        },
        localBounds = container.localBoundingBoxOf(coordinates, clipBounds = false),
        isEnabled = { rowEnabled },
      ) { select() },
    )
  }
}

@Composable
internal fun MenuDragColumn(drag: MenuDrag?, fill: Color, radius: Dp = MenuRowRadius, content: @Composable ColumnScope.() -> Unit) {
  if (drag == null) {
    Column(content = content)
    return
  }
  DisposableEffect(drag) {
    onDispose {
      drag.containerCoordinates = null
      drag.cancel()
    }
  }
  Box(Modifier.fillMaxWidth().onPlaced { drag.containerCoordinates = it }) {
    MenuDragHighlight(drag, fill, NavigatorTheme.reduceMotion, Modifier.matchParentSize(), radius)
    Column(Modifier.fillMaxWidth(), content = content)
  }
}
