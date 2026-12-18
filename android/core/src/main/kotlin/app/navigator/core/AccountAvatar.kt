package app.navigator.core

/**
 * The avatar drawn for an account with no picture. Jellyfin has no default
 * avatar, so the app draws one on the device: a gradient picked from the
 * user ID and the first letter of the name. Nothing leaves the device, so
 * no name goes to a third party. The Swift twin is `AccountAvatar.swift`,
 * and both must pick the same gradient for the same ID.
 */
public object AccountAvatar {
  /** One gradient, drawn from the top leading corner to the bottom trailing one. Colors are "#RRGGBB". */
  public data class Swatch(val name: String, val top: String, val bottom: String)

  /** Eight gradients. The order is part of the contract, because the index picks one. */
  public val palette: List<Swatch> = listOf(
    Swatch("teal", "#1FA394", "#0B5F59"),
    Swatch("sky", "#3A8EE6", "#1B4FA8"),
    Swatch("indigo", "#6E6FE8", "#3A32A8"),
    Swatch("violet", "#A266E0", "#5E2AA6"),
    Swatch("rose", "#E0607F", "#A12A4E"),
    Swatch("coral", "#E0784A", "#A8411E"),
    Swatch("amber", "#C4841A", "#8A5208"),
    Swatch("slate", "#7A8BA3", "#3F4B5E"),
  )

  /** The user ID lower cased with its dashes removed, so "F00D-BEEF" and "f00dbeef" agree. */
  public fun seed(userID: String): String = userID.lowercase().replace("-", "")

  /** FNV-1a, 32 bits, over the UTF-8 bytes of [text]. */
  public fun hash(text: String): Long {
    var value = 0x811c9dc5L
    for (byte in text.toByteArray(Charsets.UTF_8)) {
      value = value xor (byte.toLong() and 0xff)
      value = (value * 0x01000193L) and 0xffffffffL
    }
    return value
  }

  /** The palette index for a user ID: the hash of its seed, modulo the palette size. */
  public fun paletteIndex(userID: String): Int = (hash(seed(userID)) % palette.size).toInt()

  /** The gradient for a user ID. */
  public fun swatch(userID: String): Swatch = palette[paletteIndex(userID)]

  /**
   * The first character a person sees in the trimmed name, upper case. It is a whole grapheme,
   * so an emoji with joiners stays in one piece. Null when the name is empty or only spaces,
   * and the avatar then draws the user icon.
   */
  public fun initial(of: String?): String? {
    val name = of?.trim().orEmpty()
    if (name.isEmpty()) return null
    return name.substring(0, firstGraphemeEnd(name)).uppercase()
  }

  /**
   * The end of the first grapheme: one code point, then the marks, variation selectors and skin
   * tones that join it, then any zero width joiner with the code point it joins. A pair of
   * regional indicators (a flag) stays together. The JVM's BreakIterator splits joined emoji on
   * older runtimes, so the rule is written out here and the Swift twin gets it from Character.
   */
  private fun firstGraphemeEnd(text: String): Int {
    var end = text.offsetByCodePoints(0, 1)
    if (isRegionalIndicator(text.codePointAt(0)) && end < text.length && isRegionalIndicator(text.codePointAt(end))) {
      end = text.offsetByCodePoints(end, 1)
    }
    while (end < text.length) {
      val next = text.codePointAt(end)
      when {
        isExtender(next) -> end = text.offsetByCodePoints(end, 1)
        next == ZERO_WIDTH_JOINER && end + 1 < text.length -> {
          end = text.offsetByCodePoints(end, 1)
          end = text.offsetByCodePoints(end, 1)
        }
        else -> break
      }
    }
    return end
  }

  private const val ZERO_WIDTH_JOINER = 0x200D

  private fun isRegionalIndicator(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF

  private fun isExtender(codePoint: Int): Boolean =
    codePoint in 0x1F3FB..0x1F3FF || // skin tones
      codePoint in 0xFE00..0xFE0F || // variation selectors
      when (Character.getType(codePoint).toByte()) {
        Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> true
        else -> false
      }
}
