package app.navigator.mobile.navigation

import android.animation.ValueAnimator
import android.graphics.Outline
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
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
    OnActivityEntersBackground { back?.pause() }
    OnActivityDestroys { detachFromActivity() }
    OnDestroy { main.post { detachFromActivity() } }
  }

  private fun attachToActivity() {
    if (!started || Build.VERSION.SDK_INT < 34) return
    val activity = appContext.currentActivity as? ReactActivity ?: return
    if (activity.isDestroyed) return
    if (back?.activity !== activity) {
      detachFromActivity()
      back = PredictiveBack(activity) { openSheets.isNotEmpty() }
    }
    back?.resume()
  }

  private fun detachFromActivity() {
    back?.dispose()
    back = null
  }
}

@RequiresApi(34)
private class PredictiveBack(
  val activity: ReactActivity,
  private val sheetIsOpen: () -> Boolean,
) : OnBackAnimationCallback, FragmentManager.OnBackStackChangedListener {
  private val main = Handler(Looper.getMainLooper())
  private val fragments = activity.supportFragmentManager
  private val dispatcher = activity.onBackInvokedDispatcher
  private var resumed = false
  private var registered = false
  private var preview: BackPreview? = null
  private var tracking = false
  private var committing = false
  private var reportedProgress = false
  private val refreshRegistration = Runnable { updateRegistration() }

  init {
    fragments.addOnBackStackChangedListener(this)
  }

  fun resume() {
    resumed = true
    scheduleRegistration()
  }

  fun pause() {
    resumed = false
    main.removeCallbacks(refreshRegistration)
    unregister()
    resetPreview()
  }

  private fun scheduleRegistration() {
    main.removeCallbacks(refreshRegistration)
    // The fragment transaction and ReactActivity's callback registrations must
    // finish first. At equal priority Android selects the last registered
    // callback. Register at the window rather than inside the AndroidX
    // dispatcher, where React Native can consume Back without gesture progress.
    main.post(refreshRegistration)
  }

  private fun updateRegistration() {
    if (tracking || committing) return
    val top = fragments.primaryNavigationFragment
    val canPreview = resumed && !activity.isDestroyed && fragments.backStackEntryCount > 0 &&
      top?.javaClass?.name == STACK_FRAGMENT
    unregister()
    if (canPreview) {
      dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this)
      registered = true
      Log.d(TAG, "Back animation callback registered")
    } else if (resumed && fragments.backStackEntryCount > 0) {
      Log.d(TAG, "Back animation callback unavailable: no primary Navigator stack screen")
    }
  }

  private fun unregister() {
    if (!registered) return
    dispatcher.unregisterOnBackInvokedCallback(this)
    registered = false
  }

  override fun onBackStackChanged() {
    // Don't reset the outgoing view halfway through our own pop transaction.
    if (!committing && preview?.fragment !== fragments.primaryNavigationFragment) resetPreview()
    scheduleRegistration()
  }

  override fun onBackStarted(backEvent: BackEvent) {
    if (committing) return
    resetPreview()
    if (sheetIsOpen() || fragments.isStateSaved) return
    if (!ValueAnimator.areAnimatorsEnabled()) {
      Log.d(TAG, "Back preview unavailable: system animations disabled")
      return
    }

    val entryCount = fragments.backStackEntryCount
    if (entryCount == 0) return
    val fragment = fragments.primaryNavigationFragment ?: return
    if (fragment.javaClass.name != STACK_FRAGMENT) return
    val view = fragment.view ?: return
    val parent = view.parent ?: return
    if (!view.isAttachedToWindow || !view.isLaidOut) return
    // The native stack keeps earlier screens attached underneath the current screen.
    val previous = fragments.fragments.lastOrNull {
      it !== fragment && it.javaClass == fragment.javaClass && it.view?.parent === parent &&
        it.view?.isAttachedToWindow == true
    } ?: run {
      Log.d(TAG, "Back preview unavailable: previous stack screen is not attached")
      return
    }
    val entryId = fragments.getBackStackEntryAt(entryCount - 1).id
    preview = BackPreview(fragment, previous, view, entryId, backEvent.swipeEdge)
    tracking = true
    Log.d(TAG, "Back preview started")
  }

  override fun onBackProgressed(backEvent: BackEvent) {
    if (!tracking) return
    val moved = preview?.move(backEvent.progress) == true
    if (moved && !reportedProgress) {
      reportedProgress = true
      Log.d(TAG, "Back preview progressed")
    }
  }

  override fun onBackCancelled() {
    if (!tracking) return
    tracking = false
    preview?.restoreAnimated {
      resetPreview()
      Log.d(TAG, "Back preview cancelled")
    }
  }

  override fun onBackInvoked() {
    if (committing) return
    val active = preview
    val sheetOpen = sheetIsOpen()
    if (!tracking || active == null || sheetOpen) {
      resetPreview()
      if (!sheetOpen) Log.d(TAG, "Back invoked without an interactive preview")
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
      if (fragments.popBackStackImmediate(active.entryId, FragmentManager.POP_BACK_STACK_INCLUSIVE)) {
        Log.d(TAG, "Back preview committed")
      } else {
        resetPreview()
        dispatchBack(toReact = false)
      }
    } finally {
      active.fragment.returnTransition = outgoing
      active.previous.reenterTransition = incoming
      resetPreview()
      scheduleRegistration()
    }
  }

  @Suppress("DEPRECATION")
  private fun dispatchBack(toReact: Boolean) {
    // This callback is registered with the window, not the AndroidX dispatcher,
    // so forwarding the event cannot re-enter it. Same-window sheets still close
    // or change panes through React Native's BackHandler.
    if (toReact) activity.onBackPressed() else activity.onBackPressedDispatcher.onBackPressed()
  }

  fun resetPreview() {
    val active = preview
    preview = null
    tracking = false
    committing = false
    reportedProgress = false
    active?.restore()
  }

  fun dispose() {
    pause()
    fragments.removeOnBackStackChangedListener(this)
  }

  companion object {
    private const val TAG = "NavigatorBack"
    private const val STACK_FRAGMENT = "com.swmansion.rnscreens.gamma.stack.screen.StackScreenFragment"
  }
}

@RequiresApi(34)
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
    BackEvent.EDGE_LEFT -> 1
    BackEvent.EDGE_RIGHT -> -1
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

  fun move(value: Float): Boolean {
    val progress = value.coerceIn(0f, 1f)
    val scale = 1f - 0.10f * progress
    view.scaleX = scaleX * scale
    view.scaleY = scaleY * scale
    view.translationX = translationX + shift * progress
    return progress > 0f && view.scaleX < scaleX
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
