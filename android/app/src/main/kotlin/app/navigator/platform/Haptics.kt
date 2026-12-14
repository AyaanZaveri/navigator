package app.navigator.platform

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf
import app.navigator.core.AppSettings
import app.navigator.core.HapticEffect
import app.navigator.core.HapticFeedback
import app.navigator.core.HapticPerformer

/**
 * Plays haptic effects through the window's view, which follows the
 * system's touch feedback setting and needs no vibrate permission.
 *
 * The constants pick the closest Android effect to each UIKit generator:
 * a light tick for selection changes, a key press for impacts and the
 * confirm effect for success.
 */
class ViewHapticPerformer(private val view: View) : HapticPerformer {
  override fun perform(effect: HapticEffect) {
    view.performHapticFeedback(constant(effect))
  }

  companion object {
    /** The view constant for [effect] on the running Android version. */
    fun constant(effect: HapticEffect, sdk: Int = Build.VERSION.SDK_INT): Int =
      when (effect) {
        // segment ticks are the system's own picker and slider feedback.
        HapticEffect.selection ->
          if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK
        HapticEffect.lightImpact -> HapticFeedbackConstants.VIRTUAL_KEY
        HapticEffect.softImpact -> HapticFeedbackConstants.KEYBOARD_TAP
        // android has no rigid impact; a virtual key is its crispest click, a clear end stop.
        HapticEffect.rigidImpact -> HapticFeedbackConstants.VIRTUAL_KEY
        HapticEffect.success ->
          if (sdk >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
        // the frequent tick is made to repeat fast without buzzing; before it, the text handle tick is the lightest.
        HapticEffect.tick ->
          if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.TEXT_HANDLE_MOVE
      }
  }
}

/**
 * Plays haptics for committed actions, and only while the Haptic feedback
 * setting is on. Read it from composition with `LocalHaptics.current`:
 *
 *     val haptics = LocalHaptics.current
 *     Button(onClick = { haptics.play(HapticFeedback.selection); ... })
 *
 * The feedback kinds and their effects live in `:core` (`HapticFeedback`).
 */
class HapticsService(
  private val settings: AppSettings,
  private val performer: HapticPerformer,
) {
  fun play(feedback: HapticFeedback) {
    performer.perform(feedback, enabled = settings.hapticsEnabled.value)
  }

  companion object {
    /** Plays nothing, for previews and tests. */
    val silent: HapticsService
      get() = HapticsService(AppSettings(app.navigator.core.InMemorySettingsStore()), object : HapticPerformer {
        override fun perform(effect: HapticEffect) = Unit
      })
  }
}

/** The window's haptics. `MainActivity` provides it; previews get a silent one. */
val LocalHaptics = staticCompositionLocalOf { HapticsService.silent }
