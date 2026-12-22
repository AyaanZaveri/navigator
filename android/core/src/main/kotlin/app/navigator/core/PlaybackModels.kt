package app.navigator.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The player that will open a stream. Each one sends the server its own
 * device profile, so the server knows what it can play without converting.
 */
public enum class PlaybackClient {
  /**
   * AetherEngine: FFmpeg demuxing with VideoToolbox decoding. Plays MKV,
   * HEVC, AV1, HDR10 and Dolby Vision files as they are.
   */
  aether,

  /** AVPlayer: MP4 and MOV with codecs Apple decodes, an HLS transcode otherwise. */
  avPlayer,
}

/** How the server delivers the stream, in the words Jellyfin reports use. */
@Serializable
public enum class PlaybackMethod(public val rawValue: String) {
  @SerialName("DirectPlay")
  directPlay("DirectPlay"),

  @SerialName("DirectStream")
  directStream("DirectStream"),

  @SerialName("Transcode")
  transcode("Transcode"),
  ;

  public companion object {
    public fun fromRawValue(raw: String): PlaybackMethod? = entries.firstOrNull { it.rawValue == raw }
  }
}

/** One audio, video or subtitle stream in a media source. */
@Serializable
public data class PlaybackStream(
  /** The server's stream index, used in reports and subtitle URLs. */
  val index: Int,
  val kind: Kind,
  val codec: String? = null,
  val profile: String? = null,
  val language: String? = null,
  val title: String? = null,
  val displayTitle: String? = null,
  val channels: Int? = null,
  val width: Int? = null,
  val height: Int? = null,
  val bitDepth: Int? = null,
  /** Jellyfin's range type, such as `SDR`, `HDR10` or `DOVIWithHDR10`. */
  val videoRange: String? = null,
  val isDefault: Boolean = false,
  val isForced: Boolean = false,
  val isHearingImpaired: Boolean = false,
  val isExternal: Boolean = false,
  val isTextSubtitle: Boolean = false,
) {
  @Serializable
  public enum class Kind(public val rawValue: String) {
    @SerialName("video")
    video("video"),

    @SerialName("audio")
    audio("audio"),

    @SerialName("subtitle")
    subtitle("subtitle"),
    ;

    public companion object {
      public fun fromRawValue(raw: String): Kind? = entries.firstOrNull { it.rawValue == raw }
    }
  }

  val id: Int get() = index
}

/**
 * A chapter mark from the server. Chapters only have a start; each one ends
 * where the next starts.
 */
@Serializable
public data class PlaybackChapter(
  val name: String?,
  val startSeconds: Double,
  /** The server's chapter image, when it extracted one. */
  val imageURL: String? = null,
)

/**
 * A subtitle file next to the video. The URL carries the key, because the
 * player fetches it without custom headers.
 */
public data class ExternalSubtitle(
  val streamIndex: Int,
  val url: String,
  val language: String?,
  val title: String?,
  val codec: String? = null,
  val isForced: Boolean = false,
  val isDefault: Boolean = false,
) {
  val id: Int get() = streamIndex
}

/** One file version of an item, such as a director's cut or a 4K copy. */
public data class MediaVersion(
  val id: String,
  /** The version's name, only when the item has more than one. */
  val title: String?,
  /** A release-style line such as `1080p HDR10 HEVC 10bit EAC3 5.1`. */
  val technicalLine: String?,
  val filename: String? = null,
  /** The file size in bytes. */
  val size: Long? = null,
)

/** Everything the player needs to open one item, and to report on it. */
public data class PlaybackSession(
  val itemID: String,
  val mediaSourceID: String,
  val playSessionID: String?,
  val url: String,
  /** Headers the player sends with every media request. */
  val httpHeaders: Map<String, String> = emptyMap(),
  val method: PlaybackMethod,
  /** Where to start, from the server's resume point. */
  val startSeconds: Double = 0.0,
  val durationSeconds: Double? = null,
  val container: String? = null,
  val streams: List<PlaybackStream> = emptyList(),
  val externalSubtitles: List<ExternalSubtitle> = emptyList(),
  /**
   * WebVTT urls by stream index for every text subtitle the server can
   * deliver, embedded ones too. The second subtitle track reads these; the
   * key travels in the url.
   */
  val textSubtitleURLs: Map<Int, String> = emptyMap(),
  val chapters: List<PlaybackChapter> = emptyList(),
  val versions: List<MediaVersion> = emptyList(),
  val technicalLine: String? = null,
  /**
   * The chosen source's `HasSegments` flag. False means the server has no
   * media segments for it, so the player skips that request. Null when the
   * server does not say.
   */
  val hasSegments: Boolean? = null,
  val trackDefaults: ServerTrackDefaults? = null,
  /** The bitrate preference used to negotiate this session. */
  val streamingQuality: StreamingQuality = StreamingQuality.original,
  /** The server can convert this source, so a lower quality is possible. */
  val canConvert: Boolean = false,
  /** Server trickplay tile metadata for this media source, when available. */
  val trickplay: TrickplayInfo? = null,
) {
  val audioStreams: List<PlaybackStream> get() = streams.filter { it.kind == PlaybackStream.Kind.audio }
  val subtitleStreams: List<PlaybackStream> get() = streams.filter { it.kind == PlaybackStream.Kind.subtitle }
  val videoStream: PlaybackStream? get() = streams.firstOrNull { it.kind == PlaybackStream.Kind.video }
}

/** Jellyfin counts time in ticks of 100 nanoseconds. */
public object PlaybackTicks {
  public const val perSecond: Long = 10_000_000L

  public fun seconds(ticks: Long?): Double {
    if (ticks == null || ticks <= 0) return 0.0
    return ticks.toDouble() / perSecond.toDouble()
  }

  public fun ticks(seconds: Double): Long {
    if (!seconds.isFinite() || seconds <= 0) return 0
    // swift's rounded() rounds half away from zero; the value is positive here.
    return Math.round(seconds * perSecond.toDouble())
  }
}
