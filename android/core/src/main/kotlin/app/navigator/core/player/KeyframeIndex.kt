package app.navigator.core.player

/**
 * The keyframe index of one video file, read from the container's own index
 * (Matroska cues or MP4 sample tables). Ported from the types at the top of
 * `KeyframePreviewer.swift`.
 *
 * android's MediaMetadataRetriever scans the first 20 seconds of an MKV
 * before its first frame (`MatroskaExtractor::findThumbnails`), which is
 * 44 MB for a 4K remux. With this index a preview costs one keyframe.
 */
public enum class KeyframeCodec { h264, hevc }

public enum class KeyframeContainer { matroska, mp4 }

/** The video track a preview decodes. Colour fields use the ISO/IEC 23091-2 codes, 2 when unknown. */
public class KeyframeTrack(
  public val number: Long,
  public val codec: KeyframeCodec,
  /** `avcC` or `hvcC` record bytes. */
  public val codecPrivate: ByteArray,
  /** Matroska header stripping bytes to put back in front of each frame; empty for most files. */
  public val headerStrip: ByteArray,
  public val pixelWidth: Int,
  public val pixelHeight: Int,
  public val displayWidth: Int,
  public val displayHeight: Int,
  public val matrix: Int,
  public val range: Int,
  public val transfer: Int,
  public val primaries: Int,
) {
  /** PQ (16) or HLG (18). */
  public val isHDR: Boolean get() = transfer == 16 || transfer == 18
}

/**
 * One keyframe. For Matroska, [offset] is the cluster's file position and
 * [relative] the block's position inside the cluster when the cues give it;
 * [size] is null when unknown. For MP4, [offset] and [size] are the sample's.
 */
public data class KeyframeEntry(
  val timeMs: Long,
  val offset: Long,
  val relative: Long?,
  val size: Long?,
)

public class KeyframeIndex(
  public val kind: KeyframeContainer,
  public val track: KeyframeTrack,
  public val durationMs: Long,
  public val scaleNs: Long,
  public val entries: List<KeyframeEntry>,
) {
  /** The keyframe at or before [seconds]. */
  public fun index(at: Double): Int {
    val target = (maxOf(0.0, at) * 1000.0).toLong()
    var low = 0
    var high = entries.size
    while (low < high) {
      val mid = (low + high) / 2
      if (entries[mid].timeMs <= target) low = mid + 1 else high = mid
    }
    return maxOf(0, low - 1)
  }

  /** Seconds from keyframe [idx] up to the next one. */
  public fun span(idx: Int): ClosedFloatingPointRange<Double> {
    val start = entries[idx].timeMs / 1000.0
    val endMs = if (idx + 1 < entries.size) entries[idx + 1].timeMs else maxOf(durationMs, entries[idx].timeMs + 1000)
    return start..maxOf(start + 0.001, endMs / 1000.0)
  }
}

/** Reads up to `length` bytes at `position`; fewer only at the end of the file. Throws on network errors. */
public fun interface KeyframeByteReader {
  public suspend fun read(position: Long, length: Long): ByteArray
}
