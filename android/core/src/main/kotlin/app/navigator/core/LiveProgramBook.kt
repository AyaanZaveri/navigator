package app.navigator.core

import java.io.BufferedOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// parity: search.live-tv
/**
 * Programs as lines of text, one for each, and where each channel's are.
 *
 * Not thread safe: who writes to a book keeps its readers out.
 */
// days of thousands of channels are too much to keep as values. the text stays
// on disk, mapped, and only the lines that somebody asks for become programs.
// new lines go after the mapped ones, so a write does not copy the file.
internal class LiveProgramBook(
  private val saved: ByteBuffer = ByteBuffer.allocate(0),
  places: Map<String, IntRange> = emptyMap(),
) {
  private val _places = HashMap(places)
  val places: Map<String, IntRange> get() = _places

  private var added = ByteArray(0)
  private var size = 0

  /** Room for one channel's lines. */
  class Scratch {
    var bytes = ByteArray(1 shl 14)
  }

  // MARK: Writing

  /** Puts a channel's programs in place of the ones it has. */
  fun put(programs: List<LiveProgram>, key: String) {
    val from = saved.capacity() + size
    for (program in programs.sortedBy { it.start }) {
      val line = line(
        start = program.start.epochSecond,
        end = program.end.epochSecond,
        name = program.name,
        episode = program.episodeTitle.orEmpty(),
        overview = program.overview.orEmpty(),
      ).encodeToByteArray()
      if (size + line.size > added.size) added = added.copyOf(maxOf(added.size * 2, size + line.size, 1 shl 16))
      line.copyInto(added, size)
      size += line.size
    }
    val to = saved.capacity() + size
    if (from < to) _places[key] = from until to else _places.remove(key)
  }

  /** Drops the channels that are not in the set. */
  fun keep(keys: Set<String>) {
    _places.keys.retainAll(keys)
  }

  /**
   * Writes the lines that a channel points to. Each file is whole or not there,
   * and the index goes last. Gives the book as it is on disk, which takes no
   * memory.
   */
  // swift compacts in memory first. here the file gets only the lines in use, so no second copy is made.
  fun save(base: File): LiveProgramBook {
    base.parentFile?.mkdirs()
    val text = File("${base.path}.txt")
    val index = File("${base.path}.tsv")
    val partial = File("${base.path}.part")
    val rows = StringBuilder()
    val scratch = Scratch()
    var written = 0
    BufferedOutputStream(partial.outputStream(), 1 shl 16).use { output ->
      for ((key, place) in _places) {
        val length = read(place, scratch)
        output.write(scratch.bytes, 0, length)
        rows.append(key).append('\t').append(written).append('\t').append(written + length).append('\n')
        written += length
      }
    }
    index.delete()
    Files.move(partial.toPath(), text.toPath(), StandardCopyOption.REPLACE_EXISTING)
    val temporary = File("${base.path}.tsv.part")
    temporary.writeText(rows.toString())
    Files.move(temporary.toPath(), index.toPath(), StandardCopyOption.REPLACE_EXISTING)
    return open(base) ?: LiveProgramBook()
  }

  // MARK: Reading

  /** Copies a channel's lines to the start of the scratch and gives their length. */
  private fun read(place: IntRange, scratch: Scratch): Int {
    val length = place.last + 1 - place.first
    if (scratch.bytes.size < length) scratch.bytes = ByteArray(maxOf(length, scratch.bytes.size * 2))
    if (place.first >= saved.capacity()) {
      added.copyInto(scratch.bytes, 0, place.first - saved.capacity(), place.last + 1 - saved.capacity())
    } else {
      // its own position, so two searches can read at once.
      val view = saved.duplicate()
      view.position(place.first)
      view.get(scratch.bytes, 0, length)
    }
    return length
  }

  fun programs(on: String, prefix: String = ""): List<LiveProgram> {
    val place = places[on] ?: return emptyList()
    val scratch = Scratch()
    val length = read(place, scratch)
    return scratch.bytes.decodeToString(0, length).split('\n').mapNotNull { program(it, on, prefix) }
  }

  fun airing(on: String, at: Instant, prefix: String = ""): LiveProgram? = programs(on, prefix).firstOrNull { it.isAiring(at) }

  private fun program(line: String, key: String, prefix: String): LiveProgram? {
    val fields = line.split('\t')
    if (fields.size != 5) return null
    val start = fields[0].toLongOrNull() ?: return null
    val end = fields[1].toLongOrNull() ?: return null
    return LiveProgram(
      id = "$prefix$key:${fields[0]}",
      channelID = key,
      name = fields[2],
      episodeTitle = fields[3].nonBlank,
      overview = fields[4].nonBlank,
      start = Instant.ofEpochSecond(start),
      end = Instant.ofEpochSecond(end),
    )
  }

  // MARK: Search

  /** A program that fits a search. */
  data class Match(val key: String, val program: LiveProgram, val rank: Rank) {
    /** Where the search is, the best place first. */
    enum class Rank { title, titleStart, titleWord, titleWords, episode, overview }
  }

  /** The same as `matches`, on more than one core. */
  suspend fun search(query: LiveQuery, keys: List<String>, prefix: String = "", now: Instant, until: Instant): List<Match> {
    val job = currentCoroutineContext()
    return sideBySide(keys) { matches(query, it, prefix = prefix, now = now, until = until, checkCancelled = { job.ensureActive() }) }
  }

  /**
   * The programs that fit and are not over: for each channel what is on, and
   * the first time of each one that comes later.
   */
  fun matches(
    query: LiveQuery,
    keys: Iterable<String>,
    prefix: String = "",
    now: Instant,
    until: Instant,
    checkCancelled: () -> Unit = {},
  ): List<Match> {
    val present = now.epochSecond
    val last = until.epochSecond
    val found = ArrayList<Match>()
    val scratch = Scratch()
    val titles = HashSet<String>()
    var count = 0
    for (key in keys) {
      if (count++ % 64 == 0) checkCancelled()
      val place = places[key] ?: continue
      val length = read(place, scratch)
      val bytes = scratch.bytes
      titles.clear()
      var from = 0
      while (from < length) {
        val to = next('\n', bytes, from, length)
        val line = from
        from = to + 1
        // the times come first, and most lines are for another day.
        val end = number(bytes, line + 11, to)
        if (end <= present) continue
        val start = number(bytes, line, to)
        if (start < 0 || start >= last) continue
        val name = next('\t', bytes, line + 11, to) + 1
        if (name >= to) continue
        val rank = rank(query, bytes, name, to) ?: continue
        val program = program(bytes.decodeToString(line, to), key, prefix) ?: continue
        if (!titles.add(program.name)) continue
        found.add(Match(key, program, rank))
        // four are enough of one channel, so the rest of its lines is not read.
        if (titles.size == 4) break
      }
    }
    return found
  }

  // parity: search.leagues
  /** A program with a game of a league. */
  data class Game(val key: String, val program: LiveProgram, val game: LiveMatchup?)

  /** Games still on or ahead. A null league reads all sports in one pass. */
  // most guides leave the league out ("Pistons at Lakers"), so a search for its name does not find them.
  suspend fun games(league: SportsLeague?, keys: List<String>, prefix: String = "", now: Instant, until: Instant, year: Int): List<Game> {
    val job = currentCoroutineContext()
    return sideBySide(keys) { some -> games(league, some, prefix, now.epochSecond, until.epochSecond, year) { job.ensureActive() } }
  }

  private fun games(league: SportsLeague?, keys: List<String>, prefix: String, now: Long, until: Long, year: Int, checkCancelled: () -> Unit): List<Game> {
    val found = ArrayList<Game>()
    val known = HashMap<String, LiveMatchup?>()
    val live = if (league?.hasSessions != false) LiveQuery("live") else null
    val scratch = Scratch()
    for ((count, key) in keys.withIndex()) {
      if (count % 64 == 0) checkCancelled()
      val place = places[key] ?: continue
      val length = read(place, scratch)
      val bytes = scratch.bytes
      var from = 0
      while (from < length) {
        val to = next('\n', bytes, from, length)
        val line = from
        from = to + 1
        val end = number(bytes, line + 11, to)
        if (end <= now) continue
        val start = number(bytes, line, to)
        if (start < 0 || start >= until) continue
        val name = next('\t', bytes, line + 11, to) + 1
        if (name >= to) continue
        val title = next('\t', bytes, name, to)
        val episode = next('\t', bytes, minOf(title + 1, to), to)
        // reading the two sides of a game takes far longer than this look, and most programs are no game.
        // A session may only name the day or court. Raised live marks start with 0xE1.
        val session = live != null && end - start >= 90 * 60
        val candidate = if (league == null) {
          LiveMatchup.canBeGame(bytes, name, episode) || (episode + 1 < to && LiveMatchup.canBeSport(bytes, name, title))
        } else {
          league.canBe(bytes, name, episode) || league.names.any { it.fit(bytes, name, title) != null }
        }
        if (!candidate &&
          !(session && ((name until episode).any { bytes[it] == 0xE1.toByte() } || live.fit(bytes, name, episode) != null))
        ) continue
        // the start and the end change nothing about who plays.
        val text = bytes.decodeToString(name, to)
        if (!session && text in known && known[text] == null) continue
        val program = program(bytes.decodeToString(line, to), key, prefix) ?: continue
        val game = if (text in known) known[text] else {
          LiveMatchup.read(program, year) { words, isFeed -> LiveMatchup(words, isFeed = isFeed, year = year) }?.takeIf {
            league?.has(it) ?: (it.sport != null)
          }.also { known[text] = it }
        }
        if (game == null && !(session && (league?.isSession(program, year) ?: (program.sessionSport(year) != null)))) continue
        found.add(Game(key, program, game))
      }
    }
    return found
  }

  /** Where the search is in "title, sub-title, overview", with a tab between them. */
  private fun rank(query: LiveQuery, text: ByteArray, from: Int, to: Int): Match.Rank? {
    val title = next('\t', text, from, to)
    val episode = next('\t', text, minOf(title + 1, to), to)
    // one look at the whole line tells for nearly all of them that it is not there.
    if (query.fit(text, from, if (query.isShort) episode else to) == null) return null
    when (query.fit(text, from, title)) {
      LiveQuery.Fit.exact -> return Match.Rank.title
      LiveQuery.Fit.start -> return Match.Rank.titleStart
      LiveQuery.Fit.word -> return Match.Rank.titleWord
      LiveQuery.Fit.scattered, LiveQuery.Fit.inside -> return Match.Rank.titleWords
      null -> {}
    }
    return if (query.fit(text, from, episode) != null) Match.Rank.episode else Match.Rank.overview
  }

  /** Where a byte is next, or the end. */
  private fun next(byte: Char, bytes: ByteArray, from: Int, to: Int): Int {
    val wanted = byte.code.toByte()
    var at = from
    while (at < to && bytes[at] != wanted) at += 1
    return minOf(at, to)
  }

  /** Ten digits: seconds since 1970, from 2001 to 2286. -1 when they are not there. */
  private fun number(bytes: ByteArray, from: Int, to: Int): Long {
    if (from + 10 >= to) return -1
    var value = 0L
    for (at in from until from + 10) {
      val byte = bytes[at].toInt()
      if (byte !in 48..57) return -1
      value = value * 10 + (byte - 48)
    }
    return value
  }

  companion object {
    const val maxOverview = 300

    /** Null when there is none, or when it is cut short. */
    fun open(base: File): LiveProgramBook? = runCatching {
      val index = File("${base.path}.tsv").readText()
      val data = RandomAccessFile(File("${base.path}.txt"), "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }
      val places = HashMap<String, IntRange>()
      for (line in index.split('\n')) {
        val fields = line.split('\t')
        if (fields.size != 3) continue
        val from = fields[1].toIntOrNull() ?: continue
        val to = fields[2].toIntOrNull() ?: continue
        if (from >= 0 && from < to && to <= data.capacity()) places[fields[0]] = from until to
      }
      if (places.isEmpty()) null else LiveProgramBook(data, places)
    }.getOrNull()

    fun line(start: Long, end: Long, name: String, episode: String, overview: String): String {
      var text = overview
      if (text.length > maxOverview) {
        val cut = text.substring(0, maxOverview)
        text = cut.substring(0, cut.lastIndexOf(' ').let { if (it < 0) cut.length else it }) + "…"
      }
      return "$start\t$end\t${plain(name)}\t${plain(episode)}\t${plain(text)}\n"
    }

    private val whitespace = Regex("[\\s\\x00-\\x1F]+")

    /** On one line, without the character between two fields. */
    fun plain(text: String): String =
      if (text.any { it < ' ' }) text.split(whitespace).filter { it.isNotEmpty() }.joinToString(" ") else text
  }
}
