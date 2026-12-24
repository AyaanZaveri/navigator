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

// parity: browse.live-tv, browse.live-versions
/**
 * One group's channels and their schedules. A provider can list more than
 * ten thousand channels, so the first screen loads first and the rest
 * follows page by page. Copies of a channel share one row, and a copy can be
 * anywhere in the list, so the store reads from the start to the end. A new
 * row only ever goes to the end, so none moves under the viewer.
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
  /** Groups left out of the list. No server can leave out a group. */
  private val hidden: Set<String> = emptySet(),
  opening: Int = LiveGuideStore.opening,
  private val pageSize: Int = LiveGuideStore.pageSize,
) {
  public enum class Phase {
    loading,
    loaded,
    failed,
  }

  // its own job, so a guide that was replaced stops asking for more.
  private val job = SupervisorJob(scope.coroutineContext[Job])
  private val scope = CoroutineScope(scope.coroutineContext + job)

  private val opening: Int = minOf(opening, pageSize)

  private val _phase = MutableStateFlow(Phase.loading)
  public val phase: StateFlow<Phase> = _phase.asStateFlow()

  private val _total = MutableStateFlow<Int?>(null)

  /** How many rows the list has so far. Null until the first page arrives. */
  public val total: StateFlow<Int?> = _total.asStateFlow()

  private val _revision = MutableStateFlow(0)

  /** Goes up each time a channel, a schedule, [total] or [phase] changes. */
  public val revision: StateFlow<Int> = _revision.asStateFlow()

  // changed in place: thousands of rows would be copied for each page if a view watched them.
  private var rows = LiveChannelMerger()

  /** A reload's rows. The old ones stay until these are as many. */
  private var incoming = LiveChannelMerger()
  private var isReloading = false
  private val programs = HashMap<String, List<LiveProgram>>()

  /** The schedule chunks each channel has. */
  private val loadedChunks = HashMap<String, Set<Int>>()

  /** How much of the server's list the rows have. */
  private var taken = 0

  /** Where the next request starts. */
  private var next = 0

  /** What the server says is in its list. Some servers count only a page ahead. */
  private var listed = 0

  /** What one answer holds. A server can have a limit of its own, so it is known only after a full request. */
  private var step: Int? = null

  /** Answers that came before the one they follow. */
  private val early = HashMap<Int, Pair<LiveChannelPage, Int>>()
  private var pageRequests = 0

  /** Answers to requests from before this changed do not count. */
  private var reading = 0

  /** The names the rows have. Another source makes the ones on their way stale. */
  private var naming = 0
  private val schedulesInFlight = HashSet<ScheduleKey>()
  private var scheduleRequests = 0
  private var failures = 0
  private var retryTask: Job? = null
  private var movesUp = false

  /** Favorites changed here, for a page that was already on its way. */
  private val changedFavorites = HashMap<String, Boolean>()

  /** Channels whose programs are from before a reload. */
  private val isStale = HashSet<String>()

  /** A reload makes answers to older requests stale. */
  private var generation = 0
  private var shown: Shown? = null

  private data class ScheduleKey(val channelID: String, val chunk: Int)

  private data class Shown(val lower: Int, val upper: Int, val from: Instant, val to: Instant)

  public fun channel(at: Int): LiveChannel? = if (at < 0) null else rows.rows.getOrNull(at)

  /** The row that stands for the same channel. */
  internal fun row(like: String): LiveChannel? = rows.row(like)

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
    if (_total.value != null || pageRequests != 0) return
    _phase.value = Phase.loading
    changed()
    next = opening
    loadPage(0, limit = opening)
  }

  /** Loads the group again and keeps the old rows until the new ones are as many. */
  public suspend fun reload() {
    generation += 1
    val mine = generation
    retryTask?.cancel()
    retryTask = null
    failures = 0
    schedulesInFlight.clear()
    scheduleRequests = 0
    readAgain(0)
    incoming = LiveChannelMerger()
    isReloading = true
    if (_total.value == null) {
      _phase.value = Phase.loading
      changed()
    }
    val size = step ?: pageSize
    // no other page until this one is in.
    pageRequests = requestLimit
    try {
      val page = named(source.liveChannels(group, startIndex = 0, limit = size))
      if (mine != generation) return
      loadedChunks.clear()
      changedFavorites.clear()
      isStale.clear()
      isStale.addAll(programs.keys)
      pageRequests = 0
      next = size
      take(page, limit = size)
      loadNext()
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Throwable) {
      if (mine != generation) return
      isReloading = false
      pageRequests = 0
      // the rows that are here stay. reading again adds only what they lack.
      if (_total.value != null) {
        retryLater()
      } else {
        _phase.value = Phase.failed
        changed()
      }
    }
  }

  /** The names or the guide data come from another source, or more of it arrived. */
  public suspend fun relist() {
    naming += 1
    val mine = naming
    val versions = rows.rows.flatMap { it.versions }
    val names = source.named(versions).associateBy { it.id }
    if (mine != naming) return
    // rows that came while the names did have the new names already.
    rows = LiveChannelMerger(
      rows.rows.flatMap { it.versions }.map { channel ->
        val new = names[channel.id] ?: return@map channel
        channel.copy(name = new.name, listing = new.listing)
      },
    )
    changed()
    if (isReloading) return reload()
    // the programs stay on screen until the new ones come.
    generation += 1
    schedulesInFlight.clear()
    scheduleRequests = 0
    loadedChunks.clear()
    isStale.clear()
    isStale.addAll(programs.keys)
    // a page that waits for the one before it still has the old names.
    if (early.isNotEmpty()) readAgain(taken)
    loadNext()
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
    rows.setFavorite(favorite, channelID)
    incoming.setFavorite(favorite, channelID)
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
    val shown = shown
    val isNearEnd = (shown?.upper ?: 0) + hurry > total
    val limit = if (step == null) 1 else if (isReloading || isNearEnd) requestLimit else 1
    while (pageRequests < limit && next < listed) {
      val start = next
      val size = step ?: pageSize
      next += size
      pageRequests += 1
      val mine = reading
      scope.launch { if (mine == reading) loadPage(start, limit = size) }
    }
    if (shown == null) return
    val lower = shown.lower.coerceIn(0, total)
    val upper = shown.upper.coerceIn(0, total)
    if (lower >= upper) return
    for (chunk in LiveGuideTimeline.chunks(from = shown.from, to = shown.to)) {
      while (scheduleRequests < requestLimit) {
        val channels = missingSchedules(lower, upper, total, chunk)
        if (channels.isEmpty()) break
        scheduleRequests += 1
        channels.forEach { schedulesInFlight.add(ScheduleKey(it.id, chunk)) }
        val mine = generation
        // a reload before this runs has already forgotten the request.
        scope.launch { if (mine == generation) loadSchedule(channels, chunk) }
      }
    }
  }

  /**
   * One request's worth of channels without a schedule, the ones on screen
   * first. Empty while the list is far from a row that needs one, so a slow
   * scroll sends a full request now and then, and not a small one per row.
   */
  private fun missingSchedules(lower: Int, upper: Int, total: Int, chunk: Int): List<LiveChannel> {
    val rows = lower until upper
    val below = upper until minOf(total, upper + if (movesUp) behind else ahead)
    val above = maxOf(0, lower - if (movesUp) ahead else behind) until lower
    val order = if (movesUp) rows + above.reversed() + below else rows + below + above.reversed()
    val missing = ArrayList<LiveChannel>()
    var isUrgent = false
    for ((place, index) in order.withIndex()) {
      if (missing.size >= scheduleBatch) break
      val channel = channel(at = index) ?: continue
      if (loadedChunks[channel.id]?.contains(chunk) == true || ScheduleKey(channel.id, chunk) in schedulesInFlight) continue
      missing.add(channel)
      if (place < (upper - lower) + ahead / 2) isUrgent = true
    }
    return if (isUrgent) missing else emptyList()
  }

  /** Forgets the pages on their way and reads on from here. */
  private fun readAgain(start: Int) {
    reading += 1
    early.clear()
    pageRequests = 0
    taken = start
    next = start
  }

  /** The page with the names the app shows. */
  private suspend fun named(page: LiveChannelPage): LiveChannelPage {
    var mine: Int
    var channels: List<LiveChannel>
    do {
      mine = naming
      channels = source.named(page.channels)
    } while (mine != naming)
    return page.copy(channels = channels)
  }

  private suspend fun loadPage(start: Int, limit: Int) {
    val mine = reading
    if (start == 0) pageRequests += 1
    try {
      val answer = named(source.liveChannels(group, startIndex = start, limit = limit))
      if (mine != reading) return
      pageRequests -= 1
      failures = 0
      early[start] = answer to limit
      while (true) {
        val (page, size) = early.remove(taken) ?: break
        take(page, limit = size)
      }
      loadNext()
    } catch (cancel: CancellationException) {
      // a later start() must be able to ask again.
      if (mine == reading && _total.value == null) pageRequests -= 1
      throw cancel
    } catch (error: Throwable) {
      if (mine != reading) return
      if (_total.value == null) {
        pageRequests -= 1
        _phase.value = Phase.failed
        changed()
      } else {
        readAgain(taken)
        retryLater()
      }
    }
  }

  /** Adds a page to the end of the rows. */
  private fun take(answer: LiveChannelPage, limit: Int) {
    val isWhole = answer.read >= limit
    taken += answer.read
    listed = if (answer.read == 0) taken else answer.total
    if (taken < listed) {
      if (!isWhole) {
        // the server gives less than it was asked for, so the next page starts sooner.
        readAgain(taken)
        step = answer.read
      } else if (limit == pageSize) {
        step = pageSize
      }
    }
    val list = if (isReloading) incoming else rows
    for (channel in answer.channels) {
      if (channel.isIn(hidden)) continue
      // the reply often says what is on now, so a row has its program at once.
      val current = channel.current
      val place = list.add(channel.copy(isFavorite = changedFavorites[channel.id] ?: channel.isFavorite, current = null))
      val id = list.rows[place].id
      if (current == null) continue
      if (programs[id] == null || isStale.remove(id)) programs[id] = listOf(current.on(id))
      // the first copy with guide data: what was asked of the ones before it had no answer.
      if (id != channel.id && list.rows[place].scheduleID == channel.id) loadedChunks.remove(id)
    }
    val isDone = taken >= listed
    val known = _total.value
    if (known != null && isReloading && !isDone && list.rows.size < known) {
      changed()
    } else {
      rows = list
      if (isReloading) incoming = LiveChannelMerger()
      isReloading = false
      _total.value = if (rows.rows.isEmpty() || isDone) rows.rows.size else rows.rows.size + waitingRows
      _phase.value = if (rows.rows.isEmpty() && !isDone) Phase.loading else Phase.loaded
      changed()
    }
  }

  private suspend fun loadSchedule(channels: List<LiveChannel>, chunk: Int) {
    val mine = generation
    val times = LiveGuideTimeline.interval(ofChunk = chunk)
    fun finished() {
      scheduleRequests -= 1
      channels.forEach { schedulesInFlight.remove(ScheduleKey(it.id, chunk)) }
    }
    val found = try {
      source.liveProgramsFor(channels, from = times.start, to = times.end)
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
    val byChannel = found.groupBy { it.channelID }
    for (channel in channels) {
      val new = byChannel[channel.id].orEmpty()
      // what came before a reload, or from the other source, makes room.
      val isListed = new.firstOrNull()?.isListed
      val old = if (isStale.remove(channel.id)) {
        emptyList()
      } else {
        programs[channel.id].orEmpty().filter { isListed == null || it.isListed == isListed }
      }
      // a program that crosses two chunks comes with both. the new copy
      // wins, since the one from the channel list has no description.
      programs[channel.id] = (new + old).distinctBy { it.id }.sortedBy { it.start }
    }
    for (channel in channels) loadedChunks[channel.id] = loadedChunks[channel.id].orEmpty() + chunk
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

    /** Rows without a channel at the end of a list that is still on its way. */
    internal const val waitingRows: Int = 8

    /** How close to the end of the read rows the viewer is when the store hurries. */
    internal const val hurry: Int = 300

    /** Channels asked for in one schedule request. */
    internal const val scheduleBatch: Int = 60

    /** Rows to load schedules for beyond the ones on screen, the way the list moves. */
    internal const val ahead: Int = 60
    internal const val behind: Int = 20

    /**
     * Requests at one time. The next one goes to the rows on screen by then,
     * so a fling does not leave a queue of rows it only passed.
     */
    private const val requestLimit = 3
  }
}
