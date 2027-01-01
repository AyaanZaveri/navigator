package app.navigator.core

import java.util.Locale

// parity: browse.live-versions
/**
 * Which channel a provider's name means, so that copies of one channel
 * find each other: "CA: MP 31" and "CA | Maple Pulse 31 (MP31) [HD]" are
 * both MP31 of Canada.
 *
 * A wrong match hides a channel, and a missed one only leaves two rows, so
 * every word that is not surely a note about the picture counts.
 */
public data class ChannelIdentity private constructor(
  /**
   * The same for every copy. Null for a feed that carries one event, since
   * two providers number those as they like.
   */
  val key: String?,
  /** The name without the country, the picture size and the provider's marks. */
  val title: String,
  val quality: ChannelQuality,
  /** The words of the name itself, without any note. */
  internal val words: List<String>,
) {
  /** Every way a list can write the name behind a key, and the country of the key. */
  internal data class Names(val country: String, val names: List<String>)

  public companion object {
    public operator fun invoke(
      name: String,
      group: String? = null,
      region: String? = ChannelLogoCatalog.currentRegion(),
    ): ChannelIdentity {
      val parser = Parser(name, group = group, region = region)
      return ChannelIdentity(parser.key(), parser.title(), parser.quality, parser.words)
    }

    /** What one country's guide calls a channel, for a name whose country is known. */
    internal fun key(name: String, country: String): String? {
      val parser = Parser(name, group = null, region = null)
      parser.country = country
      return parser.key()
    }

    /**
     * Every way a list can write the name behind a key, the usual one first:
     * "us/foxsports1" is also "fs1". Null for a feed that carries one event.
     */
    internal fun names(key: String): Names? {
      val slash = key.indexOf('/')
      if (key.startsWith("id:") || slash < 0) return null
      val country = key.substring(0, slash)
      var name = key.substring(slash + 1).substringBefore('+')
      if (name.startsWith("=")) {
        // a station's own logo, and then the one of its network.
        val parts = name.drop(1).split('-').filter { it.isNotEmpty() }
        return Names(country, if (parts.size == 2) listOf(parts[0], parts[1] + parts[0], parts[1]) else parts)
      }
      if (name.endsWith("-west")) name = name.dropLast(5)
      // "ITV2 +1" is ITV2, an hour later.
      return Names(country, others(name, country) + if (name.endsWith("plus1")) others(name.dropLast(5), country) else emptyList())
    }

    private fun others(base: String, country: String): List<String> =
      listOf(base) + Parser.others[country]?.get(base).orEmpty() +
        // one country can have another use for a name that the rest share.
        Parser.others[""]?.get(base).orEmpty().filter { Parser.sameIn[country]?.get(it) == null } +
        Parser.starts[country].orEmpty().filter { base.startsWith(it.second) }.map { it.first + base.drop(it.second.length) }

    /** The key of a local station. One sign can carry two networks, such as ABC and FOX. */
    internal fun stationKey(sign: String, network: String): String =
      "us/=${sign.lowercase(Locale.ROOT)}-${network.takeWhile { it.isLetter() }.lowercase(Locale.ROOT)}"
  }

  private class Station(val sign: String, val sub: String, val network: String)

  private class Parser(name: String, group: String?, region: String?) {
    var country: String? = null
    var quality = ChannelQuality()
    private val original: String = name.trim { isSpace(it) }
    private val region: String? = region?.let { if (it == "GB") "uk" else it.lowercase(Locale.ROOT) }
    private val hasGroup = group != null

    /** The name's own words, without notes. */
    val words = mutableListOf<String>()

    /** What sets the feed apart from the channel it is named after: "NBA" in "NBA: VORN (MATCH FEED)". */
    private var extras = mutableListOf<String>()
    private var isWest = false
    private var initials: String? = null
    private var station: Station? = null
    private var stationTitle: String? = null
    private var isEvent = false

    init {
      val text = ChannelName.plain(name)
      isEvent = namesEvent(text)
      val parts = mutableListOf<String>()
      for (raw in text.split('|')) {
        val part = raw.trim { isSpace(it) }
        // "UK: KELP | VIP" and "4K| MELLOW" have a part that is only a note.
        if (part.isNotEmpty() && !takesNote(part)) parts += part
      }
      var body = parts.lastOrNull()
      if (body != null) {
        val groupCountry = group?.let { groupCode(it) }
        if (parts.size > 1) {
          val tag = parts[0]
          if (tag in states && group?.let { countryOfGroup(it) } == "us") {
            // "LA | LAKEVIEW | ABC 3 KQTZ" is not from Laos.
            country = "us"
          } else {
            val known = country(tag)
            if (known != null) {
              // "TF| KELPO" is in "ES| VERANO".
              country = groupCountry ?: known
            } else {
              if (!takesCountry(tag) && groupCountry == null) extras.add(tag)
              country = groupCountry ?: country
            }
          }
          if (parts.size > 2 && stationSign(body) == null) extras.addAll(parts.subList(1, parts.size - 1))
        }
        val colon = body.indexOf(':')
        if (colon >= 0) {
          val head = body.substring(0, colon).trim { isSpace(it) }
          val rest = body.substring(colon + 1).trim { isSpace(it) }
          if (rest.isEmpty()) {
            isEvent = true
          } else if (head == "LA" && group?.contains("latin", ignoreCase = true) == true) {
            country = "lam"
            body = rest
          } else {
            val known = country(head)
            if (known != null) {
              country = groupCountry ?: known
              body = rest
            } else {
              // "US-S: OVAL SPORTS 1" is in one list, "US: OVAL SPORTS 1" in the next.
              if (!takesNote(head) && !takesCountry(head)) extras.add(head)
              // "OVAL PL: OVAL SPORTS 4" in "UK| SPORTS UHD" is not from Poland.
              country = groupCountry ?: country
              body = rest
            }
          }
        } else if (parts.size == 1) {
          val space = body.indexOf(' ')
          val first = if (space < 0) null else body.substring(0, space)
          val known = first?.let { country(it) }
          if (first != null && known != null && first.all { it.isUpperCase() }) {
            val rest = body.substring(space).trimStart(' ')
            // "GR MIX" is in the group "GREEK", and "FR (STV) KELP" is clear on its own. "IT CROWD" is neither.
            // "CW (KQZW) Harbor City" is a station, and not from Curaçao.
            if (stationSign(body) == null && (rest.startsWith("(") || group?.let { countryOfGroup(it) } == known)) {
              country = known
              body = rest
            }
          }
        }
        readStation(body, parts)
        read(body)
        if (country == null) country = group?.let { countryOfGroup(it) }
      }
    }

    /** Reads a longer tag that has its country inside: "US-S", "4K-UK" or "MX-QIX". */
    private fun takesCountry(tag: String): Boolean {
      val inside = ChannelName.countryInside(tag) ?: return false
      country = inside
      for (word in tag.split('-')) quality = quality.read(word)
      // "SP-US" and "ES-C" say no more than the country does. "MX-QIX" is a service.
      val rest = splitCharacters(tag) { !isLetter(it) }
        .filter { ChannelName.country(it) == null && characterCount(it) > 2 && it.lowercase(Locale.ROOT) !in packages }
      if (rest.isNotEmpty()) extras.add(tag)
      return true
    }

    // MARK: Answers

    fun key(): String? {
      if (isEvent) return null
      station?.let { return stationKey(it.sign + it.sub, network = it.network) }
      val whole = initials ?: ChannelLogoCatalog.key(words.joinToString(" "))
      // the country first: "CBSSN" is CBS Sports Network where that is on.
      var place = country ?: home(listOf(whole, core(whole)))
      var base = base(whole, place)
      // most lists put ireland's channels with the ones of the uk.
      if (place == "uk") {
        irish(base)?.let {
          place = "ie"
          base = it
        }
      }
      // "006" is a feed of something the name does not say.
      if (base.length <= 1 || base.none { it.isLetter() }) return null
      val extra = extras.map { ChannelLogoCatalog.key(it) }
        // "Chicago Sports Network [CHSN]" says its name twice.
        .filter { it.isNotEmpty() && base(it, place) != base }.joinToString("") { "+$it" }
      return "$place/$base${if (isWest) "-west" else ""}$extra"
    }

    fun title(): String {
      stationTitle?.let { return it }
      if (isEvent || extras.isNotEmpty() || words.isEmpty()) return original
      initials?.let { return it.uppercase(Locale.ROOT) }
      return words.joinToString(" ") + if (isWest) " West" else ""
    }

    // most lists without country tags are north american, and a list from
    // elsewhere tags none of its channels. so "ESPN" is the one of the us,
    // but only canada has a "TSN".
    /**
     * The country of a name that does not say its own. The whole name
     * counts too: "Disney" alone is a channel of Russia.
     */
    private fun home(names: List<String>): String {
      val found = (names + names.mapNotNull { same[it] }).map { ChannelLogoCatalog.shared.lookup(it) }
      // a tuner has no groups, and its channels are the ones of where it stands.
      val isLocal = !hasGroup && region != null && region != "ca"
      for (country in if (isLocal) listOf(region, "us") else listOf("us", region)) {
        if (country != null && found.any { country in it }) return country
      }
      // "Alice" the series is not Alice of Italy, but "TSN" is a channel. canada's is
      // the likely one, and not malta's.
      if (!ChannelName.isRare(words)) return "us"
      val near = listOfNotNull(region, "us").flatMap { ChannelLogoCatalog.near(it) }
      return near.firstOrNull { country -> found.any { country in it } } ?: found.firstOrNull { it.size == 1 }?.keys?.first() ?: "us"
    }

    // MARK: Reading

    /** Reads a part that is only about the picture. False when it says something else. */
    private fun takesNote(text: String): Boolean {
      val found = text.split(' ', '/', '-').filter { it.isNotEmpty() }
      if (found.isEmpty() || !found.all { ChannelQuality.isNote(it) }) return false
      for (word in found) quality = quality.read(word)
      return true
    }

    private fun read(body: String) {
      val bare = StringBuilder()
      var note: StringBuilder? = null
      val notes = mutableListOf<String>()
      for (character in body) {
        when (character) {
          '(', '[' -> note = note ?: StringBuilder()
          ')', ']' -> {
            note?.let { notes += it.toString() }
            note = null
            bare.append(' ')
          }
          else -> if (note != null) note.append(character) else bare.append(character)
        }
      }
      for (word in splitCharacters(bare.toString()) { isWhitespace(it) }) {
        // the show is named after the word.
        if (ChannelQuality.isNote(word) && words.lastOrNull()?.lowercase(Locale.ROOT) != "wwe") quality = quality.read(word) else words += word
      }
      // "VORN -" once its note is gone.
      while (words.isNotEmpty() && ChannelLogoCatalog.key(words.last()).isEmpty()) words.removeLast()
      val isAmerican = country in americas
      // "Sportsnet East" and "Bally Sports West" are channels of their own.
      val hasCoasts = isAmerican && !words.any { word -> word.lowercase(Locale.ROOT).let { it.startsWith("sport") || it.startsWith("tsn") } }
      val last = words.lastOrNull()?.lowercase(Locale.ROOT)
      if (hasCoasts && words.size > 1 && last != null && last in coasts &&
        words[words.size - 2].lowercase(Locale.ROOT) !in notCoasts
      ) {
        isWest = last != "east"
        words.removeLast()
      }
      val whole = ChannelLogoCatalog.key(words.joinToString(" "))
      val short = words.flatMap { word -> splitCharacters(word) { !(isLetter(it) || isNumber(it)) } }
        .joinToString("") { if (isNumber(it.codePointAt(0))) it else firstCharacter(it) }.lowercase(Locale.ROOT)
      for (item in notes) {
        val key = ChannelLogoCatalog.key(item)
        val noteWords = item.split(' ', '/').filter { it.isNotEmpty() }
        if (key.isEmpty() || key == whole || key == station?.sign) continue
        // "Leeds United (2)" is one more feed of the same game, and "(S)" is a provider's mark.
        if (key.length == 1 && words.isNotEmpty()) {
          // west where there are coasts, and Wales in "QUV One (W)".
          if (key == "w") if (hasCoasts) isWest = true else extras.add(item)
          continue
        }
        // one list marks its canadian channels with their owner: "CA: (GLB) PINE SPARK".
        if (marks[country]?.contains(key) == true) continue
        if (key.length > 2 && key == short) {
          initials = key
          continue
        }
        // "Sportsnet (East)" is the channel Sportsnet East.
        if (!hasCoasts && isAmerican && key in coasts) {
          words += item.trim { isSpace(it) }
          continue
        }
        if (noteWords.all { ChannelQuality.isNote(it) || (hasCoasts && it.lowercase(Locale.ROOT) in coasts) }) {
          for (word in noteWords) {
            if (word.lowercase(Locale.ROOT) in coasts) isWest = word.lowercase(Locale.ROOT) != "east" else quality = quality.read(word)
          }
        } else {
          val known = country(item)
          if (known != null && (country == null || country == known || country == "lam")) country = known else extras.add(item)
        }
      }
    }

    /** "AK | NORTHPORT | ABC - KQZN" and "ABC (KQZN) Northport AK" are one station. */
    private fun readStation(body: String, parts: List<String>) {
      val found = stationSign(body) ?: return
      station = Station(found.sign.lowercase(Locale.ROOT), found.sub.lowercase(Locale.ROOT), body)
      country = "us"
      extras = mutableListOf()
      if (found.text.startsWith("(")) {
        stationTitle = withoutNotes(body)
      } else {
        val network = body.takeWhile { it != '-' }.replace(found.sign, "").trim { isSpace(it) }
        val city = if (parts.size > 2) {
          parts[1].split(' ').filter { it.isNotEmpty() }.joinToString(" ") { if (characterCount(it) > 2) capitalized(it) else it }
        } else {
          null
        }
        val tag = "(${found.sign}${if (found.sub.isEmpty()) "" else if (found.sub == "plus") "+" else "-" + found.sub})"
        stationTitle = listOfNotNull(withoutNotes(network), tag, city).joinToString(" ")
      }
    }

    private fun withoutNotes(text: String): String =
      text.split(' ').filter { it.isNotEmpty() && !ChannelQuality.isNote(it) }.joinToString(" ")

    private class Sign(val sign: String, val sub: String, val text: String)

    private fun stationSign(body: String): Sign? {
      // a sign alone is not enough: "KIDS" and "WWE" look like one.
      val first = body.takeWhile { it.isLetter() }.lowercase(Locale.ROOT)
      // "ABC - KQZN", "ABC (KQZN)", "ABC KQZN" and "ABC 3 KQZN".
      if (!(first in networks || first.startsWith("my"))) return null
      val match = signPattern.find(body) ?: return null
      val sign = match.groupValues[1]
      if (sign in notSigns) return null
      val sub = match.groups[2]?.value ?: if (match.groups[3] != null) "plus" else ""
      return Sign(sign, sub, match.value)
    }

    // MARK: Countries

    /** Only a real country's letters. "TY" and "TF" are some provider's own marks. */
    private fun country(tag: String): String? {
      val code = ChannelName.country(tag) ?: return null
      return if (code.length == 3 || code == "uk" || LiveGroupIcon.isCountry(code)) code else null
    }

    /** The code a group's name starts with: "ES| VERANO". */
    private fun groupCode(group: String): String? {
      val bar = group.indexOf('|')
      if (bar < 0) return null
      // one provider's "IR| IRELAND UHD" is not Iran.
      val code = country(group.substring(0, bar))
      return if (code == "ir" && group.contains("ireland", ignoreCase = true)) "ie" else code
    }

    private fun countryOfGroup(group: String): String? {
      val icon = LiveGroupIcon.named(group) as? LiveGroupIcon.Flag ?: return null
      return if (icon.code.startsWith("gb")) "uk" else icon.code
    }

    companion object {
      private fun isSpace(character: Char): Boolean = character == '\t' || Character.getType(character) == Character.SPACE_SEPARATOR.toInt()

      /** What a provider sells beside its own copies of the same channels. */
      private val packages = setOf("nowtv", "bbci")
      private val states = (
        "AL AK AZ AR CA CO CT DE FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI SC " +
          "SD TN TX UT VT VA WA WV WI WY"
        ).split(" ").toSet()

      /** The part of a name that every list writes. */
      private fun base(whole: String, country: String): String {
        var name = whole
        // "CA | PINE TV Canada" says where it is twice.
        val own = ownNames[country]
        if (own != null && name.endsWith(own) && name.length >= own.length + 2 && name != "radiocanada") name = name.dropLast(own.length)
        return usual(core(name), country)
      }

      /** The name without "the" at its start and "channel", "network" or "tv" at its end. */
      private fun core(whole: String): String {
        var name = whole
        if (name.startsWith("the") && name.length > 5) name = name.drop(3)
        // providers spell bein sports in many ways.
        for (spelling in beinSpellings) {
          if (name.startsWith(spelling) && !name.startsWith("beinsports")) name = "beinsports" + name.drop(spelling.length)
        }
        // "A&E Network" is A&E, but "MTV" is not M.
        for (ending in endings) {
          if (name.endsWith(ending) && name.length >= ending.length + 3) {
            name = name.dropLast(ending.length)
            break
          }
        }
        return name
      }

      /** One name for the channels that lists write in two ways, or that changed their name. */
      private fun usual(base: String, country: String): String {
        var name = base
        for ((old, new) in starts[country].orEmpty()) {
          if (name.startsWith(old) && name.length > old.length) name = new + name.drop(old.length)
        }
        if (country == "ca") name = canadian(name)
        return sameIn[country]?.get(name) ?: same[name] ?: name
      }

      private val ownNames = mapOf("ca" to "canada", "uk" to "uk", "us" to "usa")
      private val beinSpellings = listOf("beensports", "beensport", "beinsport")
      private val endings = listOf("channel", "network", "tv")
      private val americas = setOf(null, "us", "ca", "lam", "mx", "car", "es")
      private val notCoasts = setOf("middle", "far", "south", "north", "wild")
      private val notSigns = setOf("WEST", "KIDS", "WILD", "WWE", "KAYO")
      private val marks = mapOf("ca" to setOf("ig", "glb", "city", "ph", "sh"), "fr" to setOf("stv"))
      private val coasts = setOf("east", "west", "pacific")
      private val networks = setOf(
        "abc", "cbs", "nbc", "fox", "cw", "pbs", "ion", "mynetworktv", "mytv", "independent", "ind", "telemundo", "univision", "unimas",
      )

      // swift's \b after the sign breaks words the unicode way, so "KQZN.TV" is one word.
      private const val afterLetter = "(?![\\p{L}\\p{M}\\p{Nd}_]|[.':’·](?=\\p{L}))"
      private const val afterDigit = "(?![\\p{L}\\p{M}\\p{Nd}_]|[.,;'’](?=\\p{Nd}))"
      private val signPattern = Regex(
        "(?:- *(?:\\p{Nd}+ +)?|\\(|^[A-Za-z]+ ?\\p{Nd}* +)([KW][A-Z]{2,3})(?:-?([A-Z]{0,2}\\p{Nd})$afterDigit|(\\+)|$afterLetter)\\)?",
      )

      private fun namesEvent(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        if (lower.contains("no event") || lower.contains("ppv")) return true
        // a date, such as 2026-12-31.
        var digits = 0
        var dashes = 0
        for (byte in lower.encodeToByteArray()) {
          val value = byte.toInt()
          if (value in 0x30..0x39) {
            digits += 1
          } else if (value == 0x2D && (digits == 4 && dashes == 0 || digits == 6 && dashes == 1)) {
            dashes += 1
          } else {
            digits = 0
            dashes = 0
          }
          if (digits == 8 && dashes == 2) return true
        }
        return false
      }

      /** Two ways to start a name: "CITY TV MAPLE BAY" is City Toronto, and "NBCSN Harbor City" is NBC Sports Harbor City. */
      val starts: Map<String, List<Pair<String, String>>> = mapOf(
        "ca" to listOf(
          "iciradiocanadatele" to "icitele", "citynews247" to "citynews", "citytv" to "city", "ctvtwo" to "ctv2",
          "hollywoodsuite19" to "hollywoodsuite",
        ),
        "us" to listOf("nbcsn" to "nbcsports"),
      )

      /** "CTV Regina Saskatchewan" is CTV Regina. */
      private fun canadian(base: String): String {
        val network = canadianNetworks.firstOrNull { base.startsWith(it) } ?: return base
        for (ending in canadianEndings) {
          if (base.endsWith(ending) && base.length > network.length + ending.length) return base.dropLast(ending.length)
        }
        return base
      }

      private val canadianNetworks = listOf("ctv2", "ctv", "cbc", "global")
      private val canadianEndings = listOf(
        "saskatchewan", "ontario", "alberta", "manitoba", "quebec", "newbrunswick", "princeedwardisland", "northwestterritories", "news",
      )

      // the left side is the key of a name, without "the", "channel", "network" and "tv" at its ends.
      private val same = mapOf(
        "fs1" to "foxsports1", "fs2" to "foxsports2", "natgeo" to "nationalgeographic", "nationalgeo" to "nationalgeographic",
        "natgeowild" to "nationalgeographicwild", "americanheroes" to "americanhero", "ahc" to "americanhero", "nick" to "nickelodeon",
        "nickjunior" to "nickjr", "disneyjunior" to "disneyjr", "crimeinvestigation" to "crimeandinvestigation",
        "crimeplusinvestigation" to "crimeandinvestigation", "h2" to "history2", "history2h2" to "history2", "msnbc" to "msnow",
        "turnerclassic" to "tcm", "turnerclassicmovies" to "tcm", "espnnews" to "espnews", "skycinemapremier" to "skycinemapremiere",
        "beinsportsesp" to "beinsportsespanol", "beinsportsenespanol" to "beinsportsespanol", "beinsportsnespanol" to "beinsportsespanol",
        "msnbcmsnow" to "msnow",
      )
      val sameIn: Map<String, Map<String, String>> = mapOf(
        "us" to mapOf(
          "cbssn" to "cbssports", "byubrighamyounguniversity" to "byu", "cheddarnews" to "cheddar", "betjams" to "betjamz",
          "nbcuniverso" to "universo", "oneamericanewsnetworkoan" to "oneamericanews", "oan" to "oneamericanews", "homeshopping" to "hsn",
          "homeshoppingnetwork2" to "hsn2", "lifetimemovies" to "lifetimemovie", "lmn" to "lifetimemovie", "justicecentral" to "justice",
          "paramountpluswithshowtime" to "showtime", "showtimefamilyzone" to "showtimefamily", "moviechannelextra" to "moviechannelxtra",
          "outsidetelevision" to "outside", "viceland" to "vice", "hallmarkmoviesandmysteries" to "hallmarkmystery", "fxmovies" to "fxm",
          "fxmovie" to "fxm", "fmc" to "familymovieclassics", "up" to "uptv",
          "pbsnetworkeastern" to "pbs", "pbsnetworkpacific" to "pbs-west", "oneamericannews" to "oneamericanews", "cnbcnews" to "cnbc",
          "foxnewslivenow" to "livenowfromfox", "livenowfox" to "livenowfromfox", "aljazeera" to "aljazeeraenglish",
          "aljazeeranews" to "aljazeeraenglish", "tmc" to "movie", "tmcthemovie" to "movie", "tmcthemoviechannelextra" to "moviechannelxtra",
          "showtimebet" to "shoxbet", "msgsn1" to "msgsn", "msgsportsnet" to "msgsn", "msgsportsnet2" to "msgsn2", "sportsnetny" to "sny",
          "sportsnetnysny" to "sny", "sportsnetnewyork" to "sny", "chsn" to "chicagosports", "t2" to "tennischannel2",
          "nbcsportsphilly" to "nbcsportsphiladelphia", "nbcsportsphillyplus" to "nbcsportsphiladelphiaplus", "willowcricket" to "willow",
          "willowcricketxtra" to "willowxtra",
        ),
        "ca" to mapOf(
          "sportsnetone" to "sportsnet1", "bnn" to "bnnbloomberg", "muchmusic" to "much", "tvontario" to "tvo", "tvasports1" to "tvasports",
          "todaysshoppingchoice" to "shopping", "globalbc" to "globalvancouver", "aljazeera" to "aljazeeraenglish",
          "globalvancouverbc" to "globalvancouver", "icitelegrandmontreal" to "icitelemontreal", "icitelequebeccity" to "icitelequebec",
        ),
        "uk" to mapOf(
          "bbc1" to "bbcone", "bbc2" to "bbctwo", "bbc3" to "bbcthree", "bbc4" to "bbcfour", "bbcfourcbeebies" to "bbcfour",
          "bbc4cbeebies" to "bbcfour", "bbcthreecbbc" to "bbcthree", "bbc3cbbc" to "bbcthree", "itv1london" to "itv1", "itvlondon" to "itv1",
          "itvwales" to "itv1wales", "itvgranada" to "itv1granada", "dave" to "uanddave", "alibi" to "uandalibi", "drama" to "uanddrama",
          "eden" to "uandeden", "gold" to "uandgold", "yesterday" to "uandyesterday", "skysyfy" to "syfy",
          "aljazeera" to "aljazeeraenglish", "skysportspl" to "skysportspremierleague", "skysportsmainevents" to "skysportsmainevent",
          "premiersport1" to "premiersports1", "premiersport2" to "premiersports2",
        ),
        "ie" to mapOf(
          "rte1" to "rteone", "rtetwo" to "rte2", "rtejunior" to "rtejr", "rtenewsnow" to "rtenews", "virgin1" to "virginmediaone",
          "virgin2" to "virginmediatwo", "virgin3" to "virginmediathree", "virginone" to "virginmediaone", "virgintwo" to "virginmediatwo",
          "virginthree" to "virginmediathree",
        ),
        "es" to mapOf("tvg" to "galicia", "tvg2" to "galicia2", "tvgalicia" to "galicia"),
        "de" to mapOf("rtl2" to "rtlzwei", "rtlii" to "rtlzwei"),
        "pe" to mapOf("america" to "americatelevision"),
      )

      /** The names under each key of `usual`. The empty country has the ones for all. */
      val others: Map<String, Map<String, List<String>>> = (sameIn + ("" to same)).mapValues { (_, names) ->
        names.keys.sorted().groupBy { names.getValue(it) }
      }

      private fun irish(base: String): String? {
        val name = sameIn["ie"]?.get(base) ?: base
        return name.takeIf { it == "tg4" || it == "rtenews" || sameIn.getValue("ie").containsValue(it) }
      }
    }
  }
}

// MARK: Characters

// swift reads a string as whole characters, with their marks, and judges each by its first
// scalar. these do the same for letters, numbers and spaces.

private fun isExtending(code: Int): Boolean {
  val type = Character.getType(code).toByte()
  return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK ||
    code == 0x200C || code == 0x200D || code in 0x1F3FB..0x1F3FF
}

internal fun isLetter(code: Int): Boolean = Character.isAlphabetic(code)

internal fun isNumber(code: Int): Boolean {
  val type = Character.getType(code).toByte()
  return type == Character.DECIMAL_DIGIT_NUMBER || type == Character.LETTER_NUMBER || type == Character.OTHER_NUMBER
}

private fun isWhitespace(code: Int): Boolean =
  code in 0x09..0x0D || code == 0x85 || code == 0x2028 || code == 0x2029 || Character.getType(code) == Character.SPACE_SEPARATOR.toInt()

/** The pieces between the characters that `isSeparator` picks, without the empty ones. */
internal fun splitCharacters(text: String, isSeparator: (Int) -> Boolean): List<String> {
  val parts = ArrayList<String>()
  var start = -1
  var separates = true
  var index = 0
  while (index < text.length) {
    val code = text.codePointAt(index)
    // a mark goes where the character before it went.
    if (index == 0 || !isExtending(code)) separates = isSeparator(code)
    if (!separates) {
      if (start < 0) start = index
    } else if (start >= 0) {
      parts.add(text.substring(start, index))
      start = -1
    }
    index += Character.charCount(code)
  }
  if (start >= 0) parts.add(text.substring(start))
  return parts
}

/** How many characters swift counts. */
internal fun characterCount(text: String): Int {
  var count = 0
  var index = 0
  while (index < text.length) {
    val code = text.codePointAt(index)
    if (index == 0 || !isExtending(code)) count += 1
    index += Character.charCount(code)
  }
  return count
}

internal fun firstCharacter(text: String): String {
  if (text.isEmpty()) return text
  var end = Character.charCount(text.codePointAt(0))
  while (end < text.length && isExtending(text.codePointAt(end))) end += Character.charCount(text.codePointAt(end))
  return text.substring(0, end)
}

/** Foundation's `capitalized`: a letter after a cased one is small, apostrophes do not end a word and a period does. */
private fun capitalized(word: String): String {
  val result = StringBuilder()
  var afterCased = false
  var index = 0
  while (index < word.length) {
    val code = word.codePointAt(index)
    index += Character.charCount(code)
    result.appendCodePoint(if (afterCased) Character.toLowerCase(code) else Character.toTitleCase(code))
    val type = Character.getType(code).toByte()
    val isIgnored = isExtending(code) || code == '\''.code || code == 0x2019 ||
      type == Character.FORMAT || type == Character.MODIFIER_LETTER || type == Character.MODIFIER_SYMBOL
    if (!isIgnored) afterCased = Character.isUpperCase(code) || Character.isLowerCase(code) || Character.isTitleCase(code)
  }
  return result.toString()
}

/** What a channel's name says about its picture. */
public data class ChannelQuality(
  /** Null when the name does not say, which is usually HD. */
  val size: Size? = null,
) {
  public enum class Size {
    standard,
    high,
    full,
    ultra,
  }

  public val label: String?
    get() = when (size) {
      Size.standard -> "SD"
      Size.high -> "HD"
      Size.full -> "Full HD"
      Size.ultra -> "4K"
      null -> null
    }

  // a phone shows no more than full hd, and a 4k feed is the first to stall.
  // so 4k is a choice, not the start.
  /** The order to try the copies of one channel in. */
  internal val rank: Int
    get() = when (size) {
      Size.full -> 3
      Size.high, null -> 2
      Size.ultra -> 1
      Size.standard -> 0
    }

  /** The quality after another word of the name. Swift changes it in place. */
  internal fun read(word: String): ChannelQuality {
    var next = size
    for (part in plain(word).split('/')) {
      // "VORN HD 4K" is the better of the two.
      val found = sizes[part] ?: continue
      next = if (next == null || found > next) found else next
    }
    return ChannelQuality(next)
  }

  internal companion object {
    private val sizes = mapOf(
      "sd" to Size.standard, "lq" to Size.standard, "hd" to Size.high, "720p" to Size.high, "fhd" to Size.full, "1080p" to Size.full,
      "1920p" to Size.full, "uhd" to Size.ultra, "4k" to Size.ultra, "8k" to Size.ultra, "2160p" to Size.ultra, "3840p" to Size.ultra,
    )
    private val others = setOf("hevc", "h264", "h265", "h.264", "h.265", "raw", "vip", "50fps", "60fps", "30fps")

    private fun plain(word: String): String = word.lowercase(Locale.ROOT).trim { it == '*' || it == ',' }

    /** "HD", "FHD*" and "UHD/4K" are only about the picture. */
    fun isNote(word: String): Boolean {
      val parts = plain(word).split('/').filter { it.isNotEmpty() }
      return parts.isNotEmpty() && parts.all { sizes[it] != null || it in others }
    }
  }
}
