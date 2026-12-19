package app.navigator.core

import java.math.RoundingMode
import java.text.NumberFormat

/**
 * The viewer's maximum streaming bitrate, in bits per second.
 * Original keeps the uncapped direct-play path.
 */
public enum class StreamingQuality(public val rawValue: Int) {
  original(0),
  mbps40(40_000_000),
  mbps20(20_000_000),
  mbps15(15_000_000),
  mbps10(10_000_000),
  mbps8(8_000_000),
  mbps6(6_000_000),
  mbps4(4_000_000),
  mbps3(3_000_000),
  mbps2(2_000_000),
  mbps1_5(1_500_000),
  mbps1(1_000_000),
  mbps0_72(720_000),
  mbps0_42(420_000),
  ;

  public val maxBitrate: Int? get() = if (this == original) null else rawValue

  public val title: String
    get() {
      val bitrate = maxBitrate ?: return "Original"
      val megabits = bitrate.toDouble() / 1_000_000
      // `.number.precision(.fractionLength(0...2))` in the person's locale.
      val format = NumberFormat.getNumberInstance().apply {
        minimumFractionDigits = 0
        maximumFractionDigits = 2
        roundingMode = RoundingMode.HALF_EVEN
      }
      return "${format.format(megabits)} Mbps"
    }

  public companion object {
    public fun fromRawValue(raw: Int): StreamingQuality? = entries.firstOrNull { it.rawValue == raw }
  }
}
