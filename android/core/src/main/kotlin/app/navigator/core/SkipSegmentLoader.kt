package app.navigator.core

import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Loads skip segments from Jellyfin first. Enabled online providers can
 * fill in missing kinds. See apple/docs/skip-and-next-episode.md, sections 1 and 2.
 *
 * The flow emits a merged plan (see `SkipSegmentPlan.merge`) once
 * Jellyfin answers, then again each time an online provider changes it.
 * It completes when every source has answered. Failures count as no answer,
 * and nothing here ever holds up playback. Cancel the collecting coroutine,
 * or stop collecting, to stop every request. A slow collector sees only the
 * newest plan, like Swift's `.bufferingNewest(1)`.
 */
public object SkipSegmentLoader {
  /** The longest wait for one online provider. */
  public val onlineTimeout: Duration = 5.seconds

  /**
   * Segments for `item`, played from `session`. Completes at once, with
   * no value, when the session has no duration.
   */
  public fun segments(
    service: JellyfinService,
    item: MediaItem,
    session: PlaybackSession,
    preferences: PlaybackPreferenceValues,
    providers: List<SkipTimingLookup>,
  ): Flow<List<SkipSegment>> {
    val duration = session.durationSeconds ?: return emptyFlow()
    return segments(
      service = service,
      item = item,
      hasSegments = session.hasSegments,
      durationSeconds = duration,
      preferences = preferences,
      providers = providers,
    )
  }

  /**
   * Segments for `item`. Skips the Jellyfin request when `hasSegments`
   * is false.
   */
  public fun segments(
    service: JellyfinService,
    item: MediaItem,
    hasSegments: Boolean?,
    durationSeconds: Double,
    preferences: PlaybackPreferenceValues,
    providers: List<SkipTimingLookup>,
  ): Flow<List<SkipSegment>> {
    val itemID = item.id
    val jellyfin: (suspend () -> List<SkipSegment>)? =
      if (hasSegments == false) null else suspend { service.jellyfinSegments(itemID) }
    return segments(
      durationSeconds = durationSeconds,
      preferences = preferences,
      providers = providers,
      jellyfin = jellyfin,
      query = { service.skipTimingQuery(item, durationSeconds) },
    )
  }

  /** The loader with its sources passed in, for tests. */
  internal fun segments(
    durationSeconds: Double,
    preferences: PlaybackPreferenceValues,
    providers: List<SkipTimingLookup>,
    timeout: Duration = onlineTimeout,
    jellyfin: (suspend () -> List<SkipSegment>)?,
    query: suspend () -> SkipTimingQuery?,
  ): Flow<List<SkipSegment>> = channelFlow {
    val server = jellyfin?.let { load -> runCatchingCancellable { load() }.getOrNull() } ?: emptyList()
    var plan = SkipSegmentPlan.merge(
      jellyfin = server, online = emptyList(), duration = durationSeconds, order = preferences.onlineSourceOrder,
    )
    send(plan)

    // Online sources only fill kinds Jellyfin did not provide.
    val missing = preferences.wantedKinds - plan.map { it.kind }.toSet()
    val sources = preferences.activeOnlineSources
    val active = providers.filter { it.source in sources }
    if (missing.isEmpty() || active.isEmpty() || !isActive) return@channelFlow
    val lookup = query() ?: return@channelFlow

    // the task group: each provider answers into this channel as it finishes.
    val answers = Channel<List<SkipSegment>>(capacity = active.size)
    for (provider in active) {
      launch { answers.send(answer(provider, lookup, timeout)) }
    }
    var online = emptyList<SkipSegment>()
    repeat(active.size) {
      val answer = answers.receive()
      online = online + answer.filter { it.kind in missing && it.source != SkipSegment.Source.jellyfin }
      val next = SkipSegmentPlan.merge(
        jellyfin = server, online = online, duration = durationSeconds, order = preferences.onlineSourceOrder,
      )
      if (next != plan && isActive) {
        plan = next
        send(plan)
      }
    }
  }.buffer(Channel.CONFLATED)

  /**
   * One provider's segments, or none after `timeout`, an error or
   * cancellation. It returns on time even when the provider ignores
   * cancellation.
   */
  internal suspend fun answer(provider: SkipTimingLookup, query: SkipTimingQuery, timeout: Duration): List<SkipSegment> {
    // the lookup runs outside this coroutine's job, like Swift's unstructured
    // Task in the race, so a provider that ignores cancellation cannot hold
    // the caller past the timeout. it keeps the caller's dispatcher, so test
    // schedulers still drive it.
    val race = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
    val lookup = race.async {
      runCatchingCancellable { provider.segments(query) }.getOrNull() ?: emptyList()
    }
    return try {
      withTimeoutOrNull(timeout) { lookup.await() } ?: emptyList()
    } catch (cancel: CancellationException) {
      // the caller's own cancellation propagates; a lookup that cancelled
      // itself counts as no answer.
      currentCoroutineContext().ensureActive()
      emptyList()
    } finally {
      lookup.cancel()
    }
  }
}
