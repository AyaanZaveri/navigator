package app.navigator.ui.player

/**
 * Decides which lines of a channel's captions to show. Broadcasters type live
 * captions a word at a time. A centered line that grows would jump about with
 * each word, so a line shows once it is finished, as on iOS. Captions that
 * arrive whole show at once.
 */
internal class LiveCaptionLines {
  private var last = ""
  private var shown = ""

  // the finished lines at the last rest. an unfinished line that was shown stays up until they change.
  private var restedAt: String? = null

  /** [raw] is every line on the broadcaster's screen. A line break at the end means the last line is finished. */
  fun update(raw: String, mayType: Boolean): String {
    val finished = raw.substringBeforeLast('\n', "")
    val isTyping = mayType && raw.isNotEmpty() && (raw.endsWith('\n') || grows(raw) || rolled(finished))
    if (raw != last && !(isTyping && finished == restedAt)) {
      shown = clean(if (isTyping) finished else raw)
      restedAt = null
    }
    last = raw
    return shown
  }

  /** The typing stopped, so the line may be the last for a while. Show it as it is. */
  fun rest(): String {
    shown = clean(last)
    restedAt = last.substringBeforeLast('\n', "")
    return shown
  }

  // an accented letter first takes back its plain form, so the end may change a little.
  private fun grows(raw: String): Boolean = raw.commonPrefixWith(last).length >= last.length - 2 && raw.length - last.length <= MAX_STEP

  private fun rolled(finished: String): Boolean {
    val line = last.substringAfterLast('\n')
    return line.isNotBlank() && finished.endsWith(line)
  }

  private fun clean(text: String): String = text.lines().map(String::trim).filter(String::isNotEmpty).joinToString("\n")

  companion object {
    /** Longer than the gap between two typed words, shorter than a viewer waits for the end of a sentence. */
    const val REST_MS = 1_200L

    /** The most letters one update adds. The data channel carries two for each frame. */
    private const val MAX_STEP = 4
  }
}
