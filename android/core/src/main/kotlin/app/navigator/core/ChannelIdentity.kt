package app.navigator.core

import java.util.Locale

// parity: browse.live-versions
/**
 * Which channel a provider's name means, so that copies of one channel
 * find each other: "CA: CP 24" and "CA | Cable Pulse 24 (CP24) [HD]" are
 * both CP24 of Canada.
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
) {
  public companion object {
    public operator fun invoke(
      name: String,
      group: String? = null,
      region: String? = ChannelLogoCatalog.currentRegion(),
    ): ChannelIdentity {
      val parser = Parser(name, group = group, region = region)
      return ChannelIdentity(parser.key(), parser.title(), parser.quality)
    }

    /** What one country's guide calls a channel, for a name whose country is known. */
    internal fun key(name: String, country: String): String? {
      val parser = Parser(name, group = null, region = null)
      parser.country = country
      return parser.key()
    }

    /** The key of a local station. One sign can carry two networks, such as ABC and FOX. */
    internal fun stationKey(sign: String, network: String): String =
      "us/=${sign.lowercase(Locale.ROOT)}-${network.takeWhile { it.isLetter() }.lowercase(Locale.ROOT)}"
  }

  private class Station(val sign: String, val sub: String, val network: String)

  private class Parser(name: String, group: String?, region: String?) {
    var country: String? = null
    var quality = ChannelQuality()
    private val original: String = name.trim { isSpace(it) }
    private val region: String? = region?.lowercase(Locale.ROOT)

    /** The name's own words, without notes. */
    private val words = mutableListOf<String>()

    /** What sets the feed apart from the channel it is named after: "NBA" in "NBA: ESPN (GAMES ONLY)". */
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
        // "UK: EDEN | VIP" and "4K| RELAX" have a part that is only a note.
        if (part.isNotEmpty() && !takesNote(part)) parts += part
      }
      var body = parts.lastOrNull()
      if (body != null) {
        val groupCountry = group?.let { groupCode(it) }
        if (parts.size > 1) {
          val tag = parts[0]
          val known = country(tag)
          val inside = if (known == null) ChannelName.countryInside(tag) else null
          if (known != null) {
            // "TF| CUATRO" is in "ES| TELEFONICA".
            country = groupCountry ?: known
          } else if (inside != null) {
            country = inside
            for (word in tag.split('-')) quality = quality.read(word)
            // "SP-US" and "ES-C" say no more than the country does. "MX-VIX" is a service.
            val rest = tag.split(notLetter).filter { it.isNotEmpty() && ChannelName.country(it) == null && it.length > 2 }
            if (rest.isNotEmpty()) extras.add(tag)
          } else if (groupCountry != null) {
            country = groupCountry
          } else {
            extras.add(tag)
          }
          if (parts.size > 2 && stationSign(body) == null) extras.addAll(parts.subList(1, parts.size - 1))
        }
        val colon = body.indexOf(':')
        if (colon >= 0) {
          val head = body.substring(0, colon).trim { isSpace(it) }
          val rest = body.substring(colon + 1).trim { isSpace(it) }
          val known = country(head)
          if (rest.isEmpty()) {
            isEvent = true
          } else if (known != null) {
            country = groupCountry ?: known
            body = rest
          } else if (takesNote(head)) {
            body = rest
          } else {
            extras.add(head)
            body = rest
          }
        }
        readStation(body, parts)
        read(body)
        if (country == null) country = group?.let { countryOfGroup(it) }
      }
    }

    // MARK: Answers

    fun key(): String? {
      if (isEvent) return null
      station?.let { return stationKey(it.sign + it.sub, network = it.network) }
      var base = initials ?: ChannelLogoCatalog.key(words.joinToString(" "))
      if (base.startsWith("the") && base.length > 5) base = base.drop(3)
      // providers spell bein sports in many ways.
      for (spelling in listOf("beensports", "beensport", "beinsport")) {
        if (base.startsWith(spelling) && !base.startsWith("beinsports")) base = "beinsports" + base.drop(spelling.length)
      }
      // "A&E Network" is A&E, but "MTV" is not M.
      for (ending in listOf("channel", "network", "tv")) {
        if (base.endsWith(ending) && base.length >= ending.length + 3) {
          base = base.dropLast(ending.length)
          break
        }
      }
      // "006" is a feed of something the name does not say.
      if (base.length <= 1 || base.none { it.isLetter() }) return null
      base = usual(base, country)
      val extra = extras.map { ChannelLogoCatalog.key(it) }.filter { it.isNotEmpty() }.joinToString("") { "+$it" }
      return "${country ?: home(base)}/$base${if (isWest) "-west" else ""}$extra"
    }

    fun title(): String {
      stationTitle?.let { return it }
      if (isEvent || extras.isNotEmpty() || words.isEmpty()) return original
      initials?.let { return it.uppercase(Locale.ROOT) }
      return words.joinToString(" ") + if (isWest) " West" else ""
    }

    // most lists without country tags are north american, and a list from
    // elsewhere tags none of its channels. so "ESPN" is the one of the us,
    // but only canada has a "TSN 1".
    /** The country of a name that does not say its own. */
    private fun home(base: String): String {
      val found = ChannelLogoCatalog.shared.lookup(base)
      if (found["us"] != null) return "us"
      val local = region?.let { if (it == "gb") "uk" else it }
      if (local != null && found[local] != null) return local
      return if (found.size == 1) found.keys.first() else "us"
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
      for (word in bare.split(whitespace).filter { it.isNotEmpty() }) {
        // the show is named after the word.
        if (ChannelQuality.isNote(word) && words.lastOrNull()?.lowercase(Locale.ROOT) != "wwe") quality = quality.read(word) else words += word
      }
      // "ESPN -" once its note is gone.
      while (words.isNotEmpty() && ChannelLogoCatalog.key(words.last()).isEmpty()) words.removeLast()
      val isAmerican = country == null || country == "us" || country == "ca"
      // "Sportsnet East" and "Bally Sports West" are channels of their own.
      val hasCoasts = isAmerican && !words.any { word -> listOf("sport", "tsn").any { word.lowercase(Locale.ROOT).startsWith(it) } }
      val last = words.lastOrNull()?.lowercase(Locale.ROOT)
      if (hasCoasts && words.size > 1 && last != null && last in coasts &&
        words[words.size - 2].lowercase(Locale.ROOT) !in listOf("middle", "far", "south", "north", "wild")
      ) {
        isWest = last != "east"
        words.removeLast()
      }
      val whole = ChannelLogoCatalog.key(words.joinToString(" "))
      val short = words.flatMap { it.split(notWord).filter { part -> part.isNotEmpty() } }
        .joinToString("") { if (it.first().isDigit()) it else it.take(1) }.lowercase(Locale.ROOT)
      for (item in notes) {
        val key = ChannelLogoCatalog.key(item)
        val noteWords = item.split(' ', '/').filter { it.isNotEmpty() }
        // "Ipswich Town (2)" is one more feed of the same game.
        if (key.isEmpty() || key == whole || (key.length == 1 && key.first().isDigit() && words.isNotEmpty())) continue
        if (key == station?.sign) continue
        // one list marks its canadian channels with their owner: "CA: (GLB) ABC SPARK".
        if (country == "ca" && key in owners) continue
        if (key.length > 2 && key == short) {
          initials = key
          continue
        }
        val known = country(item)
        if (noteWords.all { ChannelQuality.isNote(it) || (hasCoasts && it.lowercase(Locale.ROOT) in coasts) }) {
          for (word in noteWords) {
            if (word.lowercase(Locale.ROOT) in coasts) isWest = word.lowercase(Locale.ROOT) != "east" else quality = quality.read(word)
          }
        } else if (known != null && (country == null || country == known || country == "lam")) {
          country = known
        } else {
          extras.add(item)
        }
      }
    }

    /** "AK | FAIRBANKS | ABC - KATN" and "ABC (KATN) Fairbanks AK" are one station. */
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
          parts[1].split(' ').filter { it.isNotEmpty() }.joinToString(" ") { if (it.length > 2) capitalized(it) else it }
        } else {
          null
        }
        val tag = "(${found.sign}${if (found.sub.isEmpty()) "" else if (found.sub == "plus") "+" else "-" + found.sub})"
        stationTitle = listOfNotNull(withoutNotes(network), tag, city).joinToString(" ")
      }
    }

    private fun capitalized(word: String): String = word.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }

    private fun withoutNotes(text: String): String =
      text.split(' ').filter { it.isNotEmpty() && !ChannelQuality.isNote(it) }.joinToString(" ")

    private class Sign(val sign: String, val sub: String, val text: String)

    private fun stationSign(body: String): Sign? {
      // a sign alone is not enough: "KIDS" and "WWE" look like one.
      val first = body.takeWhile { it.isLetter() }.lowercase(Locale.ROOT)
      if (!(first in networks || first.startsWith("my"))) return null
      val match = signPattern.find(body) ?: return null
      val sign = match.groupValues[1]
      if (sign in listOf("WEST", "KIDS", "WILD")) return null
      val sub = match.groups[2]?.value ?: if (match.groups[3] != null) "plus" else ""
      return Sign(sign, sub, match.value)
    }

    // MARK: Countries

    /** Only a real country's letters. "TY" and "TF" are some provider's own marks. */
    private fun country(tag: String): String? {
      val code = ChannelName.country(tag) ?: return null
      return if (code.length == 3 || code == "uk" || LiveGroupIcon.isCountry(code)) code else null
    }

    /** The code a group's name starts with: "ES| TELEFONICA". */
    private fun groupCode(group: String): String? {
      val bar = group.indexOf('|')
      return if (bar < 0) null else country(group.substring(0, bar))
    }

    private fun countryOfGroup(group: String): String? {
      val icon = LiveGroupIcon.named(group) as? LiveGroupIcon.Flag ?: return null
      return if (icon.code.startsWith("gb")) "uk" else icon.code
    }

    companion object {
      private fun isSpace(character: Char): Boolean = character == '\t' || Character.getType(character) == Character.SPACE_SEPARATOR.toInt()

      private val whitespace = Regex("\\s+")
      private val notLetter = Regex("[^\\p{L}]+")
      private val notWord = Regex("[^\\p{L}\\p{N}]+")
      private val owners = setOf("ig", "glb", "city", "ph", "sh")
      private val coasts = setOf("east", "west", "pacific")
      private val networks = setOf(
        "abc", "cbs", "nbc", "fox", "cw", "pbs", "ion", "mynetworktv", "mytv", "independent", "ind", "telemundo", "univision", "unimas",
      )
      private val signPattern = Regex("(?:- *|\\(|^[A-Za-z]+ )([KW][A-Z]{2,3})(?:-?([A-Z]{0,2}\\d)\\b|(\\+)|\\b)\\)?")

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

      /** One name for the channels that lists write in two ways, or that changed their name. */
      private fun usual(base: String, country: String?): String {
        var name = base
        if (country == "ca") name = canadian(name)
        return country?.let { sameIn[it]?.get(name) } ?: same[name] ?: name
      }

      /** "CITY TV TORONTO" is City Toronto, and "CTV Regina Saskatchewan" is CTV Regina. */
      private fun canadian(base: String): String {
        var name = base
        for ((long, short) in listOf("iciradiocanadatele" to "icitele", "citynews247" to "citynews", "citytv" to "city", "ctvtwo" to "ctv2")) {
          if (name.startsWith(long) && name.length > long.length) name = short + name.drop(long.length)
        }
        val network = listOf("ctv2", "ctv", "cbc", "global").firstOrNull { name.startsWith(it) } ?: return name
        val endings = listOf(
          "saskatchewan", "ontario", "alberta", "manitoba", "quebec", "newbrunswick", "princeedwardisland", "northwestterritories", "news",
        )
        for (ending in endings) {
          if (name.endsWith(ending) && name.length > network.length + ending.length) return name.dropLast(ending.length)
        }
        return name
      }

      // the left side is the key of a name, without "the", "channel", "network" and "tv" at its ends.
      private val same = mapOf(
        "fs1" to "foxsports1", "fs2" to "foxsports2", "natgeo" to "nationalgeographic", "nationalgeo" to "nationalgeographic",
        "natgeowild" to "nationalgeographicwild", "americanheroes" to "americanhero", "ahc" to "americanhero", "nick" to "nickelodeon",
        "nickjunior" to "nickjr", "disneyjunior" to "disneyjr", "crimeinvestigation" to "crimeandinvestigation",
        "crimeplusinvestigation" to "crimeandinvestigation", "h2" to "history2", "history2h2" to "history2", "msnbc" to "msnow",
        "turnerclassic" to "tcm", "turnerclassicmovies" to "tcm", "espnnews" to "espnews",
      )
      private val sameIn = mapOf(
        "us" to mapOf(
          "cbssn" to "cbssports", "byubrighamyounguniversity" to "byu", "cheddarnews" to "cheddar", "betjams" to "betjamz",
          "nbcuniverso" to "universo", "oneamericanewsnetworkoan" to "oneamericanews", "oan" to "oneamericanews", "homeshopping" to "hsn",
          "homeshoppingnetwork2" to "hsn2", "lifetimemovies" to "lifetimemovie", "lmn" to "lifetimemovie", "justicecentral" to "justice",
          "paramountpluswithshowtime" to "showtime", "showtimefamilyzone" to "showtimefamily", "moviechannelextra" to "moviechannelxtra",
          "outsidetelevision" to "outside", "viceland" to "vice", "hallmarkmoviesandmysteries" to "hallmarkmystery", "fxmovies" to "fxm",
          "pbsnetworkeastern" to "pbs", "pbsnetworkpacific" to "pbs-west",
        ),
        "ca" to mapOf(
          "sportsnetone" to "sportsnet1", "bnn" to "bnnbloomberg", "muchmusic" to "much", "tcmcanada" to "tcm", "tvontario" to "tvo",
          "h2canada" to "history2", "todaysshoppingchoice" to "shopping", "weathernetworkcanada" to "weather", "discoverycanada" to "discovery",
          "globalbc" to "globalvancouver", "globalvancouverbc" to "globalvancouver", "icitelegrandmontreal" to "icitelemontreal",
          "icitelequebeccity" to "icitelequebec",
        ),
        "uk" to mapOf(
          "bbc1" to "bbcone", "bbc2" to "bbctwo", "bbc3" to "bbcthree", "bbc4" to "bbcfour", "bbcfourcbeebies" to "bbcfour",
          "bbc4cbeebies" to "bbcfour", "bbcthreecbbc" to "bbcthree", "bbc3cbbc" to "bbcthree", "itv1london" to "itv1", "itvlondon" to "itv1",
          "itvwales" to "itv1wales", "itvgranada" to "itv1granada", "dave" to "uanddave", "alibi" to "uandalibi", "drama" to "uanddrama",
          "eden" to "uandeden", "gold" to "uandgold", "yesterday" to "uandyesterday", "skysyfy" to "syfy", "rte1" to "rteone",
          "rtetwo" to "rte2", "rtejunior" to "rtejr", "virgin1" to "virginmediaone", "virgin2" to "virginmediatwo",
          "virgin3" to "virginmediathree",
        ),
      )
    }
  }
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
      // "TVN HD 4K" is the better of the two.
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
