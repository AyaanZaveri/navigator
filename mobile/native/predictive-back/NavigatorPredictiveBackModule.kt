package app.navigator.mobile.navigation

import android.animation.ValueAnimator
import android.graphics.Outline
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresApi
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.facebook.react.ReactActivity
import com.google.android.material.transition.MaterialSharedAxis
import expo.modules.kotlin.functions.Queues
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

private const val STACK_FRAGMENT = "com.swmansion.rnscreens.gamma.stack.screen.StackScreenFragment"

class NavigatorPredictiveBackModule : Module() {
  private val main = Handler(Looper.getMainLooper())
  private var started = false
  private val openSheets = mutableSetOf<String>()
  // Null removes an overlay; zero blocks a preview while another pane owns Back.
  private val overlayTargets = linkedMapOf<String, Int>()
  private var rootHome = false
  private var back: PredictiveBack? = null
  private var pageTransitions: PageTransitions? = null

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
      back?.refresh()
      Unit
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("setOverlayTarget") { id: String, tag: Int? ->
      val previousTag = overlayTargets[id]
      if (tag == null) overlayTargets.remove(id) else overlayTargets[id] = tag
      back?.onOverlayTargetChanged(previousTag, tag)
      Unit
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("setRootHome") { eligible: Boolean ->
      rootHome = eligible
      back?.refresh()
      Unit
    }.runOnQueue(Queues.MAIN)

    OnActivityEntersForeground { attachToActivity() }
    OnActivityEntersBackground { back?.pause() }
    OnActivityDestroys { detachFromActivity() }
    OnDestroy { main.post { detachFromActivity() } }
  }

  private fun attachToActivity() {
    if (!started) return
    val activity = appContext.currentActivity as? ReactActivity ?: return
    if (activity.isDestroyed) return
    if (pageTransitions?.activity !== activity) {
      detachFromActivity()
      pageTransitions = PageTransitions(activity)
    }
    // Page motion is available before Android 14; only predictive Back needs API 34.
    if (Build.VERSION.SDK_INT < 34) return
    if (back?.activity !== activity) {
      back = PredictiveBack(activity, { openSheets.isNotEmpty() },
        { overlayTargets.values.lastOrNull() }, { rootHome })
    }
    back?.resume()
  }

  private fun detachFromActivity() {
    back?.dispose()
    back = null
    pageTransitions?.detach()
    pageTransitions = null
  }
}

// SDK 56's ExperimentalStack hardcodes slide transitions. Its fragments are
// otherwise standard AndroidX fragments. Apply Material's shared z-axis motion
// via the public lifecycle callback, before special effects are dispatched.
// Keep Expo's navigation transactions and all predictive Back callbacks intact.
private class PageTransitions(val activity: ReactActivity) : FragmentManager.FragmentLifecycleCallbacks() {
  private val fragments = activity.supportFragmentManager
  private val previous = mutableMapOf<Fragment, PreviousTransitions>()

  init {
    fragments.registerFragmentLifecycleCallbacks(this, false)
    // Home may already have mounted before the JS startup hook runs.
    fragments.fragments.forEach { fragment -> fragment.view?.let { configure(fragment, it) } }
  }

  override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: Bundle?) {
    configure(f, v)
  }

  private fun configure(fragment: Fragment, view: View) {
    if (fragment.javaClass.name != STACK_FRAGMENT || previous.containsKey(fragment)) return
    // Target the entire native screen, not each of its child views. Material
    // uses platform property animators, including the system animator scale.
    previous[fragment] = PreviousTransitions(fragment.enterTransition, fragment.exitTransition,
      fragment.returnTransition, fragment.reenterTransition)
    fragment.enterTransition = sharedAxis(view, true)
    fragment.exitTransition = sharedAxis(view, true)
    fragment.returnTransition = sharedAxis(view, false)
    fragment.reenterTransition = sharedAxis(view, false)
  }

  private fun sharedAxis(view: View, forward: Boolean) =
    MaterialSharedAxis(MaterialSharedAxis.Z, forward).apply {
      duration = 280L
      addTarget(view)
    }

  override fun onFragmentViewDestroyed(fm: FragmentManager, f: Fragment) {
    restore(f)
  }

  private fun restore(fragment: Fragment) {
    val saved = previous.remove(fragment) ?: return
    fragment.enterTransition = saved.enter
    fragment.exitTransition = saved.exit
    fragment.returnTransition = saved.returning
    fragment.reenterTransition = saved.reenter
  }

  fun detach() {
    fragments.unregisterFragmentLifecycleCallbacks(this)
    previous.keys.toList().forEach(::restore)
  }

  private data class PreviousTransitions(val enter: Any?, val exit: Any?, val returning: Any?, val reenter: Any?)
}

@RequiresApi(34)
private class PredictiveBack(
  val activity: ReactActivity,
  private val sheetIsOpen: () -> Boolean,
  private val overlayTarget: () -> Int?,
  private val rootHome: () -> Boolean,
) : OnBackAnimationCallback, FragmentManager.OnBackStackChangedListener {
  private val main = Handler(Looper.getMainLooper())
  private val fragments = activity.supportFragmentManager
  private val dispatcher = activity.onBackInvokedDispatcher
  private var resumed = false
  private var registered = false
  private var preview: BackPreview? = null
  private val dismissedOverlays = mutableMapOf<Int, BackPreview>()
  private var tracking = false
  private var committing = false
  private var reportedProgress = false
  private val refreshRegistration = Runnable { updateRegistration() }
  private val restoreOverlay = Runnable { resetPreview(); refresh() }
  // RN 0.85's API 36 compatibility callback consumes Back before the system
  // can preview the launcher. It is not a platform hidden API. Keep it enabled
  // everywhere except the focused root Home, and fail safely if RN changes it.
  private val reactBackCallback by lazy {
    if (Build.VERSION.SDK_INT < 36 || activity.applicationInfo.targetSdkVersion < 36) null
    else runCatching {
      ReactActivity::class.java.getDeclaredField("mBackPressedCallback").apply { isAccessible = true }
        .get(activity) as? OnBackPressedCallback
    }.onFailure { Log.w(TAG, "React Native root Back callback unavailable", it) }.getOrNull()
  }
  private var originalRootBackEnabled: Boolean? = null

  private fun allowSystemHomePreview(allow: Boolean) {
    val callback = reactBackCallback ?: return
    if (allow) {
      if (originalRootBackEnabled == null) {
        originalRootBackEnabled = callback.isEnabled
        Log.d(TAG, "System Home preview enabled")
      }
      callback.isEnabled = false
    } else {
      originalRootBackEnabled?.let { callback.isEnabled = it }
      originalRootBackEnabled = null
    }
  }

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
    allowSystemHomePreview(false)
    resetPreview()
  }

  fun refresh() = scheduleRegistration()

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
    allowSystemHomePreview(resumed && !activity.isDestroyed && rootHome() &&
      fragments.backStackEntryCount == 0 && !sheetIsOpen() && overlayTarget() == null)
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
    val entryId = fragments.getBackStackEntryAt(entryCount - 1).id
    // Stream results are a full-screen native view above the retained title.
    // Never shrink or pop the title fragment when that overlay owns Back.
    val target = overlayTarget()
    if (target != null) {
      if (target <= 0) return
      val overlay = activity.findViewById<View>(target) ?: return
      if (!overlay.isAttachedToWindow || !overlay.isLaidOut || !overlay.isShown) return
      var ancestor = overlay.parent
      while (ancestor != null && ancestor !== view) ancestor = ancestor.parent
      if (ancestor !== view) return
      preview = BackPreview(fragment, null, overlay, entryId, backEvent.swipeEdge, target)
      tracking = true
      Log.d(TAG, "Back preview started (overlay)")
      return
    }
    // The native stack keeps earlier screens attached underneath the current screen.
    val previous = fragments.fragments.lastOrNull {
      it !== fragment && it.javaClass == fragment.javaClass && it.view?.parent === parent &&
        it.view?.isAttachedToWindow == true
    } ?: run {
      Log.d(TAG, "Back preview unavailable: previous stack screen is not attached")
      return
    }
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
    val target = overlayTarget()
    val overlayOpen = sheetOpen || target != null
    if (!tracking || active == null || sheetOpen || active.overlayTag != target) {
      resetPreview()
      if (!overlayOpen) Log.d(TAG, "Back invoked without an interactive preview")
      dispatchBack(toReact = overlayOpen)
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

    // Overlay dismissal stays in React so filters, stream requests and the retained
    // title scroll state keep their established lifecycle. Hold the completed
    // visual transform until the overlay unmounts, with a bounded recovery.
    if (active.overlayTag != null) {
      if (overlayTarget() != active.overlayTag || sheetIsOpen()) { resetPreview(); return }
      main.postDelayed(restoreOverlay, 600)
      dispatchBack(toReact = true)
      Log.d(TAG, "Back preview committed (overlay)")
      return
    }
    val previous = active.previous ?: run { resetPreview(); return }
    // The preview has already animated the pop. Keep the native stack's dismissal
    // event, but skip its default transition for this transaction.
    val outgoing = active.fragment.returnTransition
    val incoming = previous.reenterTransition
    active.fragment.returnTransition = null
    previous.reenterTransition = null
    try {
      if (fragments.popBackStackImmediate(active.entryId, FragmentManager.POP_BACK_STACK_INCLUSIVE)) {
        Log.d(TAG, "Back preview committed")
      } else {
        resetPreview()
        dispatchBack(toReact = false)
      }
    } finally {
      active.fragment.returnTransition = outgoing
      previous.reenterTransition = incoming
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

  fun onOverlayTargetChanged(previousTag: Int?, tag: Int?) {
    if (tag != null && tag > 0) dismissedOverlays.remove(tag)?.restore()
    if (previousTag == tag) return
    val active = preview
    // React layout-effect cleanup can precede Fabric's native removeView.
    // Acknowledging a committed dismissal must not make that outgoing view
    // visible again while it is still on screen.
    if (previousTag != null && committing && active != null && active.overlayTag == previousTag && tag == null) {
      resetPreview(holdDismissedOverlay = true)
    } else {
      resetPreview()
    }
    refresh()
  }

  fun resetPreview(holdDismissedOverlay: Boolean = false) {
    main.removeCallbacks(restoreOverlay)
    val active = preview
    preview = null
    tracking = false
    committing = false
    reportedProgress = false
    if (holdDismissedOverlay && active?.overlayTag != null) {
      val tag = active.overlayTag
      dismissedOverlays[tag] = active
      active.restoreAfterDetach {
        if (dismissedOverlays[tag] === active) dismissedOverlays.remove(tag)
      }
    } else {
      active?.restore()
    }
  }

  fun dispose() {
    pause()
    // Pending dismissed views still restore themselves when detached.
    dismissedOverlays.clear()
    fragments.removeOnBackStackChangedListener(this)
  }

  companion object {
    private const val TAG = "NavigatorBack"
  }
}

@RequiresApi(34)
private class BackPreview(
  val fragment: Fragment,
  val previous: Fragment?,
  private val view: View,
  val entryId: Int,
  edge: Int,
  val overlayTag: Int? = null,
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
  private var detachListener: View.OnAttachStateChangeListener? = null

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

  fun restoreAfterDetach(onRestored: () -> Unit) {
    if (!view.isAttachedToWindow) {
      restore()
      onRestored()
      return
    }
    view.animate().cancel()
    view.alpha = 0f
    val listener = object : View.OnAttachStateChangeListener {
      override fun onViewAttachedToWindow(attached: View) = Unit

      override fun onViewDetachedFromWindow(detached: View) {
        detached.removeOnAttachStateChangeListener(this)
        detachListener = null
        restore()
        onRestored()
      }
    }
    detachListener = listener
    view.addOnAttachStateChangeListener(listener)
  }

  fun restore() {
    detachListener?.let { view.removeOnAttachStateChangeListener(it) }
    detachListener = null
    view.animate().cancel()
    view.scaleX = scaleX
    view.scaleY = scaleY
    view.translationX = translationX
    view.alpha = alpha
    view.outlineProvider = outline
    view.clipToOutline = clipToOutline
  }
}
