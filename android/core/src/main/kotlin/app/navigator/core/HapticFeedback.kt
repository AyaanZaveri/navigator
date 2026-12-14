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
  success,

  /** A brightness or volume swipe reached the end of its range. */
  endStop,

  /** A piece of an Ask Navigator reply or a result card animated in. */
  reveal;

  /** The generator to fire, or null when nothing should play. */
  fun effect(enabled: Boolean): HapticEffect? {
    if (!enabled) return null
    return when (this) {
      none -> null
      selection, carousel, railDot -> HapticEffect.selection
      railPress -> HapticEffect.softImpact
      impact -> HapticEffect.lightImpact
      success -> HapticEffect.success
      endStop -> HapticEffect.rigidImpact
      reveal -> HapticEffect.tick
    }
  }
}

/** The feedback generator behind each `HapticFeedback` (a UIKit generator on iOS). */
enum class HapticEffect {
  selection,
  lightImpact,
  softImpact,
  rigidImpact,
  success,

  /** The lightest tick, for small events that can come several times a second. */
  tick,
}

/**
 * Decides when a value dragged across 0..1 has hit one of its ends, so a
 * haptic marks the stop once, the way system sliders do. Pushing on against
 * the end stays quiet; the stop re-arms after the value moves [release] away
 * from it, so jitter at the edge never buzzes twice.
 */
class HapticEndStop {
  private var resting = false

  /** Feeds the next value and returns true when the haptic should play. */
  fun reached(value: Double): Boolean {
    val atEnd = value <= 0.0 || value >= 1.0
    if (atEnd) {
      val play = !resting
      resting = true
      return play
    }
    if (value > release && value < 1.0 - release) resting = false
    return false
  }

  companion object {
    const val release: Double = 0.02
  }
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
