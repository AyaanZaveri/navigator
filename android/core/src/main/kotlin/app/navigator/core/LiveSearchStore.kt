package app.navigator.core

import java.time.Instant
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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

  private val _games = MutableStateFlow<LiveLeagueGames?>(null)

  // parity: search.leagues
  /** The games of the league that the viewer typed. [results] has the rest. */
  public val games: StateFlow<LiveLeagueGames?> = _games.asStateFlow()

  private val _isWaiting = MutableStateFlow(false)

  /** Nothing was found, but not every channel is known yet and the server has not answered. */
  public val isWaiting: StateFlow<Boolean> = _isWaiting.asStateFlow()

  private val _isLate = MutableStateFlow(false)

  /** Something came for a search that had nothing, after the page had settled. */
  public val isLate: StateFlow<Boolean> = _isLate.asStateFlow()

  /** Runs after each change of the answer. */
  internal var changed: (() -> Unit)? = null

  /** Shows an answer, unless the viewer typed on. */
  // "nfl" has hundreds of rows to put together, and the keyboard would stop for it on the main thread.
  private suspend fun show(next: LiveSearchResults, games: LiveLeagueGames? = _games.value, isWaiting: Boolean = _isWaiting.value, isLate: Boolean = _isLate.value) {
    val now = clock()
    val rows = withContext(Dispatchers.Default) { next.grouped(now).let { rows -> games?.let(rows::without) ?: rows } }
    currentCoroutineContext().ensureActive()
    // the place comes before the rows, since each is a flow of its own.
    _isLate.value = isLate
    found = next
    // the games come first, or a row of one is nowhere for a moment and the page jumps.
    _games.value = games
    _results.value = rows
    _isWaiting.value = isWaiting && games == null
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
    if (results.term == forTerm || !results.isEmpty || _games.value != null) return isWaiting
    return isWaiting || results.term.isEmpty() || !forTerm.lowercase(Locale.getDefault()).startsWith(results.term.lowercase(Locale.getDefault()))
  }

  /** Searches until it is cancelled: more can come while the index loads. `leagues` puts the games of a league apart. */
  internal suspend fun search(term: String, hidden: Set<String>, favorites: Set<String>, leagues: Boolean = false, now: () -> Instant = Instant::now) {
    val wanted = term.nonBlank
    if (wanted == null) {
      _isLate.value = false
      _isWaiting.value = false
      found = LiveSearchResults()
      _games.value = null
      _results.value = found
      changed?.invoke()
      return
    }
    clock = now
    // the page came back with the same search: what the server added stays.
    val before = found.takeIf { it.term == wanted } ?: LiveSearchResults()
    val changes = index.changes()
    try {
      index.prepare(forSearch = true)
      val league = if (leagues) SportsLeague.named(wanted) else null
      // the games come with the first rows and not after them, or they would push them down.
      val (known, games) = coroutineScope {
        val games = async { games(league, hidden, favorites, now()) }
        index.search(wanted, hidden, favorites, now()) to games.await()
      }
      val isWhole = index.isComplete()
      val first = known.adding(before.current(now()))
      show(first, games, isWaiting = first.isEmpty && !isWhole, isLate = false)
      delay(settle)
      val (channels, programs) = coroutineScope {
        val channels = async { runCatchingCancellable { find(LiveTVModel.spellings(wanted), source) }.getOrDefault(emptyList()) }
        val programs = async { runCatchingCancellable { source.searchLivePrograms(wanted) }.getOrDefault(emptyList()) }
        channels.await() to programs.await()
      }
      val answer = index.results(wanted, channels, programs, hidden, favorites, now())
      val all = found.adding(answer)
      // a row that opens over the titles now would push them down, so it stays out of their way.
      show(all, isWaiting = false, isLate = all.isEmpty || (isWhole && found.isEmpty))
      addPrograms(now())
      for (change in changes) {
        // a guide comes in hundreds of parts, and reading all of it for each one would keep the phone busy.
        if (league != null) delay(settle * 10)
        val more = index.search(wanted, hidden, favorites, now())
        show(found.adding(more), games(league, hidden, favorites, now()))
      }
    } finally {
      index.forget(changes)
    }
  }

  // parity: search.sports
  /** Follow the guide while Sports is visible. The viewer can change the query without restarting this work. */
  internal fun searchSports(hidden: Set<String>, favorites: Set<String>, now: () -> Instant = Instant::now): Flow<LiveSports> = flow {
    val changes = index.changes()
    try {
      index.prepare(forSearch = true, now = now())
      while (true) {
        val time = now()
        val loading = index.isFilling()
        val games = withContext(Dispatchers.Default) {
          LiveSports(index.games(null, hidden, favorites, time), time)
        }
        if (!loading || games.sports.isNotEmpty()) emit(games)
        // The guide arrives in batches. Refresh on the clock as games start and finish, too.
        val changed = withTimeoutOrNull(1.minutes) { changes.receiveCatching().isSuccess }
        if (changed == false) break
        if (changed == true) delay(settle * 10)
      }
    } finally {
      index.forget(changes)
    }
  }

  /** The games of the league, one row each. */
  private suspend fun games(league: SportsLeague?, hidden: Set<String>, favorites: Set<String>, now: Instant): LiveLeagueGames? {
    if (league == null) return null
    return withContext(Dispatchers.Default) { LiveLeagueGames(league, index.games(league, hidden, favorites, now).grouped(now), now) }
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
