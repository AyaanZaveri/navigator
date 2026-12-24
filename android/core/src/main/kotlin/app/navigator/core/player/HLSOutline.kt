package app.navigator.core.player

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * As much of an HLS playlist as it takes to learn a stream's picture: what
 * it says about its best version, or where a piece of video is.
 */
data class HLSOutline private constructor(
  /** The version with the largest picture. Null in a playlist of plain segments. */
  val best: Variant?,
  /** The newest segment. Null when it does not stand on its own. */
  val segment: String?,
) {
  data class Variant(val url: String, val width: Int = 0, val height: Int = 0, val frameRate: Double? = null)

  companion object {
    private val pair = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")

    /** Null when the text is not a playlist. */
    operator fun invoke(text: String, at: String): HLSOutline? {
      if (!text.contains("#EXTM3U")) return null
      val base = at.toHttpUrlOrNull()
      var offer: Map<String, String>? = null
      var whole = true
      var best: Variant? = null
      var segment: String? = null
      for (line in text.lines()) {
        if (line.isEmpty()) continue
        if (line.startsWith("#EXT-X-STREAM-INF:")) {
          offer = attributes(line.removePrefix("#EXT-X-STREAM-INF:"))
        } else if (line.startsWith("#EXT-X-MAP") || (line.startsWith("#EXT-X-KEY") && !line.contains("METHOD=NONE"))) {
          // a segment without its header or its key says nothing.
          whole = false
        } else if (!line.startsWith("#")) {
          val url = base?.resolve(line.trim())?.toString() ?: continue
          val known = offer
          if (known == null) {
            segment = url
            continue
          }
          offer = null
          val size = known["RESOLUTION"]?.split('x')?.mapNotNull { it.toIntOrNull() }.orEmpty()
          val found = Variant(
            url,
            width = if (size.size == 2) size[0] else 0,
            height = if (size.size == 2) size[1] else 0,
            frameRate = known["FRAME-RATE"]?.toDoubleOrNull(),
          )
          val current = best
          if (current == null || found.width * found.height > current.width * current.height) best = found
        }
      }
      return HLSOutline(best, if (whole) segment else null)
    }

    /** `KEY=value` pairs. A value in quotes can hold commas. */
    private fun attributes(text: String): Map<String, String> =
      pair.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
  }
}
