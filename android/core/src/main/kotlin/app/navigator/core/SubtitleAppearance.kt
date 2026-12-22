package app.navigator.core

/**
 * How host-drawn text subtitles look. The choices, names and values match
 * the web player's `lib/subtitle-appearance.ts` and
 * `components/subtitle-text.module.css`, so a viewer's habits carry over.
 * Picture subtitles (PGS, DVD) are images and keep their own look.
 */
public enum class SubtitleSize(public val rawValue: String) {
  small("small"),
  standard("standard"),
  large("large"),
  extraLarge("extra-large"),
  ;

  public val title: String
    get() = when (this) {
      small -> "Small"
      standard -> "Standard"
      large -> "Large"
      extraLarge -> "Extra large"
    }

  /** Multiplies the player's width-based size (18 to 30 points). */
  public val scale: Double
    get() = when (this) {
      small -> 0.8
      standard -> 1.0
      large -> 1.2
      extraLarge -> 1.5
    }

  public companion object {
    public fun fromRawValue(raw: String): SubtitleSize? = entries.firstOrNull { it.rawValue == raw }
  }
}

public enum class SubtitleColor(public val rawValue: String) {
  white("white"),
  warmWhite("warm-white"),
  yellow("yellow"),
  lightBlue("light-blue"),
  ;

  public val title: String
    get() = when (this) {
      white -> "White"
      warmWhite -> "Warm white"
      yellow -> "Yellow"
      lightBlue -> "Light blue"
    }

  /** sRGB, 0xRRGGBB. */
  // swift uses UInt32; 24 bits fit in a kotlin Int without the sign bit.
  public val rgb: Int
    get() = when (this) {
      white -> 0xFFFFFF
      warmWhite -> 0xFFF4DC
      yellow -> 0xFFE45C
      lightBlue -> 0xBDE7FF
    }

  public companion object {
    public fun fromRawValue(raw: String): SubtitleColor? = entries.firstOrNull { it.rawValue == raw }
  }
}

public enum class SubtitleOutline(public val rawValue: String) {
  thin("thin"),
  strong("strong"),
  none("none"),
  ;

  public val title: String
    get() = when (this) {
      thin -> "Thin"
      strong -> "Strong"
      none -> "None"
    }

  /**
   * The black stroke around each glyph, in points. None also drops the
   * soft shadow, as on the web.
   */
  public val strokeWidth: Double
    get() = when (this) {
      thin -> 1.5
      strong -> 3.0
      none -> 0.0
    }

  public companion object {
    public fun fromRawValue(raw: String): SubtitleOutline? = entries.firstOrNull { it.rawValue == raw }
  }
}

/** The black box behind text subtitles. */
public enum class SubtitleBackground(public val rawValue: String) {
  none("none"),
  translucent("translucent"),
  solid("solid"),
  ;

  public val title: String
    get() = when (this) {
      none -> "None"
      translucent -> "Translucent"
      solid -> "Solid"
    }

  /** Translucent is dark enough to read white text on a white picture. */
  public val opacity: Double
    get() = when (this) {
      none -> 0.0
      translucent -> 0.6
      solid -> 1.0
    }

  public companion object {
    public fun fromRawValue(raw: String): SubtitleBackground? = entries.firstOrNull { it.rawValue == raw }
  }
}

/**
 * Where the second subtitle track sits. Top is the top of the picture;
 * above stacks it right over the main subtitles.
 */
public enum class SecondarySubtitlePlacement(public val rawValue: String) {
  top("top"),
  above("above"),
  ;

  public val title: String
    get() = when (this) {
      top -> "Top"
      above -> "Above main"
    }

  public companion object {
    public fun fromRawValue(raw: String): SecondarySubtitlePlacement? = entries.firstOrNull { it.rawValue == raw }
  }
}

/** The second subtitle's opacity, in whole percent from 30 to 100 in steps of 10. */
public object SecondarySubtitleOpacity {
  public const val min: Int = 30
  public const val max: Int = 100
  public const val step: Int = 10
  public const val default: Int = 80

  /** The nearest allowed step. A stored value from another build or a hand edit can be any integer. */
  public fun clamp(percent: Int): Int {
    val stepped = Math.round(percent.toDouble() / step).toInt() * step
    return stepped.coerceIn(min, max)
  }

  public fun alpha(percent: Int): Float = clamp(percent) / 100f
}
