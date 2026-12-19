package app.navigator.core

import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The kinds of library item the prototype shows. */
@Serializable
public enum class MediaKind(public val rawValue: String) {
  @SerialName("movie")
  movie("movie"),

  @SerialName("series")
  series("series"),

  @SerialName("episode")
  episode("episode"),
  ;

  public companion object {
    public fun fromRawValue(raw: String): MediaKind? = entries.firstOrNull { it.rawValue == raw }
  }
}

/** A library item reduced to what Home, the title page and the player need. */
@Serializable
public data class MediaItem(
  val id: String,
  val kind: MediaKind,
  val name: String,
  val overview: String? = null,
  val year: Int? = null,
  val runtimeMinutes: Int? = null,
  val officialRating: String? = null,
  val communityRating: Double? = null,
  val genres: List<String> = emptyList(),
  /** Show name and coordinates for an episode. */
  val seriesID: String? = null,
  val seriesName: String? = null,
  val seasonNumber: Int? = null,
  val episodeNumber: Int? = null,
  /** Fraction watched, 0...1, when the user started it. */
  val progress: Double? = null,
  val playbackPositionTicks: Long? = null,
  val backdrop: ImageRef? = null,
  val poster: ImageRef? = null,
  val logo: ImageRef? = null,
) {
  /** `S1 E2` for an episode. */
  val episodeCode: String?
    get() {
      if (kind != MediaKind.episode) return null
      val season = seasonNumber ?: return null
      val episode = episodeNumber ?: return null
      return "S$season E$episode"
    }

  /** The item the title page shows: the show for an episode, the item itself otherwise. */
  val titleID: String
    get() = if (kind == MediaKind.episode) (seriesID ?: id) else id

  /** Remaining minutes for a started title. */
  val minutesLeft: Int?
    get() {
      val runtime = runtimeMinutes ?: return null
      val watched = progress ?: return null
      if (watched <= 0) return null
      return max(1, (runtime.toDouble() * (1 - watched)).roundToInt())
    }
}

/** A server image: the item that owns it, its type and cache tag. */
@Serializable
public data class ImageRef(
  val itemID: String,
  val kind: Kind,
  val tag: String,
) {
  @Serializable
  public enum class Kind(public val rawValue: String) {
    @SerialName("Primary")
    primary("Primary"),

    @SerialName("Backdrop")
    backdrop("Backdrop"),

    @SerialName("Logo")
    logo("Logo"),

    @SerialName("Thumb")
    thumb("Thumb"),
    ;

    public companion object {
      public fun fromRawValue(raw: String): Kind? = entries.firstOrNull { it.rawValue == raw }
    }
  }
}

/** Everything Home shows, in display order. */
public data class HomeContent(
  val featured: List<MediaItem> = emptyList(),
  val continueWatching: List<MediaItem> = emptyList(),
  val recentMovies: List<MediaItem> = emptyList(),
  val recentShows: List<MediaItem> = emptyList(),
) {
  val isEmpty: Boolean
    get() = featured.isEmpty() && continueWatching.isEmpty() && recentMovies.isEmpty() && recentShows.isEmpty()
}

/** The signed-in account, persisted in the Keychain. */
@Serializable
public data class StoredSession(
  val server: String,
  val serverName: String?,
  val userID: String,
  val userName: String,
  val accessToken: String,
  val deviceID: String,
)

/**
 * The signed-in user as the account button draws them: the name, and the
 * tag of their Jellyfin profile picture when they set one. Kept with the
 * session in memory, not in the Keychain, and read again each launch.
 */
public data class AccountProfile(
  val userID: String,
  val name: String,
  val imageTag: String?,
) {
  public companion object {
    /** The letter shown when there is no picture: the name's first letter or digit, upper case. */
    public fun initial(of: String): String {
      val first = of.firstOrNull { it.isLetterOrDigit() } ?: return "?"
      return first.toString().uppercase()
    }
  }
}
