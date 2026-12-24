package app.navigator.core.player

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/** Port of AutoChapters.swift. Model output can only name an opening. */
class AutoChapters(
  private val original: List<Mark>,
  cues: List<PlayerTextCue>,
  skips: List<PlayerTextCue>,
  private val duration: Double,
  episode: Boolean,
) {
  @Serializable data class Mark(val time: Double, val title: String)
  data class Opening(val time: Double, val dialogue: String)

  private val resumes = mutableListOf<Mark>()
  private val fixed = mutableListOf<Mark>()
  // how many subtitle lines use each word, so a word this title rarely says can stand out.
  private val uses = cues.flatMap { words(it.text).toSet() }.groupingBy { it }.eachCount()
  private val lineCount = cues.size.coerceAtLeast(2).toDouble()
  val openings: List<Opening>

  init {
    val lines = cues.filter { it.start >= 0 && it.start < duration && it.end > it.start && it.text.isNotEmpty() }.sortedBy { it.start }
    // an intro that starts a moment in would leave a chapter a second long.
    val anchors = skips.filter { it.start >= 0 && it.start < it.end && it.end <= duration }
      .mapTo(mutableListOf()) { if (original.isEmpty() && it.start < 8) it.copy(start = 0.0) else it }
    if (anchors.none { it.text == "Credits" }) {
      lines.firstOrNull { it.start >= duration * .75 && credits.containsMatchIn(it.text) }?.let {
        anchors += PlayerTextCue(it.start, duration, "Credits")
      }
    }
    val times = when {
      !duration.isFinite() || duration <= 0 || duration > 86400 -> emptyList()
      original.isNotEmpty() -> original.map { it.time }
      lines.size < 8 -> emptyList()
      else -> {
        val cuts = mutableSetOf(0.0)
        for (skip in anchors) {
          cuts += skip.start
          fixed += Mark(skip.start, skip.text)
          if (skip.end < duration - 8 || lines.any { it.start >= skip.end }) {
            cuts += skip.end
            resumes += Mark(skip.end, "After the " + skip.text)
          }
        }
        val start = anchors.firstOrNull { it.text == "Intro" }?.end ?: 0.0
        val end = anchors.firstOrNull { it.text == "Credits" }?.start ?: duration
        val length = (end - start).coerceAtLeast(0.0)
        val count = (length / (if (episode) 185 else 220)).roundToInt().coerceIn(2, if (episode) 7 else 37)
        val spacing = length / count
        if (spacing > 0) for (i in 1 until count) {
          val center = start + i * spacing
          var best = Double.NEGATIVE_INFINITY
          var next = 0.0
          for (j in 1 until lines.size) {
            val t = lines[j].start
            val distance = abs(t - center) / spacing
            if (distance > .45 || t > end - spacing * .45 || cuts.any { abs(it - t) < spacing * .48 }
              || anchors.any { it.start <= t && t < it.end }) continue
            val last = lines[j - 1]
            val pause = (t - last.end).coerceAtLeast(0.0)
            val continuation = last.text.last() in ",-–" || lines[j].text.first().isLowerCase()
            val score = ln1p(pause) - 2 * distance - if (continuation) 1.8 else 0.0
            if (score > best) {
              best = score
              next = t
            }
          }
          if (best.isFinite()) cuts += next
        }
        cuts.sorted()
      }
    }
    val ocr = lines.asSequence().filter { ocrError.containsMatchIn(it.text) }.take(3).count() == 3
    val unnamed = placeholders(original.map { it.title })
    openings = times.mapIndexedNotNull { i, time ->
      val limit = times.getOrNull(i + 1) ?: duration
      if (time < 0 || time >= limit || limit > duration) return@mapIndexedNotNull null
      if (original.isNotEmpty()) {
        if (!unnamed[i]) return@mapIndexedNotNull null
        val skip = anchors.firstOrNull { abs(it.start - time) <= 3 && abs(it.end - limit) <= 8 && it.start < limit && it.end > time }
        if (skip != null) {
          fixed += Mark(time, skip.text)
          return@mapIndexedNotNull null
        }
      } else if (fixed.any { it.time == time }) return@mapIndexedNotNull null
      val dialogue = lines.asSequence().filter { it.start >= time && it.start < minOf(limit, time + 60) }
        .take(10).joinToString(" ") { it.text }.trim().replace(Regex("""\s+"""), " ")
        // half a word at the cut would end up in a name.
        .let { if (it.length > 320) it.take(320).substringBeforeLast(' ') else it }
      if (dialogue.isEmpty()) null else Opening(time, if (ocr) misread.replace(dialogue, "l") else dialogue)
    }
  }

  /**
   * Only here: nano gained from it in blind scoring, the apple model did not.
   * The suggestions worth offering for an opening, best first, at most four.
   * Small models list phrases in the order they hear them, so small talk comes
   * first. The rarest words in this title's own subtitles decide instead.
   */
  fun ranked(suggestions: List<String>, scene: Opening): List<String> {
    val choices = suggestions.flatMap { it.trim().split(sentence) }.map(::clean)
      .filter { supported(it, scene.dialogue) }.distinctBy { it.lowercase() }
      .map { title ->
        val words = words(title)
        val rare = words.filter { it.length >= 3 && it !in common }.distinct()
          .map { ln(lineCount / (uses[it] ?: 1)) / ln(lineCount) }.sortedDescending()
        var score = rare[0] + .35 * (rare.getOrNull(1) ?: 0.0)
        if (words.first() in openers) score -= .35
        val phrase = title.trimEnd('?', '!', '.', ',')
        val at = scene.dialogue.indexOf(phrase, ignoreCase = true)
        val spoken = if (at < 0) "" else scene.dialogue.substring(at, at + phrase.length)
        // a capital inside the spoken phrase is usually a name.
        if (spoken.split(' ').drop(1).any { it.first().isUpperCase() && it != "I" && !it.startsWith("I'") }) score += .15
        // a lowercase word or "I" right after it means the phrase stops mid-sentence.
        val next = if (at < 0) null else following.find(scene.dialogue.substring(at + phrase.length))?.groupValues?.get(1)
        val whole = at >= 0 && (next == null || next in joiners)
        Triple(title, score, whole)
      }.sortedWith(compareByDescending<Triple<String, Double, Boolean>> { it.third }.thenByDescending { it.second })
    // the model happily takes a weak phrase when offered one, so only close rivals stay.
    return choices.takeWhile { it.third == choices[0].third && it.second >= choices[0].second - .6 }
      .take(if (choices.firstOrNull()?.third == true) 4 else 1).map { it.first }
  }

  /**
   * Each opening takes its first suggestion that the dialogue supports. No marks
   * when no name passed, so an empty answer is never cached.
   */
  fun resolve(names: Map<Double, List<String>>): List<Mark> {
    val used = original.mapTo(mutableSetOf()) { it.title.lowercase() }
    val result = fixed.toMutableList()
    for (scene in openings) {
      val title = names[scene.time]?.asSequence()?.map(::clean)
        ?.firstOrNull { supported(it, scene.dialogue) && it.lowercase() !in used } ?: continue
      used += title.lowercase()
      result += Mark(scene.time, title)
    }
    if (openings.isNotEmpty() && result.size == fixed.size) return emptyList()
    if (original.isEmpty()) {
      for (mark in resumes) if (result.none { it.time == mark.time }) result += mark
      if (result.none { it.time == 0.0 }) result += Mark(0.0, "Opening Scene")
      if (result.size < 2) return emptyList()
      // keep an unnamed jump when losing it leaves over twelve minutes to scrub.
      for (scene in openings) {
        if (result.any { it.time == scene.time }) continue
        val before = result.filter { it.time < scene.time }
        val next = result.filter { it.time > scene.time }.minOfOrNull { it.time } ?: duration
        if (next - (before.maxOfOrNull { it.time } ?: 0.0) > 720) result += Mark(scene.time, "Scene ${before.size + 1}")
      }
    }
    return result.sortedBy { it.time }
  }

  companion object {
    private val ocrError = Regex("[a-z]I[a-z]")
    // capital I for lowercase L, as in "aII" and "Iike". Leaves "Ian" and "Iowa" alone.
    private val misread = Regex("""(?<=[a-z]|[a-z]I)I|\bI(?=[eiu]|a(?!n\b)|o(?!wa))""")
    private val bullet = Regex("""^\s*(?:\d+[.)]|[-*•])\s+""")
    private val ellipsis = Regex("""\.{2,}|…""")
    private val chapterWord = listOf(
      """chapter|ch\.?|chap\.?|chapitre|kapitel|kap\.?|cap[ií]tulo|cap\.?|cap[ií]tol|capitolul|capitolo|hoofdstuk|kapittel|kappale|luku""",
      """kapitola|rozdzia[lł]|poglavl?je|fejezet|b[oö]l[uü]m|chương|phân cảnh|bab|bagian|глава|розділ|κεφάλαιο|פרק|الفصل|فصل|अध्याय|บทที่|チャプター|챕터|章[节節]""",
      """scene|sc[eè]ne|szene|escena|cena|scena|sc[eé]na|kohtaus|jelenet|sahne|cảnh|сцена|σκηνή|סצנה|दृश्य|シーン|장면|[场場]景""",
    ).joinToString("|")
    private val placeholder = Regex(
      """(?:(?:$chapterWord)(?:[\s._:#-]*\p{Nd}+(?:\s*(?:/|of)\s*\p{Nd}+)?|[\s._:#-]+[ivxl]+)""" +
        """|\p{Nd}+[\s._:#-]*(?:$chapterWord)|第\s*[\p{Nd}一二三四五六七八九十百]+\s*[章幕场場]|제?\s*\p{Nd}+\s*장""" +
        """|#?\d{1,3}|\d{1,2}:\d{2}:\d{2}(?:[.,:]\d+)?)[.)]?""",
      RegexOption.IGNORE_CASE,
    )
    private val countedUnit = Regex(
      """(?:^|[\s.])(?:day|night|week|month|year|hour|round|game|match|race|act|episode|lesson|jour|tag|d[ií]a|giorno|runde|folge|[eé]pisode|episodio|acte|akt|acto|atto)(?:$|[\s._:#-])""",
      RegexOption.IGNORE_CASE,
    )
    private val lastNumber = Regex("""(|.*[^0-9])([0-9]{1,3})([^0-9]*)""")
    private val credits = Regex("""^\s*[\[(](end|closing) credits( roll| music)?[\])]""", RegexOption.IGNORE_CASE)
    /**
     * Jellyfin titles unnamed and timecoded chapters "Chapter {n}" in the server's
     * language, and discs use "Scene" or a bare number. Match the whole label so
     * "Chapter 2: The Party" and years survive.
     */
    fun generic(title: String): Boolean = plain(title).let { it.isEmpty() || placeholder.matches(it) }

    /**
     * A list of words never covers every language or ripping tool. When most of the
     * menu is one text that only counts up, the count is all it says. Numbers past
     * the menu's length ("Apollo 11") and units people look for ("Day 2") are names.
     */
    fun placeholders(titles: List<String>): List<Boolean> {
      val groups = titles.withIndex().groupBy({ (_, title) ->
        val label = plain(title).lowercase()
        lastNumber.matchEntire(label)?.destructured?.let { (before, _, after) -> "$before#$after" } ?: label
      }, { (index, title) -> index to (lastNumber.matchEntire(plain(title))?.groupValues?.get(2)?.toInt() ?: 0) })
      val counted = groups.filter { (text, marks) ->
        marks.size >= 3 && marks.size * 2 >= titles.size && !countedUnit.containsMatchIn(text) &&
          (marks.zipWithNext().all { (a, b) -> a.second < b.second } && marks.last().second <= titles.size || marks.all { it.second == 0 })
      }.values.flatten().mapTo(mutableSetOf()) { it.first }
      return titles.mapIndexed { index, title -> index in counted || generic(title) }
    }

    // full-width digits, colons and spaces become plain ones.
    private fun plain(title: String): String = Normalizer.normalize(title, Normalizer.Form.NFKC).trim()

    /**
     * Streaming rips often mark only the intro or credits. Returns those marks as
     * ranges, or null when the file has real chapters. Empty means no chapters.
     */
    fun markers(chapters: List<Mark>, duration: Double): List<PlayerTextCue>? {
      if (chapters.size > 3) return null
      return chapters.mapIndexedNotNull { i, mark ->
        val next = chapters.getOrNull(i + 1)?.time
        when (val name = mark.title.trim().lowercase()) {
          "credits", "end credits", "closing credits", "outro" -> PlayerTextCue(mark.time, next ?: duration, "Credits")
          "intro", "opening credits", "recap" ->
            // without a next mark the end is unknown, so leave it to the skip data.
            if (next != null && next - mark.time <= 240) {
              PlayerTextCue(mark.time, next, if (name == "recap") "Recap" else "Intro")
            } else null
          else -> return null
        }
      }
    }

    fun english(language: String?): Boolean =
      language?.lowercase()?.substringBefore('-')?.substringBefore('_') in setOf("en", "eng", "english")

    private val common = setOf("the", "and", "you", "with", "this", "that", "for", "from", "his", "her", "are", "have", "what", "they", "your", "there", "just", "hey", "hello", "sorry", "amazing", "how", "look", "really", "yeah", "back", "welcome", "nothing", "shut", "hell", "god", "think", "trying", "doing", "happened", "good", "morning", "havent", "dont", "didnt", "doesnt", "cant", "wont", "isnt", "wasnt", "arent", "couldnt", "wouldnt", "thats", "its", "youre", "theyre", "were", "whats", "ive", "ill", "youll", "lets", "not", "was", "did", "has", "had", "know")
    private val spoilers = setOf("dead", "death", "died", "dies", "killed", "killer", "murder", "betrayal", "revealed", "diagnosis", "cancer", "suicide", "funeral", "escape", "victory", "credits", "crush", "betrays", "confession", "reveals", "murdered", "shit", "fuck", "fucking", "bitch", "kill", "kills", "goddamn", "damn", "jesus", "christ", "hitler")
    private val openers = setOf("i", "im", "ive", "ill", "you", "youre", "youve", "he", "hes", "she", "shes", "it", "its", "we", "were", "weve", "they", "theyre", "how", "what", "whats", "who", "did", "do", "does", "dont", "that", "thats", "this", "just", "to", "have", "can", "could", "was", "is", "are", "would", "should", "but", "and", "so", "if", "because", "my", "me", "not", "no", "oh", "well", "hey", "okay", "ok", "yes", "yeah", "nothing", "go", "get", "of", "or", "with", "only", "even", "also", "still", "now", "then")
    private val joiners = setOf("once", "when", "if", "because", "but", "and", "or", "while", "until", "before", "after", "with", "in", "at", "on", "for", "from", "as", "than", "here", "there", "now", "today", "again")
    private val sentence = Regex("""(?<=[.?!])(?<!\b(?:Mr|Mrs|Ms|Dr|St|[A-Z])\.)\s+""")
    private val following = Regex("""^\s(I\b|\p{Ll}[\p{L}']*)""")
    private val separator = Regex("""[^\p{L}\p{N}]+""")

    /** Keeps "haven't" whole, so half of it cannot pass as a detail. */
    private fun words(text: String): List<String> =
      text.lowercase().filter { it != '\'' && it != '’' }.split(separator).filter { it.isNotEmpty() }

    /** Small models number, quote and punctuate their answers. */
    private fun clean(answer: String): String =
      answer.replace(bullet, "").replace(ellipsis, " ").trim { it.isWhitespace() || it in "\"“”‘'*.,;:-–…" }
        .split(' ').filter { it.isNotEmpty() }.joinToString(" ") { it.replaceFirstChar(Char::uppercase) }

    private fun supported(title: String, dialogue: String): Boolean {
      val words = words(title)
      if (words.size !in 2..7 || title.length > 60 || title.count { it == '"' } == 1 || generic(title) || '\n' in title || '[' in title ||
        words.last() in setOf("the", "of", "and", "into", "on", "to", "at", "having", "a", "an", "my", "your", "his", "their", "our", "is", "gonna", "with", "for", "from", "than", "because", "if", "when", "as", "or", "but", "letting") || words.any { it in spoilers }) return false
      val evidence = words(dialogue).toSet()
      val details = words.filter { it.length >= 3 && it !in common }
      return details.isNotEmpty() && evidence.containsAll(details)
    }
  }
}
