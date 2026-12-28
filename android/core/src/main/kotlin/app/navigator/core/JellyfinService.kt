package app.navigator.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.HttpClientOptions
import org.jellyfin.sdk.api.client.extensions.authenticateUserByName
import org.jellyfin.sdk.api.client.extensions.authenticationApi
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.api.client.extensions.userApi
import org.jellyfin.sdk.api.okhttp.OkHttpFactory
import org.jellyfin.sdk.JellyfinOptions
import org.jellyfin.sdk.createJellyfin
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.api.AuthenticationResult
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.DeviceProfile
import org.jellyfin.sdk.model.api.DirectPlayProfile
import org.jellyfin.sdk.model.api.DlnaProfileType
import org.jellyfin.sdk.model.api.EncodingContext
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.MediaType
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.api.SortOrder
import org.jellyfin.sdk.model.api.TranscodingProfile
import org.jellyfin.sdk.model.ClientInfo as SdkClientInfo

/** The Jellyfin calls the prototype makes, on top of the official Kotlin SDK. */
public class JellyfinService internal constructor(
  public val session: StoredSession,
  internal val client: ApiClient,
  // swift sets a longer timeout on single requests. the kotlin sdk sets timeouts per api
  // client, so those requests go through a second client built with the same settings.
  private val makeTimedClient: (Double) -> ApiClient,
) {
  public data class ClientInfo(
    val name: String,
    val version: String,
    val deviceName: String,
  )

  public sealed class ServiceError(message: String) : Exception(message) {
    public data object InvalidAddress : ServiceError("Enter a server address.")

    public data object ServerUnreachable : ServiceError("Navigator could not reach a Jellyfin server at that address.")

    public data object SignInRejected : ServiceError("The server did not accept that username and password.")

    public data object NoPlayableSource : ServiceError("This title has no source the player can open.")
  }

  internal val libraryIndexMemory: LibraryIndexMemory = LibraryIndexMemory()
  internal val seriesProviderIDMemory: SeriesProviderIDMemory = SeriesProviderIDMemory()
  internal val userConfigurationWriter: UserConfigurationWriter = UserConfigurationWriter()
  internal val trackPreferenceMemory: TrackPreferenceMemory = TrackPreferenceMemory()
  internal val liveGroupMemory: LiveGroupMemory = LiveGroupMemory()
  internal val titleItems: TitleItemLoader = TitleItemLoader()

  private val timedClients = ConcurrentHashMap<Double, ApiClient>()

  public constructor(session: StoredSession, clientInfo: ClientInfo, http: OkHttpClient = NavigatorHttp.default) : this(
    session = session,
    client = makeClient(session.server, session.accessToken, session.deviceID, clientInfo, http),
    makeTimedClient = { timeout -> makeClient(session.server, session.accessToken, session.deviceID, clientInfo, http, timeout) },
  )

  /** For tests: every request, whatever its timeout, goes through [client]. */
  internal constructor(session: StoredSession, client: ApiClient) : this(session, client, { client })

  /** The client for requests that may wait [timeout] seconds for the server, like `URLRequest.timeoutInterval`. */
  internal fun clientWithTimeout(timeout: Double): ApiClient =
    timedClients.getOrPut(timeout) { makeTimedClient(timeout) }

  // MARK: Sign-in

  /** Ends the session on the server. The caller clears the Keychain either way. */
  public suspend fun signOut() {
    runCatchingCancellable { client.sessionApi.reportSessionEnded() }
  }

  // MARK: Account

  /** The signed-in user's name and picture tag, read once after sign-in. */
  public suspend fun loadAccountProfile(): AccountProfile {
    val user = client.userApi.getCurrentUser().content
    return AccountProfile(
      userID = user.id.jellyfinId(),
      name = user.name?.nonBlank ?: session.userName,
      imageTag = user.primaryImageTag?.nonBlank,
    )
  }

  /** The signed-in user's profile picture, or null when they have none. */
  public fun userImageURL(tag: String?, maxWidth: Int): String? {
    val picture = tag?.nonBlank ?: return null
    return jellyfinURL(
      session.server,
      "Users/${session.userID}/Images/Primary",
      listOf("tag" to picture, "maxWidth" to maxWidth.toString(), "quality" to "90"),
    )
  }

  // MARK: Home

  public suspend fun loadHome(): HomeContent = coroutineScope {
    val resume = async { loadContinueWatching() }
    val movies = async { loadRecent(BaseItemKind.MOVIE) }
    val shows = async { loadRecent(BaseItemKind.SERIES) }
    val resumeItems = resume.await()
    val movieItems = movies.await()
    val showItems = shows.await()
    HomeContent(
      featured = HomeLayout.featured(movies = movieItems, shows = showItems),
      continueWatching = resumeItems,
      recentMovies = movieItems,
      recentShows = showItems,
    )
  }

  internal suspend fun loadContinueWatching(): List<MediaItem> {
    val result = client.libraryApi.getResumeItems(
      userId = session.userID.jellyfinUUID(),
      limit = 12,
      mediaTypes = listOf(MediaType.VIDEO),
      includeItemTypes = listOf(BaseItemKind.MOVIE, BaseItemKind.EPISODE),
      fields = listFields,
      enableUserData = true,
    ).content
    return result.items.mapNotNull { mediaItem(it) }
  }

  internal suspend fun loadRecent(kind: BaseItemKind): List<MediaItem> {
    val result = client.libraryApi.getItems(
      userId = session.userID.jellyfinUUID(),
      includeItemTypes = listOf(kind),
      recursive = true,
      sortBy = listOf(ItemSortBy.DATE_CREATED),
      sortOrder = listOf(SortOrder.DESCENDING),
      limit = 20,
      fields = listFields,
      enableUserData = true,
    ).content
    return result.items.mapNotNull { mediaItem(it) }
  }

  // MARK: Title page

  public suspend fun loadItem(id: String): MediaItem = mediaItem(titleItem(id)) ?: throw ServiceError.NoPlayableSource

  /** Resolves the title page's default Play target without opening the page. */
  public suspend fun playTarget(item: MediaItem): MediaItem {
    if (item.kind != MediaKind.series) return item
    val (seasons, resume) = coroutineScope {
      val seasons = async { runCatchingCancellable { loadSeasons(seriesID = item.id) }.getOrNull().orEmpty() }
      val nextUp = async { runCatchingCancellable { loadNextUpEpisode(seriesID = item.id) }.getOrNull() }
      seasons.await() to nextUp.await()?.coordinates
    }
    // use the title page's season and episode rules, including multi-episode files.
    val season = selectedSeason(seasons, resume = resume)
    val episodes = loadEpisodes(seriesID = item.id, season = season)
    return playEpisode(episodes, season = season, requested = resume)?.item ?: throw ServiceError.NoPlayableSource
  }

  // MARK: Playback

  public data class PlaybackSource(
    val url: String,
    val isDirectPlay: Boolean,
    val startSeconds: Double,
  )

  /**
   * Asks the server how to play the item on AVPlayer. Direct play when the
   * file is MP4 or MOV with codecs AVPlayer decodes; otherwise the server's
   * HLS transcode.
   */
  public suspend fun playbackSource(item: MediaItem): PlaybackSource {
    val body = PlaybackInfoDto(
      deviceProfile = avPlayerProfile,
      enableDirectPlay = true,
      enableDirectStream = true,
      enableTranscoding = true,
      maxStreamingBitrate = 120_000_000,
      userId = session.userID.jellyfinUUID(),
    )
    val info = client.mediaInfoApi.getPostedPlaybackInfo(itemId = item.id.jellyfinUUID(), data = body).content
    val source = info.mediaSources.firstOrNull() ?: throw ServiceError.NoPlayableSource
    val sourceID = source.id ?: throw ServiceError.NoPlayableSource
    val start = (item.playbackPositionTicks ?: 0L).toDouble() / 10_000_000

    if (source.supportsDirectPlay) {
      val query = mutableListOf<Pair<String, String?>>(
        "static" to "true",
        "mediaSourceId" to sourceID,
        "ApiKey" to session.accessToken,
      )
      source.eTag?.let { query.add("Tag" to it) }
      source.container?.let { query.add("Container" to it) }
      val url = jellyfinURL(session.server, "Videos/${item.id}/stream", query) ?: throw ServiceError.NoPlayableSource
      return PlaybackSource(url = url, isDirectPlay = true, startSeconds = start)
    }
    val path = source.transcodingUrl
    if (path != null) {
      val url = session.server + path
      if (url.toHttpUrlOrNull() != null) return PlaybackSource(url = url, isDirectPlay = false, startSeconds = start)
    }
    throw ServiceError.NoPlayableSource
  }

  // MARK: Images

  /**
   * A sized image URL. Image requests need no token. [quality] is the
   * server's JPEG quality: 90 for large art, about 75 for small grid
   * cells, where it saves a third of the bytes with no visible loss.
   */
  public fun imageURL(image: ImageRef, maxWidth: Int, quality: Int = 90): String? =
    jellyfinURL(
      session.server,
      "Items/${image.itemID}/Images/${image.kind.rawValue}",
      listOf("tag" to image.tag, "maxWidth" to maxWidth.toString(), "quality" to quality.toString()),
    )

  // MARK: Library artwork

  /**
   * The server's own poster, backdrop and logo for a library row, used
   * when Jellyfin is the metadata source.
   */
  // declared here because kotlin cannot nest a type from an extension file; see JellyfinServiceLibrary.kt.
  public data class LibraryArtwork(
    val poster: String? = null,
    val backdrop: String? = null,
    val logo: String? = null,
  )

  public companion object {
    // MARK: Client

    /** The idle timeout URLSessionConfiguration.timeoutIntervalForRequest sets in NavigatorKit. */
    internal const val requestTimeout: Double = 15.0

    internal fun httpClientOptions(timeout: Double): HttpClientOptions = HttpClientOptions(
      // urlsession's request timeout is an idle timeout, which okhttp calls the read and
      // write (socket) timeout. a zero call timeout leaves the whole request unbounded, as
      // urlsession's resource timeout does.
      requestTimeout = Duration.ZERO,
      connectTimeout = timeout.seconds,
      socketTimeout = timeout.seconds,
    )

    /**
     * Platform options for the SDK. The Android build of the SDK refuses to
     * start without an Android context, which this plain JVM module cannot
     * name, so the app sets it here before the first client is made.
     */
    @Volatile
    public var platformOptions: (JellyfinOptions.Builder.() -> Unit)? = null

    internal fun makeClient(
      url: String,
      token: String?,
      deviceID: String,
      info: ClientInfo,
      http: OkHttpClient = NavigatorHttp.default,
      timeout: Double = requestTimeout,
    ): ApiClient {
      val factory = OkHttpFactory(base = http.newBuilder().addInterceptor(NavigatorHttp.jsonBodyInterceptor).build())
      val jellyfin = createJellyfin {
        clientInfo = SdkClientInfo(name = info.name, version = info.version)
        deviceInfo = DeviceInfo(id = deviceID, name = info.deviceName)
        apiClientFactory = factory
        socketConnectionFactory = factory
        platformOptions?.invoke(this)
      }
      return jellyfin.createApi(baseUrl = url, accessToken = token, httpClientOptions = httpClientOptions(timeout))
    }

    // MARK: Sign-in

    /** Finds the server behind what the user typed, then signs in. */
    public suspend fun signIn(
      address: String,
      username: String,
      password: String,
      deviceID: String,
      clientInfo: ClientInfo,
      http: OkHttpClient = NavigatorHttp.default,
    ): StoredSession {
      val found = resolveServer(address = address, deviceID = deviceID, clientInfo = clientInfo, http = http)
      val client = makeClient(found.url, null, deviceID, clientInfo, http)
      val result: AuthenticationResult = try {
        client.authenticationApi.authenticateUserByName(username = username, password = password).content
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Throwable) {
        throw ServiceError.SignInRejected
      }
      val token = result.accessToken ?: throw ServiceError.SignInRejected
      val user = result.user ?: throw ServiceError.SignInRejected
      return StoredSession(
        server = found.url,
        serverName = found.name,
        userID = user.id.jellyfinId(),
        userName = user.name ?: username,
        accessToken = token,
        deviceID = deviceID,
      )
    }

    // MARK: Home

    internal val listFields: List<ItemFields> =
      listOf(ItemFields.OVERVIEW, ItemFields.GENRES, ItemFields.PRIMARY_IMAGE_ASPECT_RATIO)

    // MARK: Playback

    internal val avPlayerProfile: DeviceProfile = DeviceProfile(
      name = "Navigator AVPlayer prototype",
      maxStreamingBitrate = 120_000_000,
      directPlayProfiles = listOf(
        DirectPlayProfile(
          container = "mp4,m4v,mov",
          audioCodec = "aac,ac3,eac3,mp3,alac,flac",
          videoCodec = "h264,hevc",
          type = DlnaProfileType.VIDEO,
        ),
      ),
      transcodingProfiles = listOf(
        TranscodingProfile(
          container = "mp4",
          type = DlnaProfileType.VIDEO,
          videoCodec = "hevc,h264",
          audioCodec = "aac,ac3,eac3",
          protocol = MediaStreamProtocol.HLS,
          context = EncodingContext.STREAMING,
          maxAudioChannels = "6",
          minSegments = 2,
          // the kotlin sdk requires the list; swift leaves it out, which the server reads as none.
          conditions = emptyList(),
        ),
      ),
      // required by the kotlin sdk; empty matches the swift profile, which leaves them out.
      containerProfiles = emptyList(),
      codecProfiles = emptyList(),
      subtitleProfiles = emptyList(),
    )

    // MARK: Mapping

    internal fun mediaItem(dto: BaseItemDto): MediaItem? {
      val id = dto.id.jellyfinId()
      val name = dto.name ?: return null
      val kind = when (dto.type) {
        BaseItemKind.MOVIE -> MediaKind.movie
        BaseItemKind.SERIES -> MediaKind.series
        BaseItemKind.EPISODE -> MediaKind.episode
        else -> return null
      }

      // Episodes use the show's backdrop and logo, as the mobile app does.
      val parentBackdropID = dto.parentBackdropItemId?.jellyfinId()
      val parentBackdropTag = dto.parentBackdropImageTags?.firstOrNull()
      val ownBackdropTag = dto.backdropImageTags?.firstOrNull()
      val backdrop: ImageRef? = when {
        ownBackdropTag != null -> ImageRef(itemID = id, kind = ImageRef.Kind.backdrop, tag = ownBackdropTag)
        parentBackdropID != null && parentBackdropTag != null ->
          ImageRef(itemID = parentBackdropID, kind = ImageRef.Kind.backdrop, tag = parentBackdropTag)
        else -> null
      }
      val preferredBackdrop: ImageRef? =
        if (kind == MediaKind.episode && parentBackdropID != null && parentBackdropTag != null) {
          ImageRef(itemID = parentBackdropID, kind = ImageRef.Kind.backdrop, tag = parentBackdropTag)
        } else {
          backdrop
        }
      val seriesID = dto.seriesId?.jellyfinId()
      val seriesTag = dto.seriesPrimaryImageTag
      val primaryTag = dto.imageTags?.get(ImageType.PRIMARY)
      val poster: ImageRef? = when {
        kind == MediaKind.episode && seriesID != null && seriesTag != null ->
          ImageRef(itemID = seriesID, kind = ImageRef.Kind.primary, tag = seriesTag)
        primaryTag != null -> ImageRef(itemID = id, kind = ImageRef.Kind.primary, tag = primaryTag)
        else -> null
      }
      val logoTag = dto.imageTags?.get(ImageType.LOGO)
      val parentLogoID = dto.parentLogoItemId?.jellyfinId()
      val parentLogoTag = dto.parentLogoImageTag
      val logo: ImageRef? = when {
        logoTag != null -> ImageRef(itemID = id, kind = ImageRef.Kind.logo, tag = logoTag)
        parentLogoID != null && parentLogoTag != null ->
          ImageRef(itemID = parentLogoID, kind = ImageRef.Kind.logo, tag = parentLogoTag)
        else -> null
      }

      return MediaItem(
        id = id,
        kind = kind,
        name = name,
        overview = dto.overview,
        year = dto.productionYear,
        runtimeMinutes = dto.runTimeTicks?.let { (it / 600_000_000).toInt() },
        officialRating = dto.officialRating,
        communityRating = dto.communityRating?.toDouble(),
        genres = dto.genres ?: emptyList(),
        seriesID = seriesID,
        seriesName = dto.seriesName,
        seasonNumber = dto.parentIndexNumber,
        episodeNumber = dto.indexNumber,
        progress = dto.userData?.playedPercentage?.let { it / 100 },
        playbackPositionTicks = dto.userData?.playbackPositionTicks,
        backdrop = preferredBackdrop,
        poster = poster,
        logo = logo,
      )
    }
  }
}

// MARK: Shared helpers for the JellyfinService files

/**
 * `server` with `path` appended and the query set, like
 * `URLComponents(url: server.appending(path:))`. Nil when the server is not a URL.
 */
internal fun jellyfinURL(server: String, path: String, query: List<Pair<String, String?>>): String? {
  val builder = server.toHttpUrlOrNull()?.newBuilder() ?: return null
  builder.addPathSegments(path.trimStart('/'))
  for ((name, value) in query) builder.addQueryParameter(name, value)
  return builder.build().toString()
}

/**
 * The instant a Kotlin SDK date stands for. The SDK parses server dates into
 * local date times in the system zone, where the Swift SDK keeps a `Date`.
 */
internal fun LocalDateTime.jellyfinInstant(): Instant = atZone(ZoneId.systemDefault()).toInstant()

/** Encodes an [Instant] as ISO 8601 text for the Codable types the JellyfinService files port. */
internal object JellyfinInstantSerializer : KSerializer<Instant> {
  override val descriptor: SerialDescriptor =
    PrimitiveSerialDescriptor("app.navigator.core.JellyfinInstant", PrimitiveKind.STRING)

  override fun serialize(encoder: Encoder, value: Instant) {
    encoder.encodeString(value.toString())
  }

  override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}
