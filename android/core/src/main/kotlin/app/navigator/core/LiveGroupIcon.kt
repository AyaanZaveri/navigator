package app.navigator.core

import java.text.Normalizer
import java.util.Locale

/**
 * What stands beside a channel group in the list: a country's flag when
 * the group names one, else a Lucide icon for its subject.
 *
 * Providers name groups as they like: "USA SPORTS", "CA MAPLE+ EVENTS",
 * "ESPAÑA", "FILIPINO", "24/7 | E-H". A country wins over a subject, since
 * the list sorts by country and a column of trophies says nothing.
 */
sealed interface LiveGroupIcon {
  /** The flag's file code, such as "us" or "gb-sct". */
  data class Flag(val code: String) : LiveGroupIcon

  data class Symbol(val icon: Lucide) : LiveGroupIcon

  companion object {
    fun of(group: LiveChannelGroup): LiveGroupIcon = when (group) {
      LiveChannelGroup.All -> all
      LiveChannelGroup.Favorites -> favorites
      is LiveChannelGroup.InCategory -> category(group.category.rawValue)
      is LiveChannelGroup.Named -> named(group.name)
    }

    /** The icon of the group with every channel. */
    val all: LiveGroupIcon = Symbol(Lucide.layoutGrid)

    val favorites: LiveGroupIcon = Symbol(Lucide.star)

    /** The icon of a category group, by the category's raw value: "news", "sports", "movies" or "kids". */
    fun category(rawValue: String): LiveGroupIcon = Symbol(
      when (rawValue) {
        "news" -> Lucide.newspaper
        "sports" -> Lucide.trophy
        "movies" -> Lucide.clapperboard
        "kids" -> Lucide.toyBrick
        else -> Lucide.tv
      },
    )

    /** The icon of a provider's own group, from its name. */
    fun named(name: String): LiveGroupIcon {
      val plain = folded(name)
      val words = words(plain)
      val first = words.firstOrNull()
      val code = first?.let { codes[it] }
      // one provider's "IR| IRELAND UHD" is not Iran.
      if (first != null && code != null && !(first == "ir" && "ireland" in words)) {
        // "GR | SPORTS" is a code, but "IT" or "NO" before a space can be a word.
        val trimmed = plain.trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }
        val rest = dropCharacters(trimmed, first.length).trimStart(' ')
        if (first in clearCodes || rest.firstOrNull()?.let { it in "|:/>-•" } == true) return Flag(code)
      }
      // a place before a language: "English Canada" is Canada.
      (find(places, words) ?: find(peoples, words))?.let { return Flag(it) }
      for ((icon, matching) in subjects) {
        if (words.any { word -> matching.any { matches(word, it) } }) return Symbol(icon)
      }
      return Symbol(Lucide.tv)
    }

    internal fun isCountry(code: String): Boolean = codes[code] != null

    /** Every flag the app must have a picture of. */
    internal val flags: Set<String> get() = (places.values + peoples.values + codes.values).toSet()

    // without accents or case. going up to capitals first turns "ß" into "ss", as swift's folding does.
    private fun folded(name: String): String =
      Normalizer.normalize(name.uppercase(Locale.ROOT).lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(accents, "")

    private val accents = Regex("\\p{Mn}+")

    /** The runs of letters and digits, by code point so that styled letters count. */
    private fun words(text: String): List<String> {
      val words = mutableListOf<String>()
      val word = StringBuilder()
      var index = 0
      while (index < text.length) {
        val code = text.codePointAt(index)
        index += Character.charCount(code)
        val type = Character.getType(code).toByte()
        val belongs = Character.isLetter(code) || type == Character.DECIMAL_DIGIT_NUMBER || type == Character.LETTER_NUMBER ||
          type == Character.OTHER_NUMBER ||
          // a vowel sign stays with its letter.
          word.isNotEmpty() && type == Character.COMBINING_SPACING_MARK
        if (belongs) {
          word.appendCodePoint(code)
        } else if (word.isNotEmpty()) {
          words += word.toString()
          word.clear()
        }
      }
      if (word.isNotEmpty()) words += word.toString()
      return words
    }

    /** `text` without its first characters as Swift counts them: a flag emoji is one, and so is a letter with its marks. */
    private fun dropCharacters(text: String, count: Int): String {
      var index = 0
      var left = count
      while (left > 0 && index < text.length) {
        val code = text.codePointAt(index)
        index += Character.charCount(code)
        if (code in regionalIndicators && index < text.length && text.codePointAt(index) in regionalIndicators) index += 2
        while (index < text.length && Character.getType(text.codePointAt(index)).toByte() in markTypes) {
          index += Character.charCount(text.codePointAt(index))
        }
        left -= 1
      }
      return text.substring(index)
    }

    private val regionalIndicators = 0x1F1E6..0x1F1FF
    private val markTypes = setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK)

    /** The first word, or pair of words, that the table has. */
    private fun find(table: Map<String, String>, words: List<String>): String? {
      for ((index, word) in words.withIndex()) {
        if (index + 1 < words.size) table["$word ${words[index + 1]}"]?.let { return it }
        table[word]?.let { return it }
      }
      return null
    }

    /** "sport*" stands for every word that starts with it. */
    private fun matches(word: String, subject: String): Boolean =
      if (subject.endsWith("*")) word.startsWith(subject.dropLast(1)) else word == subject

    // MARK: Tables

    private val subjects: List<Pair<Lucide, List<String>>> = listOf(
      Lucide.lock to listOf("adult*", "xxx"),
      Lucide.treePine to listOf("christmas", "navidad", "xmas"),
      Lucide.toyBrick to listOf("kid*", "children", "cartoon*", "infantil*", "junior"),
      Lucide.newspaper to listOf("news", "noticias"),
      Lucide.camera to listOf("documentar*", "documental*", "docu", "docs"),
      Lucide.music to listOf("music*", "radio"),
      Lucide.church to listOf("relig*", "church", "gospel", "christian", "catholic", "islam*", "quran", "hindu", "sikh"),
      Lucide.trophy to listOf(
        "sport*", "deporte*", "flosports", "football", "soccer", "futbol", "cricket", "tennis", "basketball", "baseball", "hockey",
        "rugby", "golf", "boxing", "wrestling", "racing", "darts", "pool", "liga", "league", "ufc", "mma", "wwe", "motogp", "formula*",
        "f1", "nfl", "ncaa*", "mlb", "milb", "nba", "wnba", "nhl", "echl", "mls", "efl", "epl", "spfl", "big10", "sec", "acc", "mw",
        "espn", "tsn", "dazn", "bein",
      ),
      Lucide.clapperboard to listOf("movie*", "cinema", "film*", "pelicula*", "vod"),
      Lucide.ticket to listOf("ppv", "event*"),
      Lucide.radioTower to listOf("local*"),
      Lucide.ultraHd to listOf("4k", "8k", "uhd"),
      Lucide.crown to listOf("vip", "premium"),
      Lucide.drama to listOf("entertainment", "entretenimiento", "general", "lifestyle", "reality"),
      // "24/7" is one show around the clock.
      Lucide.repeat to listOf("24"),
      Lucide.globe to listOf("lat", "latin*", "caribbean", "africa*", "asia*", "europe*", "balkan*", "nordic", "international", "world"),
    )

    /** Codes that are no word in a group's name. */
    private val clearCodes: Set<String> = setOf("us", "usa", "uk", "gb", "ca", "au", "nz", "uae")

    private val places: Map<String, String> = table(
      """
      ae emirates, dubai, abu dhabi
      af afghanistan
      al albania
      ar argentina
      at austria
      au australia
      ba bosnia
      bd bangladesh
      be belgium
      bg bulgaria
      bo bolivia
      br brazil, brasil
      by belarus
      ca canada
      ch switzerland
      cl chile
      cn china
      co colombia
      cr costa rica
      cu cuba
      cw curacao
      cy cyprus
      cz czech, czechia
      de germany, deutschland
      dk denmark
      do dominican republic, republica dominicana, dominicana
      dz algeria
      ec ecuador
      ee estonia
      eg egypt
      es spain, espana
      et ethiopia
      fi finland
      fr france
      gb uk, united kingdom, britain
      gb-eng england
      gb-sct scotland, scottish
      gb-wls wales
      gh ghana
      gr greece
      gt guatemala
      hk hong kong
      hn honduras
      hr croatia
      ht haiti
      hu hungary
      id indonesia
      ie ireland
      il israel
      in india
      iq iraq
      ir iran
      is iceland
      it italy, italia
      jm jamaica
      jo jordan
      jp japan
      ke kenya
      kr korea
      kw kuwait
      lb lebanon
      lk sri lanka
      lt lithuania
      lv latvia
      ly libya
      ma morocco
      me montenegro
      mk macedonia
      mt malta
      mx mexico
      my malaysia
      ng nigeria
      ni nicaragua
      nl netherlands, holland
      no norway
      np nepal
      nz new zealand
      om oman
      pa panama
      pe peru
      ph philippines
      pk pakistan
      pl poland, polska
      pr puerto rico
      ps palestine
      pt portugal
      py paraguay
      qa qatar
      ro romania
      rs serbia, ex yu, exyu
      ru russia
      sa saudi, arabia
      se sweden
      sg singapore
      si slovenia
      sk slovakia
      so somalia
      sv el salvador
      sy syria
      th thailand
      tn tunisia
      tr turkey, turkiye
      tt trinidad
      tw taiwan
      ua ukraine
      us usa, united states, america
      uy uruguay
      ve venezuela
      vn vietnam
      ye yemen
      za south africa
      """,
    )

    /** Peoples and languages, which say less than a place does. */
    private val peoples: Map<String, String> = table(
      """
      af afghan, pashto, dari
      al albanian
      bd bengali, bangla
      br brazilian
      ca canadian
      cn chinese, mandarin, cantonese
      de german, deutsch, bundesliga
      dk danish
      es spanish, espanol, espanola, castellano, laliga
      fi finnish
      fr french, francais
      gb british, english
      gr greek
      hr croatian
      hu hungarian
      ie irish
      il hebrew, israeli
      in indian, hindi, punjabi, tamil, telugu, gujarati, malayalam, kannada, marathi, bollywood, desi
      ir persian, farsi, iranian
      it italian, calcio
      jp japanese
      kr korean
      nl dutch
      no norwegian
      np nepali
      ph filipino, tagalog, pinoy
      pk pakistani, urdu
      pl polish
      pt portuguese
      ro romanian
      rs serbian
      ru russian
      sa arabic, arab
      se swedish
      so somali
      th thai
      tr turkish
      ua ukrainian
      us american
      vn vietnamese
      """,
    )

    private val codes: Map<String, String> = places.values.associateWith { it } + mapOf(
      "uk" to "gb", "en" to "gb", "eng" to "gb", "usa" to "us", "uae" to "ae", "ger" to "de", "ita" to "it", "esp" to "es",
      "por" to "pt", "fra" to "fr", "ned" to "nl", "gre" to "gr", "rus" to "ru", "ukr" to "ua", "tur" to "tr", "ind" to "in",
      "mex" to "mx", "bra" to "br",
    )

    private fun table(text: String): Map<String, String> {
      val table = mutableMapOf<String, String>()
      for (line in text.trimIndent().split('\n')) {
        val space = line.indexOf(' ')
        if (space < 0) continue
        for (name in line.substring(space + 1).split(',')) table[name.trim()] = line.substring(0, space)
      }
      return table
    }
  }
}
