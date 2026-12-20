package app.navigator.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// The rules for skip segments and Up Next, ported from the desktop app
// (`lib/media/skip-segments.ts`, `components/player-skip-segments.tsx` and
// `lib/playback-completion.ts`). Plan: apple/docs/skip-and-next-episode.md.

/**
 * Pure rules for skip segments: merging sources, choosing the segment to
 * offer, Up Next timing and when an item counts as watched.
 */
public object SkipSegmentPlan {
  /** An intro pill shows this many seconds before the intro starts. */
  public const val introLeadIn: Double = 2.0

  /** The longest unverified intro the player may offer. */
  public const val maxUnverifiedIntro: Double = 120.0

  /** Two sources agree on an intro when both edges are this close. */
  public const val agreementTolerance: Double = 3.0

  /** An online range may overlap a Jellyfin segment by this much. */
  public const val jellyfinOverlapTolerance: Double = 2.0

  /** Segments of one kind and source this close together are joined. */
  public const val joinTolerance: Double = 0.5

  /** A Skip-mode segment shorter than this is ignored. */
  public const val minimumSkipDuration: Double = 1.0

  /** An Ask-mode segment shorter than this is ignored. */
  public const val minimumAskDuration: Double = 3.0

  /** Online timings auto-skip only at this confidence or more. */
  public const val minimumAutoSkipConfidence: Double = 0.8

  /** Credits that end this close to the end of the file reach the end. */
  public const val creditsEndTolerance: Double = 5.0

  /** An item counts as watched at this share of its runtime. */
  public const val finishedRatio: Double = 0.9

  /** The Up Next countdown, in seconds. */
  public const val upNextCountdown: Double = 10.0

  /** The countdown that runs once more at the real end, in seconds. */
  public const val endCountdown: Double = 5.0

  /** Without credits, Up Next needs at least this much time left. */
  public const val upNextMinimumRemaining: Double = 20.0

  /** Without credits, Up Next needs a runtime of at least 10 minutes. */
  public const val upNextMinimumRuntime: Double = 10.0 * 60

  private val byRange: Comparator<SkipSegment> = compareBy<SkipSegment> { it.start }.thenBy { it.end }

  // MARK: Merge

  /**
   * Merges Jellyfin and online segments into one plan, at most one source
   * per kind.
   *
   * A provider passes `Double.POSITIVE_INFINITY` as the end of an open range;
   * it ends at `duration`. Jellyfin segments always win. Online sources fill
   * only the kinds Jellyfin did not provide, in three tiers. Within each tier
   * the providers follow [order], the viewer's priority:
   *
   * 1. Sound timings: exact, verified or corroborated, and TheIntroDB
   *    with a confidence of 0.5 or more, or none.
   * 2. Sound TheIntroDB timings under 0.5.
   * 3. Unverified timings.
   *
   * The default order (SkipDB, TheIntroDB, IntroDB) is the order the
   * desktop tests settled on. The first group that has a kind supplies
   * every segment of that kind.
   */
  public fun merge(
    jellyfin: List<SkipSegment>,
    online: List<SkipSegment>,
    duration: Double,
    order: List<SkipSegment.Source> = PlaybackPreferenceValues.defaultOnlineSourceOrder,
  ): List<SkipSegment> {
    if (!duration.isFinite() || !(duration > 0)) return emptyList()
    val server = prepared(jellyfin.filter { it.source == SkipSegment.Source.jellyfin }, duration)
    val candidates = prepared(online.filter { it.source != SkipSegment.Source.jellyfin }, duration)
      .filter { segment -> server.none { overlap(segment, it) > jellyfinOverlapTolerance } }
    val checked = corroborated(candidates)

    // a provider missing from the order still counts, after the listed ones,
    // so a stale saved order never hides a source.
    val ranked = PlaybackPreferenceValues.normalizedOrder(order)
    fun tier(test: (SkipSegment) -> Boolean): List<List<SkipSegment>> =
      ranked.map { source -> checked.filter { it.source == source && test(it) } }

    val sound: (SkipSegment) -> Boolean = { it.trust != SkipSegment.Trust.unverified }
    // only TheIntroDB averages submissions, so only its low confidence means weak consensus.
    val weak: (SkipSegment) -> Boolean = { it.source == SkipSegment.Source.theIntroDB && (it.confidence ?: 1.0) < 0.5 }
    val groups: List<List<SkipSegment>> = listOf(server) +
      tier { sound(it) && !weak(it) } +
      tier { sound(it) && weak(it) } +
      tier { !sound(it) }
    val merged = mutableListOf<SkipSegment>()
    for (group in groups) {
      val covered = merged.map { it.kind }.toSet()
      merged += group.filter { it.kind !in covered }
    }
    return merged.sortedWith(byRange)
  }

  /** Clamps, joins and checks one source's segments against the runtime. */
  internal fun prepared(segments: List<SkipSegment>, duration: Double): List<SkipSegment> {
    val half = duration / 2
    val clamped = segments.mapNotNull { segment ->
      if (segment.start.isNaN() || segment.end.isNaN()) return@mapNotNull null
      // A confidence outside 0...1, or zero, is not a real match.
      val confidence = segment.confidence
      if (confidence != null && !(confidence > 0 && confidence <= 1)) return@mapNotNull null
      val concrete = segment.start.isFinite() && segment.start >= 0 && segment.end.isFinite() && segment.end <= duration
      val copy = segment.copy(
        start = min(max(0.0, segment.start), duration),
        end = min(max(0.0, segment.end), duration),
      )
      if (!(copy.end > copy.start)) return@mapNotNull null
      Clamped(copy, concrete)
    }
    return joined(clamped).mapNotNull { item ->
      val segment = item.segment
      when (segment.kind) {
        SkipSegment.Kind.intro, SkipSegment.Kind.recap ->
          if (!(segment.start <= half)) return@mapNotNull null
        SkipSegment.Kind.credits ->
          // Credits from 0, or opening titles labelled as credits,
          // would offer to skip the story.
          if (!(segment.start >= half && segment.duration <= half)) return@mapNotNull null
        SkipSegment.Kind.preview, SkipSegment.Kind.commercial -> Unit
      }
      if (segment.trust == SkipSegment.Trust.unverified) {
        // An unverified timing may come from another release. Only a
        // short opening range with two real edges is safe to offer.
        if (!(
            segment.kind == SkipSegment.Kind.intro && item.concrete && segment.duration <= maxUnverifiedIntro &&
              segment.end <= half
            )
        ) {
          return@mapNotNull null
        }
      }
      segment
    }
  }

  private data class Clamped(val segment: SkipSegment, val concrete: Boolean)

  /**
   * Joins segments of one source and kind that touch, as Swiftfin does.
   * Overlapping alternatives stay separate.
   */
  private fun joined(items: List<Clamped>): List<Clamped> {
    val sorted = items.sortedWith(compareBy<Clamped> { it.segment.start }.thenBy { it.segment.end })
    val result = mutableListOf<Clamped>()
    for (item in sorted) {
      val index = result.indexOfLast { it.segment.source == item.segment.source && it.segment.kind == item.segment.kind }
      if (index >= 0 && abs(item.segment.start - result[index].segment.end) <= joinTolerance) {
        val previous = result[index]
        result[index] = Clamped(
          segment = previous.segment.copy(
            end = max(previous.segment.end, item.segment.end),
            trust = lowerTrust(previous.segment.trust, item.segment.trust),
            confidence = listOfNotNull(previous.segment.confidence, item.segment.confidence).minOrNull(),
          ),
          concrete = previous.concrete && item.concrete,
        )
      } else {
        result += item
      }
    }
    return result
  }

  private fun lowerTrust(first: SkipSegment.Trust, second: SkipSegment.Trust): SkipSegment.Trust {
    val order = listOf(SkipSegment.Trust.unverified, SkipSegment.Trust.verified, SkipSegment.Trust.exact)
    return if (order.indexOf(first) <= order.indexOf(second)) first else second
  }

  /**
   * An unverified intro that another source matches on both edges
   * within 3 s becomes verified. It still cannot auto-skip.
   */
  internal fun corroborated(segments: List<SkipSegment>): List<SkipSegment> =
    segments.map { segment ->
      if (segment.trust != SkipSegment.Trust.unverified || segment.kind != SkipSegment.Kind.intro) return@map segment
      val agrees = segments.any { other ->
        other.source != segment.source && other.kind == SkipSegment.Kind.intro &&
          abs(other.start - segment.start) <= agreementTolerance &&
          abs(other.end - segment.end) <= agreementTolerance
      }
      if (!agrees) segment else segment.copy(trust = SkipSegment.Trust.verified)
    }

  /** How many seconds two segments share. */
  internal fun overlap(first: SkipSegment, second: SkipSegment): Double =
    min(first.end, second.end) - max(first.start, second.start)

  /**
   * The same kind and an overlapping range: the "same" segment after a
   * re-merge changes its edges.
   */
  internal fun matches(first: SkipSegment, second: SkipSegment): Boolean =
    first.kind == second.kind && first.start < second.end && second.start < first.end

  // MARK: Actions

  /**
   * The action the player takes for a segment. Online timings skip on
   * their own only when the match is exact, with a confidence of 0.8 or
   * more when the provider gives one. Otherwise they can only ask.
   */
  public fun action(segment: SkipSegment, preferred: SkipSegmentAction): SkipSegmentAction {
    if (preferred != SkipSegmentAction.skip || segment.source == SkipSegment.Source.jellyfin) return preferred
    val trusted = segment.trust == SkipSegment.Trust.exact && (segment.confidence ?: 1.0) >= minimumAutoSkipConfidence
    return if (trusted) SkipSegmentAction.skip else SkipSegmentAction.ask
  }

  /** The action for a segment under the viewer's per-kind choices. */
  public fun action(segment: SkipSegment, actions: Map<SkipSegment.Kind, SkipSegmentAction>): SkipSegmentAction =
    action(
      segment,
      preferred = actions[segment.kind] ?: PlaybackPreferenceValues.defaultActions[segment.kind] ?: SkipSegmentAction.off,
    )

  /** Whether a segment is long enough to act on with this action. */
  internal fun isLongEnough(segment: SkipSegment, action: SkipSegmentAction): Boolean =
    when (action) {
      SkipSegmentAction.skip -> segment.duration >= minimumSkipDuration
      SkipSegmentAction.ask -> segment.duration >= minimumAskDuration
      SkipSegmentAction.off -> false
    }

  // MARK: Active segment

  /**
   * The segment the player offers at `time`, or null.
   *
   * A segment under the playhead wins over an intro that starts within
   * the 2 s lead-in. Skipped segments, segments set to off, Skip-mode
   * segments under 1 s and Ask-mode segments under 3 s are left out.
   */
  public fun active(
    time: Double,
    segments: List<SkipSegment>,
    skipped: List<SkipSegment> = emptyList(),
    actions: Map<SkipSegment.Kind, SkipSegmentAction>,
  ): SkipSegment? = active(time, segments, skipped) { action(it, actions) }

  internal fun active(
    time: Double,
    segments: List<SkipSegment>,
    skipped: List<SkipSegment>,
    action: (SkipSegment) -> SkipSegmentAction,
  ): SkipSegment? {
    val eligible = segments.filter { segment ->
      skipped.none { matches(it, segment) } && isLongEnough(segment, action(segment))
    }
    return eligible.firstOrNull { it.contains(time) }
      ?: eligible.firstOrNull { it.kind == SkipSegment.Kind.intro && time >= max(0.0, it.start - introLeadIn) && time < it.start }
  }

  // MARK: Up Next

  /**
   * The last credits segment when it reaches the last 5 s of the file.
   * When a next episode exists, the player shows Up Next for it instead
   * of a Skip credits pill.
   */
  public fun endCredits(segments: List<SkipSegment>, duration: Double): SkipSegment? {
    if (!duration.isFinite() || !(duration > 0)) return null
    return segments.filter { it.kind == SkipSegment.Kind.credits && duration - it.end <= creditsEndTolerance }
      .maxByOrNull { it.start }
  }

  /** Whether a credits segment ends within 5 s of the end of the file. */
  public fun creditsReachEnd(segment: SkipSegment, duration: Double): Boolean =
    segment.kind == SkipSegment.Kind.credits && duration.isFinite() && duration > 0 &&
      duration - segment.end <= creditsEndTolerance

  /**
   * When the Up Next card shows: the start of credits that reach the end.
   * Without them, the jellyfin-web fallback: 30 s before the end, 35 s
   * from 40 minutes and 40 s from 50 minutes. Null for runtimes under 10
   * minutes without credits.
   */
  public fun upNextTime(segments: List<SkipSegment>, duration: Double): Double? {
    if (!duration.isFinite() || !(duration > 0)) return null
    endCredits(segments, duration)?.let { return it.start }
    if (duration < upNextMinimumRuntime) return null
    val lead = if (duration >= 50 * 60) 40.0 else if (duration >= 40 * 60) 35.0 else 30.0
    return duration - lead
  }

  /**
   * Whether the Up Next card may show at `position`. Without credits it
   * also needs 20 s left, as in jellyfin-web, so a seek to the last
   * seconds waits for the end countdown instead.
   */
  public fun offersUpNext(position: Double, segments: List<SkipSegment>, duration: Double): Boolean {
    val start = upNextTime(segments, duration) ?: return false
    if (!(position >= start) || !(position < duration)) return false
    return endCredits(segments, duration) != null || duration - position >= upNextMinimumRemaining
  }

  /** The Up Next countdown: 10 s, never longer than the time left. */
  public fun countdownLength(remaining: Double): Double {
    if (!remaining.isFinite()) return upNextCountdown
    return min(upNextCountdown, max(0.0, remaining))
  }

  // MARK: Completion

  /**
   * Whether playback at `position` counts as watched: at 90 % of the
   * runtime or at the credits start, whichever comes first. A credits
   * start before half the runtime is ignored.
   */
  public fun completesItem(position: Double, duration: Double, creditsStart: Double? = null): Boolean {
    if (!duration.isFinite() || !(duration > 0) || !position.isFinite() || !(position > 0)) return false
    val credits = creditsStart?.takeIf { it.isFinite() && it >= duration / 2 } ?: Double.POSITIVE_INFINITY
    return position >= min(duration * finishedRatio, credits)
  }
}

/**
 * What the viewer skipped, and which segments they chose to watch, for one
 * item. The player keeps one and updates it from its tick and its seeks.
 *
 * A Swift mutating struct, so this is a class with private setters. Use
 * `copy()` where Swift relied on value semantics.
 */
public class SkipSegmentState(position: Double? = null) {
  /** Segments the viewer skipped, or the player skipped for them. */
  public var skipped: List<SkipSegment> = emptyList()
    private set

  /** Segments the viewer undid. They only ask from now on. */
  public var asked: List<SkipSegment> = emptyList()
    private set

  /**
   * The playhead at the last tick or seek. Pass the start position to the
   * constructor, so an intro at 0 can auto-skip when playback starts there.
   */
  public var lastPosition: Double? = position
    private set

  public fun isSkipped(segment: SkipSegment): Boolean = skipped.any { SkipSegmentPlan.matches(it, segment) }

  /**
   * Marks a segment as skipped. Call it before the seek, because late
   * position updates can land a few frames before the segment's end.
   */
  public fun markSkipped(segment: SkipSegment) {
    if (isSkipped(segment)) return
    skipped = skipped + segment
  }

  /**
   * Undo after an auto-skip: the segment is offered again and only asks.
   * The player then seeks back to its start.
   */
  public fun undoSkip(segment: SkipSegment) {
    skipped = skipped.filterNot { SkipSegmentPlan.matches(it, segment) }
    if (asked.none { SkipSegmentPlan.matches(it, segment) }) asked = asked + segment
    lastPosition = segment.start
  }

  /**
   * Call after a seek the viewer made, never after the player's own skip.
   * Skipped segments that end after the new playhead are offered again,
   * except when the seek lands within 0.25 s of their end.
   */
  public fun rearm(afterSeekTo: Double) {
    skipped = skipped.filterNot { afterSeekTo < it.end - seekEchoTolerance }
    lastPosition = afterSeekTo
  }

  /** The action for a segment, after the viewer's choices and Undo. */
  public fun action(segment: SkipSegment, actions: Map<SkipSegment.Kind, SkipSegmentAction>): SkipSegmentAction {
    val action = SkipSegmentPlan.action(segment, actions)
    return if (action == SkipSegmentAction.skip && asked.any { SkipSegmentPlan.matches(it, segment) }) {
      SkipSegmentAction.ask
    } else {
      action
    }
  }

  /** The segment to offer at `time`. See `SkipSegmentPlan.active`. */
  public fun active(time: Double, segments: List<SkipSegment>, actions: Map<SkipSegment.Kind, SkipSegmentAction>): SkipSegment? =
    SkipSegmentPlan.active(time, segments, skipped) { action(it, actions) }

  /**
   * Call on every playback tick. Returns a segment to skip now, already
   * marked as skipped, when playback just crossed its start and its action
   * is Skip. A seek into the middle of a segment never auto-skips it.
   */
  public fun autoSkip(
    advancingTo: Double,
    segments: List<SkipSegment>,
    actions: Map<SkipSegment.Kind, SkipSegmentAction>,
  ): SkipSegment? {
    val time = advancingTo
    val previous = lastPosition
    lastPosition = time
    if (previous == null || !(time >= previous) || !(time - previous <= maximumPlaybackStep)) return null
    val crossed = segments.firstOrNull { segment ->
      previous <= segment.start && segment.start < time && time < segment.end &&
        !isSkipped(segment) &&
        action(segment, actions) == SkipSegmentAction.skip &&
        SkipSegmentPlan.isLongEnough(segment, SkipSegmentAction.skip)
    } ?: return null
    markSkipped(crossed)
    return crossed
  }

  public fun copy(): SkipSegmentState =
    SkipSegmentState(lastPosition).also {
      it.skipped = skipped
      it.asked = asked
    }

  override fun equals(other: Any?): Boolean =
    other is SkipSegmentState && other.skipped == skipped && other.asked == asked && other.lastPosition == lastPosition

  override fun hashCode(): Int = listOf(skipped, asked, lastPosition).hashCode()

  override fun toString(): String = "SkipSegmentState(skipped=$skipped, asked=$asked, lastPosition=$lastPosition)"

  public companion object {
    /**
     * A seek that lands this close before a skipped segment's end is the
     * skip's own seek arriving late, not a rewind.
     */
    public const val seekEchoTolerance: Double = 0.25

    /** A larger jump between two ticks is a seek, not playback. */
    public const val maximumPlaybackStep: Double = 5.0
  }
}
