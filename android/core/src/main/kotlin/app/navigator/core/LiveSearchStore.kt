package app.navigator.core

import java.time.Instant
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// parity: search.live-tv
/**
 * Live TV in Search: what the device knows at once, and then what only the
 * server found, at the end.
 *
 * Swift keeps this on the main actor. Here every call comes from one thread.
 */
public class LiveSearchStore internal constructor(
  private val source: LiveTVSource,
  internal val index: LiveSearchIndex,
  /** How long the viewer stops typing before the server is asked. */
  private val settle: Duration = 300.milliseconds,
) {
  /** Each channel on its own. A search in the guide needs them all. */
  internal var found = LiveSearchResults()
    private set
  private var clock: () -> Instant = Instant::now
  private val _results = MutableStateFlow(LiveSearchResults())

  /** What Search shows: a game is one row, however many channels have it. */
  public val results: StateFlow<LiveSearchResults> = _results.asStateFlow()

  private val _isWaiting = MutableStateFlow(false)

  /** Nothing was found, but not every channel is known yet and the server has not answered. */
  public val isWaiting: StateFlow<Boolean> = _isWaiting.asStateFlow()

  private val _isLate = MutableStateFlow(false)

  /** Something came for a search that had nothing, after the page had settled. */
  public val isLate: StateFlow<Boolean> = _isLate.asStateFlow()

  /** Runs after each change of the answer. */
  internal var changed: (() -> Unit)? = null

  private fun show(results: LiveSearchResults) {
    found = results
    _results.value = results.grouped(clock())
    changed?.invoke()
  }

  private fun await(isWaiting: Boolean) {
    _isWaiting.value = isWaiting
    changed?.invoke()
  }

  /**
   * Whether the page holds a place for the answer to `term`. An earlier answer
   * stays until the next one is here, and more letters rarely find what fewer
   * did not, so typing on does not open and close the place.
   */
  public fun isWaiting(forTerm: String): Boolean {
    val results = _results.value
    val isWaiting = _isWaiting.value
    if (results.term == forTerm || !results.isEmpty) return isWaiting
    return isWaiting || results.term.isEmpty() || !forTerm.lowercase(Locale.getDefault()).startsWith(results.term.lowercase(Locale.getDefault()))
  }

  /** Searches until it is cancelled: more can come while the index loads. */
  internal suspend fun search(term: String, hidden: Set<String>, favorites: Set<String>, now: () -> Instant = Instant::now) {
    val wanted = term.nonBlank
    if (wanted == null) {
      _isLate.value = false
      await(false)
      show(LiveSearchResults())
      return
    }
    clock = now
    // the page came back with the same search: what the server added stays.
    val before = found.takeIf { it.term == wanted } ?: LiveSearchResults()
    val changes = index.changes()
    try {
      index.prepare(forSearch = true)
      val known = index.search(wanted, hidden, favorites, now())
      val isWhole = index.isComplete()
      currentCoroutineContext().ensureActive()
      val results = known.adding(before.current(now()))
      show(results)
      _isLate.value = false
      await(results.isEmpty && !isWhole)
      delay(settle)
      val (channels, programs) = coroutineScope {
        val channels = async { runCatchingCancellable { find(LiveTVModel.spellings(wanted), source) }.getOrDefault(emptyList()) }
        val programs = async { runCatchingCancellable { source.searchLivePrograms(wanted) }.getOrDefault(emptyList()) }
        channels.await() to programs.await()
      }
      val answer = index.results(wanted, channels, programs, hidden, favorites, now())
      currentCoroutineContext().ensureActive()
      // a row that opens over the titles now would push them down, so it stays out of their way.
      _isLate.value = isWhole && found.isEmpty
      show(found.adding(answer))
      if (found.isEmpty) _isLate.value = true
      await(false)
      addPrograms(now())
      for (change in changes) {
        val more = index.search(wanted, hidden, favorites, now())
        currentCoroutineContext().ensureActive()
        show(found.adding(more))
      }
    } finally {
      index.forget(changes)
    }
  }

  /** Asks the server what is on, for the channels that the index knows nothing about. */
  private suspend fun addPrograms(now: Instant) {
    if (index.hasPrograms()) return
    val silent = found.channels.map { it.channel }.filter { it.current == null }.take(LiveSearchResults.scheduleLimit)
    if (silent.isEmpty()) return
    val programs = runCatchingCancellable { source.liveProgramsFor(silent, from = now, to = now) }.getOrNull() ?: return
    currentCoroutineContext().ensureActive()
    // the first one wins when a schedule overlaps itself.
    val airing = programs.filter { it.isAiring(now) }.asReversed().associateBy { it.channelID }
    val results = found
    show(results.copy(channels = results.channels.map { hit -> airing[hit.channel.id]?.let { hit.copy(channel = hit.channel.copy(current = it)) } ?: hit }))
  }

  /** Without what is over, and without what has begun since. */
  private fun LiveSearchResults.current(now: Instant): LiveSearchResults = copy(
    airing = airing.filter { it.program?.isAiring(now) == true },
    later = later.filter { (it.program?.start ?: now) > now },
  )

  internal companion object {
    /** The answers to some searches, in order. */
    suspend fun find(terms: List<String>, source: LiveTVSource): List<LiveChannel> = coroutineScope {
      terms.map { term -> async { source.searchLiveChannels(term) } }.awaitAll().flatten()
    }
  }
}
