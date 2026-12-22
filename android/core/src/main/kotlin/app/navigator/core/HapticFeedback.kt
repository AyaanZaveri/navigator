package app.navigator.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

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

  /** A half hour of the live TV guide passed the logos during a swipe. */
  guideTime,

  /**
   * Something the person waited on worked: a download finished, sign-in or
   * Quick Connect went through, Ask Navigator opened a page or started playback.
   */
  success,

  /** A brightness or volume swipe reached the end of its range. */
  endStop,

  /** A piece of an Ask Navigator reply or a result card animated in. */
  reveal,

  /** A switch or toggle button turned on: a setting, Like, Watched. */
  toggleOn,

  /** A switch or toggle button turned off. */
  toggleOff,

  /** A long press took hold: a card menu lifted, or the player's 2x hold began. */
  hold,

  /** A held or dragged control was let go and its action ran: a scrub, the 2x hold. */
  drop,

  /** Something the person started failed: sign-in, playback, a download, a request. */
  failure,

  /** Something the person chose to delete went away: a download, a Continue Watching entry. */
  remove,

  /** Ask Navigator opened. Its own rising pulse, so the moment feels summoned. */
  summon;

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
      reveal, guideTime -> HapticEffect.tick
      toggleOn -> HapticEffect.toggleOn
      toggleOff -> HapticEffect.toggleOff
      hold -> HapticEffect.mediumImpact
      drop -> HapticEffect.softImpact
      failure -> HapticEffect.error
      remove -> HapticEffect.heavyImpact
      summon -> HapticEffect.summon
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

  /** A firmer press than light, for a long press that took hold. */
  mediumImpact,

  /** The heaviest press, for a deletion. */
  heavyImpact,

  /** The platform's failure pattern (UIKit's error notification). */
  error,

  /** The platform's switch-on feedback. */
  toggleOn,

  /** The platform's switch-off feedback, softer than on. */
  toggleOff,

  /** A short swell that ends in a crisp tap, for summoning Ask Navigator. */
  summon,
}

/**
 * Lets a repeated haptic play only when the last one is at least [gap]
 * old. Pieces of a streamed reply can land faster than two ticks can be
 * told apart, so a reveal within the gap of the last tick stays quiet and
 * a fast stream reads as a steady tick, not a buzz.
 */
class HapticThrottle(val gap: Duration = revealGap) {
  private var last: ComparableTimeMark? = null

  /** Records a reveal at [now] and returns true when its haptic should play. */
  fun allows(now: ComparableTimeMark): Boolean {
    val previous = last
    if (previous != null && now - previous < gap) return false
    last = now
    return true
  }

  companion object {
    /** About the shortest gap at which two light ticks still read as two. */
    val revealGap: Duration = 70.milliseconds
  }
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
 * Decides when a value dragged along evenly spaced lines, at 0, 1, 2 and so
 * on, passes one, so a haptic marks it as a picker does. A line plays again
 * only after the value was [release] away from it, so a finger that rests on
 * a line never buzzes. Pair it with [HapticThrottle] where a fling can run on.
 */
class HapticDetent {
  private var last: Double? = null
  private var line: Double? = null

  /** Feeds the next value and returns true when the haptic should play. */
  fun passed(value: Double): Boolean {
    val from = last
    last = value
    line?.let { if (abs(value - it) > release) line = null }
    if (from == null || value == from) return false
    // reaching a line counts and leaving it does not, so a drag that starts on one is quiet.
    val near = if (value > from) floor(value) else ceil(value)
    val reached = if (value > from) near > from else near < from
    if (!reached || near == line) return false
    line = near
    return true
  }

  companion object {
    const val release: Double = 0.1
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
