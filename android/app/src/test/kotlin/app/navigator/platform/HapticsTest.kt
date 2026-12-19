package app.navigator.platform

import android.os.Build
import android.os.VibrationEffect
import android.view.HapticFeedbackConstants
import app.navigator.core.AppSettings
import app.navigator.core.HapticEffect
import app.navigator.core.HapticFeedback
import app.navigator.core.HapticPerformer
import app.navigator.core.InMemorySettingsStore
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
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
    assertEquals(HapticFeedbackConstants.LONG_PRESS, ViewHapticPerformer.constant(HapticEffect.mediumImpact, Build.VERSION_CODES.R))
    assertEquals(HapticFeedbackConstants.LONG_PRESS, ViewHapticPerformer.constant(HapticEffect.error, Build.VERSION_CODES.Q))
    assertEquals(HapticFeedbackConstants.REJECT, ViewHapticPerformer.constant(HapticEffect.error, Build.VERSION_CODES.R))
    assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, ViewHapticPerformer.constant(HapticEffect.toggleOn, Build.VERSION_CODES.R))
    assertEquals(HapticFeedbackConstants.TOGGLE_ON, ViewHapticPerformer.constant(HapticEffect.toggleOn, Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
    assertEquals(HapticFeedbackConstants.CLOCK_TICK, ViewHapticPerformer.constant(HapticEffect.toggleOff, Build.VERSION_CODES.R))
    assertEquals(HapticFeedbackConstants.TOGGLE_OFF, ViewHapticPerformer.constant(HapticEffect.toggleOff, Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
  }

  @Test
  fun `system feedback stays on view constants and the rest compose`() {
    for (effect in listOf(HapticEffect.selection, HapticEffect.tick, HapticEffect.mediumImpact, HapticEffect.error, HapticEffect.toggleOn, HapticEffect.toggleOff)) {
      assertNull(ViewHapticPerformer.composition(effect), "$effect")
    }
    for (effect in listOf(HapticEffect.lightImpact, HapticEffect.softImpact, HapticEffect.rigidImpact, HapticEffect.success, HapticEffect.heavyImpact, HapticEffect.summon)) {
      assertNotNull(ViewHapticPerformer.composition(effect), "$effect")
    }
  }

  @Test
  fun `composed taps stay far enough apart and strong enough to tell apart`() {
    for (effect in HapticEffect.entries) {
      val steps = ViewHapticPerformer.composition(effect) ?: continue
      for (step in steps) assertTrue(step.scale in 0f..1f, "$effect scale ${step.scale}")
      // two discrete taps need a 50 ms gap to read as two; a swell into a tap may sit closer.
      val clicks = steps.filter { it.primitive == VibrationEffect.Composition.PRIMITIVE_CLICK }
      if (clicks.size > 1) assertTrue(clicks.drop(1).all { it.delayMillis >= 50 }, "$effect gap")
    }
    val light = ViewHapticPerformer.composition(HapticEffect.lightImpact)!!.single().scale
    val rigid = ViewHapticPerformer.composition(HapticEffect.rigidImpact)!!.single().scale
    // the platform guide asks for a 1.4 ratio so two strengths feel different.
    assertTrue(rigid / light >= 1.4f)
  }
}
