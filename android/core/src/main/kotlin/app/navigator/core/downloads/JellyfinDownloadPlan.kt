package app.navigator.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.userApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.VideoType

/**
 * The authorized requests and offline metadata for one original media file.
 * Requests contain credentials and must never be included in the download manifest.
 */
// a plain class, not a data class: the init merges posterRequest into artworkRequests,
// and the swift struct is not Equatable either (URLRequest values are not compared).
public class JellyfinDownloadPlan(
  public val account: DownloadAccount,
  public val item: MediaItem,
  public val mediaSourceID: String,
  public val container: String?,
  public val technicalLine: String?,
  public val versionTitle: String? = null,
  public val expectedBytes: Long?,
  public val durationSeconds: Double?,
  public val streams: List<PlaybackStream>,
  public val chapters: List<PlaybackChapter>,
  public val request: Request,
  posterRequest: Request? = null,
  artworkRequests: Map<DownloadArtwork, Request> = emptyMap(),
  public val subtitleRequests: List<DownloadSubtitlePlan> = emptyList(),
  public val delivery: DownloadDelivery = DownloadDelivery.serverFile,
  artworkTitle: CatalogTitle? = null,
) {
  /**
   * The metadata provider's title, so the Downloads card draws the same
   * textless poster and logo as Home's cards while online. Slim, so the
   * manifest stays small.
   */
  public val artworkTitle: CatalogTitle? = artworkTitle?.cardArt

  /** Optional artwork sidecars: poster, episode still, backdrop and logo. */
  public val artworkRequests: Map<DownloadArtwork, Request> =
    if (posterRequest != null && artworkRequests[DownloadArtwork.poster] == null) {
      artworkRequests + (DownloadArtwork.poster to posterRequest)
    } else {
      artworkRequests
    }

  public val posterRequest: Request? get() = artworkRequests[DownloadArtwork.poster]
}

public data class DownloadSubtitlePlan(
  val streamIndex: Int,
  val language: String?,
  val title: String?,
  val codec: String?,
  val isForced: Boolean,
  val isDefault: Boolean,
  val request: Request,
)

public sealed class DownloadResolutionError(message: String) : Exception(message) {
  public data object PermissionDenied :
    DownloadResolutionError("Your Jellyfin account or this title does not allow downloads.")
  public data object UnsupportedItem : DownloadResolutionError("You can download movies and individual episodes.")
  public data object SourceUnavailable : DownloadResolutionError("This file version is no longer available.")
  public data object UnsupportedSource : DownloadResolutionError("This file is not available for offline downloads.")
  public data object WrongAccount : DownloadResolutionError("Sign in to the account that started this download.")
  public data object SourceChanged :
    DownloadResolutionError("The file on the server has changed. Remove this download and start again.")
}

public val JellyfinService.downloadAccount: DownloadAccount
  get() = DownloadAccount(server = session.server, userID = session.userID)

/**
 * Sends one HEAD request without following redirects. Swift nests this as
 * `JellyfinService.DownloadHead`; Kotlin cannot nest a typealias in a class.
 * The returned response's body may already be closed; only its head is read.
 */
internal typealias DownloadHead = suspend (Request) -> Response

/**
 * Resolve an original file without creating a streaming or transcoding session.
 * An explicit version must still be present and downloadable. Never substitute
 * another version or use a playback endpoint to bypass download permission.
 */
public suspend fun JellyfinService.downloadPlan(
  item: MediaItem,
  mediaSourceID: String? = null,
  metadata: MetadataClient? = null,
): JellyfinDownloadPlan =
  downloadPlan(item, mediaSourceID, head = DownloadHeadTransport::downloadHead, metadata = metadata)

// Inject only the HEAD transport so metadata requests still use the same SDK.
/**
 * The artwork saved with a download. A movie saves its own poster,
 * backdrop and logo. An episode saves its own still, and the series
 * poster, backdrop and logo, so Downloads can show the show offline.
 */
internal fun JellyfinService.Companion.downloadArtwork(item: MediaItem, detail: BaseItemDto): Map<DownloadArtwork, ImageRef> {
  val mapped = JellyfinService.mediaItem(detail)
  val artwork = mutableMapOf<DownloadArtwork, ImageRef>()
  (item.poster ?: mapped?.poster)?.let { artwork[DownloadArtwork.poster] = it }
  (item.backdrop ?: mapped?.backdrop)?.let { artwork[DownloadArtwork.backdrop] = it }
  (item.logo ?: mapped?.logo)?.let { artwork[DownloadArtwork.logo] = it }
  val tag = detail.imageTags?.get(ImageType.PRIMARY)
  if (item.kind == MediaKind.episode && tag != null) {
    artwork[DownloadArtwork.still] = ImageRef(itemID = item.id, kind = ImageRef.Kind.primary, tag = tag)
  }
  return artwork
}

internal suspend fun JellyfinService.downloadPlan(
  item: MediaItem,
  mediaSourceID: String?,
  head: DownloadHead,
  metadata: MetadataClient? = null,
): JellyfinDownloadPlan {
  if (!(item.kind == MediaKind.movie || item.kind == MediaKind.episode) ||
    JellyfinService.downloadUUID(item.id) == null
  ) {
    throw DownloadResolutionError.UnsupportedItem
  }
  // All media requests stay on the signed-in server. Do not persist
  // an account address with secret query data or URL credentials.
  val address = session.server.toHttpUrlOrNull()
  if (address == null || address.scheme.lowercase() !in listOf("https", "http") ||
    address.host.isEmpty() || address.username.isNotEmpty() || address.password.isNotEmpty() ||
    address.encodedQuery != null || address.fragment != null
  ) {
    throw DownloadResolutionError.UnsupportedSource
  }
  val userID = JellyfinService.downloadUUID(session.userID) ?: throw DownloadResolutionError.PermissionDenied
  val user = client.userApi.getUserById(userID).content
  if (user.id != userID || user.policy?.enableContentDownloading != true) {
    throw DownloadResolutionError.PermissionDenied
  }

  val itemUUID = item.id.jellyfinUUID()
  val (info, detail) = coroutineScope {
    val infoRequest = async { client.mediaInfoApi.getPlaybackInfo(itemUUID, userID).content }
    val detailRequest = async { client.libraryApi.getItem(itemUUID, userID).content }
    infoRequest.await() to detailRequest.await()
  }
  if (!JellyfinService.isDownloadItem(detail, item.id)) {
    throw DownloadResolutionError.UnsupportedItem
  }

  val sources = info.mediaSources
  val source = JellyfinService.downloadSource(sources, mediaSourceID)
  val sourceID = source.id ?: throw DownloadResolutionError.UnsupportedSource

  // A grouped movie's CanDownload field refers to its primary file.
  // Check the selected file's own item, then let /Download enforce the
  // server's permission again at transfer time.
  val selectedDetail: BaseItemDto
  val delivery: DownloadDelivery
  var container: String? = source.container?.let { JellyfinService.downloadLabel(it, source.path) }
  val mediaRequest: Request
  val expectedBytes: Long?
  if (source.protocol == MediaProtocol.FILE) {
    selectedDetail = if (JellyfinService.downloadUUID(sourceID) == JellyfinService.downloadUUID(item.id)) {
      detail
    } else {
      client.libraryApi.getItem(sourceID.jellyfinUUID(), userID).content
    }
    if (!JellyfinService.isDownloadItem(selectedDetail, sourceID) ||
      !(selectedDetail.videoType == null || selectedDetail.videoType == VideoType.VIDEO_FILE)
    ) {
      throw DownloadResolutionError.UnsupportedSource
    }
    if (selectedDetail.canDownload == false) throw DownloadResolutionError.PermissionDenied
    delivery = DownloadDelivery.serverFile
    mediaRequest = downloadMediaRequest(address.downloadAppendingPath("Items/$sourceID/Download"))
    expectedBytes = source.size?.takeIf { it > 0 }
  } else {
    // A remote provider's PlaybackInfo path is not download authority.
    // Only the official, authorized endpoint can confirm that exact
    // version as downloadable, and it must explicitly redirect to it.
    if (detail.canDownload != true) throw DownloadResolutionError.PermissionDenied
    val path = source.path
    val remoteURL = path?.let { credentialFreeRemoteURL(it) }
    if (detail.locationType != LocationType.FILE_SYSTEM ||
      !(detail.videoType == null || detail.videoType == VideoType.VIDEO_FILE) ||
      remoteURL == null
    ) {
      throw DownloadResolutionError.UnsupportedSource
    }
    val remote = authorizedRemoteFile(itemID = item.id, sourceID = sourceID, selectedURL = remoteURL, head = head)
    selectedDetail = detail
    delivery = DownloadDelivery.authorizedRemote
    mediaRequest = remote.request
    expectedBytes = remote.size
    if (container == null || container.isEmpty()) container = remote.container
  }

  val streams = JellyfinService.streams(source).map { original ->
    // Never retain provider URLs or file paths in stream labels.
    original.copy(
      title = original.title?.let { JellyfinService.downloadLabel(it, source.path) },
      displayTitle = original.displayTitle?.let { JellyfinService.downloadLabel(it, source.path) },
      language = original.language?.let { JellyfinService.downloadLabel(it, source.path) },
      codec = original.codec?.let { JellyfinService.downloadLabel(it, source.path) },
      profile = original.profile?.let { JellyfinService.downloadLabel(it, source.path) },
      videoRange = original.videoRange?.let { JellyfinService.downloadLabel(it, source.path) },
    )
  }
  val versions = JellyfinService.versions(sources, itemName = item.name)
  val version = versions.firstOrNull { it.id == sourceID }
  val versionTitle = version?.title?.let { JellyfinService.downloadLabel(it, source.path) }
  val technicalLine = version?.technicalLine?.let { JellyfinService.downloadLabel(it, source.path) }
  val duration = PlaybackTicks.seconds(source.runTimeTicks ?: selectedDetail.runTimeTicks)
  var snapshot = item
  detail.userData?.playbackPositionTicks?.let { resumeTicks ->
    snapshot = snapshot.copy(playbackPositionTicks = resumeTicks)
  }
  // Jellyfin keeps genres on the series, not its episodes. Downloads
  // shows the show's first genre, so save the series genres. When a
  // public metadata provider is selected, also resolve the series' IMDb
  // ID so the offline copy matches Search and the title page. The
  // download does not depend on these metadata requests.
  val seriesID = snapshot.seriesID
  val useProviderMetadata = metadata != null && !metadata.usesLibraryMetadata
  val needsSeries = snapshot.kind == MediaKind.episode && seriesID != null && (snapshot.genres.isEmpty() || useProviderMetadata)
  val series = if (needsSeries) {
    runCatchingCancellable { client.libraryApi.getItem(seriesID!!.jellyfinUUID(), userID).content }.getOrNull()
  } else {
    null
  }
  if (series != null && snapshot.genres.isEmpty()) {
    snapshot = snapshot.copy(genres = series.genres ?: emptyList())
  }
  val providerKind = if (snapshot.kind == MediaKind.episode) CatalogKind.series else CatalogKind.movie
  val providerIMDb = if (snapshot.kind == MediaKind.episode) series?.imdbID else detail.imdbID
  val providerTitle = if (useProviderMetadata && providerIMDb != null) {
    runCatchingCancellable { metadata.title(kind = providerKind, imdbID = providerIMDb) }.getOrNull()
  } else {
    null
  }
  var providerEpisode: CatalogEpisode? = null
  if (providerTitle != null) {
    if (snapshot.kind == MediaKind.movie) {
      snapshot = snapshot.copy(
        name = providerTitle.name.nonBlank ?: snapshot.name,
        overview = providerTitle.overview?.nonBlank ?: snapshot.overview,
        year = providerTitle.year ?: snapshot.year,
        genres = providerTitle.genres?.takeIf { it.isNotEmpty() } ?: snapshot.genres,
        officialRating = providerTitle.certification?.nonBlank ?: snapshot.officialRating,
        communityRating = providerTitle.imdbRating ?: snapshot.communityRating,
      )
    } else {
      val seasonNumber = snapshot.seasonNumber
      val episodeNumber = snapshot.episodeNumber
      val baseEpisode = if (seasonNumber != null && episodeNumber != null) {
        providerTitle.episodes?.firstOrNull {
          it.coordinates.season == seasonNumber && it.coordinates.episode == episodeNumber
        }
      } else {
        null
      }
      val tmdbID = providerTitle.tmdbID
      val facts = if (metadata != null && tmdbID != null && seasonNumber != null && episodeNumber != null) {
        runCatchingCancellable { metadata.seasonFacts(tmdbID = tmdbID, season = seasonNumber) }.getOrNull()?.get(episodeNumber)
      } else {
        null
      }
      providerEpisode = baseEpisode?.applying(facts)
      val episodeRating = providerEpisode?.rating ?: providerEpisode?.imdbRating ?: facts?.rating
      snapshot = snapshot.copy(
        name = providerEpisode?.name?.nonBlank ?: snapshot.name,
        overview = providerEpisode?.overview?.nonBlank ?: snapshot.overview,
        seriesName = providerTitle.name.nonBlank ?: snapshot.seriesName,
        genres = providerTitle.genres?.takeIf { it.isNotEmpty() } ?: snapshot.genres,
        communityRating = episodeRating ?: snapshot.communityRating,
      )
    }
  }
  // Artwork is saved as a local sidecar. Do not retain online image refs
  // in records that must work without a server.
  val artworkRequests = mutableMapOf<DownloadArtwork, Request>()
  for ((kind, image) in JellyfinService.downloadArtwork(item, detail)) {
    if (JellyfinService.downloadUUID(image.itemID) == null) continue
    val url = imageURL(image, maxWidth = kind.maxWidth)?.toHttpUrlOrNull() ?: continue
    artworkRequests[kind] = downloadMediaRequest(url)
  }
  if (providerTitle != null) {
    val providerArtwork = mapOf(
      DownloadArtwork.poster to ArtworkURL.candidates(
        listOf(providerTitle.textlessPoster, providerTitle.poster),
        ArtworkURL.Usage.poster,
        pixelWidth = DownloadArtwork.poster.maxWidth.toDouble(),
      ).firstOrNull(),
      DownloadArtwork.backdrop to ArtworkURL.titleCandidates(providerTitle).firstOrNull(),
      DownloadArtwork.logo to providerTitle.logo,
      DownloadArtwork.still to if (snapshot.kind == MediaKind.episode) {
        ArtworkURL.candidates(listOf(providerEpisode?.thumbnail), ArtworkURL.Usage.episode).firstOrNull()
      } else {
        null
      },
    )
    for ((kind, candidate) in providerArtwork) {
      val url = candidate?.let { JellyfinService.publicArtworkURL(it) } ?: continue
      artworkRequests[kind] = JellyfinService.publicArtworkRequest(url)
    }
  }
  snapshot = snapshot.copy(poster = null, backdrop = null, logo = null)
  if (delivery == DownloadDelivery.authorizedRemote) {
    // Do not persist either the signed source link or its final
    // redirected URL even if a provider included one in display text.
    val privateLinks = listOfNotNull(source.path, mediaRequest.url.toString()).filter { it.isNotEmpty() }
    fun safeText(text: String?): String? = text?.let { value -> if (privateLinks.any { value.contains(it) }) null else value }
    snapshot = snapshot.copy(
      name = safeText(snapshot.name) ?: "Video",
      overview = safeText(snapshot.overview),
      officialRating = safeText(snapshot.officialRating),
      genres = snapshot.genres.mapNotNull { safeText(it) },
      seriesID = safeText(snapshot.seriesID),
      seriesName = safeText(snapshot.seriesName),
    )
  }

  // Store chapter markers without network image URLs.
  val chapters = (selectedDetail.chapters ?: detail.chapters ?: emptyList()).mapNotNull { chapter ->
    val ticks = chapter.startPositionTicks
    if (ticks < 0) return@mapNotNull null
    PlaybackChapter(
      name = chapter.name?.let { JellyfinService.downloadLabel(it, source.path) },
      startSeconds = PlaybackTicks.seconds(ticks),
    )
  }.sortedBy { it.startSeconds }

  val subtitles = streams
    .filter { it.kind == PlaybackStream.Kind.subtitle && it.isExternal && it.isTextSubtitle && it.index >= 0 }
    .map { stream ->
      val url = address.downloadAppendingPath("Videos/${item.id}/$sourceID/Subtitles/${stream.index}/Stream.vtt")
      DownloadSubtitlePlan(
        streamIndex = stream.index, language = stream.language,
        title = stream.title ?: stream.displayTitle, codec = "webvtt",
        isForced = stream.isForced, isDefault = stream.isDefault,
        request = downloadMediaRequest(url),
      )
    }
  return JellyfinDownloadPlan(
    account = downloadAccount, item = snapshot, mediaSourceID = sourceID,
    container = container, technicalLine = technicalLine, versionTitle = versionTitle,
    expectedBytes = expectedBytes,
    durationSeconds = if (duration > 0) duration else null, streams = streams, chapters = chapters,
    request = mediaRequest, artworkRequests = artworkRequests, subtitleRequests = subtitles, delivery = delivery,
    artworkTitle = providerTitle,
  )
}

/**
 * Resolve fresh authorization for the same file, including policy checks.
 * A changed known file size requires a new download instead of mixing bytes.
 */
public suspend fun JellyfinService.downloadRequest(record: DownloadRecord): Request =
  downloadRequest(record, head = DownloadHeadTransport::downloadHead)

internal suspend fun JellyfinService.downloadRequest(record: DownloadRecord, head: DownloadHead): Request {
  if (record.account != downloadAccount) throw DownloadResolutionError.WrongAccount
  val plan = downloadPlan(record.item, record.mediaSourceID, head)
  if (plan.delivery != record.delivery) throw DownloadResolutionError.SourceChanged
  val previousSize = record.expectedBytes
  val newSize = plan.expectedBytes
  if (previousSize != null && newSize != null && previousSize != newSize) {
    throw DownloadResolutionError.SourceChanged
  }
  return plan.request
}

// okhttp has no per-request cache policy, cookie flag or timeout. the clients that send
// these requests have no cache and no cookie jar, which matches reloadIgnoringLocalCacheData
// and httpShouldHandleCookies = false; the transport sets its own timeouts.
private fun JellyfinService.downloadMediaRequest(url: HttpUrl): Request =
  Request.Builder()
    .url(url)
    .get()
    .header("Authorization", authorizationHeader)
    .header("Accept-Encoding", "identity")
    .build()

private data class AuthorizedRemoteFile(val request: Request, val size: Long, val container: String?)

private suspend fun JellyfinService.authorizedRemoteFile(
  itemID: String,
  sourceID: String,
  selectedURL: HttpUrl,
  head: DownloadHead,
): AuthorizedRemoteFile {
  val downloadURL = downloadAppendingPath(session.server, "Items/$itemID/Download")
    ?.newBuilder()
    ?.addQueryParameter("MediaSourceId", sourceID)
    ?.build()
    ?: throw DownloadResolutionError.UnsupportedSource
  val request = downloadMediaRequest(downloadURL).newBuilder().head().build()

  // Do not let the authenticated request follow a redirect. Only verify it.
  val authorized = JellyfinService.performDownloadHead(request, head)
  if (authorized.code == 401 || authorized.code == 403) {
    throw DownloadResolutionError.PermissionDenied
  }
  val location = authorized.header("Location")
  val redirected = location?.let { credentialFreeRemoteURL(it) }
  if (!JellyfinService.isDownloadRedirect(authorized.code) || redirected == null ||
    redirected.toString() != selectedURL.toString()
  ) {
    throw DownloadResolutionError.UnsupportedSource
  }

  // Probe remote origin independently. Follow redirects explicitly so that
  // every hop uses a new credential-free HTTPS HEAD request. Never copy
  // Jellyfin headers, cookies or a provider response into a request.
  var current: HttpUrl = redirected
  repeat(6) {
    val probe = JellyfinService.remoteFileRequest(current).newBuilder().head().build()
    val response = JellyfinService.performDownloadHead(probe, head)
    if (JellyfinService.isDownloadRedirect(response.code)) {
      val next = response.header("Location")
        ?.let { current.resolve(it) }
        ?.let { credentialFreeRemoteURL(it.toString()) }
        ?: throw DownloadResolutionError.UnsupportedSource
      current = next
      return@repeat
    }
    val size = response.header("Content-Length")?.toLongOrNull()
    val identity = response.header("Content-Encoding")?.let { it.lowercase() == "identity" } ?: true
    if (response.code != 200 || size == null || size <= 0 ||
      !JellyfinService.downloadBinaryMIME(response.header("Content-Type")) || !identity
    ) {
      throw DownloadResolutionError.UnsupportedSource
    }
    // The HEAD response is authoritative. Providers' metadata sizes
    // can be approximate or refer to a different package of files.
    return AuthorizedRemoteFile(
      JellyfinService.remoteFileRequest(current),
      size,
      JellyfinService.remoteContainer(current, response.header("Content-Type")),
    )
  }
  throw DownloadResolutionError.UnsupportedSource
}

private suspend fun JellyfinService.Companion.performDownloadHead(request: Request, head: DownloadHead): Response {
  try {
    val response = head(request)
    if (response.request.url.toString() != request.url.toString()) {
      throw DownloadResolutionError.UnsupportedSource
    }
    return response
  } catch (cancel: CancellationException) {
    throw cancel
  } catch (error: DownloadResolutionError) {
    throw error
  } catch (error: Throwable) {
    if (!currentCoroutineContext().isActive) throw CancellationException()
    // A provider URL can contain a signed query. Do not surface URL
    // session errors that could include it in UI or durable records.
    throw DownloadResolutionError.SourceUnavailable
  }
}

private fun JellyfinService.Companion.publicArtworkURL(value: String): HttpUrl? {
  val url = value.toHttpUrlOrNull() ?: return null
  if (url.scheme.lowercase() != "https" || url.host.isEmpty() || url.username.isNotEmpty() ||
    url.password.isNotEmpty() || url.fragment != null
  ) {
    return null
  }
  return url
}

private fun JellyfinService.Companion.publicArtworkRequest(url: HttpUrl): Request =
  Request.Builder()
    .url(url)
    .get()
    .header("Accept-Encoding", "identity")
    .build()

private fun JellyfinService.Companion.remoteFileRequest(url: HttpUrl): Request =
  Request.Builder()
    .url(url)
    .get()
    .header("Accept-Encoding", "identity")
    .build()

private fun JellyfinService.Companion.isDownloadRedirect(status: Int): Boolean =
  status in listOf(301, 302, 303, 307, 308)

/**
 * A signed provider query is valid, but it must not carry the active
 * Jellyfin token even if the server supplied that URL itself.
 */
private fun JellyfinService.credentialFreeRemoteURL(value: String): HttpUrl? {
  val url = JellyfinService.httpsFileURL(value) ?: return null
  val token = session.accessToken
  if (token.isEmpty()) return url
  var text = url.toString()
  repeat(3) {
    if (text.contains(token)) return null
    val decoded = percentDecoded(text)
    if (decoded == null || decoded == text) return url
    text = decoded
  }
  return url
}

/**
 * Like Swift's `removingPercentEncoding`: null for a malformed escape or bytes
 * that are not UTF-8. Unlike `URLDecoder`, a plus sign stays a plus sign.
 */
private fun percentDecoded(text: String): String? {
  val bytes = ByteArrayOutputStream()
  var index = 0
  while (index < text.length) {
    val char = text[index]
    if (char == '%') {
      if (index + 2 >= text.length) return null
      val high = Character.digit(text[index + 1], 16)
      val low = Character.digit(text[index + 2], 16)
      if (high < 0 || low < 0) return null
      bytes.write(high * 16 + low)
      index += 3
    } else {
      bytes.write(char.toString().toByteArray(Charsets.UTF_8))
      index += 1
    }
  }
  return try {
    Charsets.UTF_8.newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)
      .decode(ByteBuffer.wrap(bytes.toByteArray()))
      .toString()
  } catch (_: CharacterCodingException) {
    null
  }
}

private fun JellyfinService.Companion.httpsFileURL(value: String): HttpUrl? {
  val url = value.toHttpUrlOrNull() ?: return null
  if (url.scheme.lowercase() != "https" || url.host.isEmpty() || url.username.isNotEmpty() ||
    url.password.isNotEmpty() || url.fragment != null
  ) {
    return null
  }
  if (downloadPathExtension(url).lowercase() in listOf("strm", "iso", "m3u", "m3u8", "mpd")) return null
  return url
}

/** The last path segment's extension, like `URL.pathExtension`. */
private fun downloadPathExtension(url: HttpUrl): String = fileExtension(url.pathSegments.lastOrNull() ?: "")

private fun fileExtension(name: String): String {
  val dot = name.lastIndexOf('.')
  return if (dot > 0 && dot < name.length - 1) name.substring(dot + 1) else ""
}

private fun JellyfinService.Companion.downloadBinaryMIME(mime: String?): Boolean {
  val type = mime?.split(";")?.firstOrNull()?.trim()?.lowercase() ?: return false
  if (type.contains("mpegurl") || type.contains("playlist")) return false
  return type.startsWith("video/") ||
    type in listOf("application/octet-stream", "binary/octet-stream", "application/x-matroska", "application/mp4")
}

private fun JellyfinService.Companion.remoteContainer(url: HttpUrl, mime: String?): String? {
  val pathExtension = downloadPathExtension(url).lowercase()
  val known = listOf("mkv", "mp4", "m4v", "mov", "avi", "webm", "ts", "m2ts", "mpg", "mpeg", "wmv", "flv", "ogv")
  if (pathExtension in known) return pathExtension
  return when (mime?.split(";")?.firstOrNull()?.trim()?.lowercase()) {
    "video/x-matroska", "application/x-matroska" -> "mkv"
    "video/mp4", "application/mp4" -> "mp4"
    "video/quicktime" -> "mov"
    "video/webm" -> "webm"
    "video/mp2t" -> "ts"
    "video/mpeg" -> "mpeg"
    else -> null
  }
}

private fun JellyfinService.Companion.downloadLabel(value: String, sourcePath: String?): String? {
  if (value.lowercase().contains("://")) return null
  if (sourcePath != null && sourcePath.isNotEmpty() && value.contains(sourcePath)) return null
  return value
}

/**
 * The default HEAD transport: a private client that keeps no cookies, cache or
 * credentials and never follows a redirect, like the Swift ephemeral session
 * with its no-redirect delegate.
 */
private object DownloadHeadTransport {
  private val session: OkHttpClient by lazy {
    NavigatorHttp.default.newBuilder()
      .cookieJar(CookieJar.NO_COOKIES)
      .cache(null)
      .followRedirects(false)
      .followSslRedirects(false)
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .callTimeout(30, TimeUnit.SECONDS)
      .build()
  }

  suspend fun downloadHead(request: Request): Response {
    val response = session.send(request)
    // only the status and headers matter; release the connection right away.
    response.close()
    return response
  }
}

private fun JellyfinService.Companion.isDownloadItem(detail: BaseItemDto, id: String): Boolean {
  val expectedID = downloadUUID(id) ?: return false
  return detail.id == expectedID &&
    (detail.type == BaseItemKind.MOVIE || detail.type == BaseItemKind.EPISODE) &&
    detail.isFolder != true &&
    detail.isPlaceHolder != true &&
    (detail.locationType == null || detail.locationType == LocationType.FILE_SYSTEM)
}

internal fun JellyfinService.Companion.downloadSource(sources: List<MediaSourceInfo>, id: String?): MediaSourceInfo {
  val source: MediaSourceInfo = if (id != null) {
    val requestedUUID = downloadUUID(id) ?: throw DownloadResolutionError.SourceUnavailable
    sources.firstOrNull { candidate -> candidate.id?.let { downloadUUID(it) } == requestedUUID }
      ?: throw DownloadResolutionError.SourceUnavailable
  } else {
    sources.firstOrNull() ?: throw DownloadResolutionError.SourceUnavailable
  }
  // the kotlin sdk types these flags as non-null booleans; swift's `!= true` becomes `!flag`.
  val supported = source.id?.let { downloadUUID(it) } != null &&
    ((source.protocol == MediaProtocol.FILE && !source.isRemote) ||
      (source.protocol == MediaProtocol.HTTP && source.isRemote)) &&
    !source.isInfiniteStream &&
    !source.requiresOpening &&
    !source.requiresClosing &&
    !source.requiresLooping &&
    source.liveStreamId.isNullOrEmpty() &&
    source.openToken.isNullOrEmpty() &&
    source.requiredHttpHeaders.isNullOrEmpty() &&
    source.type != MediaSourceType.PLACEHOLDER &&
    (source.videoType == null || source.videoType == VideoType.VIDEO_FILE) &&
    source.isoType == null
  if (!supported) throw DownloadResolutionError.UnsupportedSource
  val container = source.container
  if (container != null &&
    container.lowercase().split(",").filter { it.isNotEmpty() }.any {
      it.trim() in listOf("hls", "m3u", "m3u8", "dash", "mpd", "strm", "iso")
    }
  ) {
    throw DownloadResolutionError.UnsupportedSource
  }
  val path = source.path
  if (source.protocol == MediaProtocol.HTTP) {
    if (path == null || httpsFileURL(path) == null) throw DownloadResolutionError.UnsupportedSource
  } else if (path != null) {
    val lower = path.lowercase()
    val extensionName = fileExtension(path.substringAfterLast('/')).lowercase()
    if (lower.contains("://") || extensionName in listOf("strm", "iso", "m3u", "m3u8", "mpd")) {
      throw DownloadResolutionError.UnsupportedSource
    }
  }
  return source
}

private val downloadDashedUUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val downloadCompactUUID = Regex("^[0-9a-fA-F]{32}$")

/**
 * Jellyfin returns GUIDs both with and without dashes. Parsing prevents
 * malformed, remote-plugin and path-like IDs from becoming URL segments.
 */
internal fun JellyfinService.Companion.downloadUUID(value: String): UUID? {
  if (downloadDashedUUID.matches(value)) return UUID.fromString(value)
  if (!downloadCompactUUID.matches(value)) return null
  val formatted = listOf(
    value.substring(0, 8), value.substring(8, 12), value.substring(12, 16),
    value.substring(16, 20), value.substring(20, 32),
  ).joinToString("-")
  return UUID.fromString(formatted)
}
