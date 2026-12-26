package app.navigator.core

import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/** What a stream's picture is. */
@Serializable
public data class PlayerVideoFacts(
  val width: Int,
  val height: Int,
  val frameRate: Double? = null,
  /** The rate comes from the pictures themselves, not from what the stream says about them. */
  val isCounted: Boolean = false,
) {
  /** The size and the counted rate are both known, so another look has nothing to add. */
  public val isMeasured: Boolean get() = isCounted && frameRate != null

  /** Such as "1080p · 60 fps". 4K goes by width, since a wide film has fewer lines. */
  public val label: String
    get() {
      val size = if (width >= 3840 || height >= 2160) "4K" else "${height}p"
      val rate = frameRate
      if (rate == null || rate < 1) return size
      return "$size · ${rate.roundToInt()} fps"
    }

  /** These facts after another look at the same stream. */
  // a player says what the stream claims, so it never replaces a count of the same picture.
  public fun updated(next: PlayerVideoFacts): PlayerVideoFacts {
    if (width != next.width || height != next.height || next.isCounted) return next
    return if (isMeasured || next.frameRate == null) this else next
  }
}
