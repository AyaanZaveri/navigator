package app.navigator.core

import java.text.Normalizer
import java.util.Locale

// parity: search.live-tv
/**
 * The words a viewer types to find something on live TV, and how well a
 * text fits them.
 */
// a guide is tens of megabytes of text and a search runs at each key. so this
// reads the bytes as they are, and makes no string of a text that does not fit.
internal class LiveQuery private constructor(private val spellings: List<Spelling>) {
  /** How well a text fits, the best first. */
  enum class Fit {
    /** The search is the whole text. */
    exact,

    /** The text starts with it. */
    start,

    /** A later word starts with it. */
    word,

    /** Every word of it starts some word of the text. */
    scattered,

    /** It is only in the middle of a word. */
    inside,
  }

  private class Spelling(val words: List<IntArray>) {
    val joined: IntArray = IntArray(words.sumOf { it.size }).also { joined ->
      var at = 0
      for (word in words) {
        word.copyInto(joined, at)
        at += word.size
      }
    }

    // a short one would find too much: "one" is also in "On Edge".
    /** It can go on in the next word: "mp31" is "MP 31". */
    val crosses = words.size > 1 || joined.size >= 6 || joined.any { it in 48..57 }
  }

  /** Room for the bytes of one name, so that a search makes none for each channel. */
  class Scratch {
    var bytes = ByteArray(256)

    /** Writes the text as UTF-8 and gives its length. */
    fun read(text: String): Int {
      if (bytes.size < text.length * 3) bytes = ByteArray(text.length * 3)
      var size = 0
      var at = 0
      while (at < text.length) {
        val code = text.codePointAt(at)
        at += Character.charCount(code)
        when {
          code < 0x80 -> bytes[size++] = code.toByte()
          code < 0x800 -> {
            bytes[size++] = (0xC0 or (code shr 6)).toByte()
            bytes[size++] = (0x80 or (code and 0x3F)).toByte()
          }
          code < 0x10000 -> {
            bytes[size++] = (0xE0 or (code shr 12)).toByte()
            bytes[size++] = (0x80 or ((code shr 6) and 0x3F)).toByte()
            bytes[size++] = (0x80 or (code and 0x3F)).toByte()
          }
          else -> {
            bytes[size++] = (0xF0 or (code shr 18)).toByte()
            bytes[size++] = (0x80 or ((code shr 12) and 0x3F)).toByte()
            bytes[size++] = (0x80 or ((code shr 6) and 0x3F)).toByte()
            bytes[size++] = (0x80 or (code and 0x3F)).toByte()
          }
        }
      }
      return size
    }
  }

  /** One or two letters: the start of anything. Only names are read for it. */
  // nearly every description has a word that starts with "l". two signs of Chinese or Japanese can be a whole word.
  val isShort: Boolean = spellings.all { spelling -> spelling.joined.size < 3 && spelling.joined.all { it < 0x530 } }

  /** The viewer typed more than one word. */
  val hasWords: Boolean get() = spellings.any { it.words.size > 1 }

  /** The teams with this name that have a shorter one, and the search for that: "florida gators" is "Florida" in "Arkansas vs. Florida". */
  fun shorter(teams: SportsTeams = SportsTeams.shared): List<Pair<SportsTeam, LiveQuery>> {
    if (!hasWords) return emptyList()
    return spellings.flatMap { teams.named(text(it.joined)) }.distinct().filter { fit(it.short) == null }
      .mapNotNull { team -> LiveQuery(team.short)?.let { team to it } }
  }

  // MARK: Fit

  fun fit(text: String, inside: Boolean = false, scratch: Scratch = Scratch()): Fit? {
    val length = scratch.read(text)
    return fit(scratch.bytes, 0, length, inside)
  }

  /** `inside` also takes a search of four letters or more from the middle of a word. */
  fun fit(text: ByteArray, from: Int, to: Int, inside: Boolean = false): Fit? {
    var at = from
    var isFirst = true
    var wasLetter = false
    // a bit for each word of the two spellings. a list would be made for every line of a guide.
    var found = 0L
    var foundOther = 0L
    while (at < to) {
      val read = letter(text, at, to)
      val letter = read and 0xFFFF
      if (letter != 0 && !wasLetter) {
        for (index in spellings.indices) {
          val spelling = spellings[index]
          if (letter == spelling.joined[0]) {
            val end = end(spelling.joined, text, at, to, spelling.crosses)
            if (end >= 0) {
              if (!isFirst) return Fit.word
              return if (isOver(text, end, to)) Fit.exact else Fit.start
            }
          }
          if (spelling.words.size <= 1) continue
          for (word in 0 until minOf(64, spelling.words.size)) {
            if (letter == spelling.words[word][0] && end(spelling.words[word], text, at, to, false) >= 0) {
              if (index == 0) found = found or (1L shl word) else foundOther = foundOther or (1L shl word)
            }
          }
        }
        isFirst = false
      }
      wasLetter = letter != 0
      at += read ushr 16
    }
    if (hasAll(found, 0) || hasAll(foundOther, 1)) return Fit.scattered
    return if (inside && isInside(text, from, to)) Fit.inside else null
  }

  /** Every word of it is a whole word of the text: "heat" is one in "Miami Heat", and not in "Heatherton". */
  fun isWhole(text: String): Boolean {
    val words = words(text).map(::text).toSet()
    return spellings.any { spelling -> spelling.words.all { text(it) in words } }
  }

  /** The teams that this is a whole name of: "spurs" is San Antonio and Tottenham. */
  val teams: Set<SportsTeam> by lazy { spellings.flatMap { SportsTeams.shared.named(text(it.joined)) }.toSet() }

  /** A word of the text is the search without its last "s": "The Naked Spur" for "spurs". */
  fun hasSingular(text: String): Boolean {
    val word = spellings[0].words.singleOrNull() ?: return false
    if (word.size <= 3 || word.last() != 's'.code) return false
    val singular = word.copyOf(word.size - 1)
    return words(text).any { it.contentEquals(singular) }
  }

  /** The viewer typed a team, or two: "red wings", "miami utah". "new" is only a part of New York. */
  fun isTeam(teams: SportsTeams = SportsTeams.shared): Boolean = spellings.any { spelling ->
    val words = spelling.words.map(::text)
    // where a name can end. a short name can be the start of a longer one.
    val ends = hashSetOf(0)
    for (end in words.indices) if (ends.any { it <= end && teams.hasName(words.subList(it, end + 1).joinToString("")) }) ends.add(end + 1)
    words.size in ends
  }

  private fun hasAll(found: Long, index: Int): Boolean =
    found != 0L && java.lang.Long.bitCount(found) == minOf(64, spellings[index].words.size)

  private fun isInside(text: ByteArray, from: Int, to: Int): Boolean {
    val joined = spellings[0].joined
    if (joined.size < 4) return false
    var at = from
    while (at < to) {
      if (end(joined, text, at, to, false) >= 0) return true
      at += letter(text, at, to) ushr 16
    }
    return false
  }

  companion object {
    /** Null when there is no letter or number to look for. */
    operator fun invoke(term: String): LiveQuery? {
      val words = words(term)
      if (words.isEmpty()) return null
      return LiveQuery(listOfNotNull(Spelling(words), other(words)?.let(::Spelling)))
    }

    // guides write the long form and fans type the short one.
    private val short = mapOf(
      "f1" to "formula 1", "epl" to "premier league", "ucl" to "champions league", "uel" to "europa league", "mnf" to "monday night football",
      "snf" to "sunday night football", "tnf" to "thursday night football", "psg" to "paris saint germain", "utd" to "united", "barca" to "barcelona",
    )

    private fun text(word: IntArray): String = String(CharArray(word.size) { word[it].toChar() })

    /** The search with its short names written out, when it has any. */
    private fun other(words: List<IntArray>): List<IntArray>? {
      val texts = words.map(::text)
      val other = words.indices.flatMap { index -> short[texts[index]]?.let { words(it) } ?: listOf(words[index]) }.toMutableList()
      // "man" is a word of its own too, but not before these.
      if (texts.first() == "man" && texts.size > 1 && texts[1] in listOf("utd", "united", "city")) other[0] = words("manchester")[0]
      val isSame = other.size == words.size && other.indices.all { other[it].contentEquals(words[it]) }
      return if (isSame) null else other
    }

    /** One letter more, less or different: "takers" and "lakers". Not when one is the start of the other, as "laker" is. */
    fun isOneLetterOff(one: IntArray, other: IntArray): Boolean {
      val short = minOf(one.size, other.size)
      val long = maxOf(one.size, other.size)
      var start = 0
      while (start < short && one[start] == other[start]) start++
      if (long - short > 1 || start == short) return false
      var end = 0
      while (end < short && one[one.size - 1 - end] == other[other.size - 1 - end]) end++
      return start + end >= long - 1
    }

    fun words(text: String): List<IntArray> {
      val bytes = text.encodeToByteArray()
      val words = ArrayList<IntArray>()
      val word = ArrayList<Int>()
      var at = 0
      while (at < bytes.size) {
        val read = letter(bytes, at, bytes.size)
        val letter = read and 0xFFFF
        if (letter != 0) {
          word.add(letter)
        } else if (word.isNotEmpty()) {
          words.add(word.toIntArray())
          word.clear()
        }
        at += read ushr 16
      }
      if (word.isNotEmpty()) words.add(word.toIntArray())
      return words
    }

    /** Where the letters end, when the text has them here, or -1. */
    private fun end(letters: IntArray, text: ByteArray, from: Int, to: Int, crosses: Boolean): Int {
      var at = from
      for (wanted in letters) {
        while (true) {
          if (at >= to) return -1
          val read = letter(text, at, to)
          at += read ushr 16
          val letter = read and 0xFFFF
          if (letter == wanted) break
          if (letter != 0 || !crosses) return -1
        }
      }
      return at
    }

    private fun isOver(text: ByteArray, from: Int, to: Int): Boolean {
      var at = from
      while (at < to) {
        val read = letter(text, at, to)
        // VORN+ is not VORN.
        if (read and 0xFFFF != 0 || text[at] == '+'.code.toByte()) return false
        at += read ushr 16
      }
      return true
    }

    // MARK: Letters

    /**
     * The letter or number at a place as a small one without its mark, in the
     * low 16 bits, and how many bytes it has above them. A letter of 0 is
     * anything else.
     */
    // one Int, so that no pair is made for every character of a guide.
    private fun letter(text: ByteArray, at: Int, to: Int): Int {
      val first = text[at].toInt() and 0xFF
      if (first < 0x80) return plain[first] or (1 shl 16)
      val length = if (first >= 0xF0) 4 else if (first >= 0xE0) 3 else if (first >= 0xC0) 2 else 1
      if (length <= 1 || at + length > to) return 1 shl 16
      var code = first and (0xFF shr (length + 1))
      for (next in 1 until length) code = (code shl 6) or (text[at + next].toInt() and 0x3F)
      if (code < plain.size) return plain[code] or (length shl 16)
      // dashes, curly quotes, dots and arrows.
      if (code in 0x2000..0x2BFF || code in 0x3000..0x303F || code > 0xFFFF) return length shl 16
      return code or (length shl 16)
    }

    // these are letters of their own, but a keyboard without them writes the plain one.
    private val others = mapOf('ø' to 'o', 'ł' to 'l', 'đ' to 'd', 'ß' to 's', 'æ' to 'a', 'œ' to 'o', 'ı' to 'i')

    /** Latin, Greek and Cyrillic. The other scripts have no small letters. */
    private val plain = IntArray(0x530) { code ->
      if (!Character.isAlphabetic(code) && Character.getType(code) != Character.DECIMAL_DIGIT_NUMBER.toInt()) return@IntArray 0
      val small = code.toChar().toString().lowercase(Locale.ROOT)
      others[small[0]]?.takeIf { small.length == 1 }?.let { return@IntArray it.code }
      // through upper case, so the two small sigmas are one.
      val folded = code.toChar().toString().uppercase(Locale.ROOT).lowercase(Locale.ROOT)
      Normalizer.normalize(folded, Normalizer.Form.NFD)[0].code
    }
  }
}
