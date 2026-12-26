package app.navigator.core

import java.io.BufferedOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

// a country's whole file is 5 to 35 MB packed, and 370 MB unpacked for the US, and there is no way
// to ask for one channel. so it loads on an unmetered network only, every other day, and only
// the next days of the channels a listing can name stay on the device. the file is
// never held: it goes through the scanner a piece at a time into a file of its own.
/** What is on, from iptv-epg.org, one country at a time. */
class EPGSchedules internal constructor(
  private val folder: File,
  private val directory: EPGDirectory,
  private val session: OkHttpClient = NavigatorHttp.default,
  /** Whether this device may load a big file: an unmetered network, and no data saver. The app knows. */
  private val canDownload: () -> Boolean = { true },
) {
  /** One country's programs on disk, and where each channel's are. */
  internal class Book(val data: File, val places: Map<String, LongRange>)

  private val lock = Any()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val books = HashMap<String, Book>()
  private val loads = HashMap<String, Job>()

  /** Not to ask again before this time. */
  private val rests = HashMap<String, Instant>()
  private val arrivals = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /**
   * The programs of a channel between two times. Empty while its country's
   * file is not here, which starts to load: [changes] says when it is in.
   */
  internal suspend fun programs(listing: EPGListing, from: Instant, to: Instant): List<LiveProgram> = withContext(Dispatchers.IO) {
    prepare(listing.country)
    val book = synchronized(lock) { books[listing.country] }
    val place = book?.places?.get(listing.id)
    if (book == null || place == null) return@withContext emptyList()
    programs(read(book.data, place), listing, from, to)
  }

  internal suspend fun has(listing: EPGListing): Boolean = withContext(Dispatchers.IO) {
    prepare(listing.country)
    synchronized(lock) { books[listing.country]?.places?.get(listing.id) != null }
  }

  /** The program on a channel at one time. */
  internal suspend fun airing(listing: EPGListing, at: Instant): LiveProgram? = withContext(Dispatchers.IO) {
    val book = synchronized(lock) { books[listing.country] }
    val place = book?.places?.get(listing.id)
    if (book == null || place == null) return@withContext null
    // the two times take in every program that can be on.
    programs(read(book.data, place), listing, at, at).firstOrNull { it.isAiring(at) }
  }

  /** Says when a country's programs arrive. */
  internal fun changes(): Flow<Unit> = arrivals

  // MARK: Files

  private fun prepare(country: String) {
    val base = File(folder, country)
    synchronized(lock) {
      if (loads[country] != null || rests[country]?.isAfter(Instant.now()) == true) return
      val index = File("$base.tsv")
      var age: Duration? = null
      if (index.exists()) {
        age = Duration.ofMillis(System.currentTimeMillis() - index.lastModified())
        if (books[country] == null) open(base)?.let { books[country] = it }
      }
      if (age != null && age < lifetime && books[country] != null) {
        rests[country] = Instant.now().plus(lifetime.minus(age))
        return
      }
      loads[country] = scope.launch { load(country, base) }
    }
  }

  private suspend fun load(country: String, base: File) {
    try {
      val ids = directory.scheduleIDs(country)
      val window = Instant.now().minus(behind).epochSecond.toDouble()..Instant.now().plus(ahead).epochSecond.toDouble()
      var book: Book? = null
      if (ids.isNotEmpty() && canDownload()) {
        for (address in EPGDirectory.addresses(country)) {
          book = runCatchingCancellable { download(address, ids, window, base) }.getOrNull()
          if (book != null) break
        }
      }
      if (book == null || book.places.isEmpty()) {
        synchronized(lock) { rests[country] = Instant.now().plus(retryAfter) }
        return
      }
      synchronized(lock) {
        books[country] = book
        rests[country] = Instant.now().plus(lifetime)
      }
      arrivals.tryEmit(Unit)
    } finally {
      synchronized(lock) { loads.remove(country) }
    }
  }

  /** Counts the bytes of the file as they come in, packed. */
  private class Counter(input: InputStream) : FilterInputStream(input) {
    var count = 0L
      private set

    override fun read(): Int = super.read().also { if (it >= 0) count += 1 }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, length).also { if (it > 0) count += it }
  }

  /** Streams the file through the scanner. Neither the packed nor the unpacked file is ever whole in memory. */
  private suspend fun download(address: String, ids: Set<String>, window: ClosedFloatingPointRange<Double>, base: File): Book? {
    val client = session.newBuilder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    val call = client.newCall(Request.Builder().url(address).build())
    base.parentFile?.mkdirs()
    val data = File(base.parentFile, "${base.name}.txt")
    val index = File(base.parentFile, "${base.name}.tsv")
    val partial = File(base.parentFile, "${base.name}.part")
    try {
      return call.closingOnCancel {
        call.execute().use { response ->
          if (response.code != 200) throw IOException("bad server response ${response.code}")
          val scanner = BufferedOutputStream(partial.outputStream(), 1 shl 16).use { output ->
            val scanner = ProgramScanner(ids, window, output)
            val packed = Counter(response.body.byteStream())
            GZIPInputStream(packed, 1 shl 16).use { unpacked ->
              val piece = ByteArray(1 shl 18)
              while (true) {
                currentCoroutineContext().ensureActive()
                val count = unpacked.read(piece)
                if (count < 0) break
                scanner.add(piece, count)
                // the rest of the file has nothing that is worth its size.
                if (packed.count > wholeBytes && scanner.strangers >= strangerLimit) break
              }
            }
            scanner
          }
          // each file is whole or not there, and the index goes last.
          index.delete()
          Files.move(partial.toPath(), data.toPath(), StandardCopyOption.REPLACE_EXISTING)
          val rows = scanner.places.entries.joinToString("") { "${it.key}\t${it.value.first}\t${it.value.last + 1}\n" }
          val temporary = File(base.parentFile, "${base.name}.tsv.part")
          temporary.writeText(rows)
          Files.move(temporary.toPath(), index.toPath(), StandardCopyOption.REPLACE_EXISTING)
          Book(data, scanner.places)
        }
      }
    } finally {
      partial.delete()
    }
  }

  private fun open(base: File): Book? {
    val data = File(base.parentFile, "${base.name}.txt")
    val text = runCatching { File(base.parentFile, "${base.name}.tsv").readText() }.getOrNull() ?: return null
    if (!data.exists()) return null
    val length = data.length()
    val places = HashMap<String, LongRange>()
    for (line in text.split('\n')) {
      val fields = line.split('\t')
      if (fields.size != 3) continue
      val from = fields[1].toLongOrNull() ?: continue
      val to = fields[2].toLongOrNull() ?: continue
      if (from < to && to <= length) places[fields[0]] = from until to
    }
    return if (places.isEmpty()) null else Book(data, places)
  }

  /** Reads a channel's lines from the file in place. */
  private fun read(data: File, place: LongRange): ByteArray =
    RandomAccessFile(data, "r").use { file ->
      file.seek(place.first)
      ByteArray((place.last + 1 - place.first).toInt()).also { file.readFully(it) }
    }

  companion object {
    @Volatile private var configured: EPGSchedules? = null

    /** The app-wide schedules. The app calls `configureShared` at launch. */
    val shared: EPGSchedules
      get() = configured ?: error("EPGSchedules.shared is not configured. Call EPGSchedules.configureShared(folder) at app launch.")

    /** Sets the folder of `shared`. `canDownload` says whether the network is unmetered and data saver is off. */
    fun configureShared(folder: File, canDownload: () -> Boolean) {
      configured = EPGSchedules(folder, EPGDirectory.shared, canDownload = canDownload)
    }

    private val lifetime = Duration.ofDays(2)
    private val retryAfter = Duration.ofSeconds(1800)

    /** What is kept: a day more than the guide shows when the file is at its oldest. */
    internal val behind: Duration = Duration.ofHours(3)
    internal val ahead: Duration = Duration.ofHours(75)

    // the channels people made come first in a file, with the site's own among
    // them. the longest run of its own before the last of the others was 40.
    /** A file is read whole up to this size, and then only while it still has channels that people made. */
    internal const val wholeBytes = 40_000_000L
    internal const val strangerLimit = 100

    internal fun programs(text: ByteArray, listing: EPGListing, from: Instant, to: Instant): List<LiveProgram> =
      text.decodeToString().split('\n').mapNotNull { line ->
        val fields = line.split('\t')
        if (fields.size != 5) return@mapNotNull null
        val start = fields[0].toDoubleOrNull()?.let { Instant.ofEpochMilli((it * 1000).toLong()) } ?: return@mapNotNull null
        val end = fields[1].toDoubleOrNull()?.let { Instant.ofEpochMilli((it * 1000).toLong()) } ?: return@mapNotNull null
        if (!(end > from && start <= to)) return@mapNotNull null
        LiveProgram(
          id = "${LiveProgram.listedPrefix}${listing.id}:${fields[0]}",
          channelID = listing.id,
          name = fields[2],
          episodeTitle = fields[3].nonBlank,
          overview = fields[4].nonBlank,
          start = start,
          end = end,
        )
      }
  }
}

/**
 * Finds the programs in a guide file that comes in pieces, and keeps those of
 * some channels between two times, one line each.
 */
// an xml parser needs minutes for the half gigabyte of the US. this looks for the
// few tags it needs, and reads only the start tag of a program it drops.
internal class ProgramScanner(
  private val ids: Set<String>,
  private val window: ClosedFloatingPointRange<Double>,
  /** Where the kept lines go: a file, so that none of them stay in memory. */
  private val output: OutputStream,
) {
  /** How many bytes are kept so far. */
  var size = 0L
    private set
  val places = LinkedHashMap<String, LongRange>()

  /** The different channels of the site's own since the last one that people made. */
  var strangers = 0
    private set
  private var last: String? = null

  private var buffer = ByteArray(1 shl 19)
  private var count = 0

  fun add(piece: ByteArray, length: Int = piece.size) {
    if (count + length > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, count + length))
    System.arraycopy(piece, 0, buffer, count, length)
    count += length
    var used = 0
    var isOpen = false
    while (true) {
      val start = find(programme, used, count)
      if (start < 0) break
      val end = find(programmeEnd, start, count)
      if (end < 0) {
        // no program is this long. one that is, is not a program.
        used = if (count - start > maxProgram) start + programme.size else start
        isOpen = true
        break
      }
      read(start, end)
      used = end + programmeEnd.size
    }
    // a tag can lie across two pieces.
    if (!isOpen) used = maxOf(used, count - 10)
    System.arraycopy(buffer, used, buffer, 0, count - used)
    count -= used
  }

  private fun read(from: Int, to: Int) {
    val head = find(">", from, to)
    if (head < 0) return
    val channel = attribute(" channel=\"", from, head)
    if (channel != null) {
      // one byte each, so the same bytes and no others give the same text.
      val written = String(buffer, channel.first, channel.last + 1 - channel.first, Charsets.ISO_8859_1)
      if (written != last) {
        last = written
        strangers = if (written.any { it in 'A'..'Z' }) 0 else strangers + 1
      }
    }
    val start = attribute(" start=\"", from, head)?.let { time(it.first, it.last + 1) } ?: return
    val end = attribute(" stop=\"", from, head)?.let { time(it.first, it.last + 1) } ?: return
    if (end <= start || end < window.start || start > window.endInclusive) return
    val id = channel?.let { text(it.first, it.last + 1) } ?: return
    if (id !in ids) return
    val name = element("title", head, to)?.takeIf { it.isNotEmpty() } ?: return
    // the file lists a channel's programs together. one that comes back later keeps its first run.
    val place = places[id]
    if (place != null && place.last + 1 != size) return
    var overview = element("desc", head, to) ?: ""
    if (overview.length > maxOverview) {
      val cut = overview.substring(0, maxOverview)
      overview = cut.substring(0, cut.lastIndexOf(' ').let { if (it < 0) cut.length else it }) + "…"
    }
    val line = "${start.toLong()}\t${end.toLong()}\t$name\t${element("sub-title", head, to) ?: ""}\t$overview\n".encodeToByteArray()
    output.write(line)
    val first = place?.first ?: size
    size += line.size
    places[id] = first until size
  }

  private fun find(word: String, from: Int, to: Int): Int = find(word.encodeToByteArray(), from, to)

  private fun find(word: ByteArray, from: Int, to: Int): Int {
    val first = word[0]
    var at = from
    val last = to - word.size
    while (at <= last) {
      if (buffer[at] == first) {
        var index = 1
        while (index < word.size && buffer[at + index] == word[index]) index += 1
        if (index == word.size) return at
      }
      at += 1
    }
    return -1
  }

  /** Where the value of an attribute is, between its name and the next quote. */
  private fun attribute(name: String, from: Int, to: Int): IntRange? {
    val at = find(name, from, to)
    if (at < 0) return null
    val begin = at + name.length
    val end = find("\"", begin, to)
    return if (end < 0) null else begin until end
  }

  /** The text of the first element of a name, on one line. */
  private fun element(name: String, from: Int, to: Int): String? {
    val open = find("<$name", from, to)
    if (open < 0) return null
    val start = find(">", open + name.length + 1, to)
    if (start < 0 || buffer[start - 1] == '/'.code.toByte()) return null
    val close = find("</$name>", start, to)
    if (close < 0) return null
    return text(start + 1, close).split(whitespace).filter { it.isNotEmpty() }.joinToString(" ")
  }

  private fun text(from: Int, to: Int): String {
    val text = String(buffer, from, to - from, Charsets.UTF_8)
    if (!text.contains('&')) return text
    // the ampersand goes last, so "&amp;lt;" stays as it was written.
    var plain = text
    for ((entity, character) in listOf("&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&apos;" to "'")) plain = plain.replace(entity, character)
    plain = numeric.replace(plain) { match ->
      match.groupValues[2].toIntOrNull(if (match.groupValues[1].isEmpty()) 10 else 16)?.takeIf { Character.isValidCodePoint(it) }
        ?.let { String(Character.toChars(it)) } ?: ""
    }
    return plain.replace("&amp;", "&")
  }

  /** "20261224180000 +0000" in seconds since 1970. */
  // a date formatter takes longer than all the rest of the work.
  private fun time(from: Int, to: Int): Double? = time(buffer, from, to)

  private companion object {
    const val maxOverview = 300
    const val maxProgram = 1 shl 20
    val programme = "<programme".encodeToByteArray()
    val programmeEnd = "</programme>".encodeToByteArray()
    val whitespace = Regex("\\s+")
    val numeric = Regex("&#(x?)([0-9A-Fa-f]+);")

    fun time(bytes: ByteArray, from: Int, to: Int): Double? {
      if (to - from < 14) return null
      fun number(offset: Int, digits: Int): Int? {
        var value = 0
        for (index in from + offset until from + offset + digits) {
          val byte = bytes[index].toInt()
          if (byte !in 48..57) return null
          value = value * 10 + byte - 48
        }
        return value
      }
      val year = number(0, 4) ?: return null
      val month = number(4, 2) ?: return null
      val day = number(6, 2) ?: return null
      val hour = number(8, 2) ?: return null
      val minute = number(10, 2) ?: return null
      val second = number(12, 2) ?: return null
      if (month !in 1..12) return null
      // days since 1970, with the year counted from March so that a leap day comes last.
      val shifted = if (month <= 2) year - 1 else year
      val dayOfYear = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
      val days = 365L * shifted + shifted / 4 - shifted / 100 + shifted / 400 + dayOfYear - 719_468
      var seconds = days * 86400 + hour * 3600 + minute * 60 + second
      if (to - from >= 20) {
        val hours = number(16, 2)
        val minutes = number(18, 2)
        if (hours != null && minutes != null) {
          seconds -= (if (bytes[from + 15] == '-'.code.toByte()) -1 else 1) * (hours * 3600L + minutes * 60)
        }
      }
      return seconds.toDouble()
    }
  }
}
