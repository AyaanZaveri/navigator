package app.navigator.platform

import android.os.Build
import android.view.HapticFeedbackConstants
import app.navigator.core.AppSettings
import app.navigator.core.HapticEffect
import app.navigator.core.HapticFeedback
import app.navigator.core.HapticPerformer
import app.navigator.core.InMemorySettingsStore
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class HapticsTest {
  private class Recorder : HapticPerformer {
    val played = mutableListOf<HapticEffect>()

    override fun perform(effect: HapticEffect) {
      played += effect
    }
  }

  @Test
  fun `haptics play only while the setting is on`() {
    val settings = AppSettings(InMemorySettingsStore())
    val recorder = Recorder()
    val haptics = HapticsService(settings, recorder)

    haptics.play(HapticFeedback.selection)
    settings.setHapticsEnabled(false)
    haptics.play(HapticFeedback.impact)
    settings.setHapticsEnabled(true)
    haptics.play(HapticFeedback.impact)
    haptics.play(HapticFeedback.none)

    assertEquals(listOf(HapticEffect.selection, HapticEffect.lightImpact), recorder.played)
  }

  @Test
  fun `each effect maps to a view constant on old and new android`() {
    assertEquals(HapticFeedbackConstants.CLOCK_TICK, ViewHapticPerformer.constant(HapticEffect.selection, Build.VERSION_CODES.Q))
    assertEquals(HapticFeedbackConstants.SEGMENT_TICK, ViewHapticPerformer.constant(HapticEffect.selection, Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
    assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, ViewHapticPerformer.constant(HapticEffect.success, Build.VERSION_CODES.Q))
    assertEquals(HapticFeedbackConstants.CONFIRM, ViewHapticPerformer.constant(HapticEffect.success, Build.VERSION_CODES.R))
    assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, ViewHapticPerformer.constant(HapticEffect.lightImpact, Build.VERSION_CODES.R))
    assertEquals(HapticFeedbackConstants.KEYBOARD_TAP, ViewHapticPerformer.constant(HapticEffect.softImpact, Build.VERSION_CODES.R))
    assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, ViewHapticPerformer.constant(HapticEffect.rigidImpact, Build.VERSION_CODES.R))
    assertEquals(HapticFeedbackConstants.TEXT_HANDLE_MOVE, ViewHapticPerformer.constant(HapticEffect.tick, Build.VERSION_CODES.Q))
    assertEquals(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK, ViewHapticPerformer.constant(HapticEffect.tick, Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
  }
}
