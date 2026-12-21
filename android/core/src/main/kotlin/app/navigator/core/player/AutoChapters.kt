package app.navigator.core.player

import kotlin.math.abs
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
    openings = times.mapIndexedNotNull { i, time ->
      val limit = times.getOrNull(i + 1) ?: duration
      if (time < 0 || time >= limit || limit > duration) return@mapIndexedNotNull null
      if (original.isNotEmpty()) {
        if (!generic(original[i].title)) return@mapIndexedNotNull null
        val skip = anchors.firstOrNull { abs(it.start - time) <= 3 && abs(it.end - limit) <= 8 && it.start < limit && it.end > time }
        if (skip != null) {
          fixed += Mark(time, skip.text)
          return@mapIndexedNotNull null
        }
      } else if (fixed.any { it.time == time }) return@mapIndexedNotNull null
      val dialogue = lines.asSequence().filter { it.start >= time && it.start < minOf(limit, time + 60) }
        .take(10).joinToString(" ") { it.text }.trim().replace(Regex("""\s+"""), " ").take(320)
      if (dialogue.isEmpty()) null else Opening(time, if (ocr) misread.replace(dialogue, "l") else dialogue)
    }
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
    private val numbered = Regex("""(?:(?:chapter|ch\.?|scene)[\s._:#-]*\d+|#?\d{1,3})[.)]?""", RegexOption.IGNORE_CASE)
    private val credits = Regex("""^\s*[\[(](end|closing) credits( roll| music)?[\])]""", RegexOption.IGNORE_CASE)
    fun generic(title: String): Boolean = title.isBlank() || numbered.matches(title.trim())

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
    private val spoilers = setOf("dead", "death", "dies", "killed", "killer", "murder", "betrayal", "revealed", "diagnosis", "cancer", "suicide", "funeral", "escape", "victory", "credits", "crush", "betrays", "confession", "reveals", "murdered", "shit", "fuck", "fucking", "bitch")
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
      if (words.size !in 2..7 || title.length > 60 || generic(title) || '\n' in title ||
        words.last() in setOf("the", "of", "and", "into", "on", "to", "at", "having") || words.any { it in spoilers }) return false
      val evidence = words(dialogue).toSet()
      val details = words.filter { it.length >= 3 && it !in common }
      return details.isNotEmpty() && evidence.containsAll(details)
    }
  }
}
