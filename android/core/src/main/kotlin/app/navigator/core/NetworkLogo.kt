package app.navigator.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString

@Serializable
data class NetworkLogo(
  val aspect: Double,
  private val xml: String,
  /** Credited names that use this mark, as TMDB and Jellyfin write them. */
  val names: List<String>? = null,
) {
  fun svg(ink: String, surface: String): String =
    xml.replace("__INK__", ink)
      .replace("__SURFACE__", surface)

  companion object {
    fun matching(companyName: String): NetworkLogo? = TitleCompany.logoMark(companyName)?.let { marks[it] }

    /** The bundled mark with this key, such as `netflix`. */
    fun named(key: String): NetworkLogo? = marks[key]

    /** Every bundled mark key. */
    val keys: List<String> get() = marks.keys.sorted()

    /**
     * The mark key whose listed `names` include this match key
     * (`TitleCompany.matchKey(name)`).
     */
    internal fun markKey(matching: String): String? = nameIndex[matching]

    private val nameIndex: Map<String, String> by lazy {
      val index = mutableMapOf<String, String>()
      for (key in marks.keys.sorted()) {
        for (name in marks[key]?.names ?: emptyList()) {
          val match = TitleCompany.matchKey(name)
          if (match.isNotEmpty() && !index.containsKey(match)) index[match] = key
        }
      }
      index
    }

    // Sources and licenses: Navigator/DesignSystem/Licenses/NetworkLogos-NOTICE.txt.
    // To add marks, see apple/scripts/network-marks/README.md.
    private val marks: Map<String, NetworkLogo> by lazy {
      runCatching {
        NavigatorJson.decodeFromString<Map<String, NetworkLogo>>(NavigatorResources.text("NetworkMarks.json"))
      }.getOrNull() ?: emptyMap()
    }
  }
}
