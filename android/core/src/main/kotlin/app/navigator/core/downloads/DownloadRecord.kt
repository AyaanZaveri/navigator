package app.navigator.core

import java.time.Instant
import java.util.UUID
import kotlin.math.min
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Downloads belong to one server account, never to a token or a URL alone. */
@Serializable
public data class DownloadAccount(
  val server: String,
  val userID: String,
)

/** How the authorized resolver obtained the original file. */
@Serializable
public enum class DownloadDelivery(public val rawValue: String) {
  @SerialName("serverFile")
  serverFile("serverFile"),

  @SerialName("authorizedRemote")
  authorizedRemote("authorizedRemote"),
  ;

  public companion object {
    public fun fromRawValue(raw: String): DownloadDelivery? = entries.firstOrNull { it.rawValue == raw }
  }
}

@Serializable
public enum class DownloadState(public val rawValue: String) {
  @SerialName("queued")
  queued("queued"),

  @SerialName("transferring")
  transferring("transferring"),

  @SerialName("waiting")
  waiting("waiting"),

  @SerialName("paused")
  paused("paused"),

  @SerialName("failed")
  failed("failed"),

  @SerialName("ready")
  ready("ready"),
  ;

  internal val acceptsTransferEvents: Boolean
    get() = this == queued || this == transferring || this == waiting

  public companion object {
    public fun fromRawValue(raw: String): DownloadState? = entries.firstOrNull { it.rawValue == raw }
  }
}

/** A local subtitle's metadata. The file name is derived from its stream index. */
@Serializable
internal data class SavedDownloadSubtitle(
  val streamIndex: Int,
  val language: String?,
  val title: String?,
  val codec: String?,
  val isForced: Boolean,
  val isDefault: Boolean,
)

/**
 * Durable offline metadata. No request headers or signed URLs are stored here.
 * The artwork saved beside a download, so Downloads and the offline title
 * page draw without the server.
 */
@Serializable
public enum class DownloadArtwork(public val rawValue: String) {
  /** The movie poster, or the series poster for an episode. */
  @SerialName("poster")
  poster("poster"),

  /** An episode's own still. */
  @SerialName("still")
  still("still"),

  /** The movie or series backdrop. */
  @SerialName("backdrop")
  backdrop("backdrop"),

  /** The movie or series logo. */
  @SerialName("logo")
  logo("logo"),
  ;

  /** The width to request from the server. */
  internal val maxWidth: Int
    get() = when (this) {
      poster -> 480
      still -> 640
      backdrop -> 1280
      logo -> 640
    }

  public companion object {
    public fun fromRawValue(raw: String): DownloadArtwork? = entries.firstOrNull { it.rawValue == raw }
  }
}

/** Writes manifest dates as ISO-8601 text, so a round trip keeps every nanosecond. */
internal object DownloadInstantSerializer : KSerializer<Instant> {
  override val descriptor: SerialDescriptor =
    PrimitiveSerialDescriptor("app.navigator.core.DownloadInstant", PrimitiveKind.STRING)

  override fun serialize(encoder: Encoder, value: Instant): Unit = encoder.encodeString(value.toString())

  override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

// the primary constructor stays internal like the swift memberwise init; records come from
// a plan or from the manifest, and copy() follows the same visibility.
@Serializable
public data class DownloadRecord internal constructor(
  val id: String,
  val account: DownloadAccount,
  val item: MediaItem,
  val mediaSourceID: String,
  // Older manifests did not store a delivery kind. Those jobs used only
  // the Jellyfin original-file endpoint and remain recoverable.
  @SerialName("delivery") private val storedDelivery: DownloadDelivery? = null,
  val container: String? = null,
  val technicalLine: String? = null,
  val versionTitle: String? = null,
  val expectedBytes: Long? = null,
  val receivedBytes: Long = 0,
  val bytesPerSecond: Double = 0.0,
  val state: DownloadState = DownloadState.queued,
  val errorMessage: String? = null,
  val durationSeconds: Double? = null,
  val streams: List<PlaybackStream> = emptyList(),
  val chapters: List<PlaybackChapter> = emptyList(),
  val positionSeconds: Double = 0.0,
  val isPlayed: Boolean = false,
  @Serializable(with = DownloadInstantSerializer::class) val createdAt: Instant,
  @Serializable(with = DownloadInstantSerializer::class) val lastPlayedAt: Instant? = null,
  @Serializable(with = DownloadInstantSerializer::class) val progressSyncedAt: Instant? = null,
  // A new generation is allocated before each native task starts.
  internal val attempt: String? = null,
  internal val credentialDigest: String? = null,
  internal val retryCount: Int = 0,
  internal val posterAvailable: Boolean = false,
  /**
   * Saved artwork other than the poster. Optional so older manifests
   * decode; they have only `posterAvailable`.
   */
  internal val artwork: Set<DownloadArtwork>? = null,
  internal val subtitles: List<SavedDownloadSubtitle> = emptyList(),
  /**
   * The provider title whose card art the Downloads card draws while
   * online. Null for library metadata and for older manifests.
   */
  val artworkTitle: CatalogTitle? = null,
) {
  val delivery: DownloadDelivery get() = storedDelivery ?: DownloadDelivery.serverFile

  internal constructor(
    plan: JellyfinDownloadPlan,
    id: String = UUID.randomUUID().toString(),
    createdAt: Instant = Instant.now(),
  ) : this(
    id = id,
    account = plan.account,
    item = plan.item.copy(poster = null, backdrop = null, logo = null),
    mediaSourceID = plan.mediaSourceID,
    storedDelivery = plan.delivery,
    container = plan.container,
    technicalLine = plan.technicalLine,
    versionTitle = plan.versionTitle,
    expectedBytes = plan.expectedBytes?.takeIf { it > 0 },
    durationSeconds = plan.durationSeconds,
    streams = plan.streams,
    chapters = plan.chapters.map { PlaybackChapter(name = it.name, startSeconds = it.startSeconds) },
    positionSeconds = PlaybackTicks.seconds(plan.item.playbackPositionTicks),
    artworkTitle = plan.artworkTitle,
    createdAt = createdAt,
  )

  // The extension has no path separators or other user-supplied components.
  internal val mediaFileName: String
    get() {
      val format = container?.lowercase()?.split(",")?.firstOrNull { it.isNotEmpty() }
      val supported = listOf(
        "mkv", "mp4", "m4v", "mov", "avi", "webm", "ts", "m2ts", "mpg",
        "mpeg", "wmv", "flv", "ogv", "vob", "asf", "3gp",
      )
      return "media." + (format?.takeIf { it in supported } ?: "video")
    }
}

public sealed class DownloadError(message: String) : Exception(message) {
  public data object AccountMismatch : DownloadError("Sign in to this download's account.")
  public data object InvalidRequest : DownloadError("This media source cannot be downloaded.")
  public data object AlreadyDownloaded : DownloadError("This version is already in Downloads.")
  public data object InsufficientSpace : DownloadError("There is not enough free storage.")
  public data object UnavailableStorage : DownloadError("Navigator cannot access download storage.")
  public data object NotFound : DownloadError("This download is no longer available.")
  public data object InvalidState : DownloadError("This download cannot be started again yet.")
  public data object InvalidResponse : DownloadError("The server did not return a video file.")
  public data object WrongSize : DownloadError("The video file has an unexpected size.")
  public data object EmptyFile : DownloadError("The server returned an empty file.")
  public data object Unauthorized : DownloadError("The server denied the download. Check your account.")
  public data class ServerStatus(val status: Int) : DownloadError("The server returned an error ($status).")
}

/** Native task identifiers are scoped to a session; the description is durable. */
internal data class DownloadAttempt(
  val id: String,
  val generation: String,
) {
  val description: String get() = "$id:$generation"

  companion object {
    /** Parses a task description; nil unless it is exactly two UUIDs. */
    operator fun invoke(description: String?): DownloadAttempt? {
      val parts = description?.split(":")?.filter { it.isNotEmpty() } ?: return null
      if (parts.size != 2) return null
      val id = strictUUID(parts[0]) ?: return null
      val generation = strictUUID(parts[1]) ?: return null
      return DownloadAttempt(id = id, generation = generation)
    }
  }
}

private val uuidPattern = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/**
 * The canonical lowercase form of a dashed UUID string, or null. Strict like
 * Swift's `UUID(uuidString:)`; `java.util.UUID.fromString` accepts short groups.
 */
internal fun strictUUID(value: String): String? =
  if (uuidPattern.matches(value)) UUID.fromString(value).toString() else null

/**
 * A downloaded episode as the title page's episode card draws it, from
 * the record alone, so the offline page needs no server. Nil when the
 * record is not an episode with a season and number.
 */
public fun SeriesEpisode(download: DownloadRecord): SeriesEpisode? {
  val record = download
  if (record.item.kind != MediaKind.episode) return null
  val season = record.item.seasonNumber ?: return null
  val number = record.item.episodeNumber ?: return null
  val coordinates = EpisodeCoordinates(season = season, episode = number) ?: return null
  val duration = record.durationSeconds ?: 0.0
  return SeriesEpisode(
    item = record.item,
    coordinates = coordinates,
    lastEpisodeNumber = number,
    image = null,
    releaseDate = null,
    userData = LibraryUserData(
      isPlayed = record.isPlayed,
      positionSeconds = if (record.isPlayed) 0.0 else record.positionSeconds,
      progress = if (duration > 0 && !record.isPlayed) min(1.0, record.positionSeconds / duration) else null,
    ),
    durationSeconds = duration,
    isPlayable = record.state == DownloadState.ready,
  )
}

internal fun LibraryUserData(isPlayed: Boolean, positionSeconds: Double, progress: Double?): LibraryUserData =
  LibraryUserData(
    isPlayed = isPlayed,
    isFavorite = false,
    likes = null,
    playCount = null,
    unplayedCount = null,
    positionSeconds = positionSeconds,
    progress = progress,
    lastPlayed = null,
  )
