package app.navigator.core.player

/** A timed text cue the host draws over the video. */
public data class PlayerTextCue(
  val start: Double,
  val end: Double,
  val text: String,
)

/**
 * A small WebVTT reader for subtitle files the engine cannot read itself.
 * Positioning settings are ignored, as in the engine path; inline tags are
 * stripped.
 */
public object WebVTT {
  public fun parse(text: String): List<PlayerTextCue> {
    val lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    val cues = mutableListOf<PlayerTextCue>()
    var index = 0
    while (index < lines.size) {
      val line = lines[index]
      if (!line.contains("-->")) {
        index += 1
        continue
      }
      val parts = line.split("-->")
      val startText = parts[0].trim()
      val endText = parts[1].trim().split(" ").firstOrNull { it.isNotEmpty() } ?: ""
      index += 1
      val body = mutableListOf<String>()
      while (index < lines.size && lines[index].trim().isNotEmpty()) {
        body += lines[index]
        index += 1
      }
      val start = timestamp(startText) ?: continue
      val end = timestamp(endText) ?: continue
      if (end <= start) continue
      val cueText = stripTags(body.joinToString("\n"))
      if (cueText.isNotEmpty()) cues += PlayerTextCue(start, end, cueText)
    }
    return cues.sortedBy { it.start }
  }

  /** `01:02:03.456` or `02:03.456` in seconds. */
  public fun timestamp(text: String): Double? {
    val fields = text.replace(",", ".").split(":").filter { it.isNotEmpty() }
    if (fields.size !in 2..3) return null
    var seconds = 0.0
    for (field in fields) {
      // swift's Double(_:) takes only plain decimal text, never "1f" or "0x1p3".
      if (!field.all { it.isDigit() || it == '.' || it == '-' || it == '+' }) return null
      val value = field.toDoubleOrNull() ?: return null
      seconds = seconds * 60 + value
    }
    return seconds
  }

  internal fun stripTags(text: String): String {
    val result = StringBuilder()
    var inTag = false
    for (character in text) {
      if (character == '<') {
        inTag = true
        continue
      }
      if (character == '>') {
        inTag = false
        continue
      }
      if (!inTag) result.append(character)
    }
    return result.toString()
      .replace("&amp;", "&")
      .replace("&lt;", "<")
      .replace("&gt;", ">")
      .replace("&nbsp;", " ")
      .trim()
  }

  /** The text of every cue showing at `time`, one per line. */
  public fun activeText(cues: List<PlayerTextCue>, time: Double): String {
    if (!time.isFinite()) return ""
    return cues.filter { it.start <= time && time < it.end }.joinToString("\n") { it.text }
  }
}
