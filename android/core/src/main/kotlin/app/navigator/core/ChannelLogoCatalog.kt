package app.navigator.core

import java.text.Normalizer
import java.util.Locale

// iptv providers often send logos under 300 pixels wide, or none. two public
// collections hold sharp ones, but they know channels by name only, so the
// match must be exact: a soft logo is better than another channel's logo.
/**
 * Finds a sharp logo for a channel by its name.
 *
 * The index is `resources/ChannelLogos.tsv`, a copy of the Swift app's file from
 * `scripts/channel-logos/build_index.py`. Pictures stay on their own hosts.
 * The first use of [shared] reads the file, so keep it off the main thread.
 */
class ChannelLogoCatalog private constructor() {
  data class Match(
    val url: String,
    /**
     * The logo of the service or league and not the channel itself:
     * Peacock for "Peacock 12: Lakers at Nets". Better than no logo only.
     */
    val isSeries: Boolean,
  )

  /**
   * Sorted rows of key, country and address, searched in place: a
   * dictionary of 22,000 names would cost far more time and memory.
   */
  private val rows: ByteArray = NavigatorResources.bytes("ChannelLogos.tsv")

  /**
   * The logo of a channel, by every name that lists give it. `region` is
   * the viewer's own country, for a feed whose name does not say one.
   */
  fun match(channel: LiveChannel, region: String? = currentRegion()): Match? {
    val known = ChannelIdentity.names(channel.identity)
    val words = if (known == null) emptyList() else ChannelIdentity(channel.serverName, group = channel.group).words
    if (known != null) address(known.names, known.country, words)?.let { return Match(it, isSeries = false) }
    // one event's feed has no identity, but its name can say whose it is.
    val parsed = ChannelName(channel.serverName)
    if (known == null) {
      for (key in parsed.keys) {
        address(key, parsed.country, region, abroad = parsed.travels(key))?.let { return Match(it, isSeries = false) }
      }
    }
    // "LAT" and "CARIB" are many countries.
    val country = known?.country ?: parsed.country
    if (country == "lam" || country == "car") {
      parsed.rareKeys.firstNotNullOfOrNull { onlyAddress(it) }?.let { return Match(it, isSeries = false) }
    }
    for ((key, only) in parsed.fallbacks) {
      val url = if (only != null) {
        lookup(key)[only]?.let { url(it) }
      } else {
        address(key, null, region, abroad = false) ?: onlyAddress(key)
      }
      if (url != null) return Match(url, isSeries = false)
    }
    for (key in parsed.seriesKeys) {
      address(key, parsed.country, region, abroad = true)?.let { return Match(it, isSeries = true) }
    }
    return known?.let { family(words, it.country) }?.let { Match(it, isSeries = true) }
  }

  /** The channel a longer name starts with: BBC One for "BBC One East". */
  private fun family(words: List<String>, country: String): String? {
    // a game is not from the channel of its first team.
    if (words.size <= 1 || words.any { it.lowercase(Locale.ROOT) in games }) return null
    for (count in words.size - 1 downTo 1) {
      val name = key(words.subList(0, count).joinToString(""))
      // one word alone is a family only when it has local stations or numbers: "Premiere 2".
      val isFamily = count > 1 || name in networks || (country == "ca" && name in setOf("city", "global")) ||
        (name.length > 3 && !isGeneric(name) && words.drop(1).all { word -> word.codePoints().allMatch { isNumber(it) } })
      if (!isFamily) return null
      for (near in near(country)) best(name, near)?.let { return url(it) }
    }
    return null
  }

  /**
   * The best address for one of a channel's names: from its own country,
   * from one that gets the same channels, or from abroad.
   */
  private fun address(names: List<String>, country: String, words: List<String>): String? {
    val written = key(words.joinToString(""))
    for (near in near(country)) {
      for (name in names) best(name, near)?.let { return url(it) }
      // "NBA TV Canada", when its own country writes it out.
      lookup(written)[near]?.let { return url(it) }
    }
    for (name in names) {
      for (other in elsewhere) best(name, other, abroad = written)?.let { return url(it) }
    }
    // "Mediaset Italia" is one brand, wherever it is from. "Next TV" and "RTL II" are not.
    val long = words.map { key(it) }.filter { it.length > 2 && it != "the" && it !in endings }
    if (!(long.size > 1 || long.any { it.length > 7 }) || !written.all { it.isLetter() } ||
      written.startsWith("sky") || written.startsWith("rtl") || !travels(written, written)
    ) {
      return null
    }
    val found = lookup(written).entries.sortedBy { it.key }.map { it.value }
    return (found.firstOrNull { it.startsWith("t:") } ?: found.firstOrNull())?.let { url(it) }
  }

  /** One country's address for a name with any ending. `abroad` is the whole name of a channel from elsewhere. */
  private fun best(name: String, country: String, abroad: String? = null): String? {
    var first: String? = null
    // the ending first: "CBS Sports" alone is a brand, and "NFL" is the league.
    for (ending in endings) {
      for (the in articles) {
        val key = the + name + ending
        if (abroad != null && !travels(key, abroad, ending, isInternational = country == "int")) continue
        val found = lookup(key)[country] ?: continue
        // this collection has one hand and one size, so its logos look alike.
        if (found.startsWith("t:")) return found
        if (first == null) first = found
      }
    }
    return first
  }

  private fun address(key: String, country: String?, region: String?, abroad: Boolean): String? {
    // "24/7" and "100" are hardly channels without their country.
    if (key.length <= 1 || country == null && key.all { it.isDigit() }) return null
    val found = lookup(key)
    if (found.isEmpty()) return null
    val order = mutableListOf<String>()
    if (country != null) {
      order += country
      if (country in ChannelName.latin) order += "lam"
      // a brand such as MTV or Eurosport 1 looks the same abroad. "Canal 5" and "RTL 4" do not.
      if (abroad && (key.all { it.isLetter() } || key.count { it.isLetter() } > 7) && !isGeneric(key)) order += elsewhere
    } else {
      order += listOfNotNull(region?.let { code(it) }, "us", "uk", "int")
    }
    return order.firstNotNullOfOrNull { found[it] }?.let { url(it) }
  }

  // "Alice" the series is not Alice of Italy, but nobody else is "TSN 1".
  /** The address of a name that no country near the viewer has and only one other does. */
  private fun onlyAddress(key: String): String? = lookup(key).values.singleOrNull()?.let { url(it) }

  /** Every address for one key, by country. */
  internal fun lookup(key: String): Map<String, String> {
    val wanted = (key + "\t").encodeToByteArray()
    var low = 0
    var high = rows.size
    while (low < high) {
      val start = lineStart((low + high) / 2)
      if (precedes(start, wanted)) {
        val end = newline(start)
        low = (if (end < 0) rows.size - 1 else end) + 1
      } else {
        high = start
      }
    }
    val found = LinkedHashMap<String, String>()
    while (low < rows.size && startsWith(low, wanted)) {
      val newline = newline(low)
      val end = if (newline < 0) rows.size else newline
      val fields = rows.decodeToString(low, end).split('\t').filter { it.isNotEmpty() }
      if (fields.size == 3) found[fields[1]] = fields[2]
      low = end + 1
    }
    return found
  }

  private fun lineStart(index: Int): Int {
    var start = index
    while (start > 0 && rows[start - 1] != NEWLINE) start -= 1
    return start
  }

  private fun newline(from: Int): Int {
    for (index in from until rows.size) if (rows[index] == NEWLINE) return index
    return -1
  }

  /** Whether the row's first bytes sort before `wanted`, byte by byte as unsigned values. */
  private fun precedes(start: Int, wanted: ByteArray): Boolean {
    for (index in wanted.indices) {
      if (start + index >= rows.size) return true
      val here = rows[start + index].toInt() and 0xFF
      val there = wanted[index].toInt() and 0xFF
      if (here != there) return here < there
    }
    return false
  }

  private fun startsWith(start: Int, wanted: ByteArray): Boolean =
    start + wanted.size <= rows.size && wanted.indices.all { rows[start + it] == wanted[it] }

  companion object {
    val shared: ChannelLogoCatalog by lazy { ChannelLogoCatalog() }

    // keep in step with build_index.py.
    private const val tvLogosRevision = "d32e347bb7c4c640dceec23957802ad9182f58a6"

    private const val NEWLINE = '\n'.code.toByte()

    private val networks = setOf("abc", "cbs", "nbc", "fox", "pbs", "cw", "metv", "telemundo", "univision", "unimas", "cbc", "ctv", "itv", "wwe")
    private val endings = listOf("channel", "network", "tv", "")
    private val articles = listOf("", "the")
    private val elsewhere = listOf("int", "us", "uk")
    private val games = setOf("vs", "vs.", "v", "at", "@", "-")
    private val generic = listOf("canal", "channel", "kanal", "television")

    /** The country itself, and those that get the same channels. */
    internal fun near(country: String): List<String> {
      if (country in ChannelName.latin) return listOf(country, "lam")
      return listOf(country) + neighbors[country].orEmpty()
    }

    private val neighbors = mapOf(
      "uk" to listOf("ie"), "ie" to listOf("uk"), "us" to listOf("ca"), "ca" to listOf("us"), "at" to listOf("de"), "ch" to listOf("de"),
      "be" to listOf("nl", "fr"),
    )

    /** Whether a channel of another country with this key is likely the same one. */
    private fun travels(key: String, written: String, ending: String = "", isInternational: Boolean = false): Boolean {
      // "Fe" of Mexico is not FETV, and "Anime TV" is not Anime Network.
      if (!(written.startsWith(key) || (key.length > 6 && endings.none { it.isNotEmpty() && it != ending && written.endsWith(it) }))) return false
      // a brand such as MTV or Eurosport 1 looks the same abroad. "Canal 5" and "RTL 4" do not.
      return (isInternational || key.all { it.isLetter() } || key.count { it.isLetter() } > 7) && !isGeneric(key)
    }

    private fun isGeneric(key: String): Boolean = generic.any { key.startsWith(it) }

    internal fun currentRegion(): String? = Locale.getDefault().country.ifEmpty { null }

    private fun code(region: String): String = if (region == "GB") "uk" else region.lowercase(Locale.ROOT)

    internal fun url(address: String): String? {
      val rest = address.drop(2)
      return when (address.take(2)) {
        "t:" -> "https://cdn.jsdelivr.net/gh/tv-logo/tv-logos@$tvLogosRevision/countries/$rest.png"
        "i:" -> "https://i.imgur.com/$rest"
        "w:" -> "https://upload.wikimedia.org/wikipedia/commons/$rest"
        else -> null
      }?.let { encodedURL(it) }
    }

    /** The name with only its letters and digits. The same steps as `key` in build_index.py. */
    internal fun key(name: String): String {
      // plain letters decompose to themselves, and most names are those.
      val plain = if (name.all { it.code < 0x80 }) {
        name.lowercase(Locale.ROOT)
      } else {
        Normalizer.normalize(name.replace("℠", " "), Normalizer.Form.NFKD).lowercase(Locale.ROOT)
      }
      val key = StringBuilder()
      for (character in plain) {
        when (character) {
          in 'a'..'z', in '0'..'9' -> key.append(character)
          '&' -> key.append("and")
          '+' -> key.append("plus")
        }
      }
      return key.toString()
    }
  }
}

/** Percent-encodes the spaces and non-ASCII letters of an address, as Swift's `URL(string:)` does. */
internal fun encodedURL(address: String): String {
  if (address.all { it.code in 0x21..0x7E }) return address
  val encoded = StringBuilder()
  for (byte in address.encodeToByteArray()) {
    val value = byte.toInt() and 0xFF
    if (value in 0x21..0x7E) encoded.append(value.toChar()) else encoded.append("%%%02X".format(Locale.ROOT, value))
  }
  return encoded.toString()
}

// parity: settings.channel-logos
/**
 * What a provider's channel name says: "UK | Sky Cinema Comedy [UHD]" is
 * Sky Cinema Comedy, from the UK.
 */
internal class ChannelName(name: String) {
  var country: String? = null
    private set

  /** The country comes from a part of a longer tag, so it can be wrong. */
  var isCountryGuessed = false
    private set

  /** The names to look for, best first. */
  val keys: List<String> get() = names
  val seriesKeys: List<String> get() = series

  /** The keys of the whole names, with nothing added or left out. */
  val fullKeys: List<String> get() = whole

  /** Those of two words, a long word, or with a number or a plus. Few channels share such a name. */
  val rareKeys: List<String> get() = rare

  /** Looser names for a 4K feed, tried after its own, some in one country only. */
  val fallbacks: List<Pair<String, String?>> get() = loose

  private val names = mutableListOf<String>()
  private val series = mutableListOf<String>()
  private val whole = mutableListOf<String>()
  private val rare = mutableListOf<String>()
  private val loose = mutableListOf<Pair<String, String?>>()

  init {
    parse(name)
  }

  private fun parse(original: String) {
    val name = plain(original)
    val parts = name.split('|').filter { it.isNotEmpty() }.map { trimmed(it) }
      .filter { ChannelLogoCatalog.key(withoutTags(it)).isNotEmpty() }
    var body = parts.lastOrNull() ?: return
    if (parts.size > 1) {
      country = country(parts[0])
      if (country == null) {
        country = countryInside(parts[0])
        isCountryGuessed = true
      }
    }

    // "NBA: ESPN" and "NFL 02: 8:15PM Patriots at Chiefs" both name the channel around the colon.
    var before: String? = null
    val colon = body.indexOf(':')
    if (colon >= 0) {
      val head = body.substring(0, colon)
      val rest = trimmed(body.substring(colon + 1))
      val known = country(head)
      if (known != null) {
        country = known
        isCountryGuessed = false
        body = rest
      } else {
        before = head
        if (rest.isNotEmpty()) body = rest
      }
    }

    // Sky Sport uses the same numbers in Germany and New Zealand.
    // Only trust a known country note. Other short notes include "(SD)".
    if ((country == null || isCountryGuessed) && newZealand.containsMatchIn(body)) {
      country = "nz"
      isCountryGuessed = false
    }

    // a local station: "AK | FAIRBANKS | ABC - KATN" or "ABC (KABC) Los Angeles CA".
    val found = firstWord(callSign, body)
    val station = found?.groupValues?.get(1)
    if (found != null && station != null && station != "WEST") {
      // the first part is a state here, and CA is not Canada.
      country = "us"
      isCountryGuessed = false
      names += station.lowercase(Locale.ROOT)
      add(body.substring(0, found.range.first))
    }
    add(body)
    addInitials(body)
    if (country == null && containsWord(ultraHD, name)) addFallbacks(body)
    before?.let { addSeries(it) }
    if (parts.size > 1 && country(parts[0]) == null) {
      // "US (ESPN+ 12)" is a feed of ESPN+.
      feed.find(parts[0])?.let { addSeries(it.groupValues[1]) }
      addSeries(parts[0])
    }
  }

  /** Whether a channel of another country with this key is likely the same one. */
  fun travels(key: String): Boolean =
    // "Fe" of Mexico is not FETV.
    key.length > 6 || whole.any { it.startsWith(key) }

  private fun add(name: String) {
    val bare = withoutTags(name)
    val key = ChannelLogoCatalog.key(bare)
    if (key.length <= 1) return
    whole += key
    if (isRare(bare.split(' ').filter { it.isNotEmpty() })) rare += key
    val found = mutableListOf(key)
    // Providers spell beIN SPORTS 1 as "Bee n Sport 1". Keep the exact feed number.
    beinFeed.matchEntire(key)?.let { found += "beinsports${it.groupValues[1]}" }
    for (ending in listOf("tv", "channel", "network")) {
      if (key.endsWith(ending)) {
        if (key.length > ending.length + 2) found += key.dropLast(ending.length)
      } else {
        found += key + ending
      }
    }
    found += if (key.startsWith("the")) key.drop(3) else "the$key"
    names += found.filter { it !in names }
  }

  // most notes in brackets are a coast, a language or a date, and some of those
  // are channels too, so only the name's own initials count.
  /** "Cable Pulse 24 (CP24)" is CP24 to everybody else. */
  private fun addInitials(name: String) {
    val words = withoutTags(name).split(notASCIIWord).filter { it.isNotEmpty() }
    val initials = words.joinToString("") { if (it[0].isDigit()) it else it.take(1) }.lowercase(Locale.ROOT)
    if (initials.length <= 2 || initials in names) return
    if (brackets.findAll(name).any { ChannelLogoCatalog.key(it.value) == initials }) names += initials
  }

  // providers put one "4K UHD" picture on a whole group of these, so their own
  // picture says nothing and a looser match beats it.
  /** "Sky Sports 1 4K" is Sky Sports, and "Now HK Sports 4K" is Now Sports 4K of Hong Kong. */
  private fun addFallbacks(name: String) {
    val bare = withoutTags(name)
    val key = ChannelLogoCatalog.key(bare)
    if (key.length <= 2 || isPlainLive(key)) return
    loose += "${key}4k" to null
    val words = bare.split(' ').filter { it.isNotEmpty() }
    // in a name of capitals only, "IN" and "IT" are words.
    if (words.size > 2 && bare != bare.uppercase(Locale.ROOT)) {
      words.forEachIndexed { index, word ->
        val country = word.lowercase(Locale.ROOT)
        if (word.length != 2 || word != word.uppercase(Locale.ROOT) || country !in EPGDirectory.countries) return@forEachIndexed
        val rest = ChannelLogoCatalog.key((words.take(index) + words.drop(index + 1)).joinToString(" "))
        loose += listOf("${rest}4k" to country, rest to country)
      }
    }
    // few names are 4K feeds, so a shorter one than in `rareKeys` is still rare.
    if (key.length > 6) loose += key to null
    val brand = ChannelLogoCatalog.key(bare.replace(feedNumber, ""))
    if (brand != key && brand.length > 2) loose += brand to null
  }

  /** "Peacock 12" is one of many numbered feeds of Peacock. */
  private fun addSeries(name: String) {
    val key = ChannelLogoCatalog.key(withoutTags(name).replace(feedNumber, ""))
    // "PRIME| BBC EARTH" is a provider's best copy.
    if (key.length <= 2 || key == "prime") return
    // the network has no numbered feeds, and the service does.
    if (key == "paramount") series += "paramountplus"
    series += listOf(key, key + "tv", key + "network")
  }

  companion object {
    // swift sees a bracket with an accent or emoji selector on it as another character.
    private val brackets = Regex("[(\\[](?!\\p{M})(?:[^)\\]]|[)\\]](?=\\p{M}))*[)\\]](?!\\p{M})")
    private val notLetters = Regex("[^\\p{L}\\p{M}]+")
    private val notASCIIWord = Regex("[^A-Za-z0-9]+")
    private val pictureSize = Regex(
      "(?:hd|fhd|uhd|sd|4k|8k|hevc|h\\.?26[45]|raw|vip|720p|1080p|2160p|50fps|60fps)",
      RegexOption.IGNORE_CASE,
    )
    private val ultraHD = Regex("(?:4k|8k|uhd)", RegexOption.IGNORE_CASE)
    // swift's \s and \d cover all of unicode, and java's cover ascii only.
    private val coast = Regex("[\\s\\p{Z}]+(?:east|west)[\\s\\p{Z}]*$", RegexOption.IGNORE_CASE)
    private val feed = Regex("[(\\[]([^)\\]]*\\p{Nd})[)\\]]")
    private val feedNumber = Regex("[\\s\\p{Z}]*\\p{N}+[\\s\\p{Z}]*$")
    private val newZealand = Regex("\\(nz\\)|\\[nz\\]", RegexOption.IGNORE_CASE)
    private val beinFeed = Regex("(?:beensports?|beinsport)([0-9]+)")
    // the word boundary before the sign is given: a dash, a space or a bracket.
    private val callSign = Regex("(?:- *|\\()([KW][A-Z]{2,3})")

    /** Two words, a long word, or a number or a plus: few channels share such a name. */
    fun isRare(all: List<String>): Boolean {
      val words = all.filter { it.lowercase(Locale.ROOT) != "the" }
      val joined = words.joinToString("")
      val key = ChannelLogoCatalog.key(joined)
      val named = words.count { word -> word.codePoints().anyMatch { isLetter(it) } }
      return named > 1 ||
        (named == 1 && !isPlainLive(key) && (key.length > 7 || joined.codePoints().anyMatch { isNumber(it) || it == '+'.code }))
    }

    /** "4K Live 2" is any provider's feed, not Live 2 of Singapore. */
    private fun isPlainLive(key: String): Boolean = key.filter { it.isLetter() } == "live"

    /** The name without the picture size, the coast and notes in brackets. */
    fun withoutTags(name: String): String = replacingWords(pictureSize, name.replace(brackets, " "), " ").replace(coast, "")

    private fun trimmed(text: String): String = text.trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }

    /** The name in plain letters: providers write "RAW" and "HD" small and raised, as in "MTV ᴿᴬᵂ". */
    fun plain(name: String): String {
      if (name.all { it.code < 0x80 }) return name
      return Normalizer.normalize(name.replace(marks, " "), Normalizer.Form.NFKC)
    }

    private val marks = Regex("[℠®™]")

    fun country(tag: String): String? {
      val lower = trimmed(tag).lowercase(Locale.ROOT)
      tags[lower]?.let { return it }
      return lower.takeIf { it.length == 2 && it.all { letter -> letter in 'a'..'z' } }
    }

    /** The country in a longer tag: "DAZN CA", "MX-VIX" or "US-Music Choice". */
    fun countryInside(tag: String): String? {
      val words = tag.split(notLetters).filter { it.isNotEmpty() }
      if (words.size < 2) return null
      // small letters are words: "Die Welt in HD" is not from India.
      return listOf(words.last(), words.first()).filter { it == it.uppercase(Locale.ROOT) }.firstNotNullOfOrNull { word ->
        val code = word.lowercase(Locale.ROOT)
        tags[code] ?: code.takeIf { it in EPGDirectory.countries }
      }
    }

    val latin: Set<String> = setOf(
      "ar", "bo", "cl", "co", "cr", "cu", "do", "ec", "gt", "hn", "lam", "mx", "ni", "pa", "pe", "pr", "py", "sv", "uy", "ve",
    )

    /** The tags that are not a country's own two letters. */
    private val tags = mapOf(
      "usa" to "us", "gb" to "uk", "sp-uk" to "uk", "can" to "ca", "ca-fr" to "ca", "aus" to "au", "arg" to "ar", "mex" to "mx",
      "ecu" to "ec", "nic" to "ni", "r.do" to "do", "lat" to "lam", "latam" to "lam", "car" to "car", "cur" to "car",
      "carib-amp" to "car", "carib-hub" to "car", "carib" to "car", "ire" to "ie", "ger" to "de", "ita" to "it", "esp" to "es", "fra" to "fr", "por" to "pt",
      "bra" to "br", "ind" to "in", "tur" to "tr", "pol" to "pl",
      "australia" to "au", "canada" to "ca", "mexico" to "mx", "caribbean" to "car",
    )
  }
}

// MARK: Words

// swift's \b breaks words the unicode way (UAX 29), so "ESPN.HD" and "A:HD" are one
// word each. java's \b splits them, and android's differs again, so the rule is here.

/** The first match that ends where a word ends. */
private fun firstWord(regex: Regex, text: String): MatchResult? {
  var match = regex.find(text)
  while (match != null && !isWordBoundary(text, match.range.last + 1)) match = regex.find(text, match.range.first + 1)
  return match
}

/** `regex` matched only as whole words, each match replaced. */
internal fun replacingWords(regex: Regex, text: String, replacement: String): String {
  val result = StringBuilder()
  var copied = 0
  var match = regex.find(text)
  while (match != null) {
    val start = match.range.first
    val end = match.range.last + 1
    if (isWordBoundary(text, start) && isWordBoundary(text, end)) {
      result.append(text, copied, start).append(replacement)
      copied = end
      match = regex.find(text, end)
    } else {
      match = regex.find(text, start + 1)
    }
  }
  return if (copied == 0) text else result.append(text, copied, text.length).toString()
}

/** Whether `regex` matches a whole word somewhere in `text`. */
internal fun containsWord(regex: Regex, text: String): Boolean = replacingWords(regex, text, "") != text

private enum class WordClass { letter, digit, katakana, joiner, midLetter, midNumber, midBoth, mark, other }

private fun wordClass(code: Int): WordClass = when {
  code == ':'.code || code == 0xB7 || code == 0x387 || code == 0x5F4 || code == 0x2027 || code == 0xFE13 || code == 0xFE55 ||
    code == 0xFF1A -> WordClass.midLetter
  code == ','.code || code == ';'.code || code == 0x37E || code == 0x589 || code == 0x66C || code == 0x2044 || code == 0xFE50 ||
    code == 0xFE54 || code == 0xFF0C || code == 0xFF1B -> WordClass.midNumber
  code == '.'.code || code == '\''.code || code == 0x2018 || code == 0x2019 || code == 0x2024 || code == 0xFE52 ||
    code == 0xFF07 || code == 0xFF0E -> WordClass.midBoth
  // thai, lao, myanmar, khmer, hiragana and chinese characters do not run into a latin word.
  code in 0x0E00..0x0EFF || code in 0x1000..0x109F || code in 0x1780..0x17FF || code in 0x3040..0x309F ||
    Character.isIdeographic(code) -> WordClass.other
  code in 0x30A0..0x30FF -> WordClass.katakana
  else -> when (Character.getType(code).toByte()) {
    Character.DECIMAL_DIGIT_NUMBER -> WordClass.digit
    Character.CONNECTOR_PUNCTUATION -> WordClass.joiner
    Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> WordClass.mark
    // a soft hyphen or a direction mark is unseen, and so is a zero width space, which does end a word.
    Character.FORMAT -> if (code == 0x200B) WordClass.other else WordClass.mark
    else -> if (Character.isLetter(code)) WordClass.letter else WordClass.other
  }
}

/** Whether a word can begin or end at `index`, for a match of latin letters and digits on one side. */
private fun isWordBoundary(text: String, index: Int): Boolean {
  if (index <= 0 || index >= text.length) return true
  // an accent or an unseen mark belongs to the character before it.
  if (wordClass(text.codePointAt(index)) == WordClass.mark) return false
  var at = index
  fun previous(): WordClass? {
    while (at > 0) {
      val code = text.codePointBefore(at)
      at -= Character.charCount(code)
      val found = wordClass(code)
      if (found != WordClass.mark) return found
    }
    return null
  }
  val left = previous() ?: return true
  val leftmost = previous()
  val code = text.codePointAt(index)
  val right = wordClass(code)
  var next = index + Character.charCount(code)
  while (next < text.length && wordClass(text.codePointAt(next)) == WordClass.mark) next += Character.charCount(text.codePointAt(next))
  val rightmost = if (next < text.length) wordClass(text.codePointAt(next)) else null

  val joinsLetters = setOf(WordClass.midLetter, WordClass.midBoth)
  val joinsDigits = setOf(WordClass.midNumber, WordClass.midBoth)
  val word = setOf(WordClass.letter, WordClass.digit)
  return when {
    left in word && right in word -> false
    left == WordClass.katakana && right == WordClass.katakana -> false
    right == WordClass.joiner && (left in word || left == WordClass.joiner || left == WordClass.katakana) -> false
    left == WordClass.joiner && (right in word || right == WordClass.katakana) -> false
    left == WordClass.letter && right in joinsLetters && rightmost == WordClass.letter -> false
    leftmost == WordClass.letter && left in joinsLetters && right == WordClass.letter -> false
    left == WordClass.digit && right in joinsDigits && rightmost == WordClass.digit -> false
    leftmost == WordClass.digit && left in joinsDigits && right == WordClass.digit -> false
    else -> true
  }
}
