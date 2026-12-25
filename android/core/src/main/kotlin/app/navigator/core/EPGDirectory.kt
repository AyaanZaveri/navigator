package app.navigator.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater
import javax.xml.parsers.SAXParserFactory
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** A channel in one of IPTV-EPG's guides. */
public data class EPGListing(
  /** The guide it is in, such as "ca". */
  val country: String,
  /** Its name in that guide's schedule, such as "CP24.ca". */
  val id: String,
  val name: String,
)

// it began as the source of the logos only, and the saved choice keeps its key.
// portal hop's guide source. its guide files are large, 60 MB for the US, but
// each one starts with its channel list, so a phone can stop after about 1 MB.
/**
 * The channels of iptv-epg.org, one country at a time: names and logos.
 * [EPGSchedules] has what is on them.
 */
class EPGDirectory internal constructor(
  private val folder: File,
  private val session: OkHttpClient = NavigatorHttp.default,
) {
  /** One country's list. */
  internal data class Guide(
    /** By the letters and digits of the name. */
    val logos: Map<String, String> = emptyMap(),
    /** By `ChannelIdentity.key`. */
    val listings: Map<String, EPGListing> = emptyMap(),
  )

  private val mutex = Mutex()
  // a download outlives the row that asked for it, so another row can use it.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val lists = mutableMapOf<String, Deferred<Guide?>>()

  /** The lists that are in, for a caller that cannot wait. */
  private val ready = mutableMapOf<String, Guide>()
  private val failed = mutableMapOf<String, Instant>()
  private val arrivals = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /** The logo's address, or null. */
  suspend fun logo(name: String, region: String? = Locale.getDefault().country.ifEmpty { null }): String? {
    val parsed = ChannelName(name)
    val wanted = listOfNotNull(parsed.country, if (parsed.country == null) region?.lowercase(Locale.ROOT) else null, "us")
    val tried = mutableSetOf<String>()
    for (country in wanted.mapNotNull { file(it) }) {
      if (!tried.add(country)) continue
      // a channel from abroad is often not the US one of the same name.
      val isAbroad = country == "us" && parsed.country != null && parsed.country != "us"
      if (isAbroad && !parsed.isCountryGuessed) break
      val list = list(country)?.logos ?: continue
      for (key in parsed.keys) if (!isAbroad || parsed.travels(key)) list[key]?.let { return it }
    }
    return null
  }

  /**
   * The channels the lists know, by identity. Does not wait for a list
   * that must come from the network: [changes] says when it is in.
   */
  internal suspend fun listings(identities: List<String>): Map<String, EPGListing> {
    val found = mutableMapOf<String, EPGListing>()
    for ((country, names) in identities.groupBy { it.substringBefore('/') }) {
      val code = file(country) ?: continue
      if (mutex.withLock { ready[code] } == null) prepare(code)
      val guide = mutex.withLock { ready[code] } ?: continue
      val own = if (code == "gb") "uk" else code
      for (name in names) guide.listings[own + name.drop(country.length)]?.let { found[name] = it }
    }
    return found
  }

  /** Every channel of one country's schedule that a listing can name. */
  internal suspend fun scheduleIDs(code: String): Set<String> =
    mutex.withLock { ready[code]?.listings?.values?.map { it.id }?.toSet() } ?: emptySet()

  /** Says when a list arrives. */
  internal fun changes(): Flow<Unit> = arrivals

  /** Uses the saved list at once, also an old one, and leaves a download for later. */
  private suspend fun prepare(code: String) {
    val file = File(folder, "$code.tsv")
    if (mutex.withLock { lists[code] } == null) {
      val saved = withContext(Dispatchers.IO) { read(file, code) }
      if (saved != null) mutex.withLock { if (ready[code] == null) ready[code] = saved }
    }
    if (mutex.withLock { lists[code] } == null) scope.launch { list(code) }
  }

  private suspend fun list(country: String): Guide? {
    val task = mutex.withLock {
      lists[country] ?: run {
        val last = failed[country]
        if (last != null && Duration.between(last, Instant.now()) < retryAfter) return null
        // one download for all the rows that ask at once.
        scope.async {
          val found = load(country, File(folder, "$country.tsv"))
          var isNew = false
          mutex.withLock {
            if (found == null) {
              lists.remove(country)
              failed[country] = Instant.now()
            } else if (ready[country] != found) {
              ready[country] = found
              isNew = true
            }
          }
          if (isNew) arrivals.tryEmit(Unit)
          found
        }.also { lists[country] = it }
      }
    }
    return task.await()
  }

  private suspend fun load(country: String, file: File): Guide? {
    val saved = file.lastModified()
    if (saved > 0 && System.currentTimeMillis() - saved < lifetime.toMillis()) read(file, country)?.let { return it }
    val xml = runCatchingCancellable { download(country) }.getOrNull() ?: return read(file, country)
    val list = guide(xml, country)
    if (list.logos.isEmpty()) return read(file, country)
    runCatching {
      folder.mkdirs()
      // the prefix needs three letters, more than a country's code has.
      val temporary = File.createTempFile("guide-$country", ".tmp", folder)
      temporary.writeText(
        list.logos.entries.joinToString("") { "L\t${it.key}\t${it.value}\n" } +
          list.listings.entries.joinToString("") { "C\t${it.key}\t${it.value.id}\t${it.value.name}\n" },
      )
      Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    return list
  }

  private fun read(file: File, country: String): Guide? {
    val text = runCatching { file.readText() }.getOrNull() ?: return null
    val logos = LinkedHashMap<String, String>()
    val listings = LinkedHashMap<String, EPGListing>()
    for (line in text.split('\n')) {
      val fields = line.split('\t').filter { it.isNotEmpty() }
      if (fields.size == 3 && fields[0] == "L") logos[fields[1]] = fields[2]
      if (fields.size == 4 && fields[0] == "C") listings[fields[1]] = EPGListing(country, fields[2], fields[3])
    }
    return if (logos.isEmpty()) null else Guide(logos, listings)
  }

  /** Reads the file until its first program, then drops the rest. */
  private suspend fun download(country: String): ByteArray {
    val client = session.newBuilder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    val response = client.send(Request.Builder().url("https://iptv-epg.org/files/epg-$country.xml.gz").build())
    response.use {
      if (response.code != 200) throw IOException("bad server response ${response.code}")
      val stream = response.body.byteStream()
      GuideHead().use { list ->
        val chunk = ByteArray(32_768)
        while (true) {
          var filled = 0
          while (filled < chunk.size) {
            val read = stream.read(chunk, filled, chunk.size - filled)
            if (read < 0) break
            filled += read
          }
          list.add(chunk, 0, filled)
          if (filled < chunk.size || list.isComplete || list.size > maxListBytes) break
        }
        // closing the response drops the rest of the file.
        return list.xml
      }
    }
  }

  private class ChannelReader : DefaultHandler() {
    val found = mutableListOf<Triple<String, String, String?>>()
    private var id = ""
    private val name = StringBuilder()
    private var icon: String? = null
    private var isName = false

    override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
      when (qName.orEmpty().ifEmpty { localName.orEmpty() }) {
        "channel" -> {
          id = attributes.getValue("id").orEmpty()
          name.clear()
          icon = null
        }
        "display-name" -> isName = name.isEmpty()
        "icon" -> icon = attributes.getValue("src")?.takeIf { it.startsWith("https://") }?.let { encodedURL(it) }
      }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
      if (isName) name.appendRange(ch, start, start + length)
    }

    override fun endElement(uri: String?, localName: String?, qName: String?) {
      val element = qName.orEmpty().ifEmpty { localName.orEmpty() }
      if (element == "display-name") isName = false
      if (element == "channel" && name.isNotEmpty()) found += Triple(id, name.toString(), icon)
    }

    // a guide may name a DTD, which must never be fetched.
    override fun resolveEntity(publicId: String?, systemId: String?): InputSource = InputSource(ByteArrayInputStream(ByteArray(0)))
  }

  companion object {
    @Volatile private var configured: EPGDirectory? = null

    /** The app-wide directory. The app calls `configureShared` at launch. */
    val shared: EPGDirectory
      get() = configured ?: error(
        "EPGDirectory.shared is not configured. Call EPGDirectory.configureShared(folder) at app launch.",
      )

    /** Sets the folder of `shared`, such as `File(context.cacheDir, "EPGChannels")`. */
    fun configureShared(folder: File) {
      configured = EPGDirectory(folder)
    }

    /** The guide file for a country as `ChannelIdentity` writes it. */
    internal fun file(country: String): String? {
      // most channels for all of Latin America are in the list of Mexico.
      val code = if (country == "uk") "gb" else if (country == "lam") "mx" else country
      return code.takeIf { it in countries }
    }

    /** The countries that have a guide file. */
    internal val countries: Set<String> = (
      "al ar am au at bs by be bo ba br bg ca cl co cr hr cw cz dk do eg sv fi fr ge de gh gr gt hn hk hu is in id il it jm lb lt lu " +
        "mk my mt mx me nl nz ni ng no py pe ph pl pt ro ru rs sg si za kr es se ch tw th tt tr ug ua ae gb us uy ve zw"
      ).split(" ").toSet()

    private val lifetime = Duration.ofDays(7)
    private val retryAfter = Duration.ofSeconds(600)
    /** Far more than the longest list. Ends the download if the file changes its order. */
    private const val maxListBytes = 12_000_000

    private val countryPrefix = Regex("^[A-Z]{2,4}[\\s\\p{Z}]-[\\s\\p{Z}]")
    private val largePicture = Regex("(?:4k|8k|uhd)", RegexOption.IGNORE_CASE)
    private val trailingStation = Regex("[\\s\\p{Z}]([KW][A-Z]{2,3})$")

    internal fun guide(xml: ByteArray, country: String): Guide {
      val reader = ChannelReader()
      // the list is cut inside a program, so close it by hand.
      val end = lastEnd(xml, "</channel>".encodeToByteArray())
      if (end < 0) return Guide()
      val closed = ByteArrayOutputStream(end + 5).apply {
        write(xml, 0, end)
        write("</tv>".encodeToByteArray())
      }
      // a bad byte ends the parse, and the channels before it still count.
      runCatching { SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(closed.toByteArray()), reader) }
      return Guide(
        logos = logos(reader.found.mapNotNull { (_, name, icon) -> icon?.let { name to it } }),
        listings = listings(reader.found.map { it.first to it.second }, country),
      )
    }

    private val tagPrefix = Regex("([A-Z]{2,9}) - ")
    private val stationName = Regex("^([A-Za-z]+)( East| West)? ([KW][A-Z]{2,3})\\b(?!\\.)")

    /**
     * Channels by identity. The names start with their country: "CA - CP 24".
     * The others, such as "DKO - ESPN+ 058", are some provider's event feeds,
     * and their numbers mean nothing to another provider.
     */
    internal fun listings(found: List<Pair<String, String>>, country: String): Map<String, EPGListing> {
      val own = if (country == "gb") "uk" else country
      val listings = LinkedHashMap<String, EPGListing>()
      val tagged = mutableListOf<Pair<String, EPGListing>>()
      for ((id, original) in found) {
        if (id.isEmpty()) continue
        var name = original.trim().replace("\t", " ")
        val tag = tagPrefix.matchAt(name, 0)
        if (tag != null) {
          if (ChannelName.country(tag.groupValues[1]) != own) continue
          name = name.substring(tag.range.last + 1)
        }
        val keys = mutableListOf<String>()
        // "ABC East WABC" is the network and its station in New York.
        val sign = stationName.find(name)
        if (sign != null && sign.groupValues[3] !in listOf("KIDS", "WEST", "WILD")) {
          keys += ChannelIdentity.stationKey(sign.groupValues[3], network = sign.groupValues[1])
          sign.groups[2]?.let { name = sign.groupValues[1] + it.value }
        }
        val parsed = ChannelIdentity(name)
        ChannelIdentity.key(name, own)?.let { keys += it }
        val listing = EPGListing(country, id, cased(name, like = id))
        for (key in keys) {
          if (key.startsWith("us/=") && own != "us") continue
          // a feed with "4K" in its name has a schedule of its own, so the plain one speaks for the channel.
          if (parsed.quality == ChannelQuality()) {
            if (key !in listings) listings[key] = listing
          } else {
            tagged += key to listing
          }
        }
      }
      for ((key, listing) in tagged) if (key !in listings) listings[key] = listing
      return listings
    }

    /** "GOLF CHANNEL" with the ID "GolfChannel.ca" is Golf Channel. */
    internal fun cased(name: String, like: String): String {
      if (name != name.uppercase(Locale.ROOT) || name.none { it.isLetter() }) return name
      val letters = like.takeWhile { it != '.' }.filter { it.isLetterOrDigit() }
      var place = 0
      val cased = StringBuilder()
      for (character in name) {
        if (!character.isLetterOrDigit()) {
          cased.append(character)
          continue
        }
        if (place >= letters.length) return name
        val next = letters[place++]
        if (next.uppercase() != character.uppercase()) return name
        cased.append(next)
      }
      return if (place == letters.length) cased.toString() else name
    }

    /** Logos by channel key. A plain name wins over the same name with a tag. */
    internal fun logos(found: List<Pair<String, String>>): Map<String, String> {
      val logos = LinkedHashMap<String, String>()
      // Normalize each channel once. Plain names win even when their HD copies come first.
      val tagged = mutableListOf<Triple<String, String, String>>()
      fun add(key: String, bare: String, icon: String) {
        if (key in logos) return
        logos[key] = icon
        val station = trailingStation.find(bare)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        if (station != null && station !in logos) logos[station] = icon
      }
      for ((name, icon) in found) {
        val plain = name.replaceFirst(countryPrefix, "")
        if (containsWord(largePicture, plain)) continue
        val bare = ChannelName.withoutTags(plain)
        val key = ChannelLogoCatalog.key(bare)
        if (key.length <= 1) continue
        if (bare != plain && ChannelLogoCatalog.key(plain) != key) {
          tagged += Triple(key, bare, icon)
        } else {
          add(key, bare, icon)
        }
      }
      for ((key, bare, icon) in tagged) add(key, bare, icon)
      return logos
    }

    /** Where the last `mark` in `bytes` ends, or -1. */
    private fun lastEnd(bytes: ByteArray, mark: ByteArray): Int {
      for (start in bytes.size - mark.size downTo 0) {
        if (mark.indices.all { bytes[start + it] == mark[it] }) return start + mark.size
      }
      return -1
    }
  }
}

/**
 * Unpacks a gzip file piece by piece, up to its first program. The first
 * piece must hold the whole gzip header, which is under a kilobyte.
 */
internal class GuideHead : AutoCloseable {
  var isComplete = false
    private set

  private val output = Output()
  private var inflater: Inflater? = null

  /** A copy of what is unpacked so far. */
  val xml: ByteArray get() = output.toByteArray()
  val size: Int get() = output.size()

  fun add(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
    if (isComplete || length <= 0) return
    var start = offset
    var count = length
    var inflater = inflater
    if (inflater == null) {
      // the header is read by hand, as in swift, and the rest is raw deflate.
      val body = bodyStart(data.copyOfRange(offset, offset + min(length, 4096))) ?: throw IOException("cannot decode the guide file")
      start += body
      count -= body
      inflater = Inflater(true).also { this.inflater = it }
    }
    // the word can lie across two pieces.
    val from = max(0, output.size() - 16)
    inflater.setInput(data, start, count)
    val piece = ByteArray(65_536)
    while (true) {
      val made = inflater.inflate(piece)
      if (made == 0) break
      output.write(piece, 0, made)
    }
    isComplete = output.contains(programme, from)
  }

  override fun close() {
    inflater?.end()
  }

  private class Output : ByteArrayOutputStream() {
    fun contains(mark: ByteArray, from: Int): Boolean {
      for (start in from..count - mark.size) {
        if (mark.indices.all { buf[start + it] == mark[it] }) return true
      }
      return false
    }
  }

  internal companion object {
    val programme = "<programme".encodeToByteArray()

    internal fun bodyStart(bytes: ByteArray): Int? {
      if (bytes.size <= 10 || bytes[0] != 0x1F.toByte() || bytes[1] != 0x8B.toByte() || bytes[2] != 8.toByte()) return null
      val flags = bytes[3].toInt()
      var index = 10
      if (flags and 4 != 0) {
        if (bytes.size <= 12) return null
        index += 2 + (bytes[10].toInt() and 0xFF) + ((bytes[11].toInt() and 0xFF) shl 8)
      }
      // a file name and a comment, each ended by a zero.
      for (flag in intArrayOf(8, 16)) {
        if (flags and flag == 0) continue
        while (index < bytes.size && bytes[index] != 0.toByte()) index += 1
        if (index >= bytes.size) return null
        index += 1
      }
      if (flags and 2 != 0) index += 2
      return index.takeIf { it < bytes.size }
    }
  }
}
