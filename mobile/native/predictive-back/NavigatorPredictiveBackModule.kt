package app.navigator.mobile.navigation

import android.animation.ValueAnimator
import android.graphics.Outline
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.facebook.react.ReactActivity
import expo.modules.kotlin.functions.Queues
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

class NavigatorPredictiveBackModule : Module() {
  private val main = Handler(Looper.getMainLooper())
  private var started = false
  private val openSheets = mutableSetOf<String>()
  private var back: PredictiveBack? = null

  override fun definition() = ModuleDefinition {
    Name("NavigatorPredictiveBack")

    AsyncFunction("start") {
      started = true
      attachToActivity()
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("setSheetOpen") { id: String, open: Boolean ->
      if (open) {
        openSheets.add(id)
        back?.resetPreview()
      } else {
        openSheets.remove(id)
      }
      Unit
    }.runOnQueue(Queues.MAIN)

    OnActivityEntersForeground { attachToActivity() }
    OnActivityEntersBackground { back?.resetPreview() }
    OnActivityDestroys { detachFromActivity() }
    OnDestroy { main.post { detachFromActivity() } }
  }

  private fun attachToActivity() {
    if (!started || Build.VERSION.SDK_INT < 34) return
    val activity = appContext.currentActivity as? ReactActivity ?: return
    if (back?.activity === activity || activity.isDestroyed) return
    detachFromActivity()
    back = PredictiveBack(activity) { openSheets.isNotEmpty() }
  }

  private fun detachFromActivity() {
    back?.dispose()
    back = null
  }
}

private class PredictiveBack(
  val activity: ReactActivity,
  private val sheetIsOpen: () -> Boolean,
) : OnBackPressedCallback(false), FragmentManager.OnBackStackChangedListener {
  private val fragments = activity.supportFragmentManager
  private val dispatcher = activity.onBackPressedDispatcher
  private var preview: BackPreview? = null
  private var tracking = false
  private var committing = false

  init {
    // Register after ReactActivity so this callback receives system gesture progress.
    dispatcher.addCallback(activity, this)
    fragments.addOnBackStackChangedListener(this)
    onBackStackChanged()
  }

  override fun onBackStackChanged() {
    if (preview?.fragment !== fragments.primaryNavigationFragment) resetPreview()
    isEnabled = fragments.backStackEntryCount > 0 && fragments.primaryNavigationFragment != null
  }

  override fun handleOnBackStarted(backEvent: BackEventCompat) {
    if (committing) return
    resetPreview()
    if (sheetIsOpen() || fragments.isStateSaved || !ValueAnimator.areAnimatorsEnabled()) return

    val entryCount = fragments.backStackEntryCount
    if (entryCount == 0) return
    val fragment = fragments.primaryNavigationFragment ?: return
    val view = fragment.view ?: return
    val parent = view.parent ?: return
    if (!view.isLaidOut) return
    // The native stack keeps earlier screens attached underneath the current screen.
    val previous = fragments.fragments.lastOrNull {
      it !== fragment && it.isVisible && it.view?.parent === parent
    } ?: return
    val entryId = fragments.getBackStackEntryAt(entryCount - 1).id
    preview = BackPreview(fragment, previous, view, entryId, backEvent.swipeEdge)
    tracking = true
  }

  override fun handleOnBackProgressed(backEvent: BackEventCompat) {
    if (tracking) preview?.move(backEvent.progress)
  }

  override fun handleOnBackCancelled() {
    if (!tracking) return
    tracking = false
    preview?.restoreAnimated { resetPreview() }
  }

  override fun handleOnBackPressed() {
    if (committing) return
    val active = preview
    val sheetOpen = sheetIsOpen()
    if (!tracking || active == null || sheetOpen) {
      resetPreview()
      dispatchBack(toReact = sheetOpen)
      return
    }

    tracking = false
    committing = true
    active.dismissAnimated { commit(active) }
  }

  private fun commit(active: BackPreview) {
    if (preview !== active) return
    val entryCount = fragments.backStackEntryCount
    if (fragments.isStateSaved || fragments.primaryNavigationFragment !== active.fragment ||
      entryCount == 0 || fragments.getBackStackEntryAt(entryCount - 1).id != active.entryId
    ) {
      resetPreview()
      return
    }

    // The preview has already animated the pop. Keep the native stack's dismissal
    // event, but skip its default slide for this transaction.
    val outgoing = active.fragment.returnTransition
    val incoming = active.previous.reenterTransition
    active.fragment.returnTransition = null
    active.previous.reenterTransition = null
    try {
      if (!fragments.popBackStackImmediate(active.entryId, FragmentManager.POP_BACK_STACK_INCLUSIVE)) {
        resetPreview()
        dispatchBack(toReact = false)
      }
    } finally {
      active.fragment.returnTransition = outgoing
      active.previous.reenterTransition = incoming
      resetPreview()
    }
  }

  @Suppress("DEPRECATION")
  private fun dispatchBack(toReact: Boolean) {
    isEnabled = false
    try {
      // Same-window sheets close or change panes through React Native's BackHandler.
      if (toReact) activity.onBackPressed() else dispatcher.onBackPressed()
    } finally {
      onBackStackChanged()
    }
  }

  fun resetPreview() {
    val active = preview
    preview = null
    tracking = false
    committing = false
    active?.restore()
  }

  fun dispose() {
    resetPreview()
    fragments.removeOnBackStackChangedListener(this)
    remove()
  }
}

private class BackPreview(
  val fragment: Fragment,
  val previous: Fragment,
  private val view: View,
  val entryId: Int,
  edge: Int,
) {
  private val scaleX = view.scaleX
  private val scaleY = view.scaleY
  private val translationX = view.translationX
  private val alpha = view.alpha
  private val outline = view.outlineProvider
  private val clipToOutline = view.clipToOutline
  private val density = view.resources.displayMetrics.density
  private val direction = when (edge) {
    BackEventCompat.EDGE_LEFT -> 1
    BackEventCompat.EDGE_RIGHT -> -1
    else -> 0
  }
  private val shift = (view.width * 0.05f - 8 * density).coerceAtLeast(0f) * direction
  private val settle = PathInterpolator(0.1f, 0.1f, 0f, 1f)

  init {
    view.outlineProvider = object : ViewOutlineProvider() {
      override fun getOutline(view: View, outline: Outline) {
        outline.setRoundRect(0, 0, view.width, view.height, 24 * density)
      }
    }
    view.clipToOutline = true
  }

  fun move(value: Float) {
    val progress = value.coerceIn(0f, 1f)
    val scale = 1f - 0.10f * progress
    view.scaleX = scaleX * scale
    view.scaleY = scaleY * scale
    view.translationX = translationX + shift * progress
  }

  fun restoreAnimated(end: () -> Unit) {
    view.animate().scaleX(scaleX).scaleY(scaleY).translationX(translationX)
      .setDuration(180).setInterpolator(settle).withEndAction { end() }.start()
  }

  fun dismissAnimated(end: () -> Unit) {
    view.animate().scaleX(scaleX * 0.9f).scaleY(scaleY * 0.9f)
      .translationX(translationX + shift).alpha(0f)
      .setDuration(120).setInterpolator(settle).withEndAction { end() }.start()
  }

  fun restore() {
    view.animate().cancel()
    view.scaleX = scaleX
    view.scaleY = scaleY
    view.translationX = translationX
    view.alpha = alpha
    view.outlineProvider = outline
    view.clipToOutline = clipToOutline
  }
}
