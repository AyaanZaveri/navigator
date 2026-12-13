package app.navigator.core

/**
 * What a control asks for when it fires. Ported from the mobile app's
 * `interaction-policy.ts` so both apps tick at the same moments.
 */
enum class HapticFeedback {
  none,

  /** A choice changed: a tab, a segment, a menu item, a card tap. */
  selection,

  /** A primary action committed: View, Play. */
  impact,

  /** The hero carousel settled on another title. */
  carousel,

  /** A finger came down on the hero dot rail. */
  railPress,

  /** A scrub across the dot rail reached another dot. */
  railDot,

  /** A download the person is watching finished. */
  success;

  /** The generator to fire, or null when nothing should play. */
  fun effect(enabled: Boolean): HapticEffect? {
    if (!enabled) return null
    return when (this) {
      none -> null
      selection, carousel, railDot -> HapticEffect.selection
      railPress -> HapticEffect.softImpact
      impact -> HapticEffect.lightImpact
      success -> HapticEffect.success
    }
  }
}

/** The feedback generator behind each `HapticFeedback` (a UIKit generator on iOS). */
enum class HapticEffect {
  selection,
  lightImpact,
  softImpact,
  success,
}

/**
 * Plays haptic effects on the device. The Android app implements it with
 * its vibrator or view haptics; `core` stays free of platform types.
 */
interface HapticPerformer {
  fun perform(effect: HapticEffect)

  /** Plays what `feedback` asks for, when haptics are `enabled`. */
  fun perform(feedback: HapticFeedback, enabled: Boolean) {
    feedback.effect(enabled)?.let { perform(it) }
  }
}
