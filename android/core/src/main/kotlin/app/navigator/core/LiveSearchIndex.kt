package app.navigator.core

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// parity: search.live-tv
/**
 * Something on live TV that fits a search: a channel by its name, or a
 * program and the channel it is on.
 */
public data class LiveSearchHit(
  /** With what is on it now, when that is known. */
  val channel: LiveChannel,
  /** The program that fits. Null when the channel's name does. */
  val program: LiveProgram? = null,
  /** The program is not on yet. */
  val isLater: Boolean = false,
  /** The channel is called what the viewer typed: "vorn" is VORN and VORN2. */
  internal val isNamesake: Boolean = false,
  /** Only the program's description has the search in it. */
  internal val isMention: Boolean = false,
  /** Only the episode's title has the search in it. */
  internal val isEpisode: Boolean = false,
  /** The two sides that the program names, or the feed of one event. */
  internal val matchup: LiveMatchup? = null,
  /** The same for what is on a channel that fits by its name. */
  internal val airs: LiveMatchup? = null,
) {
  /** The row of a game: it opens the best of its channels. */
  internal fun showing(game: LiveGame, isMention: Boolean): LiveSearchHit {
    val best = game.channels[0]
    // the channel's own program, since its end can be another one.
    val own = if (isLater) null else best.current
    return copy(channel = best.copy(game = game), program = if (program == null) null else own ?: program, isMention = isMention)
  }

  /** Every channel of this row. */
  public val channels: List<LiveChannel> get() = channel.game?.channels ?: listOf(channel)

  public val id: String
    get() {
      // a game keeps its row when a better channel for it comes in.
      val game = channel.game
      if (game != null && matchup != null) return "game:${matchup.key}:${(if (isLater) program?.start else game.day) ?: ""}"
      return program?.let { "${channel.identity}:${it.start.epochSecond}" } ?: channel.identity
    }

  /** What the program is called, with the words that fit: "Hillcrest", and "Hillcrest: The Contest" for "contest". */
  // many guides call every game "NBA Basketball" and have the teams in the episode's title.
  public val title: String?
    get() = channel.game?.title ?: program?.let { if (isEpisode) listOfNotNull(it.name, it.episodeTitle).joinToString(": ") else it.name }

  /** The search is in its name, and not only in the middle of a word or spread over two teams. */
  internal fun isCalled(query: LiveQuery?): Boolean = query == null || query.fit(title ?: channel.serverName) != null ||
    (channel.game == null && program != null) || query.fit(channel.name) != null || hasTeam(query)

  /** A game of the team that the viewer typed. */
  internal fun isGame(of: LiveQuery?): Boolean = of != null && hasTeam(of)

  private fun hasTeam(query: LiveQuery): Boolean = channel.game?.hasTeam(query) == true

  /** The search is a whole word of a side's name, and not only its start. */
  // "spurs" is Tottenham too, and its game can have only the club's name.
  internal fun hasWholeTeam(query: LiveQuery): Boolean =
    channel.game?.sides.orEmpty().any { side -> query.isWhole(side.name) || side.team?.let { query.isWhole(it.name) || it in query.teams } == true }

  /** The same for all that it is called. */
  internal fun isWhole(query: LiveQuery): Boolean = query.isWhole(title ?: channel.serverName) || query.isWhole(channel.serverName) || hasWholeTeam(query)

  /** The channel says that it shows nothing: "No Game Today". */
  public val isIdle: Boolean
    get() = program == null && matchup == null && (LiveEventName.isFree(channel.current?.name ?: channel.serverName) || notice != null)

  /** What is on is only a note about a later game: "Next Game: Pistons @ Warriors on 2026-12-30 at 10:00PM EST". */
  internal val notice: String? get() = (program ?: channel.current)?.let { LiveEventName.notice(it.name) }

  /** The channel of a note, as a feed for the game that the note names. */
  internal val asFeed: LiveSearchHit get() = LiveSearchHit(channel, isMention = isMention, matchup = matchup)
}

/** What a search finds on live TV, the best first in each part. */
public data class LiveSearchResults(
  val term: String = "",
  /** Channels with the search in their name. */
  val channels: List<LiveSearchHit> = emptyList(),
  /** Programs that are on now, on other channels than those. */
  val airing: List<LiveSearchHit> = emptyList(),
  /** Programs of later today and of tomorrow. */
  val later: List<LiveSearchHit> = emptyList(),
  /** A game of the team whose whole name the viewer typed: "florida gators". A name of one word can be a film's: "heat". */
  val hasTeamGame: Boolean = false,
  /** The games that a provider's feed says are over, so another showing of one is a replay. */
  internal val overGames: Set<String> = emptySet(),
  /** Where the viewer is, since channels from there come first. */
  internal val home: Locale = Locale.getDefault(),
  /** Every row by its score. The screen draws again and again, so this is made once, with the games. */
  internal val ranking: Ranking? = null,
) {
  public val count: Int get() = channels.size + airing.size + later.size
  public val isEmpty: Boolean get() = count == 0

  /** Something has the search in its name, and not only in its description. */
  public val hasNames: Boolean get() = channels.isNotEmpty() || airing.any { !it.isMention } || later.any { !it.isMention }

  /** The names that more than one channel here has: ten countries have a VORN, with one logo. */
  public val sharedNames: Set<String>
    get() = (channels + airing + later).map { it.channel }.groupBy { it.name }
      .filterValues { owners -> owners.map { it.identity }.toSet().size > 1 }.keys

  /** Something that fits is on now. A film with this name waits under it, and leads when there is only a later program. */
  public val isOnNow: Boolean get() = channels.any { !it.isIdle } || airing.any { !it.isMention }

  /** The viewer typed what a program is called, and not a channel, so the programs come before the channels. */
  public val startsWithPrograms: Boolean
    get() = channels.none { it.isNamesake && !it.isIdle } && airing.any { !it.isMention }

  /** The few rows beside the titles, the best score first. */
  // a viewer who looks for a team wants its next game, and not the one that a guide happens to describe better.
  // `besides` has its games in a part of their own, and then their replays would fill these rows.
  public fun best(count: Int, now: Instant = Instant.now(), besides: SportsLeague? = null): List<LiveSearchHit> {
    val query = LiveQuery(term)
    val whole = ranking ?: ranked(now)
    val ranking = if (besides == null) whole else whole.copy(hits = whole.hits.filter { hit -> hit.channel.game?.matchup?.let(besides::has) != true })
    val rows = ranking.hits.take(count).toMutableList()
    if (rows.isEmpty()) return rows
    // a team's game has a place, or three shows with "magic" in their names hide it. three letters can be the start of anything.
    fun isGame(hit: LiveSearchHit) = hit.program != null && hit.isGame(query)
    if ((ranking.isTeam || term.length > 3) && rows.none(::isGame)) ranking.hits.firstOrNull(::isGame)?.let { rows[rows.lastIndex] = it }
    // and its next one too: "stars" is a cricket team tonight and a hockey team tomorrow.
    if (ranking.isTeam && !isGame(rows.last())) {
      ranking.hits.firstOrNull { it.isLater && isGame(it) && it.channel.game?.isLive == true }?.takeIf { game -> rows.none { it.id == game.id } }?.let { rows[rows.lastIndex] = it }
    }
    // the score says which games are here, and the clock in which order: today's after tomorrow's reads as a mistake.
    val places = rows.indices.filter { rows[it].isLater && isGame(rows[it]) && rows[it].id !in ranking.repeats }
    val games = places.map { rows[it] }.sortedBy { it.program?.start ?: now }
    places.zip(games).forEach { (place, game) -> rows[place] = game }
    return rows
  }

  internal fun ranked(now: Instant): Ranking {
    val score = LiveSearchScore(this, LiveQuery(term), now)
    val hasNames = hasNames
    // a word in a description is no answer to a search for a film, so it waits in the filter unless there is nothing else.
    val hits = channels + (airing + later).filter { it.isMention != hasNames }
    // one show can be on many stations, and one game again at night. each has one row before any has two.
    val names = HashSet<Any>()
    val repeats = HashSet<String>()
    val ranked = hits.map { it to score.points(it) }.sortedByDescending { it.second }.map { (hit, points) ->
      val name = if (hit.program == null && hit.channel.game == null) null else hit.channel.game?.matchup?.key ?: hit.title?.let { title -> LiveQuery.words(title).map { it.toList() } }
      if (name == null || names.add(name)) return@map hit to points
      repeats.add(hit.id)
      hit to points - LiveSearchScore.AGAIN
    }.sortedByDescending { it.second }.map { it.first }
    return Ranking(ranked, repeats, score.isTeam)
  }

  public data class Ranking internal constructor(
    internal val hits: List<LiveSearchHit>,
    /** The rows whose show or game a better one has already. */
    internal val repeats: Set<String>,
    internal val isTeam: Boolean,
  )

  /** The later programs by the clock, those with the search only in their description last. */
  public val timetable: List<LiveSearchHit>
    get() = later.sortedWith(compareBy<LiveSearchHit> { it.isMention }.thenBy { it.program?.start ?: Instant.MIN })

  /** What a guide shows of a search. */
  internal data class GuideRows(
    val channels: List<LiveChannel>,
    /** When the guide starts, if nothing fits now. */
    val opensAt: Instant?,
    /** Programs start later than the first screen shows. */
    val hasLater: Boolean,
  )

  /**
   * The channels whose name fits, and those with a program that fits in the
   * part of the guide a phone shows: from now, or from the first time that
   * something fits.
   */
  // a row whose program is hours to the right looks like a mistake. a word in a description counts only when no name has it.
  internal fun rows(now: Instant): GuideRows {
    val hasNames = hasNames
    val first = channels + airing.filter { it.isMention != hasNames }
    val next = later.filter { it.isMention != hasNames }.sortedBy { it.program?.start ?: now }
    val opensAt = if (first.isEmpty()) next.firstOrNull()?.program?.start else null
    val end = (opensAt ?: LiveGuideTimeline.start(now)).plusSeconds(45 * 60)
    val near = next.takeWhile { (it.program?.start ?: now) < end }
    return GuideRows(LiveChannelMerger((first + near).map { it.channel }).rows.toList(), opensAt, hasLater = near.size < next.size)
  }

  /**
   * These and what the others have more, at the end of each part, so that
   * nothing moves under the viewer's finger.
   */
  internal fun adding(more: LiveSearchResults): LiveSearchResults {
    fun joined(old: List<LiveSearchHit>, new: List<LiveSearchHit>, besides: Set<String> = emptySet()): List<LiveSearchHit> {
      val known = old.map { it.id }.toSet()
      return (old + new.filter { it.id !in known && it.channel.identity !in besides }).take(maxOf(limit, old.size))
    }
    val all = joined(channels, more.channels)
    return copy(
      ranking = null,
      channels = all,
      airing = joined(airing, more.airing, besides = all.map { it.channel.identity }.toSet()),
      later = joined(later, more.later),
    ).withoutOwnShows()
  }

  /** Without the coming shows of a channel that is called what the viewer typed. */
  // "mp31" is one channel, and its "MP31 Midday" tomorrow is no other answer. a game tonight is one.
  internal fun withoutOwnShows(): LiveSearchResults {
    val known = channels.filter { it.isNamesake && !it.isIdle }.map { it.channel.identity }.toSet()
    return copy(later = later.filter { it.channel.identity !in known || it.matchup != null })
  }

  internal companion object {
    const val limit = 60

    /** The channels with a game of the team that the viewer typed. One game can be on fifty. */
    const val gameLimit = 120

    /** The channels whose program is asked for when the index does not know it yet: the rows, and the start of the full list. */
    const val scheduleLimit = 20
  }
}

/**
 * Every channel of the server and what is on until the end of tomorrow, on
 * this device, so a search answers at each key.
 */
// a server needs seconds to search thirty thousand channels, and most have no search for programs at all.
// swift makes this an actor. here `lock` guards the state, and no network call holds it.
public class LiveSearchIndex internal constructor(
  private val source: LiveTVSource,
  /** Where it stays between launches, without an extension. */
  private val file: File?,
  private val network: () -> Network,
  /** The app build, since another one can read the names better. */
  private val build: String,
  private val ages: Ages,
  private val rests: List<Duration> = listOf(2.seconds, 6.seconds, 15.seconds),
  private val pageSize: Int = LiveSearchIndex.pageSize,
  private val home: Locale = Locale.getDefault(),
) {
  public constructor(source: LiveTVSource, file: File? = null, build: String = "", network: () -> Network = { Network.free }) :
    this(source, file, network, build, Ages())

  /** What the network is good for now. All of it is about 15 MB for the largest providers. */
  public enum class Network {
    /** Low data use. */
    nothing,

    /** Cellular or a hotspot: only for a viewer who searches. */
    metered,
    free,
  }

  /** How often each part loads again, in seconds. */
  internal data class Ages(val channels: Long = 24 * 3600, val programs: Long = 6 * 3600)

  private val lock = Mutex()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  private var list = LiveChannelList()

  /** A newer list while it loads. The old one answers until it is whole. */
  private var incoming: LiveChannelList? = null

  /** What is on, by a channel's identity. */
  private var book = LiveProgramBook()

  /** When all the programs were read. */
  private var bookDate: Instant? = null

  /** The channels whose programs are in the chosen guide and not in `book`. */
  private var held: Map<String, EPGListing>? = null

  /** The ones that were when the book was read. */
  private var skipped: Set<String> = emptySet()
  private var loading: Job? = null
  private var filling: Job? = null
  private var restsUntil: Instant = Instant.MIN
  private var isOpen = false

  @Volatile private var isClosed = false
  private val listeners = HashSet<Channel<Unit>>()

  /** The games that names were found to have, and the names without one. */
  private val matchups = HashMap<String, LiveMatchup?>()

  /** It has every channel, so what it does not find is not there. */
  public suspend fun isComplete(): Boolean = lock.withLock { list.isWhole }

  /** The list or the guide is still loading. */
  internal suspend fun isFilling(): Boolean = lock.withLock { filling != null && bookDate == null }

  /** It knows what is on. */
  internal suspend fun hasPrograms(): Boolean = lock.withLock { bookDate != null }

  /** A complete All list is replaced on refresh, so page offsets stay valid for this visit. */
  internal suspend fun channelPages(): (suspend (Int, Int) -> LiveChannelPage)? {
    val channels = lock.withLock { if (list.isWhole) list.channels else return null }
    return { start, limit ->
      withContext(Dispatchers.Default) {
        val now = Instant.now()
        val page = channels.subList(minOf(start, channels.size), minOf(start + limit, channels.size))
        lock.withLock {
          LiveChannelPage(page.map { channel ->
            book.airing(channel.identity, now)?.let { channel.copy(current = it.on(channel.id)) } ?: channel
          }, total = channels.size)
        }
      }
    }
  }

  // MARK: Life

  /**
   * Reads the saved index and brings it up to date. Goes on after it returns.
   * `forSearch` is for a viewer who is about to search; without it only what
   * is old loads, and nothing stays in memory.
   */
  public suspend fun prepare(forSearch: Boolean, now: Instant = Instant.now()) {
    lock.withLock {
      if (isClosed) return
      if (forSearch) isOpen = true else if (isFresh(now)) return
    }
    load()
    lock.withLock {
      if (filling != null || now < restsUntil || isClosed) return
      val network = network()
      if (network != Network.free && !(network == Network.metered && forSearch)) return
      val firstGuide = bookDate == null
      filling = scope.launch {
        try {
          // a full disk or an odd file must not take the app down.
          runCatchingCancellable { fill(now) }
        } finally {
          if (isActive) {
            lock.withLock {
              filling = null
              // it is on disk now.
              if (!isOpen && file != null) {
                list = LiveChannelList()
                book = LiveProgramBook()
                bookDate = null
                held = null
                loading = null
              }
            }
            // A sports search can now distinguish an empty guide from one still loading.
            if (firstGuide) tell()
          }
        }
      }
    }
  }

  /** Ends the work and forgets everything, for a sign-out. */
  public suspend fun close() {
    val jobs = lock.withLock {
      isClosed = true
      listOfNotNull(filling, loading)
    }
    jobs.forEach { it.cancelAndJoin() }
    lock.withLock {
      list = LiveChannelList()
      incoming = null
      book = LiveProgramBook()
      bookDate = null
      held = null
      deleteFiles()
    }
    synchronized(listeners) {
      listeners.forEach { it.close() }
      listeners.clear()
    }
  }

  /** The names or the guide's source changed. */
  public suspend fun relist() {
    lock.withLock { held = null }
    tell()
  }

  /** Says when a search can find more than before. Cancel the channel to stop. */
  internal fun changes(): ReceiveChannel<Unit> {
    val channel = Channel<Unit>(Channel.CONFLATED)
    synchronized(listeners) { listeners.add(channel) }
    return channel
  }

  internal fun forget(channel: ReceiveChannel<Unit>) {
    synchronized(listeners) { listeners.removeAll { it === channel } }
  }

  private fun tell() {
    synchronized(listeners) { listeners.forEach { it.trySend(Unit) } }
  }

  /** For the tests. */
  internal suspend fun waitForFill() {
    lock.withLock { filling }?.join()
  }

  // MARK: Files

  private val listFile: File? get() = file?.let { File("${it.path}.channels") }
  private val bookFile: File? get() = file?.let { File("${it.path}.tsv") }

  private fun deleteFiles() {
    val base = file ?: return
    for (extension in listOf("channels", "channels.part", "txt", "tsv", "tsv.part", "part")) File("${base.path}.$extension").delete()
  }

  private fun isFresh(now: Instant): Boolean {
    val list = listFile?.lastModified()?.takeIf { it > 0 } ?: return false
    val book = bookFile?.lastModified()?.takeIf { it > 0 } ?: return false
    return now.epochSecond - list / 1000 < ages.channels && now.epochSecond - book / 1000 < ages.programs
  }

  private suspend fun load() {
    val job = lock.withLock {
      loading ?: scope.launch(Dispatchers.IO) {
        val base = file ?: return@launch
        // the page opens it, and the first letter waits for it.
        val written = async { LiveProgramBook.open(base) }
        val saved = LiveChannelList.open(File("${base.path}.channels"), reader)
        val programs = written.await()
        if (saved == null) return@launch
        lock.withLock {
          if (isClosed || list.channels.isNotEmpty()) return@withLock
          list = saved
          if (programs == null) return@withLock
          book = programs
          bookDate = bookFile?.lastModified()?.takeIf { it > 0 }?.let(Instant::ofEpochMilli)
        }
      }.also { loading = it }
    }
    job.join()
  }

  /** What was read from the names is only good for the app and the region that read them. */
  private val reader: String get() = "1 $build ${Locale.getDefault().country}"

  private suspend fun save(programs: Boolean): Unit = withContext(Dispatchers.IO) {
    val base = file ?: return@withContext
    if (isClosed) return@withContext
    val copy = lock.withLock {
      if (programs) runCatching { book.save(base) }.getOrNull()?.let { book = it }
      list.copy()
    }
    runCatching { copy.save(File("${base.path}.channels"), reader) }
    // a sign-out came in between.
    if (isClosed) deleteFiles()
  }

  // MARK: Filling

  private suspend fun fill(now: Instant) {
    val (isFirst, date) = lock.withLock { !list.isWhole to list.date }
    // the guide of a day runs out long before the list does.
    if (!isFirst) readPrograms(now)
    if (isFirst || now.epochSecond - date.epochSecond >= ages.channels) {
      if (!readList(tells = isFirst)) {
        lock.withLock { restsUntil = Instant.now().plusSeconds(60) }
        return
      }
    }
    readPrograms(now)
  }

  /** Reads the server's list to its end. False when it had to stop. */
  private suspend fun readList(tells: Boolean): Boolean {
    try {
      // a server can give less than it is asked for, so the first answer says how long a page is.
      var next = lock.withLock {
        if (list.isWhole) incoming = LiveChannelList()
        (incoming ?: list).read
      }
      val first = page(next, pageSize, whole = false) ?: return false
      take(first)
      var listed = first.total
      var step = maxOf(1, minOf(first.read, pageSize))
      if (first.read == 0) listed = next
      next += first.read
      var pages = 1
      while (next < listed) {
        // side by side, and added in the server's order.
        val starts = (0 until requestLimit).map { next + it * step }.filter { it < listed }
        val size = step
        val answers = coroutineScope { starts.map { start -> async { page(start, size, whole = true) } }.awaitAll() }
        for ((start, page) in starts.zip(answers)) {
          if (page == null) {
            keepPart()
            return false
          }
          take(page)
          next = start + page.read
          // some servers count only a page ahead.
          listed = if (page.read < size) next else maxOf(page.total, next)
          if (page.read < size) break
        }
        step = size
        pages += starts.size
        if (tells) tell()
        // half of a first list is better than none at the next launch.
        if (pages % 16 < starts.size && lock.withLock { incoming == null }) save(programs = false)
        currentCoroutineContext().ensureActive()
      }
      lock.withLock {
        val whole = incoming
        if (whole != null) {
          whole.finish()
          list = whole
        } else {
          list.finish()
        }
        held = null
      }
      save(programs = false)
      tell()
      return true
    } finally {
      if (currentCoroutineContext().isActive) lock.withLock { incoming = null }
    }
  }

  private suspend fun keepPart() {
    if (lock.withLock { incoming == null }) save(programs = false)
  }

  /** Some of the list. `whole` asks again until all of it is there. Null when the server does not answer. */
  private suspend fun page(start: Int, count: Int, whole: Boolean): LiveChannelPage? {
    val channels = ArrayList<LiveChannel>()
    var total = 0
    var read = 0
    for (wait in listOf(Duration.ZERO) + rests) {
      delay(wait)
      try {
        do {
          val answer = source.liveChannels(LiveChannelGroup.All, startIndex = start + read, limit = count - read)
          channels.addAll(answer.channels)
          total = answer.total
          read += answer.read
          if (answer.read == 0) break
        } while (whole && read < count && start + read < total)
        return LiveChannelPage(channels, total = total, read = read)
      } catch (error: Throwable) {
        // the client's own timeout is a cancellation too.
        currentCoroutineContext().ensureActive()
      }
    }
    return null
  }

  private suspend fun take(page: LiveChannelPage) {
    lock.withLock {
      for (channel in page.channels) {
        // a program from the list stands in until the channel's schedule is here.
        val current = channel.current ?: continue
        if (channel.identity !in book.places) book.put(listOf(current), channel.identity)
      }
      (incoming ?: list).append(page)
    }
  }

  /** Reads the next day of every channel that has a guide. */
  private suspend fun readPrograms(now: Instant) {
    val held = heldChannels()
    val wanted = lock.withLock {
      // the viewer went back to the server's guide, and the book has holes where the other one was.
      if (skipped.any { it !in held }) bookDate = null
      val date = bookDate
      if (date != null && now.epochSecond - date.epochSecond < ages.programs) return
      list.schedules().filter { it.identity !in held }
    }
    val waiting = ArrayDeque(wanted.chunked(scheduleBatch))
    val done = HashSet<String>()
    var failures = 0
    coroutineScope {
      repeat(requestLimit) {
        launch {
          while (true) {
            // a server in trouble is left alone.
            val batch = synchronized(waiting) { if (failures < 3) waiting.removeFirstOrNull() else null } ?: break
            val programs = try {
              source.livePrograms(batch.map { it.channelID }, from = now, to = end(now))
            } catch (error: Throwable) {
              currentCoroutineContext().ensureActive()
              null
            }
            if (programs == null) {
              synchronized(waiting) {
                failures += 1
                waiting.addLast(batch)
              }
              continue
            }
            val found = programs.groupBy { it.channelID }
            lock.withLock {
              for (schedule in batch) {
                // no answer for it leaves what the list said is on.
                found[schedule.channelID]?.let { book.put(it, schedule.identity) }
                done.add(schedule.identity)
              }
            }
            tell()
          }
        }
      }
    }
    currentCoroutineContext().ensureActive()
    if (isClosed || waiting.isNotEmpty()) {
      // the programs from before stay, and the next search asks again.
      lock.withLock { restsUntil = Instant.now().plusSeconds(60) }
      return
    }
    lock.withLock {
      book.keep(done)
      bookDate = Instant.now()
      skipped = held.keys.toSet()
    }
    save(programs = true)
  }

  private suspend fun heldChannels(): Map<String, EPGListing> {
    val identities = lock.withLock {
      held?.let { return it }
      list.identities.toList()
    }
    val text = (source as? LiveListings)?.guideText ?: return emptyMap()
    val found = text.held(identities)
    lock.withLock { held = found }
    return found
  }

  // MARK: Search

  /** What this device knows, at once. */
  internal suspend fun search(term: String, hidden: Set<String>, favorites: Set<String>, now: Instant = Instant.now()): LiveSearchResults =
    withContext(Dispatchers.Default) {
      val query = LiveQuery(term) ?: return@withContext LiveSearchResults(term = term)
      val held = heldChannels()
      var programs = programs(query, held, now)
      // a guide can call the florida gators only "Florida". their games count, and not each show about florida.
      val year = now.atZone(ZoneId.systemDefault()).year
      for ((team, shorter) in query.shorter()) {
        val games = programs(shorter, held, now).filter { it.rank != LiveProgramBook.Match.Rank.overview && matchup(it.program, year)?.has(team) == true }
        // the same program can have the long name in its description, and here it is found by its own name.
        val known = games.map { it.key to it.program.id }.toSet()
        programs = programs.filter { (it.key to it.program.id) !in known } + games
      }
      val picks = lock.withLock { pick(query, term, list, programs, hidden, favorites, now) }
      named(picks, term, now)
    }

  /** The programs that fit, from the server's guide and from the chosen ones. */
  private suspend fun programs(query: LiveQuery, held: Map<String, EPGListing>, now: Instant): List<LiveProgramBook.Match> {
    val until = end(now)
    val programs = lock.withLock { book.search(query, book.places.keys.toList(), now = now, until = until) }
    val text = (source as? LiveListings)?.guideText
    if (held.isEmpty() || text == null) return programs
    val owners = held.keys.groupBy { held[it]?.id.orEmpty() }
    val listed = text.matches(query, held.values.distinct(), now = now, until = until)
    return programs.filter { it.key !in held } + listed.flatMap { match -> owners[match.key].orEmpty().map { match.copy(key = it) } }
  }

  /** The same for what a server found by itself. */
  internal suspend fun results(
    term: String,
    channels: List<LiveChannel>,
    programs: List<LiveProgram>,
    hidden: Set<String>,
    favorites: Set<String>,
    now: Instant = Instant.now(),
  ): LiveSearchResults = withContext(Dispatchers.Default) {
    val query = LiveQuery(term) ?: return@withContext LiveSearchResults(term = term)
    val until = end(now)
    // the programs only have the ID of their channel.
    val ids = programs.map { it.channelID }.toSet()
    val owners = if (ids.isEmpty()) emptyList() else lock.withLock { list.channels.filter { it.id in ids } }
    val found = LiveChannelList()
    found.append(LiveChannelPage(channels + owners, total = 0))
    val identities = owners.associate { it.id to it.identity }
    val own = LiveProgramBook()
    for ((channel, shows) in programs.groupBy { it.channelID }) identities[channel]?.let { own.put(shows, it) }
    val matches = own.matches(query, own.places.keys, now = now, until = until)
    val answered = channels.map { it.id }.toSet()
    named(pick(query, term, found, matches, hidden, favorites, now, answered), term, now)
  }

  // parity: search.leagues
  /** Games through tomorrow, with one hit per channel. A null league includes all sports. */
  internal suspend fun games(league: SportsLeague?, hidden: Set<String>, favorites: Set<String>, now: Instant = Instant.now()): LiveSearchResults =
    withContext(Dispatchers.Default) {
      val held = heldChannels()
      val until = end(now)
      val year = now.atZone(ZoneId.systemDefault()).year
      var games = lock.withLock { book.games(league, book.places.keys.filter { it !in held }, now = now, until = until, year = year) }
      val text = (source as? LiveListings)?.guideText
      if (held.isNotEmpty() && text != null) {
        val owners = held.keys.groupBy { held[it]?.id.orEmpty() }
        games = games + text.games(league, held.values.distinct(), now, until, year).flatMap { game -> owners[game.key].orEmpty().map { game.copy(key = it) } }
      }
      val picks = lock.withLock { pick(league, list, games, hidden, favorites, now, year) }
      named(picks, league?.name.orEmpty(), now).copy(overGames = picks.over)
    }

  private suspend fun pick(
    league: SportsLeague?, list: LiveChannelList, games: List<LiveProgramBook.Game>, hidden: Set<String>, favorites: Set<String>, now: Instant, year: Int,
  ): Picks {
    val events = LiveEventName(now)
    // a provider's feeds for one game each: "NHL 11: 10pm Red Wings @ Kings".
    val (ended, feeds) = sideBySide(list.channels) { channels ->
      channels.mapNotNull { channel ->
        if ((!channel.identity.startsWith("id:") && " vs" !in channel.serverName) || channel.isIn(hidden)) return@mapNotNull null
        val bytes = channel.serverName.encodeToByteArray()
        if (!(league?.canBe(bytes) ?: LiveMatchup.canBeGame(bytes))) return@mapNotNull null
        val end = endedFeed.find(channel.serverName)
        val name = if (end == null) channel.serverName else channel.serverName.substring(end.range.last + 1)
        // the names of old events stay in the list, and those have a date.
        if (LiveEventName.isFree(name)) return@mapNotNull null
        val away = events.away(name) ?: if (end == null) 0 else return@mapNotNull null
        if (away !in (if (end == null) 0 else -1)..1) return@mapNotNull null
        LiveMatchup(name, isFeed = true, year = year)?.takeIf { league?.has(it) ?: (it.sport != null) }?.let { Triple(channel, it, end != null) }
      }
    }.partition { it.third }
    currentCoroutineContext().ensureActive()
    val keys = league?.games(
      games.mapNotNull { row ->
        row.game?.let { listOfNotNull(row.program.name, row.program.episodeTitle).joinToString(": ") to it }
      } + feeds.map { it.first.serverName to it.second },
    )
    // the viewer's own channels first, then those from home, then the server's order.
    fun place(channel: LiveChannel) = Place(fit = 0, isOther = channel.identity !in favorites, isAbroad = channel.isAbroad(home), row = list.row(channel.identity) ?: 0)
    val picks = Picks(over = ended.map { it.second.key }.toSet())
    val room = HashMap<String, Int>()
    // whether one more channel of a game has a place.
    fun takes(key: String): Boolean = room.merge(key, 1, Int::plus)!! <= channelsOfGame
    val shown = games.filter { keys == null || it.game == null || it.game.key in keys }.mapNotNull { game ->
      val versions = list.versions(game.key).filter { !it.isIn(hidden) }
      versions.firstOrNull()?.let { Triple(place(it), versions, game) }
    }.sortedWith(compareBy<Triple<Place, List<LiveChannel>, LiveProgramBook.Game>> { it.first }.thenBy { it.third.program.start })
    for ((_, versions, game) in shown) {
      val isLater = game.program.start > now
      if (LiveEventName.notice(game.program.name) != null || LiveEventName.isFree(game.program.name)) continue
      if (game.game != null && !takes("${game.game.key} $isLater")) continue
      val rank = if (game.game == null) LiveProgramBook.Match.Rank.episode else LiveProgramBook.Match.Rank.title
      (if (isLater) picks.later else picks.airing).add(versions to LiveProgramBook.Match(game.key, game.program, rank))
    }
    val names = HashSet<String>()
    for ((channel, game) in feeds.filter { keys == null || it.second.key in keys }.sortedBy { place(it.first) }) {
      if (names.add(channel.serverName) && takes("${game.key} feed")) picks.channels.add(list.versions(channel.identity).filter { !it.isIn(hidden) } to false)
    }
    return picks
  }

  private class Picks(
    /** Every copy of each channel, and whether it is called what the viewer typed. */
    val channels: MutableList<Pair<List<LiveChannel>, Boolean>> = ArrayList(),
    val airing: MutableList<Pair<List<LiveChannel>, LiveProgramBook.Match>> = ArrayList(),
    val later: MutableList<Pair<List<LiveChannel>, LiveProgramBook.Match>> = ArrayList(),
    /** The games that a feed says are over. */
    val over: Set<String> = emptySet(),
  )

  /** What is on these days comes first, then the best fit, a favorite, a channel before a feed for one event, one from home, and the server's order. */
  private data class Place(
    val days: Int = 0,
    val fit: Int,
    val isOther: Boolean,
    val isFeed: Boolean = false,
    val isAbroad: Boolean = false,
    val start: Long = 0,
    val row: Int,
  ) : Comparable<Place> {
    override fun compareTo(other: Place): Int = order.compare(this, other)

    companion object {
      val order: Comparator<Place> =
        compareBy<Place> { it.days }.thenBy { it.fit }.thenBy { it.isOther }.thenBy { it.isFeed }.thenBy { it.isAbroad }.thenBy { it.start }.thenBy { it.row }
    }
  }

  /** Sorts what fits. The server's `answered` channels count even when no word of them starts with the search. */
  private suspend fun pick(
    query: LiveQuery,
    term: String,
    list: LiveChannelList,
    programs: List<LiveProgramBook.Match>,
    hidden: Set<String>,
    favorites: Set<String>,
    now: Instant,
    answered: Set<String> = emptySet(),
  ): Picks {
    val events = LiveEventName(now)
    val scratch = LiveQuery.Scratch()
    val places = HashMap<String, Place>()
    for ((row, channel) in list.channels.withIndex()) {
      if (row % 512 == 0) currentCoroutineContext().ensureActive()
      val isAnswer = channel.id in answered
      val fit = (if (channel.number == term) LiveQuery.Fit.exact else query.fit(channel.serverName, inside = true, scratch))
        ?: (if (isAnswer) LiveQuery.Fit.inside else null)
        ?: continue
      if (channel.isIn(hidden)) continue
      val isFeed = channel.identity.startsWith("id:")
      // some of the feeds with one match have a name that looks like a channel's.
      val days = if (isFeed || " vs" in channel.serverName) events.days(channel.serverName) ?: continue else 0
      // the marks before a name are not its start: "US: VORN".
      var best = minOf(fit, query.fit(channel.plainName, scratch = scratch) ?: fit)
      // the server lists the viewer's own VORN2 before the VORN of ten other countries, and only those with a guide are sure to be a channel of that name.
      if (best == LiveQuery.Fit.exact && !channel.hasGuide) best = LiveQuery.Fit.start
      val place = Place(days = days, fit = best.ordinal, isOther = channel.identity !in favorites, isFeed = isFeed, isAbroad = channel.isAbroad(home), row = row)
      val known = places[channel.identity]
      if (known == null || place < known) places[channel.identity] = place
    }
    val picks = Picks()
    val names = HashSet<String>()
    for ((identity, place) in places.entries.sortedBy { it.value }) {
      val versions = list.versions(identity).filter { !it.isIn(hidden) }
      // a provider can list one event many times, each with an ID of its own.
      val first = versions.firstOrNull() ?: continue
      if (!names.add(first.serverName)) continue
      picks.channels.add(versions to (place.fit <= LiveQuery.Fit.start.ordinal && !place.isFeed))
      if (picks.channels.size == LiveSearchResults.limit) break
    }
    val shown = picks.channels.map { it.first[0].identity }.toSet()
    val sorted = ArrayList<Triple<Place, List<LiveChannel>, LiveProgramBook.Match>>()
    for (match in programs) {
      val versions = list.versions(match.key).filter { !it.isIn(hidden) }
      val first = versions.firstOrNull() ?: continue
      val isLater = match.program.start > now
      val notice = LiveEventName.notice(match.program.name)
      // "No Game Today", with the next game in its description. a note about a game is good for now, and only until that game.
      if (LiveEventName.isFree(match.program.name) || (notice != null && (isLater || events.days(notice) == null))) continue
      // its card is there already, with the program under the name.
      if (!isLater && match.key in shown) continue
      val place = Place(
        days = if (notice == null) 0 else 1,
        fit = if (isLater) maxOf(1, match.rank.ordinal) else match.rank.ordinal,
        isOther = match.key !in favorites,
        start = if (isLater) match.program.start.epochSecond else 0,
        row = list.row(first.identity) ?: 0,
      )
      sorted.add(Triple(place, versions, match))
    }
    sorted.sortBy { it.first }
    // the games of a team have room of their own: "thunder" is in the names of a hundred cartoons that start before its game.
    val isTeam = query.isTeam()
    val year = now.atZone(ZoneId.systemDefault()).year
    val games = HashMap<String, Boolean>()
    fun isGame(match: LiveProgramBook.Match): Boolean = isTeam && match.rank != LiveProgramBook.Match.Rank.overview &&
      games.getOrPut(listOfNotNull(match.program.name, match.program.episodeTitle).joinToString(": ")) {
        LiveMatchup(listOfNotNull(match.program.name, match.program.episodeTitle).joinToString(": "), year = year) != null
      }
    val room = intArrayOf(LiveSearchResults.limit, LiveSearchResults.limit)
    val gameRoom = intArrayOf(LiveSearchResults.gameLimit, LiveSearchResults.gameLimit)
    for ((_, versions, match) in sorted) {
      val isLater = match.program.start > now
      val part = if (isLater) 1 else 0
      if (gameRoom[part] > 0 && isGame(match)) gameRoom[part]-- else if (room[part] > 0) room[part]-- else continue
      (if (isLater) picks.later else picks.airing).add(versions to match)
    }
    return picks
  }

  /** The picks as the app names them, each with what is on it now. */
  private suspend fun named(picks: Picks, term: String, now: Instant): LiveSearchResults {
    val wanted = LinkedHashMap<String, List<LiveChannel>>()
    for (versions in picks.channels.map { it.first } + picks.airing.map { it.first } + picks.later.map { it.first }) {
      wanted.getOrPut(versions[0].identity) { versions }
    }
    // all names in one call, so a guide on disk is asked once.
    val named = source.named(wanted.values.flatten())
    val channels = HashMap<String, LiveChannel>()
    var from = 0
    for ((identity, versions) in wanted) {
      val merged = LiveChannelMerger(named.subList(from, from + versions.size)).rows.firstOrNull()
      from += versions.size
      if (merged == null) continue
      // the list can be a day old, and the book knows the time.
      val current = merged.current ?: lock.withLock { book.airing(merged.identity, now) }?.on(merged.id)
      channels[identity] = merged.copy(current = current)
    }
    val year = now.atZone(ZoneId.systemDefault()).year
    fun hits(picked: List<Pair<List<LiveChannel>, LiveProgramBook.Match>>, isLater: Boolean): List<LiveSearchHit> =
      picked.mapNotNull { (versions, match) ->
        var channel = channels[versions[0].identity] ?: return@mapNotNull null
        val program = match.program.on(channel.id)
        if (!isLater) channel = channel.copy(current = program)
        LiveSearchHit(
          channel,
          program = program,
          isLater = isLater,
          isMention = match.rank == LiveProgramBook.Match.Rank.overview,
          isEpisode = match.rank == LiveProgramBook.Match.Rank.episode,
          matchup = matchup(program, year),
        )
      }
    // who types a team wants its game, and a talk show has the name first: "Lakers Tonight". done here and not for
    // the whole answer, so that what the server adds later stays at the end.
    val query = LiveQuery(term)
    fun gamesFirst(hits: List<LiveSearchHit>): List<LiveSearchHit> = hits.sortedByDescending { hit ->
      hit.notice == null && hit.matchup != null && (!hit.isMention || query?.fit(hit.matchup.title) != null)
    }
    return LiveSearchResults(
      term = term,
      channels = picks.channels.mapNotNull { (versions, isNamesake) ->
        channels[versions[0].identity]?.let { channel ->
          val notice = channel.current?.let { LiveEventName.notice(it.name) }
          LiveSearchHit(
            channel,
            isNamesake = isNamesake,
            matchup = matchup(channel.serverName, isFeed = true, year) ?: notice?.let { matchup(it, isFeed = true, year) },
            airs = if (notice == null) channel.current?.let { matchup(it, year) } else null,
          )
        }
      },
      airing = gamesFirst(hits(picks.airing, isLater = false)),
      later = gamesFirst(hits(picks.later, isLater = true)),
    ).withoutOwnShows()
  }

  private fun matchup(program: LiveProgram, year: Int): LiveMatchup? =
    LiveMatchup.read(program, year) { text, isFeed -> matchup(text, isFeed, year) }

  /** Kept, since the next letter finds most of the same names again. */
  private fun matchup(name: String, isFeed: Boolean, year: Int): LiveMatchup? = synchronized(matchups) {
    if (name in matchups) return matchups[name]
    if (matchups.size > 2000) matchups.clear()
    LiveMatchup(name, isFeed = isFeed, year = year).also { matchups[name] = it }
  }

  internal companion object {
    const val pageSize = 500
    const val scheduleBatch = 40

    /** How many channels one game takes. A big one is on a hundred. */
    private const val channelsOfGame = 40
    private val endedFeed = Regex("^end ?\\| ?", RegexOption.IGNORE_CASE)

    /** How far ahead a search looks: to the end of tomorrow. */
    // 24 hours from the last time it loaded did not have tomorrow night's game yet.
    fun end(now: Instant, zone: ZoneId = ZoneId.systemDefault()): Instant = now.atZone(zone).toLocalDate().plusDays(2).atStartOfDay(zone).toInstant()

    /** The guide on screen reads from the same server, so this leaves it room. */
    private const val requestLimit = 2
  }
}

/** Reads the names of feeds that carry one event: "US (VORN+ 017) | Akron vs. Drake (2026-12-30 12:00:25)". */
// providers leave them in the list for months after the event.
internal class LiveEventName(now: Instant) {
  /** Days since 1970. */
  // providers write times of the US and of Europe without saying which, so a day ends late.
  val today: Int = ((now.epochSecond / 3600.0 - 12) / 24).toInt()

  /** 0 for one of these days or without a date, and `someDay` for a free slot. Null when the event is over. */
  fun days(until: String): Int? {
    if (isFree(until)) return someDay
    // "End | Hawks vs. Trail Blazers | 30-12-2026".
    if (over.containsMatchIn(until)) return null
    val away = away(until) ?: return 0
    return if (away < 0) null else if (away <= 2) 0 else away
  }

  /** How many days from now the date in a name is. */
  fun away(name: String): Int? {
    yearFirst.find(name)?.destructured?.let { (year, month, day) -> return since(year, month, day) }
    dayFirst.find(name)?.destructured?.let { (day, month, year) -> return since(year, month, day) }
    val (number, month) = dayMonth.find(name)?.destructured?.let { (day, month) -> day to month }
      ?: monthDay.find(name)?.destructured?.let { (month, day) -> day to month }
      ?: return null
    val day = number.toInt()
    val place = months.indexOf(month.lowercase(Locale.ROOT))
    // no year, so it is the nearest one.
    val year = (today / 365.2425).toInt() + 1970
    return (year - 1..year + 1).map { day(it, place + 1, day) - today }.minByOrNull { kotlin.math.abs(it) }
  }

  private fun since(year: String, month: String, day: String): Int = day(year.toInt(), month.toInt(), day.toInt()) - today

  companion object {
    const val someDay = 1000

    /** "OVAL+ / QCN extra 27: NO EVENT", or a program with the name "No Game Today". */
    fun isFree(name: String): Boolean = noEvent.containsMatchIn(name)

    /**
     * The rest of a program's name that only tells about a later one: "Next Game: Pistons @ Warriors on 2026-12-30 at 10:00PM EST",
     * "Upcoming (Warriors v Pistons (2026-12-30 22:00:00))".
     */
    fun notice(name: String): String? {
      // this runs for each program that fits, and most start with another letter.
      if (name.isEmpty() || name[0] !in "NnUu") return null
      return noteStart.find(name)?.let { name.substring(it.range.last + 1) }
    }

    private val noteStart = Regex("^(?:next (?:game|event|match)|upcoming) ?[:(\\-|]\\s*", RegexOption.IGNORE_CASE)
    private val over = Regex("^end ?\\|", RegexOption.IGNORE_CASE)
    private val noEvent = Regex("\\bno (scheduled )?(event|game)", RegexOption.IGNORE_CASE)
    private val yearFirst = Regex("\\b(20[0-9]{2})-([0-9]{2})-([0-9]{2})\\b")
    private val dayFirst = Regex("\\b([0-9]{2})-([0-9]{2})-(20[0-9]{2})\\b")
    private val dayMonth = Regex("\\b([0-9]{1,2})(?:st|nd|rd|th)? (jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\b", RegexOption.IGNORE_CASE)
    private val monthDay = Regex("\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]* ([0-9]{1,2})\\b", RegexOption.IGNORE_CASE)
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    /** Days since 1970, with the year counted from March so that a leap day comes last. */
    fun day(year: Int, month: Int, day: Int): Int {
      val shifted = if (month <= 2) year - 1 else year
      return 365 * shifted + shifted / 4 - shifted / 100 + shifted / 400 + (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1 - 719_468
    }
  }
}

/** The server's whole channel list, with the copies of each channel. */
internal class LiveChannelList {
  /** Where to read a channel's programs. */
  data class Schedule(val identity: String, val channelID: String)

  private val rows = ArrayList<LiveChannel>()
  val channels: List<LiveChannel> get() = rows

  /** How much of the server's list it has. */
  var read = 0
    private set
  var isWhole = false
    private set
  var date: Instant = Instant.EPOCH
    private set

  // the first copy of each channel, and for each row the one after it.
  private val first = HashMap<String, Int>()
  private val last = HashMap<String, Int>()
  private var next = IntArray(16)

  val identities: Collection<String> get() = first.keys

  fun append(page: LiveChannelPage) {
    read += page.read
    for (channel in page.channels) {
      // it is over in an hour. the book has the programs.
      val kept = if (channel.current == null) channel else channel.copy(current = null, airs = channel.hasGuide)
      val row = rows.size
      if (row >= next.size) next = next.copyOf(next.size * 2)
      val before = last[channel.identity]
      if (before != null) next[before] = row else first[channel.identity] = row
      last[channel.identity] = row
      next[row] = row
      rows.add(kept)
    }
  }

  fun finish(at: Instant = Instant.now()) {
    isWhole = true
    date = at
  }

  fun row(of: String): Int? = first[of]

  fun versions(of: String): List<LiveChannel> {
    var row = first[of] ?: return emptyList()
    val versions = ArrayList<LiveChannel>(1)
    versions.add(rows[row])
    while (next[row] != row) {
      row = next[row]
      versions.add(rows[row])
    }
    return versions
  }

  /** The copy of each channel that has a guide. */
  fun schedules(): List<Schedule> {
    val seen = HashSet<String>()
    return rows.mapNotNull { if (it.hasGuide && seen.add(it.identity)) Schedule(it.identity, it.id) else null }
  }

  /** The rows as they are now, to write while more arrive. */
  fun copy(): LiveChannelList = LiveChannelList().also {
    it.rows.addAll(rows)
    it.read = read
    it.isWhole = isWhole
    it.date = date
  }

  // MARK: File

  fun save(file: File, reader: String) {
    file.parentFile?.mkdirs()
    val partial = File("${file.path}.part")
    partial.bufferedWriter().use { text ->
      text.write("$reader\t$read\t${if (isWhole) 1 else 0}\t${date.toEpochMilli() / 1000.0}\n")
      for (channel in rows) {
        for (field in listOf(
          channel.id, channel.serverName, channel.plainName, channel.identity, channel.number.orEmpty(), channel.logo?.tag.orEmpty(),
          channel.group.orEmpty(),
        )) {
          text.write(LiveProgramBook.plain(field))
          text.write("\t")
        }
        text.write("${channel.quality.size?.ordinal ?: -1}\t${if (channel.isFavorite) 1 else 0}\t${if (channel.hasGuide) 1 else 0}\n")
      }
    }
    Files.move(partial.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
  }

  companion object {
    suspend fun open(file: File, reader: String): LiveChannelList? = runCatchingCancellable {
      file.bufferedReader().use { text ->
        val head = text.readLine()?.split('\t') ?: return null
        if (head.size != 4) return null
        val read = head[1].toInt()
        val date = head[3].toDouble()
        val isSame = head[0] == reader
        val channels = sideBySide(text.readLines()) { lines -> lines.mapNotNull { line ->
          val fields = line.split('\t')
          if (fields.size != 10) return@mapNotNull null
          val id = fields[0]
          val number = fields[4].nonBlank
          val logo = fields[5].nonBlank?.let { ImageRef(itemID = id, kind = ImageRef.Kind.primary, tag = it) }
          val isFavorite = fields[8] == "1"
          val group = fields[6].nonBlank
          val airs = fields[9] == "1"
          if (!isSame) {
            // a new version can know the names better.
            LiveChannel(id = id, name = fields[1], number = number, logo = logo, isFavorite = isFavorite, group = group).copy(airs = airs)
          } else {
            LiveChannel(
              id = id, name = fields[1], serverName = fields[1], plainName = fields[2], identity = fields[3],
              quality = ChannelQuality(fields[7].toIntOrNull()?.let { ChannelQuality.Size.entries.getOrNull(it) }),
              number = number, logo = logo, isFavorite = isFavorite, group = group, airs = airs,
            )
          }
        } }
        LiveChannelList().also {
          it.append(LiveChannelPage(channels, total = 0, read = read))
          if (head[2] == "1") it.finish(Instant.ofEpochMilli((date * 1000).toLong()))
        }
      }
    }.getOrNull()
  }
}
