package app.navigator.core

import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The channels the live player can change to, and what is on each of them
 * now. The guide hands the list over once, so its programs go out of date
 * while the viewer watches; [refresh] brings them up to now.
 *
 * Swift keeps this on the main actor. Here every call comes from one thread.
 */
public class LiveLineup(
  public val channels: List<LiveChannel>,
  /** What is on some channels between two times. Null without a server. */
  private val fetch: (suspend (channels: List<LiveChannel>, from: Instant, to: Instant) -> List<LiveProgram>)?,
) {
  private val _programs = MutableStateFlow(
    channels.mapNotNull { channel -> channel.current?.let { channel.id to listOf(it) } }.toMap(),
  )

  /** The known programs of each channel, for a list to draw. */
  public val programs: StateFlow<Map<String, List<LiveProgram>>> = _programs.asStateFlow()

  /** When the server last had nothing more for a channel. */
  private val empty = HashMap<String, Instant>()

  public fun program(on: String, at: Instant): LiveProgram? = _programs.value[on]?.firstOrNull { it.isAiring(at) }

  /** The channel some places away from another one, or null past the ends. */
  public fun neighbor(of: String, step: Int): LiveChannel? {
    val index = channels.indexOfFirst { it.id == of }
    return if (index < 0) null else channels.getOrNull(index + step)
  }

  /**
   * Asks what is on the channels whose program is unknown or about to end,
   * the ones nearest to [around] first, since the list opens there.
   */
  public suspend fun refresh(around: String, now: Instant = Instant.now()) {
    val fetch = fetch ?: return
    val middle = channels.indexOfFirst { it.id == around }.coerceAtLeast(0)
    val soon = now + lead
    fun isKnown(id: String) = program(on = id, at = now) != null && program(on = id, at = soon) != null
    val missing = channels.indices
      .sortedBy { abs(it - middle) }
      .map { channels[it] }
      .filter { channel -> !isKnown(channel.id) && empty[channel.id]?.let { Duration.between(it, now) >= rest } ?: true }
    for (asked in missing.chunked(LiveGuideStore.scheduleBatch)) {
      // a failure is not an answer, so the next refresh asks again.
      val found = runCatchingCancellable { fetch(asked, now, now + reach) }.getOrNull() ?: return
      val ids = asked.map { it.id }
      val byChannel = found.groupBy { it.channelID }
      _programs.value = _programs.value + ids.associateWith { id ->
        // the program on screen stays until it ends, even when the server no longer lists it.
        val current = program(on = id, at = now)
        val new = byChannel[id].orEmpty().sortedBy { it.start }
        if (new.any { it.isAiring(now) }) new else listOfNotNull(current) + new
      }
      for (id in ids) if (isKnown(id)) empty.remove(id) else empty[id] = now
    }
  }

  internal companion object {
    /** How long a channel with no schedule is left alone. */
    // many channels never have one, and would be asked for each minute.
    val rest: Duration = Duration.ofMinutes(10)

    /** How long before a program ends the next one is asked for. */
    // most programs end on the hour, all at once. asked for only then, every row would lose its program for a moment.
    val lead: Duration = Duration.ofMinutes(2)

    /** How far ahead a request looks, so that a half hour needs only one. */
    val reach: Duration = Duration.ofMinutes(30)
  }
}
