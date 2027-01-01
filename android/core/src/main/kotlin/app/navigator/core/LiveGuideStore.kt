package app.navigator.core

import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.SecureConnectionException
import org.jellyfin.sdk.api.client.exception.TimeoutException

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
  internal val hidden: Set<String> = emptySet(),
  opening: Int = LiveGuideStore.opening,
  private val pageSize: Int = LiveGuideStore.pageSize,
  after: LiveGuideStore? = null,
) {
  public enum class Phase {
    loading,
    loaded,
    failed,
  }

  /** The waits, apart so that tests need not take seconds. */
  internal data class Waits(
    /** After one failed request, two, three and so on. The last one repeats. */
    val rests: List<Duration> = listOf(1, 2, 4, 8, 15, 30).map { it.seconds },
    /** How long the rows on screen hold still before another request makes room for them. */
    val settle: Duration = 150.milliseconds,
    /** After the server says that it gets too many requests. */
    val busy: Duration = 5.seconds,
  )

  // its own job, so a guide that was replaced stops asking for more.
  private val job = SupervisorJob(scope.coroutineContext[Job])
  private val scope = CoroutineScope(scope.coroutineContext + job)

  /** Search pages only as far as the viewer scrolls. Use the server if its index is cold or disabled. */
  internal var browseIndex: LiveSearchIndex? = null
  private var indexedPage: (suspend (Int, Int) -> LiveChannelPage)? = null
  private val opening: Int = minOf(opening, pageSize)
  internal var waits = Waits()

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

  /** The rows are those of the last visit, and the first answer takes their place. */
  private var showsSaved = false
  private val programs = HashMap<String, List<LiveProgram>>()

  /**
   * The schedule chunks each channel has. The views draw these and the
   * programs, so nothing leaves them before a new answer is in.
   */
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

  /** The schedule requests on their way. */
  private val requests = LinkedHashMap<Int, ScheduleRequest>()
  private var sent = 0

  /** How many requests in a row have failed with a channel in them. */
  private val tries = HashMap<String, Int>()

  /** The channels of failed requests, until their rest ends. */
  private val resting = HashSet<String>()
  private val rests = HashMap<Int, Job>()

  /** Set while no request can work: the server is away, or gets too many. */
  private var pause: Job? = null

  /** How many times in a row the server was away. */
  private var absences = 0

  /** Waits for the rows on screen to hold still. */
  private var settling: Job? = null
  private var pageFailures = 0
  private var pageRetry: Job? = null
  private var movesUp = false

  /** Favorites changed here, for a page that was already on its way. */
  private val changedFavorites = HashMap<String, Boolean>()

  /** Channels whose schedule is old. It stays on screen, and loads again. */
  private val isStale = HashSet<String>()

  /** A reload makes the answer to the one before it stale. */
  private var generation = 0

  /** What the guide before this one knew. A channel in both groups has its programs at once. */
  private var earlier: Earlier? = after?.let { last ->
    Earlier(HashMap(last.programs), last.loadedChunks.filterKeys { it !in last.isStale })
  }
  private var shown: Shown? = null

  // not the object itself, which the guide of the next letter can share.
  public val id: String = java.util.UUID.randomUUID().toString()

  /** What the viewer looks for, when these are not a group's channels but those of a search. */
  private var query: LiveQuery? = null
  public var isSearch: Boolean = false
    private set

  /** The search is only in the descriptions of the programs. */
  private var readsText = false

  /** The names that several of the channels found have. */
  private var sharedNames: Set<String> = emptySet()

  /** When the first program that was looked for starts, if nothing is on now. */
  public var opensAt: Instant? = null
    private set

  private val _hasLater = MutableStateFlow(false)

  /** The search found programs that start later than those in the rows. */
  public val hasLater: StateFlow<Boolean> = _hasLater.asStateFlow()

  /** When the list was last read from its start. */
  private var readAt = Instant.now()

  private class Earlier(val programs: Map<String, List<LiveProgram>>, val chunks: Map<String, Set<Int>>)

  private data class Shown(val rows: IntRange, val from: Instant)

  private class ScheduleRequest(
    /** Where the channels were in the list when it was sent. */
    val rows: List<Int>,
    var channels: List<LiveChannel>,
    val chunks: IntRange,
  ) {
    var job: Job? = null
  }

  /** A guide of what a search found. Its channels are here already, so only their schedules load. */
  internal constructor(
    found: LiveSearchResults,
    isWaiting: Boolean,
    source: LiveTVSource,
    scope: CoroutineScope,
    after: LiveGuideStore?,
  ) : this(group = LiveChannelGroup.All, source = source, scope = scope, after = after) {
    query = LiveQuery(found.term)
    isSearch = true
    add(found, isWaiting)
  }

  /** Takes what else the same search found, at the end. */
  internal fun add(results: LiveSearchResults, isWaiting: Boolean, now: Instant = Instant.now()) {
    val answer = results.rows(now)
    val found = answer.channels
    val known = earlier
    if (rows.rows.isEmpty()) {
      readsText = !results.hasNames
      opensAt = answer.opensAt
    }
    _hasLater.value = answer.hasLater
    sharedNames = results.sharedNames
    take(LiveChannelPage(found, total = taken + found.size), limit = found.size)
    next = taken
    earlier = if (rows.rows.isEmpty()) known else null
    if (rows.rows.isEmpty() && isWaiting) _phase.value = Phase.loading
    changed()
    loadNext()
  }

  /** A channel's name, with its country when a search found another of that name. */
  public fun title(of: LiveChannel): String = if (of.name in sharedNames) of.nameWithCountry else of.name

  /** Whether a program is what the viewer looks for. */
  public fun isMatch(program: LiveProgram): Boolean {
    val query = query ?: return false
    return listOfNotNull(program.name, program.episodeTitle, if (readsText) program.overview else null).any { query.fit(it) != null }
  }

  public fun channel(at: Int): LiveChannel? = if (at < 0) null else rows.rows.getOrNull(at)

  /** A playable channel in Search, with the current program from its merged guide row. */
  public fun searchHit(at: Int, now: Instant = Instant.now()): LiveSearchHit? {
    val channel = channel(at) ?: return null
    return LiveSearchHit(channel.copy(current = program(channel.id, now)))
  }

  /** Nearby search rows share one request. Stop asking for schedules when the list leaves. */
  public fun browse(at: Int?, now: Instant = Instant.now()) {
    if (at == null) return setAside()
    val start = at / scheduleBatch * scheduleBatch
    shown?.let { if (it.rows.first == start && LiveGuideTimeline.chunk(it.from) == LiveGuideTimeline.chunk(now)) return }
    show(start until start + scheduleBatch, now)
  }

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

  /**
   * Loads the first channels. Does nothing once they are there. Those of the
   * last visit show until the server answers.
   */
  public suspend fun start() {
    if (_total.value != null || pageRequests != 0) return
    readAt = Instant.now()
    _phase.value = Phase.loading
    changed()
    next = opening
    pageRequests = 1
    // side by side, so reading the file adds no wait.
    scope.launch { showSaved() }
    loadPage(0, limit = opening)
  }

  /** Puts the last visit's rows in the guide as if a reload was replacing them. */
  private suspend fun showSaved() {
    val mine = reading
    val saved = source.savedLiveChannels(group).filterNot { it.isIn(hidden) }
    if (saved.isEmpty()) return
    val page = named(LiveChannelPage(saved, total = 0, read = 0))
    // the server was faster.
    if (mine != reading || _total.value != null) return
    val now = Instant.now()
    val known = earlier
    take(page.copy(channels = page.channels.map { if (it.current?.isAiring(now) == false) it.copy(current = null) else it }), limit = 0)
    earlier = known
    isReloading = true
    showsSaved = true
    // what was on may have changed, so the server's word replaces it.
    isStale.addAll(programs.keys.filter { it !in loadedChunks })
    // a failed first request is tried again under these rows.
    listed = maxOf(listed, 1)
    if (pageRequests == 0) {
      next = taken
      retryPages()
    }
    loadNext()
  }

  /** Loads the group again and keeps the old rows until the new ones are as many. */
  public suspend fun reload() {
    // the rows of a search are nobody's list.
    if (isSearch) return relist()
    generation += 1
    indexedPage = null
    val mine = generation
    readAt = Instant.now()
    pageRetry?.cancel()
    pageRetry = null
    pageFailures = 0
    rests.values.forEach { it.cancel() }
    rests.clear()
    resting.clear()
    tries.clear()
    pause?.cancel()
    pause = null
    absences = 0
    askAgain()
    readAgain(0)
    incoming = LiveChannelMerger()
    isReloading = true
    showsSaved = false
    if (_total.value == null) {
      _phase.value = Phase.loading
      changed()
    }
    val size = step ?: pageSize
    // no other page until this one is in.
    pageRequests = requestLimit
    // the schedules on screen need not wait for the channels.
    loadNext()
    try {
      val answer = source.liveChannels(group, startIndex = 0, limit = size)
      val page = named(answer)
      if (mine != generation) return
      remember(answer)
      changedFavorites.clear()
      pageRequests = 0
      next = size
      take(page, limit = size)
      loadNext()
    } catch (error: Throwable) {
      val isCancelled = error is CancellationException
      if (mine == generation) {
        isReloading = false
        pageRequests = 0
        // the rows that are here stay. reading again adds only what they lack.
        if (_total.value != null) {
          retryPages()
        } else if (!isCancelled) {
          _phase.value = Phase.failed
          changed()
        }
      }
      if (isCancelled) throw error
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
    // the first answer is still on its way, and gets the new names when it lands.
    if (isReloading && !showsSaved) return reload()
    askAgain()
    // a page that waits for the one before it still has the old names.
    if (early.isNotEmpty()) readAgain(taken)
    loadNext()
  }

  /**
   * Loads the schedules that the rows on screen lack, then those near them,
   * for the whole length of the guide from its start. So a sideways scroll
   * never has to load.
   */
  // no wait for the scroll to rest: a finger that keeps moving would never
  // load a row. the request limit is what keeps a fling cheap.
  public fun show(rows: IntRange, from: Instant) {
    shown?.let {
      if (it.rows != rows) {
        if (it.rows.first != rows.first) movesUp = rows.first < it.rows.first
        // the wait for the rows to hold still starts over.
        settling?.cancel()
        settling = null
      }
    }
    shown = Shown(rows, from)
    loadNext()
  }

  /** The provider can have other channels by now. */
  internal fun isOld(after: Duration): Boolean =
    _total.value != null && java.time.Duration.between(readAt, Instant.now()).toMillis() >= after.inWholeMilliseconds

  /**
   * The guide left the screen and may come back. Its channels go on loading,
   * and no schedule does until it shows its rows again.
   */
  internal fun setAside() {
    shown = null
    movesUp = false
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

  /** Sends the most useful requests the limits allow. Each answer calls it again. */
  private fun loadNext() {
    val total = _total.value ?: return
    if (job.isCancelled) return
    if (pageRetry == null) loadPages(total)
    loadSchedules(total)
  }

  private fun loadPages(total: Int) {
    val isNearEnd = (shown?.let { it.rows.last + 1 } ?: 0) + hurry > total
    if (browseIndex != null && !isReloading && !isNearEnd) return
    val limit = if (step == null || browseIndex != null) 1 else if (isReloading || isNearEnd) requestLimit else 1
    while (pageRequests < limit && next < listed) {
      val start = next
      val size = step ?: pageSize
      next += size
      pageRequests += 1
      val mine = reading
      scope.launch { if (mine == reading) loadPage(start, limit = size) }
    }
  }

  private fun loadSchedules(total: Int) {
    val screen = screen(total)
    if (pause != null || screen.isEmpty()) return
    while (requests.size < requestLimit) {
      val batch = nextBatch(screen, total)
      if (batch.isEmpty()) return
      send(batch)
    }
    // every slot is taken. a row on screen that no request has gets one once the rows hold still.
    if (settling == null && passedRequest(screen) != null && lacksSchedules(screen)) {
      settling = later(waits.settle) {
        settling = null
        makeRoom()
      }
    }
  }

  private fun screen(total: Int): IntRange {
    val rows = shown?.rows ?: return IntRange.EMPTY
    return rows.first.coerceIn(0, total) until (rows.last + 1).coerceIn(0, total)
  }

  /**
   * One request's worth of channels without a schedule, the ones on screen
   * first. Empty while the list is far from a row that needs one, so a slow
   * scroll sends a full request now and then, and not a small one per row.
   */
  private fun nextBatch(screen: IntRange, total: Int): List<Pair<Int, LiveChannel>> {
    val end = screen.last + 1
    val below = (end until minOf(total, end + if (movesUp) behind else ahead)).toList()
    val above = (maxOf(0, screen.first - if (movesUp) ahead else behind) until screen.first).reversed().toList()
    val front = if (movesUp) above else below
    val back = if (movesUp) below else above
    val wanted = wanted()
    // a request is worth sending for a row less than half way to the end of what is loaded.
    val near = if (browseIndex == null) screen + front.take(ahead / 2) + back.take(behind / 2) else screen.toList()
    val lead = near.firstNotNullOfOrNull(wanted) ?: return emptyList()
    // channels that failed go on their own, in smaller requests each time,
    // so one bad channel cannot keep the others empty.
    val failed = tries[lead.id] ?: 0
    val most = maxOf(1, scheduleBatch shr minOf(failed, 6))
    val batch = ArrayList<Pair<Int, LiveChannel>>()
    for (row in screen + front + back) {
      if (batch.size >= most) break
      val channel = wanted(row) ?: continue
      if ((tries[channel.id] ?: 0) == failed) batch.add(row to channel)
    }
    return batch
  }

  /** Gives a row's channel when it lacks its schedule and can be asked for now. */
  private fun wanted(): (Int) -> LiveChannel? {
    val asked = requests.values.flatMapTo(HashSet()) { request -> request.channels.map { it.id } }
    return { row ->
      channel(at = row)?.takeIf { it.id !in asked && it.id !in resting && missing(it.id).isNotEmpty() }
    }
  }

  private fun lacksSchedules(rows: IntRange): Boolean {
    val wanted = wanted()
    return rows.any { wanted(it) != null }
  }

  /** The chunks of the guide that a channel lacks. */
  private fun missing(channelID: String): List<Int> {
    val from = shown?.from ?: return emptyList()
    val end = if (browseIndex == null) from.plusSeconds(LiveGuideTimeline.length.toLong()) else from
    val chunks = LiveGuideTimeline.chunks(from = from, to = end)
    if (channelID in isStale) return chunks.toList()
    return chunks.filter { loadedChunks[channelID]?.contains(it) != true }
  }

  private fun send(batch: List<Pair<Int, LiveChannel>>) {
    // one request, from the first chunk that one of them lacks to the last.
    val chunks = batch.flatMap { missing(it.second.id) }
    if (chunks.isEmpty()) return
    sent += 1
    val id = sent
    val request = ScheduleRequest(batch.map { it.first }, batch.map { it.second }, chunks.min()..chunks.max())
    requests[id] = request
    request.job = scope.launch { loadSchedule(id) }
  }

  /** The request with all its rows off the screen and farthest from it. */
  private fun passedRequest(screen: IntRange): Int? {
    fun distance(row: Int) = if (row in screen) 0 else maxOf(screen.first - row, row - screen.last)
    val far = requests.entries.map { entry -> entry.key to (entry.value.rows.minOfOrNull(::distance) ?: 0) }.maxByOrNull { it.second }
    return far?.takeIf { it.second > 0 }?.first
  }

  /** Cancels a passed request, so that the rows on screen get its slot. */
  private fun makeRoom() {
    val total = _total.value ?: return
    if (pause != null || requests.size < requestLimit) return
    val screen = screen(total)
    if (!lacksSchedules(screen)) return
    val passed = passedRequest(screen) ?: return
    requests.remove(passed)?.job?.cancel()
  }

  /** What is on screen stays there, and loads again. */
  private fun askAgain() {
    requests.values.forEach { it.job?.cancel() }
    requests.clear()
    isStale.clear()
    isStale.addAll(programs.keys)
    isStale.addAll(loadedChunks.keys)
    earlier = null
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
    try {
      if (start == 0) indexedPage = browseIndex?.channelPages()
      val first = indexedPage?.invoke(start, limit) ?: source.liveChannels(group, startIndex = start, limit = limit)
      val answer = named(first)
      if (mine != reading) return
      if (start == 0 && indexedPage == null) remember(first)
      pageRequests -= 1
      pageFailures = 0
      early[start] = answer to limit
      while (true) {
        val (page, size) = early.remove(taken) ?: break
        take(page, limit = size)
      }
      loadNext()
    } catch (cancel: CancellationException) {
      // a later start() must be able to ask again, and saved rows ask on their own.
      if (mine == reading) {
        if (_total.value == null) {
          pageRequests -= 1
        } else {
          readAgain(taken)
          retryPages()
        }
      }
      throw cancel
    } catch (error: Throwable) {
      if (mine != reading) return
      if (_total.value == null) {
        pageRequests -= 1
        _phase.value = Phase.failed
        changed()
      } else {
        readAgain(taken)
        retryPages()
      }
    }
  }

  /** Keeps the first screen for the next launch, as the server listed it. */
  private fun remember(page: LiveChannelPage) {
    scope.launch { source.saveLiveChannels(page.channels.take(opening), group) }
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
      val old = earlier?.chunks?.get(id)
      if (old != null && id !in loadedChunks) {
        loadedChunks[id] = old
        programs[id] = earlier?.programs?.get(id).orEmpty()
      }
      if (current == null) continue
      // a row with a schedule keeps it until the new one is in.
      val isUnloaded = id !in loadedChunks
      if (programs[id].isNullOrEmpty() || (isUnloaded && id in isStale)) {
        programs[id] = listOf(current.on(id))
        if (isUnloaded) isStale.remove(id)
      }
      // the first copy with guide data: what was asked of the ones before it had no answer.
      val before = if (isReloading) rows.row(channel.identity)?.scheduleID else null
      if (id != channel.id && list.rows[place].scheduleID == channel.id && before != channel.id) {
        isStale.add(id)
        requests.values.forEach { request -> request.channels = request.channels.filterNot { it.id == id && it.scheduleID != channel.id } }
      }
    }
    val isDone = taken >= listed
    if (isDone) earlier = null
    val known = _total.value
    if (known != null && isReloading && !isDone && list.rows.size < known) {
      changed()
    } else {
      rows = list
      if (isReloading) incoming = LiveChannelMerger()
      isReloading = false
      showsSaved = false
      _total.value = if (rows.rows.isEmpty() || isDone) rows.rows.size else rows.rows.size + waitingRows
      _phase.value = if (rows.rows.isEmpty() && !isDone) Phase.loading else Phase.loaded
      changed()
    }
  }

  private suspend fun loadSchedule(id: Int) {
    val asked = requests[id] ?: return
    val from = LiveGuideTimeline.interval(ofChunk = asked.chunks.first).start
    val to = LiveGuideTimeline.interval(ofChunk = asked.chunks.last).end
    val answer = try {
      Result.success(source.liveProgramsFor(asked.channels, from = from, to = to))
    } catch (cancel: CancellationException) {
      requests.remove(id)
      throw cancel
    } catch (error: Throwable) {
      Result.failure(error)
    }
    // a cancelled request is gone, so neither its answer nor its error counts.
    val request = requests.remove(id) ?: return
    answer.fold(
      onSuccess = {
        absences = 0
        keep(it, request)
      },
      onFailure = { rest(request, id, it) },
    )
    loadNext()
  }

  /** Puts an answer in the rows. */
  private fun keep(found: List<LiveProgram>, request: ScheduleRequest) {
    val byChannel = found.groupBy { it.channelID }
    for (channel in request.channels) {
      val new = byChannel[channel.id].orEmpty()
      // what is old, or from the other source, makes room.
      val isOld = isStale.remove(channel.id)
      val isListed = new.firstOrNull()?.isListed
      val old = if (isOld) emptyList() else programs[channel.id].orEmpty().filter { isListed == null || it.isListed == isListed }
      // a program that crosses two chunks can come twice. the new copy
      // wins, since the one from the channel list has no description.
      programs[channel.id] = (new + old).distinctBy { it.id }.sortedBy { it.start }
      loadedChunks[channel.id] = (if (isOld) emptySet() else loadedChunks[channel.id].orEmpty()) + request.chunks
      tries.remove(channel.id)
    }
    changed()
  }

  /** Leaves the channels of a failed request alone for a while. Everything else goes on. */
  private fun rest(request: ScheduleRequest, id: Int, error: Throwable) {
    // no fault of these channels, and any other request would get the same.
    val wait = if (isBusy(error)) waits.busy else if (isAway(error)) wait(after = absences + 1) else null
    if (wait != null) {
      if (pause != null) return
      absences += 1
      pause = later(wait) { pause = null }
      return
    }
    val ids = request.channels.map { it.id }
    ids.forEach { tries[it] = (tries[it] ?: 0) + 1 }
    resting.addAll(ids)
    rests[id] = later(wait(after = ids.maxOfOrNull { tries[it] ?: 1 } ?: 1)) {
      resting.removeAll(ids.toSet())
      rests.remove(id)
    }
  }

  private fun isBusy(error: Throwable) = (error as? InvalidStatusException)?.status == 429

  /** The request never got to the server. A timeout can be the request's own fault: it was too large. */
  private fun isAway(error: Throwable): Boolean = when (error) {
    is InvalidStatusException -> error.status == 502 || error.status == 503
    is TimeoutException, is SocketTimeoutException -> false
    is SecureConnectionException, is IOException -> true
    is ApiClientException -> error.cause is IOException && error.cause !is SocketTimeoutException
    else -> false
  }

  private fun retryPages() {
    if (pageRetry != null) return
    pageFailures += 1
    pageRetry = later(wait(after = pageFailures)) { pageRetry = null }
  }

  /**
   * Longer each time, so a server in trouble is not asked in a loop, and
   * uneven, so failed requests do not all come back at once.
   */
  private fun wait(after: Int): Duration = waits.rests[minOf(after, waits.rests.size) - 1] * Random.nextDouble(0.8, 1.2)

  /** Waits, does [then], and loads again. */
  private fun later(wait: Duration, then: () -> Unit): Job = scope.launch {
    delay(wait)
    then()
    loadNext()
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
    internal const val scheduleBatch: Int = 40

    /** Rows to load schedules for beyond the ones on screen, the way the list moves. */
    internal const val ahead: Int = 160
    internal const val behind: Int = 40

    /**
     * Requests at one time. The next one goes to the rows on screen by then,
     * so a fling does not leave a queue of rows it only passed.
     */
    private const val requestLimit = 3
  }
}
