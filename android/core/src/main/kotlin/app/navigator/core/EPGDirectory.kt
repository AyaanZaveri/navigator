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

// parity: settings.channel-logos
private val networks = setOf(
  "us/abc", "us/abc-west", "us/cbs", "us/cbs-west", "us/fox", "us/fox-west", "us/nbc", "us/nbc-west",
)
private val stationID = Regex("""_[KW][A-Z]{2,3}\.us$""")

/** Keep existing tiles except when a station could have supplied a network's logo
 * or another copy supplies a new picture for the tile's color. */
public fun ChannelLogoSource.tileKey(channel: LiveChannel): String {
  // tiles from before this used iptv-epg are made again, and those of the old choice stay.
  val source = if (this == ChannelLogoSource.server) rawValue else if (channel.identity in networks) "iptv-epg-network" else "iptv-epg"
  val key = "$source ${channel.id} ${channel.logo?.tag.orEmpty()}"
  if (channel.copies.isEmpty()) return key
  val logos = channel.logos
  if (logos.size < 2) return key
  return buildString {
    append(key)
    for (index in 1 until logos.size) append('\u0000').append(logos[index].tag)
  }
}

/**
 * Every address that can have a channel's logo, the best first.
 * `server` is what the server has for it.
 */
public fun ChannelLogoSource.logos(server: List<String>, match: ChannelLogoCatalog.Match?, listing: EPGListing?, identity: String): List<String> {
  if (this == ChannelLogoSource.server) return server
  val own = listing?.takeUnless { it.isOnlyStation(identity) }
  // the last ones are a guess: a machine picked the logo, or many channels share it.
  val sure = listOfNotNull(own?.takeIf { it.isCurated }?.logo, match?.takeUnless { it.isSeries }?.url)
  val rest = listOfNotNull(own?.takeUnless { it.isCurated }?.logo, match?.takeIf { it.isSeries }?.url)
  return sure + server + rest
}

/** A network can share a schedule with a station such as WABC without carrying its logo. */
private fun EPGListing.isOnlyStation(identity: String): Boolean = identity in networks && stationID.containsMatchIn(id)

/** A channel in one of IPTV-EPG's guides. */
public data class EPGListing(
  /** The guide it is in, such as "ca". */
  val country: String,
  /** Its name in that guide's schedule, such as "MP31.ca". */
  val id: String,
  val name: String,
  val logo: String? = null,
) {
  // the site adds thousands of channels by machine, with ids in small letters
  // only, and picks a logo by a loose match: "maplepulse31(mp31).ca" had the
  // one of a channel called pulse.
  /** People made this entry, so its name and its logo are right. */
  public val isCurated: Boolean get() = id.any { it.isUpperCase() }
}

// it began as the source of the logos only, and the saved choice keeps its key.
// portal hop's guide source. its guide files are large, 370 MB for the US, but
// each one starts with its channel list, so a phone can stop after about 1 MB.
/**
 * The channels of iptv-epg.org, one country at a time: names and logos.
 * [EPGSchedules] has what is on them.
 */
class EPGDirectory internal constructor(
  private val folder: File,
  private val session: OkHttpClient = NavigatorHttp.default,
  /** The data saver is on, so nothing loads. The app knows. */
  private val isConstrained: () -> Boolean = { false },
  /** The network is metered, so only the lists that a row needs load. */
  private val isMetered: () -> Boolean = { false },
) {
  private val mutex = Mutex()
  // a download outlives the row that asked for it, so another row can use it.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val lists = mutableMapOf<String, Deferred<Map<String, EPGListing>?>>()

  /** The lists that are in, for a caller that cannot wait. One country's channels, by `ChannelIdentity.key`. */
  private val ready = mutableMapOf<String, Map<String, EPGListing>>()
  private val failed = mutableMapOf<String, Instant>()
  private val arrivals = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /**
   * One channel by its identity, or null when its country's list does not
   * have it. Waits for a list that must come from the network, and throws
   * when it does not come.
   */
  public suspend fun listing(identity: String): EPGListing? {
    val (country, name) = split(identity) ?: return null
    val code = file(country) ?: return null
    val guide = list(code) ?: throw IOException("the guide list is unavailable")
    return guide[code + name]
  }

  /**
   * The channels whose logo is not here, so another source can have the best
   * one. Waits for the lists. A channel of a list that does not come is left
   * out, since nobody knows.
   */
  public suspend fun withoutLogo(identities: Set<String>): Set<String> {
    val found = HashSet<String>()
    for ((country, names) in identities.groupBy { identity -> split(identity)?.let { file(it.first) } }) {
      if (country == null) {
        found += names
        continue
      }
      val guide = list(country) ?: continue
      found += names.filter { identity ->
        val listing = split(identity)?.let { guide[country + it.second] }
        listing == null || !listing.isCurated || listing.logo == null || listing.isOnlyStation(identity)
      }
    }
    return found
  }

  /**
   * The channels the lists know, by identity. Does not wait for a list
   * that must come from the network: [changes] says when it is in.
   * `isWhole` is for all channels of a server, which can need every list.
   */
  internal suspend fun listings(identities: List<String>, isWhole: Boolean = false): Map<String, EPGListing> {
    val found = mutableMapOf<String, EPGListing>()
    for ((country, names) in identities.mapNotNull { split(it) }.groupBy { it.first }) {
      val code = file(country) ?: continue
      if (mutex.withLock { ready[code] } == null) prepare(code, loads = !isWhole || !isMetered())
      val guide = mutex.withLock { ready[code] } ?: continue
      for ((_, name) in names) guide[code + name]?.let { found[country + name] = it }
    }
    return found
  }

  /** "ca/mp31" is "/mp31" of Canada. */
  private fun split(identity: String): Pair<String, String>? {
    val slash = identity.indexOf('/')
    return if (slash < 0) null else identity.substring(0, slash) to identity.substring(slash)
  }

  /** Every channel of one country's schedule that a listing can name. */
  internal suspend fun scheduleIDs(code: String): Set<String> =
    mutex.withLock { ready[code]?.values?.map { it.id }?.toSet() } ?: emptySet()

  /** Says when a list arrives. */
  internal fun changes(): Flow<Unit> = arrivals

  /** Uses the saved list at once, also an old one, and leaves a download for later. */
  private suspend fun prepare(code: String, loads: Boolean) {
    val file = File(folder, "$code.tsv")
    if (mutex.withLock { lists[code] } == null) {
      val saved = withContext(Dispatchers.IO) { read(file, code) }
      if (saved != null) mutex.withLock { if (ready[code] == null) ready[code] = saved }
    }
    if (loads && mutex.withLock { lists[code] } == null) scope.launch { list(code) }
  }

  private suspend fun list(country: String): Map<String, EPGListing>? {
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

  private suspend fun load(country: String, file: File): Map<String, EPGListing>? {
    val saved = file.lastModified()
    if (saved > 0 && System.currentTimeMillis() - saved < lifetime.toMillis()) read(file, country)?.let { return it }
    val xml = download(country) ?: return read(file, country)
    val list = guide(xml, country)
    if (list.isEmpty()) return read(file, country)
    runCatching {
      folder.mkdirs()
      // the prefix needs three letters, more than a country's code has.
      val temporary = File.createTempFile("guide-$country", ".tmp", folder)
      temporary.writeText(list.entries.joinToString("") { "${it.key}\t${it.value.id}\t${it.value.name}\t${it.value.logo.orEmpty()}\n" })
      Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    return list
  }

  private fun read(file: File, country: String): Map<String, EPGListing>? {
    val text = runCatching { file.readText() }.getOrNull() ?: return null
    val guide = LinkedHashMap<String, EPGListing>()
    for (line in text.split('\n')) {
      val fields = line.split('\t')
      // a file from an older version has other rows.
      if (fields.size == 4 && "/" in fields[0]) guide[fields[0]] = EPGListing(country, fields[1], fields[2], fields[3].ifEmpty { null })
    }
    return guide.ifEmpty { null }
  }

  private suspend fun download(country: String): ByteArray? {
    if (isConstrained()) return null
    for (address in addresses(country)) runCatchingCancellable { head(address) }.getOrNull()?.let { return it }
    return null
  }

  /** Reads the file until its first program, then drops the rest. */
  private suspend fun head(address: String): ByteArray {
    val client = session.newBuilder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    val response = client.send(Request.Builder().url(address).build())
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

    /** Sets the folder of `shared`, such as `File(context.cacheDir, "EPGChannels")`, and what the network is good for. */
    fun configureShared(folder: File, isConstrained: () -> Boolean = { false }, isMetered: () -> Boolean = { false }) {
      configured = EPGDirectory(folder, isConstrained = isConstrained, isMetered = isMetered)
    }

    /** The guide file for a country as `ChannelIdentity` writes it. */
    internal fun file(country: String): String? {
      // most channels for all of Latin America are in the list of Mexico.
      val code = if (country == "lam") "mx" else country
      return code.takeIf { it in countries }
    }

    /** Where a guide file is. The one of the UK has moved before. */
    internal fun addresses(country: String): List<String> =
      (if (country == "uk") listOf("uk", "gb") else listOf(country)).map { "https://iptv-epg.org/files/epg-$it.xml.gz" }

    /** The countries that have a guide file. */
    internal val countries: Set<String> = (
      "ae al am ar at au ba be bg bo br bs by ca ch cl cn co cr cw cy cz de dk do ec ee eg en es fi fr ge gh gr gt hk hn hr hu id ie il in is it " +
        "jm jp ke kr kz lb lt lu lv ma md me mk mt mx my ng ni nl no nz pa pe ph pk pl pr pt py qa ro rs ru sa se sg si sk sv th tn tr tt tw tz ua " +
        "ug uk us uy uz ve vn za zw"
      ).split(" ").toSet()

    private val lifetime = Duration.ofDays(7)
    private val retryAfter = Duration.ofSeconds(600)
    /** Far more than the longest list. Ends the download if the file changes its order. */
    private const val maxListBytes = 24_000_000

    internal fun guide(xml: ByteArray, country: String): Map<String, EPGListing> {
      val reader = ChannelReader()
      // the list is cut inside a program, so close it by hand.
      val end = lastEnd(xml, "</channel>".encodeToByteArray())
      if (end < 0) return emptyMap()
      val closed = ByteArrayOutputStream(end + 5).apply {
        write(xml, 0, end)
        write("</tv>".encodeToByteArray())
      }
      // a bad byte ends the parse, and the channels before it still count.
      runCatching { SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(closed.toByteArray()), reader) }
      return listings(reader.found, country)
    }

    private val tagPrefix = Regex("([A-Z]{2,9}) - ")
    // swift's \b after the sign breaks words the unicode way.
    private val stationName = Regex("^([A-Za-z]+)( East| West)? ([KW][A-Z]{2,3})(?![\\p{L}\\p{M}\\p{Nd}_.]|[':’·](?=\\p{L}))")
    private val notSigns = setOf("KIDS", "WEST", "WILD")

    /**
     * Channels by identity. The names start with their country: "CA - MP 31".
     * The others, such as "DKO - VORN+ 058", are some provider's event feeds,
     * and their numbers mean nothing to another provider.
     */
    internal fun listings(found: List<Triple<String, String, String?>>, country: String): Map<String, EPGListing> {
      // what people made speaks for the channel, and then an entry without "4K" in
      // its name, since a feed with it has a schedule of its own.
      val ranks = List(4) { mutableListOf<Pair<String, EPGListing>>() }
      for ((id, original, logo) in found) {
        if (id.isEmpty()) continue
        var name = original.trim { it in '\u0009'..'\u000D' || it == '\u0085' || it == '\u2028' || it == '\u2029' || Character.isSpaceChar(it) }
          .replace("\t", " ")
        val tag = tagPrefix.matchAt(name, 0)
        if (tag != null) {
          if (ChannelName.country(tag.groupValues[1]) != country) continue
          name = name.substring(tag.range.last + 1)
        }
        val keys = mutableListOf<String>()
        // "ABC East WABC" is the network and its station in New York.
        val sign = if (country == "us") stationName.find(name) else null
        if (sign != null && sign.groupValues[3] !in notSigns) {
          keys += ChannelIdentity.stationKey(sign.groupValues[3], network = sign.groupValues[1])
          sign.groups[2]?.let { name = sign.groupValues[1] + it.value }
        }
        ChannelIdentity.key(name, country)?.let { keys += it }
        val listing = EPGListing(country, id, cased(name, like = id), logo)
        val isPlain = ChannelIdentity(name).quality == ChannelQuality()
        for (key in keys) {
          if (!key.startsWith("us/=") || country == "us") ranks[(if (listing.isCurated) 0 else 2) + (if (isPlain) 0 else 1)].add(key to listing)
        }
      }
      val listings = LinkedHashMap<String, EPGListing>()
      for (rank in ranks) for ((key, listing) in rank) if (key !in listings) listings[key] = listing
      return listings
    }

    /** "KITE CHANNEL" with the ID "KiteChannel.ca" is Kite Channel. */
    internal fun cased(name: String, like: String): String {
      if (name != name.uppercase(Locale.ROOT) || name.codePoints().noneMatch { isLetter(it) } || like == like.lowercase(Locale.ROOT)) return name
      val letters = like.substringBefore('.').filter { isLetter(it.code) || isNumber(it.code) }
      var place = 0
      val cased = StringBuilder()
      for (character in name) {
        if (!isLetter(character.code) && !isNumber(character.code)) {
          cased.append(character)
          continue
        }
        if (place >= letters.length) return name
        val next = letters[place++]
        if (next.uppercase(Locale.ROOT) != character.uppercase(Locale.ROOT)) return name
        cased.append(next)
      }
      return if (place == letters.length) cased.toString() else name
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
