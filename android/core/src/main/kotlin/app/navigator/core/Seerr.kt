package app.navigator.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import kotlin.math.floor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Seerr (Jellyseerr, Overseerr) status rules, ported from the web app's lib/seerr.ts so a title
// reads the same state in every Navigator app.

/** Seerr's media availability codes. Overseerr used 6 for deleted; Seerr moved that to 7 and uses 6 for blocklisted. */
public object SeerrMedia {
  public const val unknown: Int = 1
  public const val pending: Int = 2
  public const val processing: Int = 3
  public const val partial: Int = 4
  public const val available: Int = 5
  public const val blocklisted: Int = 6
  public const val deleted: Int = 7
}

/** Seerr's request codes. */
public object SeerrRequestStatus {
  public const val pending: Int = 1
  public const val approved: Int = 2
  public const val declined: Int = 3
  public const val failed: Int = 4
  public const val completed: Int = 5
}

/** The permission bits that decide whether the Request pill shows. */
public object SeerrPermission {
  public const val admin: Int = 2
  public const val request: Int = 32
  public const val requestMovie: Int = 262144
  public const val requestTV: Int = 524288
}

/** The kind of title Seerr knows: `movie/{id}` or `tv/{id}`. */
public enum class SeerrMediaType(public val rawValue: String) {
  movie("movie"),
  tv("tv"),
  ;

  public companion object {
    public fun forKind(kind: CatalogKind): SeerrMediaType = if (kind == CatalogKind.movie) movie else tv
  }
}

/** What the title page shows, from most to least done. */
public enum class SeerrState {
  /** Everything is on the server. */
  available,

  /** Some seasons are on the server and more can be requested. */
  partial,

  /** Files are on their way right now. */
  downloading,

  /** Approved or monitored, with nothing downloading yet. */
  processing,

  /** Waiting for an admin to approve. */
  pending,

  /** An admin declined the last request. */
  declined,

  /** The download service rejected it. */
  failed,

  /** An admin blocked this title. */
  blocked,

  /** Nobody asked yet. */
  requestable,
}

/**
 * One entry of Seerr's live download list, which it reads from Radarr and
 * Sonarr every minute. [season] is null for a movie.
 */
public data class SeerrDownload(
  val status: String?,
  val season: Int? = null,
  /** The file's bytes, and how many are still to come. */
  val size: Double? = null,
  val sizeLeft: Double? = null,
  val estimatedCompletion: Instant? = null,
)

/** How far the downloads of a title or season are. */
public data class SeerrProgress(
  /** 0 to 99. The last step is the import, after which the title reads as available. */
  val percent: Int,
  /** Whole minutes until the last file is done, when the download client knows. */
  val minutesLeft: Int? = null,
)

/**
 * One regular season of a show. It is never [SeerrState.blocked];
 * [SeerrState.partial] means some episodes are on the server.
 */
public data class SeerrSeason(
  val seasonNumber: Int,
  val name: String,
  val episodeCount: Int,
  val state: SeerrState,
  /** The season's poster, or the show's when the season has none. */
  val poster: String? = null,
  val progress: SeerrProgress? = null,
)

/** What one title looks like on the connected Seerr server. */
public sealed interface SeerrTitleStatus {
  /** No Seerr server is connected. */
  public data object NotConnected : SeerrTitleStatus

  /** Connected, but the status could not be read. [expired] is true when Seerr no longer accepts the sign-in. */
  public data class Failed(val error: String, val expired: Boolean = false) : SeerrTitleStatus

  public data class Ready(
    val state: SeerrState,
    /** False when this Seerr user may not request this kind of title. */
    val canRequest: Boolean,
    /** Regular seasons only, for shows. Specials stay out like Seerr's own season picker. */
    val seasons: List<SeerrSeason>? = null,
    /** Opens the title in Seerr's own web app. */
    val url: String,
    val progress: SeerrProgress? = null,
    /** TMDB's poster, for a title whose own source has none. */
    val poster: String? = null,
  ) : SeerrTitleStatus {
    /** Seasons a new request can ask for. */
    public val openSeasons: List<SeerrSeason>
      get() = seasons.orEmpty().filter { it.state == SeerrState.requestable || it.state == SeerrState.declined || it.state == SeerrState.failed }

    /**
     * The state the Request pill shows. A show follows its seasons: with some
     * left to ask for it reads [SeerrState.partial] even when another season is
     * requested, and otherwise as far as its furthest request got.
     */
    public fun displayState(type: SeerrMediaType): SeerrState {
      if (type != SeerrMediaType.tv || seasons.isNullOrEmpty() || state == SeerrState.available || state == SeerrState.blocked) return state
      val inFlight = listOf(SeerrState.downloading, SeerrState.processing, SeerrState.pending)
      if (openSeasons.isNotEmpty()) return if (state in inFlight) SeerrState.partial else state
      val states = seasons.map { it.state }.toSet()
      return inFlight.firstOrNull { it == state || it in states }
        // some episodes are missing, but seerr has nothing left to request
        ?: if (state == SeerrState.partial) SeerrState.available else state
    }
  }

  public companion object {
    /** Seerr answered, and it does not know the title. Another failure is worth asking again. */
    internal val unknownTitle: Failed = Failed("Seerr can’t find this title.")
  }
}

/** How the Seerr session signs in. */
@Serializable
public enum class SeerrMethod(public val rawValue: String) {
  /** A Seerr session cookie from a username and password. */
  @SerialName("account")
  account("account"),

  /** A Seerr API key. */
  @SerialName("key")
  key("key"),
}

/** The saved Seerr connection: where it is, how it signed in, and who it acts as. */
@Serializable
public data class SeerrSession(
  val server: String,
  val method: SeerrMethod,
  /** The `connect.sid` value for an account, or the API key. */
  val secret: String,
  val userId: Int,
  val userName: String,
  val permissions: Int,
)

/** The parts of a Seerr request that decide a title's state. */
public data class SeerrRequest(
  val id: Int = 0,
  val status: Int? = null,
  val is4k: Boolean = false,
  /** The seasons asked for, or null when the request names none (a movie). */
  val seasons: List<Int>? = null,
)

/** Why a Seerr call failed. The message is plain text for people. */
public sealed class SeerrError(message: String) : Exception(message) {
  /** The address field is empty or not a web address. */
  public class InvalidAddress(message: String = "Enter your Seerr server address.") : SeerrError(message)

  /** The address answered, but not as Seerr. */
  public class NotSeerr(message: String = "This address is not a Seerr server.") : SeerrError(message)

  /** The address sent the check to a different host. */
  public class Redirected(message: String = "This address redirects to a different server.") : SeerrError(message)

  /** Seerr signed in but sent no session. */
  public class MissingSession(message: String = "Seerr signed in but sent no session.") : SeerrError(message)

  /** Seerr answered with an error status. */
  public class Status(public val status: Int, message: String) : SeerrError(message)

  /** The server could not be reached, or sent something unreadable. */
  public class Unreachable(message: String = "Couldn’t reach Seerr.") : SeerrError(message)

  /** A person-facing reason a request or sign-in was refused. */
  public class Refused(message: String) : SeerrError(message)
}

/** The state a non-4K request list reports, newest request first. */
private fun requestState(requests: List<SeerrRequest>, season: Int?): SeerrState? {
  val relevant = requests.filter { request ->
    !request.is4k && (season == null || request.seasons == null || season in request.seasons)
  }
  for (request in relevant) {
    if (request.status == SeerrRequestStatus.pending) return SeerrState.pending
    if (request.status == SeerrRequestStatus.approved) return SeerrState.processing
  }
  return when (relevant.firstOrNull()?.status) {
    SeerrRequestStatus.declined -> SeerrState.declined
    SeerrRequestStatus.failed -> SeerrState.failed
    else -> null
  }
}

/**
 * True when a file is on its way. The list also holds paused, queued and
 * failed downloads, so a list that isn't empty is not enough. "completed" is a
 * finished file on its way into the library.
 */
public fun seerrDownloading(downloads: List<SeerrDownload>, season: Int? = null): Boolean =
  downloads.any { (it.status == "downloading" || it.status == "completed") && (season == null || it.season == season) }

/**
 * The share of the queued bytes that arrived, over every file of the title or
 * season. Null when nothing is on its way or no size is known. Files that wait
 * their turn count too, so a season does not run from 0 to 100 once per episode.
 */
public fun seerrProgress(downloads: List<SeerrDownload>, season: Int? = null, now: Instant = Instant.now()): SeerrProgress? {
  if (!seerrDownloading(downloads, season)) return null
  val files = downloads.filter {
    (season == null || it.season == season) &&
      it.status in setOf("downloading", "completed", "queued", "paused") &&
      it.size != null && it.sizeLeft != null && it.size > 0
  }
  val size = files.sumOf { it.size ?: 0.0 }
  if (size <= 0) return null
  val left = files.sumOf { file -> (file.sizeLeft ?: 0.0).coerceIn(0.0, file.size) }
  val done = files.mapNotNull { it.estimatedCompletion }.maxOrNull()
  val minutes = done?.let { kotlin.math.ceil(Duration.between(now, it).toMillis() / 60_000.0) } ?: 0.0
  return SeerrProgress(
    percent = minOf(99, floor((size - left) * 100 / size).toInt()),
    // a stalled client can report an end years away, which is no estimate
    minutesLeft = minutes.takeIf { it > 0 && it < 1_000_000 }?.toInt(),
  )
}

/**
 * Maps Seerr's media status, request list and live downloads onto one state.
 * Requests win over unknown, so a fresh request shows as pending before Seerr
 * updates the media row. Processing only means Radarr or Sonarr has the title,
 * such as a season that airs next year, so it never reads as downloading. Pass
 * [season] for one season of a show.
 */
public fun seerrState(
  status: Int?,
  requests: List<SeerrRequest> = emptyList(),
  season: Int? = null,
  downloads: List<SeerrDownload> = emptyList(),
): SeerrState {
  if (status == SeerrMedia.available) return SeerrState.available
  if (status == SeerrMedia.blocklisted) return SeerrState.blocked
  if (status == SeerrMedia.partial && season == null) return SeerrState.partial
  // a download wins over the media row: seerr's jellyfin scan resets a monitored season to unknown
  // until its next sonarr scan, even while that season downloads
  if (seerrDownloading(downloads, season)) return SeerrState.downloading
  val fromRequests = requestState(requests, season)
  return when (status) {
    SeerrMedia.processing -> if (fromRequests == SeerrState.pending) SeerrState.pending else SeerrState.processing
    SeerrMedia.pending -> fromRequests ?: SeerrState.pending
    // seerr takes no new request for a season that is partly on the server, so it isn't offered
    SeerrMedia.partial -> fromRequests?.takeIf { it == SeerrState.pending || it == SeerrState.processing } ?: SeerrState.partial
    else -> fromRequests ?: SeerrState.requestable
  }
}

/** Whether a Seerr user with these [permissions] may request this kind of title. */
public fun seerrCanRequest(permissions: Int, type: SeerrMediaType): Boolean {
  fun has(bit: Int): Boolean = (permissions and bit) == bit
  return has(SeerrPermission.admin) ||
    has(SeerrPermission.request) ||
    has(if (type == SeerrMediaType.movie) SeerrPermission.requestMovie else SeerrPermission.requestTV)
}

/** True when the Request pill can send a new request for this state. */
public fun seerrStateRequestable(state: SeerrState): Boolean =
  state == SeerrState.requestable || state == SeerrState.partial || state == SeerrState.declined || state == SeerrState.failed

/**
 * Accepts `192.168.1.20:5055`, `https://requests.example.com/` and the same
 * with `/api/v1`. Keeps a reverse-proxy path and drops the query and a
 * trailing slash. A bare host gets `http://`, since Seerr is usually on the
 * home network.
 */
public fun normalizeSeerrServer(input: String): String {
  val trimmed = input.trim()
  if (trimmed.isEmpty() || trimmed.length > 2048) throw SeerrError.InvalidAddress()
  val hasScheme = Regex("^[a-z][a-z\\d+.-]*://", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)
  val url = (if (hasScheme) trimmed else "http://$trimmed").toHttpUrlOrNull() ?: throw SeerrError.InvalidAddress()
  val path = url.encodedPath.replace(Regex("/api/v1(/.*)?$", RegexOption.IGNORE_CASE), "").trimEnd('/')
  return url.newBuilder()
    .username("")
    .password("")
    .query(null)
    .fragment(null)
    .encodedPath(path.ifEmpty { "/" })
    .build()
    .toString()
    .trimEnd('/')
}
