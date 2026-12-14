package app.navigator.platform

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf
import app.navigator.core.AppSettings
import app.navigator.core.HapticEffect
import app.navigator.core.HapticFeedback
import app.navigator.core.HapticPerformer

// parity: settings.haptics
/** One primitive in a composed haptic: what to play, how strong, and the pause before it. */
data class HapticStep(val primitive: Int, val scale: Float, val delayMillis: Int = 0)

/**
 * Plays haptic effects through the window's view, which follows the
 * system's touch feedback setting and needs no vibrate permission.
 *
 * The view constants carry each effect's meaning (toggle, reject, long
 * press). On a phone with rich haptics (Android 13+ with composition
 * primitives), the impacts, success, deletion and Ask Navigator's summon
 * play composed primitives instead, because the view constants for all of
 * them collapse to the same click.
 */
class ViewHapticPerformer(private val view: View) : HapticPerformer {
  private val vibrator: Vibrator? by lazy { richVibrator() }

  // primitive support never changes at runtime, so ask once per effect.
  private val supported = mutableMapOf<HapticEffect, Boolean>()

  override fun perform(effect: HapticEffect) {
    val steps = composition(effect)
    if (steps != null && playComposition(effect, steps)) return
    view.performHapticFeedback(constant(effect))
  }

  private fun playComposition(effect: HapticEffect, steps: List<HapticStep>): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    // the view-level switch is the same one performHapticFeedback honors.
    if (!view.isHapticFeedbackEnabled) return false
    val vibrator = vibrator ?: return false
    val canPlay = supported.getOrPut(effect) {
      vibrator.areAllPrimitivesSupported(*steps.map { it.primitive }.distinct().toIntArray())
    }
    if (!canPlay) return false
    val composed = VibrationEffect.startComposition().apply {
      steps.forEach { addPrimitive(it.primitive, it.scale, it.delayMillis) }
    }.compose()
    return try {
      // touch usage keeps the person's touch feedback setting and intensity in charge.
      vibrator.vibrate(composed, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
      true
    } catch (_: SecurityException) {
      false
    }
  }

  private fun richVibrator(): Vibrator? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    val context = view.context
    if (context.checkSelfPermission(Manifest.permission.VIBRATE) != PackageManager.PERMISSION_GRANTED) return null
    val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return null
    return vibrator.takeIf { it.hasVibrator() }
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
        // long press is the system's heavy click, the same one launchers play.
        HapticEffect.mediumImpact -> HapticFeedbackConstants.LONG_PRESS
        HapticEffect.heavyImpact -> HapticFeedbackConstants.LONG_PRESS
        // reject is the system's double click for a failed action.
        HapticEffect.error ->
          if (sdk >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
        // before android 14 a plain tick and the texture tick keep on firmer than off.
        HapticEffect.toggleOn ->
          if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.CONTEXT_CLICK
        HapticEffect.toggleOff ->
          if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.CLOCK_TICK
        HapticEffect.summon -> HapticFeedbackConstants.VIRTUAL_KEY
      }

    /**
     * The primitives for [effect] on a phone with rich haptics, or null to
     * use the view constant. Scales follow the platform guide: 0.5, 0.7 and
     * 1.0 for low, medium and high, and at least 50 ms between two taps.
     */
    fun composition(effect: HapticEffect): List<HapticStep>? =
      when (effect) {
        HapticEffect.lightImpact -> listOf(HapticStep(Composition.PRIMITIVE_CLICK, 0.7f))
        // the low tick is round and quiet, unlike the key click it replaces.
        HapticEffect.softImpact -> listOf(HapticStep(Composition.PRIMITIVE_LOW_TICK, 1f))
        HapticEffect.rigidImpact -> listOf(HapticStep(Composition.PRIMITIVE_CLICK, 1f))
        // a soft tap then a firm one, the rising double tap of UIKit's success.
        HapticEffect.success -> listOf(
          HapticStep(Composition.PRIMITIVE_CLICK, 0.5f),
          HapticStep(Composition.PRIMITIVE_CLICK, 1f, delayMillis = 60),
        )
        // a full click that falls away, so a deletion feels like something dropping out.
        HapticEffect.heavyImpact -> listOf(
          HapticStep(Composition.PRIMITIVE_CLICK, 1f),
          HapticStep(Composition.PRIMITIVE_QUICK_FALL, 0.5f),
        )
        // the swell then tick the system plays for its assistant, a little stronger.
        HapticEffect.summon -> listOf(
          HapticStep(Composition.PRIMITIVE_QUICK_RISE, 0.35f),
          HapticStep(Composition.PRIMITIVE_TICK, 1f, delayMillis = 40),
        )
        // the rest have a system constant whose meaning people already know.
        HapticEffect.selection,
        HapticEffect.tick,
        HapticEffect.mediumImpact,
        HapticEffect.error,
        HapticEffect.toggleOn,
        HapticEffect.toggleOff,
        -> null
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
