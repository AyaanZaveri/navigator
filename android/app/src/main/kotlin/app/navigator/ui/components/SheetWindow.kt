package app.navigator.ui.components

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.navigator.R
import java.util.UUID

/**
 * A full-screen, edge-to-edge window above the app for [FloatingSheet]: no
 * platform dim, no window animation (the sheet animates itself), the
 * keyboard reported as insets, and its own back dispatcher so predictive
 * back reaches the sheet. Compose's `Dialog` would add the platform dialog
 * scale and fade, which fights a sheet sliding up.
 *
 * [lightBars] asks for dark status and navigation bar icons.
 */
@Composable
internal fun SheetWindow(lightBars: Boolean, content: @Composable () -> Unit) {
  val view = LocalView.current
  val layoutDirection = LocalLayoutDirection.current
  val composition = rememberCompositionContext()
  val currentContent by rememberUpdatedState(content)
  // a stable id keeps the window's saved state apart from the page's across recreation.
  val id = rememberSaveable { UUID.randomUUID() }
  val dialog = remember(view) {
    SheetDialog(view, id).apply { setContent(composition) { currentContent() } }
  }
  DisposableEffect(dialog) {
    dialog.show()
    onDispose {
      dialog.dismiss()
      dialog.disposeComposition()
    }
  }
  SideEffect { dialog.update(layoutDirection, lightBars) }
}

private class SheetDialog(composeView: View, id: UUID) :
  ComponentDialog(ContextThemeWrapper(composeView.context, R.style.Theme_Navigator_SheetWindow)) {
  private val layout: SheetLayout

  init {
    val window = checkNotNull(window) { "the sheet dialog has no window" }
    window.requestFeature(Window.FEATURE_NO_TITLE)
    window.setBackgroundDrawableResource(android.R.color.transparent)
    WindowCompat.setDecorFitsSystemWindows(window, false)
    layout = SheetLayout(context, window).apply {
      setTag(androidx.compose.ui.R.id.compose_view_saveable_id_tag, "FloatingSheet:$id")
      // the shadow and the stretch draw past the sheet's bounds.
      clipChildren = false
    }
    setContentView(layout)
    // the content lives as long as the page under it, and saves state with it.
    layout.setViewTreeLifecycleOwner(composeView.findViewTreeLifecycleOwner())
    layout.setViewTreeViewModelStoreOwner(composeView.findViewTreeViewModelStoreOwner())
    layout.setViewTreeSavedStateRegistryOwner(composeView.findViewTreeSavedStateRegistryOwner())
    window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    // the keyboard arrives as ime insets, so the sheet can sit 8dp above it.
    @Suppress("DEPRECATION")
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    // the sheet draws its own scrim; the platform dim would double it.
    window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    window.isNavigationBarContrastEnforced = false
    window.isStatusBarContrastEnforced = false
    // draw under a cutout too, so the scrim covers the whole screen (min sdk 29 has short edges).
    window.attributes = window.attributes.apply {
      layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    // back with no sheet handler (mid close) must not tear the window down under compose.
    setCancelable(false)
  }

  fun setContent(parent: CompositionContext, content: @Composable () -> Unit) = layout.setContent(parent, content)

  fun disposeComposition() = layout.disposeComposition()

  fun update(layoutDirection: LayoutDirection, lightBars: Boolean) {
    layout.layoutDirection = when (layoutDirection) {
      LayoutDirection.Ltr -> View.LAYOUT_DIRECTION_LTR
      LayoutDirection.Rtl -> View.LAYOUT_DIRECTION_RTL
    }
    val window = window ?: return
    WindowCompat.getInsetsController(window, window.decorView).apply {
      isAppearanceLightStatusBars = lightBars
      isAppearanceLightNavigationBars = lightBars
    }
  }
}

private class SheetLayout(context: Context, override val window: Window) :
  AbstractComposeView(context), DialogWindowProvider {
  private var content: @Composable () -> Unit by mutableStateOf({})

  override var shouldCreateCompositionOnAttachedToWindow: Boolean = false
    private set

  fun setContent(parent: CompositionContext, content: @Composable () -> Unit) {
    setParentCompositionContext(parent)
    this.content = content
    shouldCreateCompositionOnAttachedToWindow = true
    createComposition()
  }

  @Composable
  override fun Content() {
    content()
  }
}
