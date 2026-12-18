package app.navigator.core

/**
 * The avatar drawn for an account with no Jellyfin profile picture, ported from
 * `AccountAvatar.swift`. Jellyfin has no default avatar, and a web avatar service would send the
 * name to a third party, so it is drawn on the device: a two-color gradient chosen from the user
 * ID, with the name's first letter. Both apps must pick the same gradient for the same ID.
 */
public object GeneratedAvatar {
  /** A gradient from the top leading corner to the bottom trailing one, as 24-bit sRGB hex values. */
  public data class Colors(val top: Int, val bottom: Int)

  /** Teal, sky, indigo, violet, rose, coral, amber and slate. The order is part of the contract. */
  public val palette: List<Colors> = listOf(
    Colors(0x1FA394, 0x0B5F59),
    Colors(0x3A8EE6, 0x1B4FA8),
    Colors(0x6E6FE8, 0x3A32A8),
    Colors(0xA266E0, 0x5E2AA6),
    Colors(0xE0607F, 0xA12A4E),
    Colors(0xE0784A, 0xA8411E),
    Colors(0xC4841A, 0x8A5208),
    Colors(0x7A8BA3, 0x3F4B5E),
  )

  /** The user ID as the seed: lower case with dashes removed, so the dashed and plain forms agree. */
  public fun seed(userID: String): String = userID.lowercase().replace("-", "")

  /** FNV-1a, 32 bits, over the UTF-8 bytes. A fixed hash, not `hashCode`, which may change between runtimes. */
  public fun hash(text: String): Long {
    var value = 0x811c9dc5L
    for (byte in text.toByteArray(Charsets.UTF_8)) {
      value = value xor (byte.toLong() and 0xff)
      value = (value * 0x01000193L) and 0xffffffffL
    }
    return value
  }

  /** Which of the eight color pairs a user gets. */
  public fun paletteIndex(userID: String): Int = (hash(seed(userID)) % palette.size).toInt()

  public fun colors(userID: String): Colors = palette[paletteIndex(userID)]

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
