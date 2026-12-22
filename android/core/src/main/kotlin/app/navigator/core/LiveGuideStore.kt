package app.navigator.core

import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * One group's channels and their schedules. A provider can list more than
 * ten thousand channels, so the rows on screen load first, then the ones a
 * scroll will reach. The names of the rest follow one page at a time, so a
 * long scroll meets no empty rows.
 *
 * Swift keeps this on the main actor. Here every call comes from one thread,
 * and loads run in `scope`, which must use that thread's dispatcher. The row
 * reads are plain calls; [revision] says when to read them again.
 *
 * Rows use Swift's half open `Range<Int>`: `0 until 10` is ten rows.
 */
public class LiveGuideStore(
  public val group: LiveChannelGroup,
  private val source: LiveTVSource,
  scope: CoroutineScope,
  /**
   * Groups left out of the list. No server can leave out a group, so the
   * store reads the pages in order and keeps the other channels.
   */
  private val hidden: Set<String> = emptySet(),
  opening: Int = LiveGuideStore.opening,
  pageSize: Int? = null,
) {
  public enum class Phase {
    loading,
    loaded,
    failed,
  }

  // its own job, so a guide that was replaced stops asking for more.
  private val job = SupervisorJob(scope.coroutineContext[Job])
  private val scope = CoroutineScope(scope.coroutineContext + job)

  private val pageSize: Int = pageSize ?: if (hidden.isEmpty()) Companion.pageSize else hidingPageSize
  private val opening: Int = minOf(opening, this.pageSize)

  private val _phase = MutableStateFlow(Phase.loading)
  public val phase: StateFlow<Phase> = _phase.asStateFlow()

  private val _total = MutableStateFlow<Int?>(null)

  /** How many channels the group has. Null until the first page arrives. */
  public val total: StateFlow<Int?> = _total.asStateFlow()

  private val _revision = MutableStateFlow(0)

  /** Goes up each time a channel, a schedule, [total] or [phase] changes. */
  public val revision: StateFlow<Int> = _revision.asStateFlow()

  private var pages = HashMap<Int, List<LiveChannel>>()
  private val programs = HashMap<String, List<LiveProgram>>()

  /** The schedule chunks each channel has. */
  private val loadedChunks = HashMap<String, Set<Int>>()

  /** The pages that have all their channels. The first one starts with a few. */
  private val fullPages = HashSet<Int>()
  private val pagesInFlight = HashSet<Int>()
  private val schedulesInFlight = HashSet<ScheduleKey>()
  private var scheduleRequests = 0
  private var failures = 0
  private var retryTask: Job? = null
  private var movesUp = false

  /** Favorites changed here, for a page that was already on its way. */
  private val changedFavorites = HashMap<String, Boolean>()

  /** A reload makes answers to older requests stale. */
  private var generation = 0
  private val kept = ArrayList<LiveChannel>()

  /** The next page to read for `kept`. Null when all are in. */
  private var unread: Int? = null

  /** A reload reads from the start, and the old rows stay until it is as far. */
  private var catchesUp = false
  private var shown: Shown? = null

  private data class ScheduleKey(val channelID: String, val chunk: Int)

  private data class Shown(val lower: Int, val upper: Int, val from: Instant, val to: Instant)

  public fun channel(at: Int): LiveChannel? {
    if (at < 0) return null
    return pages[at / pageSize]?.getOrNull(at % pageSize)
  }

  /** The row for a channel between two times. */
  public fun blocks(channel: LiveChannel, from: Instant, to: Instant): List<LiveGuideBlock> =
    LiveGuideTimeline.blocks(
      channelID = channel.id,
      programs = programs[channel.id].orEmpty(),
      loaded = loadedChunks[channel.id].orEmpty(),
      from = from,
      to = to,
    )

  public fun program(on: String, at: Instant): LiveProgram? = programs[on]?.firstOrNull { it.isAiring(at) }

  /**
   * The loaded channels around a row, in order and without holes, for
   * the player's channel up and down. Each carries what the guide knows is
   * on it now, so the player can name the program before it asks the server.
   */
  public fun lineup(around: Int, reach: Int = 200, now: Instant = Instant.now()): List<LiveChannel> {
    val channel = channel(at = around) ?: return emptyList()
    val after = ArrayList<LiveChannel>()
    for (step in 1..reach) after.add(channel(at = around + step) ?: break)
    val before = ArrayList<LiveChannel>()
    for (step in 1..reach) before.add(channel(at = around - step) ?: break)
    return (before.asReversed() + channel + after).map { known ->
      program(on = known.id, at = now)?.let { known.copy(current = it) } ?: known
    }
  }

  /** Loads the first channels. Does nothing once they are there. */
  public suspend fun start() {
    if (_total.value != null || 0 in pagesInFlight) return
    if (_phase.value != Phase.loading) {
      _phase.value = Phase.loading
      changed()
    }
    loadPage(0, limit = opening)
  }

  /** Loads the group again and keeps the old rows until the answer. */
  public suspend fun reload() {
    generation += 1
    val mine = generation
    retryTask?.cancel()
    retryTask = null
    failures = 0
    pagesInFlight.clear()
    schedulesInFlight.clear()
    scheduleRequests = 0
    if (_total.value == null) {
      _phase.value = Phase.loading
      changed()
    }
    try {
      val page = source.liveChannels(group, startIndex = 0, limit = pageSize)
      if (mine != generation) return
      if (hidden.isEmpty()) pages = HashMap()
      catchesUp = hidden.isNotEmpty()
      programs.clear()
      loadedChunks.clear()
      fullPages.clear()
      changedFavorites.clear()
      take(page, page = 0, limit = pageSize)
      loadNext()
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Throwable) {
      if (mine != generation || _total.value != null) return
      _phase.value = Phase.failed
      changed()
    }
  }

  /** Loads what the rows and times on screen lack, then what is near them. */
  // no wait for the scroll to rest: a finger that keeps moving would never
  // load a row. the request limit is what keeps a fling cheap.
  public fun show(rows: IntRange, from: Instant, to: Instant) {
    val lower = rows.first
    val upper = maxOf(lower, rows.last + 1)
    shown?.let { if (it.lower != lower) movesUp = lower < it.lower }
    shown = Shown(lower, upper, from, to)
    loadNext()
  }

  /** A favorite changed somewhere else. */
  internal fun setFavorite(favorite: Boolean, channelID: String) {
    changedFavorites[channelID] = favorite
    fun apply(channel: LiveChannel) = if (channel.id == channelID) channel.copy(isFavorite = favorite) else channel
    for (entry in pages.entries) entry.setValue(entry.value.map(::apply))
    kept.replaceAll { apply(it) }
    changed()
  }

  /** Stops the loads of a guide that left the screen. */
  internal fun retire() {
    job.cancel()
  }

  // MARK: Loading

  private fun changed() {
    _revision.value += 1
  }

  /** Sends the most useful requests the limit allows. Each answer calls it again. */
  private fun loadNext() {
    val total = _total.value ?: return
    if (retryTask != null || job.isCancelled) return
    val next = unread
    if (next != null && pagesInFlight.isEmpty()) requestPage(next)
    if (total <= 0) return
    val shown = shown
    val lower = (shown?.lower ?: 0).coerceIn(0, total)
    val upper = (shown?.upper ?: 0).coerceIn(0, total)
    while (hidden.isEmpty() && pagesInFlight.size < requestLimit) {
      requestPage(nextPage(lower, upper, total) ?: break)
    }
    if (shown == null || lower == upper) return
    for (chunk in LiveGuideTimeline.chunks(from = shown.from, to = shown.to)) {
      while (scheduleRequests < requestLimit) {
        val ids = missingSchedules(lower, upper, total, chunk)
        if (ids.isEmpty()) break
        scheduleRequests += 1
        ids.forEach { schedulesInFlight.add(ScheduleKey(it, chunk)) }
        val mine = generation
        // a reload before this runs has already forgotten the request.
        scope.launch { if (mine == generation) loadSchedule(ids, chunk) }
      }
    }
  }

  private fun requestPage(page: Int) {
    pagesInFlight.add(page)
    val mine = generation
    scope.launch { if (mine == generation) loadPage(page, limit = pageSize) }
  }

  /** The page on screen, then the one the list moves to, then the nearest of the rest. */
  private fun nextPage(lower: Int, upper: Int, total: Int): Int? {
    val last = (total - 1) / pageSize
    fun isMissing(page: Int) = page in 0..last && page !in fullPages && page !in pagesInFlight
    val first = lower / pageSize
    val end = maxOf(first, (upper - 1) / pageSize)
    (first..end).firstOrNull(::isMissing)?.let { return it }
    // everything else takes turns, so it never holds up the rows on screen.
    if (pagesInFlight.isNotEmpty()) return null
    for (step in 1..(last + 1)) {
      val next = if (movesUp) listOf(first - step, end + step) else listOf(end + step, first - step)
      next.firstOrNull(::isMissing)?.let { return it }
    }
    return null
  }

  /**
   * One request's worth of channels without a schedule, the ones on screen
   * first. Empty while the list is far from a row that needs one, so a slow
   * scroll sends a full request now and then, and not a small one per row.
   */
  private fun missingSchedules(lower: Int, upper: Int, total: Int, chunk: Int): List<String> {
    val rows = lower until upper
    val below = upper until minOf(total, upper + if (movesUp) behind else ahead)
    val above = maxOf(0, lower - if (movesUp) ahead else behind) until lower
    val order = if (movesUp) rows + above.reversed() + below else rows + below + above.reversed()
    val ids = ArrayList<String>()
    var isUrgent = false
    for ((place, index) in order.withIndex()) {
      if (ids.size >= scheduleBatch) break
      val id = channel(at = index)?.id ?: continue
      if (loadedChunks[id]?.contains(chunk) == true || ScheduleKey(id, chunk) in schedulesInFlight) continue
      ids.add(id)
      if (place < (upper - lower) + ahead / 2) isUrgent = true
    }
    return if (isUrgent) ids else emptyList()
  }

  private suspend fun loadPage(page: Int, limit: Int) {
    pagesInFlight.add(page)
    val mine = generation
    try {
      val answer = source.liveChannels(group, startIndex = page * pageSize, limit = limit)
      if (mine != generation) return
      pagesInFlight.remove(page)
      failures = 0
      take(answer, page = page, limit = limit)
      loadNext()
    } catch (cancel: CancellationException) {
      // a later start() must be able to ask again.
      if (mine == generation) pagesInFlight.remove(page)
      throw cancel
    } catch (error: Throwable) {
      if (mine != generation) return
      pagesInFlight.remove(page)
      if (_total.value == null) {
        _phase.value = Phase.failed
        changed()
      } else {
        retryLater()
      }
    }
  }

  private fun take(answer: LiveChannelPage, page: Int, limit: Int) {
    // the reply often says what is on now, so a row has its program at once.
    val channels = answer.channels.map { channel ->
      val current = channel.current
      if (current != null && channel.id !in programs) programs[channel.id] = listOf(current)
      channel.copy(isFavorite = changedFavorites[channel.id] ?: channel.isFavorite, current = null)
    }
    if (hidden.isNotEmpty()) {
      keep(channels, page = page, limit = limit, serverTotal = answer.total)
      return
    }
    pages[page] = channels
    if (limit >= pageSize || answer.total <= limit) fullPages.add(page)
    _total.value = answer.total
    _phase.value = Phase.loaded
    changed()
  }

  /**
   * Adds a page's channels that are not hidden to the end of the list, so
   * no row moves while the list is read.
   */
  private fun keep(channels: List<LiveChannel>, page: Int, limit: Int, serverTotal: Int) {
    if (page == 0) kept.clear()
    channels.filterTo(kept) { !it.isIn(hidden) }
    // the opening page is only its first few, so it is read again in full.
    val read = if (limit >= pageSize) page + 1 else 0
    unread = if ((if (limit >= pageSize) read * pageSize else limit) < serverTotal) read else null
    if (catchesUp && unread != null && kept.size < (_total.value ?: 0)) {
      changed()
      return
    }
    catchesUp = false
    pages = HashMap()
    kept.chunked(pageSize).forEachIndexed { number, rows -> pages[number] = rows }
    _total.value = kept.size
    _phase.value = if (kept.isEmpty() && unread != null) Phase.loading else Phase.loaded
    changed()
  }

  private suspend fun loadSchedule(ids: List<String>, chunk: Int) {
    val mine = generation
    val times = LiveGuideTimeline.interval(ofChunk = chunk)
    fun finished() {
      scheduleRequests -= 1
      ids.forEach { schedulesInFlight.remove(ScheduleKey(it, chunk)) }
    }
    val found = try {
      source.livePrograms(ids, from = times.start, to = times.end)
    } catch (cancel: CancellationException) {
      if (mine == generation) finished()
      throw cancel
    } catch (error: Throwable) {
      null
    }
    if (mine != generation) return
    finished()
    // a failed request stays unloaded, so a later one asks again.
    if (found == null) {
      retryLater()
      return
    }
    failures = 0
    for ((id, new) in found.groupBy { it.channelID }) {
      // a program that crosses two chunks comes with both. the new copy
      // wins, since the one from the channel list has no description.
      programs[id] = (new + programs[id].orEmpty()).distinctBy { it.id }.sortedBy { it.start }
    }
    for (id in ids) loadedChunks[id] = loadedChunks[id].orEmpty() + chunk
    changed()
    loadNext()
  }

  /** Rests after a failure, longer each time, so a server in trouble is not asked in a loop. */
  private fun retryLater() {
    if (retryTask != null) return
    failures += 1
    val wait = minOf(30, 2 shl minOf(failures, 4))
    retryTask = scope.launch {
      delay(wait.seconds)
      retryTask = null
      loadNext()
    }
  }

  public companion object {
    /** Channels in the first request, which only has to fill the screen. */
    public const val opening: Int = 60

    /** Channels in every later request. A page this long is about 50 kB. */
    public const val pageSize: Int = 500

    /**
     * The same while groups are hidden. The list is then read from the start,
     * and the channels to show can be at its end, so fewer requests matter more.
     */
    public const val hidingPageSize: Int = 5000

    /** Channels asked for in one schedule request. */
    internal const val scheduleBatch = 60

    /** Rows to load schedules for beyond the ones on screen, the way the list moves. */
    internal const val ahead = 60
    internal const val behind = 20

    /**
     * Requests at one time. The next one goes to the rows on screen by then,
     * so a fling does not leave a queue of rows it only passed.
     */
    private const val requestLimit = 3
  }
}
