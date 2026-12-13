package app.navigator.core

import java.time.LocalDateTime
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Headers.Companion.toHeaders
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ChapterInfo
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.SyncPlayUserAccessType
import org.jellyfin.sdk.model.api.UserDto
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.jellyfin.sdk.model.api.UserPolicy
import org.jellyfin.sdk.model.api.VideoType
import org.jellyfin.sdk.model.serializer.toUUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class JellyfinDownloadPlanTests {
  private companion object {
    const val userID = "99999999999999999999999999999999"
    const val primaryID = "11111111111111111111111111111111"
    const val alternateID = "22222222222222222222222222222222"
    const val token = "fixture-token"
    const val providerURL = "https://provider.example.test/file?signature=fixture-provider-secret"
    const val finalURL = "https://cdn.example.test/media.mkv?signature=fixture-cdn-secret"

    // the fixture json the swift JSONEncoder writes; null fields stay out like encodeIfPresent.
    val fixtureJson = Json { encodeDefaults = false; explicitNulls = false }
  }

  /**
   * Expectations checked inside the HEAD closure. Swift's #expect records a failure without
   * throwing; the kotlin resolver turns any thrown error into a resolution error, so the
   * closure records failures here and every test checks them at the end.
   */
  private val issues: MutableList<String> = CopyOnWriteArrayList()

  private fun expect(condition: Boolean, message: String) {
    if (!condition) issues += message
  }

  @AfterEach
  fun headExpectationsHeld() {
    assertTrue(issues.isEmpty(), issues.joinToString("\n"))
  }

  private val item: MediaItem
    get() = MediaItem(
      id = primaryID, kind = MediaKind.movie, name = "Fixture",
      poster = ImageRef(itemID = primaryID, kind = ImageRef.Kind.primary, tag = "poster-tag"),
    )

  /** Like swift's `await #expect(throws: error)`: the block must throw exactly [expected]. */
  private suspend fun assertThrowsSuspending(expected: Throwable, block: suspend () -> Unit) {
    val error = try {
      block()
      null
    } catch (error: Throwable) {
      error
    }
    assertEquals<Any?>(expected, error)
  }

  @Test
  fun `selected version uses the authorized download endpoint`() = runTest {
    val service = mockService()
    val plan = service.downloadPlan(item, mediaSourceID = alternateID)
    val base = service.session.server
    assertEquals(service.downloadAccount, plan.account)
    assertEquals(primaryID, plan.item.id)
    assertEquals(alternateID, plan.mediaSourceID)
    assertEquals("4K", plan.versionTitle)
    assertEquals("mkv", plan.container)
    assertEquals(9_876_543L, plan.expectedBytes)
    assertEquals(180.0, plan.durationSeconds)
    assertEquals(100_000_000L, plan.item.playbackPositionTicks)
    assertEquals("$base/Items/$alternateID/Download", plan.request.url.toString())
    assertEquals("GET", plan.request.method)
    assertEquals(service.authorizationHeader, plan.request.header("Authorization"))
    assertEquals("identity", plan.request.header("Accept-Encoding"))
    assertNull(plan.request.url.query)
    assertNull(plan.item.poster)
    assertEquals(listOf(0.0, 60.0), plan.chapters.map { it.startSeconds })
    assertTrue(plan.chapters.all { it.imageURL == null })

    val poster = assertNotNull(plan.posterRequest)
    assertEquals("/enabled/Items/$primaryID/Images/Primary", poster.url.encodedPath)
    assertEquals(true, poster.url.query?.contains("maxWidth=480"))
    assertEquals(service.authorizationHeader, poster.header("Authorization"))
    assertFalse(poster.url.toString().contains(token))
    val subtitle = assertNotNull(plan.subtitleRequests.firstOrNull())
    assertEquals(1, plan.subtitleRequests.size)
    assertEquals(2, subtitle.streamIndex)
    assertEquals("webvtt", subtitle.codec)
    assertEquals("eng", subtitle.language)
    assertEquals("$base/Videos/$primaryID/$alternateID/Subtitles/2/Stream.vtt", subtitle.request.url.toString())
    assertEquals(service.authorizationHeader, subtitle.request.header("Authorization"))

    // The durable record contains neither request credentials nor source paths.
    val record = DownloadRecord(plan)
    val manifest = NavigatorJson.encodeToString(DownloadRecord.serializer(), record)
    assertFalse(manifest.contains(token))
    assertFalse(manifest.contains("Authorization"))
    assertFalse(manifest.contains("server-media-secret"))
    assertFalse(manifest.contains("Subtitles"))
    assertEquals(record, NavigatorJson.decodeFromString(DownloadRecord.serializer(), manifest))
  }

  @Test
  fun `default uses primary and missing version never falls back`() = runTest {
    val service = mockService()
    val plan = service.downloadPlan(item)
    assertEquals(primaryID, plan.mediaSourceID)
    assertTrue(plan.request.url.encodedPath.endsWith("/Items/$primaryID/Download"))
    assertThrowsSuspending(DownloadResolutionError.SourceUnavailable) {
      service.downloadPlan(item, mediaSourceID = "33333333333333333333333333333333")
    }
  }

  @Test
  fun `server account and selected item must allow download`() = runTest {
    for (mode in listOf("denied", "missing-policy", "wrong-user")) {
      assertThrowsSuspending(DownloadResolutionError.PermissionDenied) {
        mockService(mode = mode).downloadPlan(item)
      }
    }
    assertThrowsSuspending(DownloadResolutionError.PermissionDenied) {
      mockService(mode = "item-denied").downloadPlan(item)
    }
    assertThrowsSuspending(DownloadResolutionError.PermissionDenied) {
      mockService(mode = "alternate-denied").downloadPlan(item, mediaSourceID = alternateID)
    }
  }

  @Test
  fun `resume must match account and known file size`() = runTest {
    val service = mockService()
    val plan = service.downloadPlan(item, mediaSourceID = alternateID)
    var record = DownloadRecord(plan)
    assertEquals(plan.request.url, service.downloadRequest(record).url)
    val differentAccount = mockService(mode = "different-account")
    assertThrowsSuspending(DownloadResolutionError.WrongAccount) {
      differentAccount.downloadRequest(record)
    }
    record = record.copy(expectedBytes = 1)
    assertThrowsSuspending(DownloadResolutionError.SourceChanged) {
      service.downloadRequest(record)
    }
  }

  @Test
  fun `unsupported sources are rejected`() {
    val valid = source(protocol = MediaProtocol.FILE, id = primaryID, path = "/media/movie.mkv", videoType = VideoType.VIDEO_FILE)
    val invalid = listOf(
      valid.copy(protocol = MediaProtocol.HTTP),
      valid.copy(id = "remote-plugin-id"),
      valid.copy(isRemote = true),
      valid.copy(isInfiniteStream = true),
      valid.copy(requiresOpening = true),
      valid.copy(requiresClosing = true),
      valid.copy(requiresLooping = true),
      valid.copy(liveStreamId = "live"),
      valid.copy(type = MediaSourceType.PLACEHOLDER),
      valid.copy(videoType = VideoType.BLU_RAY),
      valid.copy(videoType = VideoType.DVD),
      valid.copy(path = "/media/movie.strm"),
      valid.copy(path = "/media/movie.iso"),
      valid.copy(path = "https://example.test/movie.mp4"),
      valid.copy(requiredHttpHeaders = mapOf("test" to "value")),
    )
    for (rejected in invalid) {
      assertEquals<Throwable>(
        DownloadResolutionError.UnsupportedSource,
        assertFailsWith<DownloadResolutionError> { JellyfinService.downloadSource(listOf(rejected, valid), null) },
      )
    }
    assertEquals(valid, JellyfinService.downloadSource(listOf(valid), "11111111-1111-1111-1111-111111111111"))
    assertNull(JellyfinService.downloadUUID("../../Download"))
  }

  @Test
  fun `authorized remote download uses separate credential free HEAD and actual size`() = runTest {
    val service = mockService(mode = "remote-allowed")
    val plan = service.downloadPlan(item, mediaSourceID = alternateID, head = remoteHead())
    assertEquals(DownloadDelivery.authorizedRemote, plan.delivery)
    assertEquals(12_345_678L, plan.expectedBytes)
    assertEquals("mkv", plan.container)
    assertEquals(alternateID, plan.mediaSourceID)
    assertEquals(finalURL, plan.request.url.toString())
    assertEquals("GET", plan.request.method)
    assertNull(plan.request.header("Authorization"))
    assertNull(plan.request.header("Cookie"))
    // swift also checks httpShouldHandleCookies. okhttp has no per-request cookie flag; the
    // download clients are built without a cookie jar, so the header check above is the whole contract.
    assertNull(plan.versionTitle) // A provider URL is not a release label.
    val record = DownloadRecord(plan)
    val manifest = NavigatorJson.encodeToString(DownloadRecord.serializer(), record)
    assertFalse(manifest.contains("fixture-provider-secret"))
    assertFalse(manifest.contains("fixture-cdn-secret"))
    assertFalse(manifest.contains(token))
    assertEquals(DownloadDelivery.authorizedRemote, record.delivery)
    assertEquals(plan.request.url, service.downloadRequest(record, head = remoteHead()).url)
    assertThrowsSuspending(DownloadResolutionError.SourceChanged) {
      service.downloadRequest(record, head = remoteHead(length = "42"))
    }
  }

  @Test
  fun `remote download requires explicit item and endpoint permission`() = runTest {
    assertThrowsSuspending(DownloadResolutionError.PermissionDenied) {
      mockService(mode = "remote-item-denied").downloadPlan(
        item, mediaSourceID = alternateID,
        head = { throw DownloadResolutionError.UnsupportedSource },
      )
    }
    val service = mockService(mode = "remote-allowed")
    assertThrowsSuspending(DownloadResolutionError.UnsupportedSource) {
      mockService(mode = "remote-token").downloadPlan(
        item, mediaSourceID = alternateID,
        head = { throw DownloadResolutionError.SourceUnavailable },
      )
    }
    assertThrowsSuspending(DownloadResolutionError.PermissionDenied) {
      service.downloadPlan(item, mediaSourceID = alternateID, head = remoteHead(authorizationStatus = 403))
    }
    assertThrowsSuspending(DownloadResolutionError.UnsupportedSource) {
      service.downloadPlan(
        item, mediaSourceID = alternateID,
        head = remoteHead(authorizedLocation = "https://provider.example.test/wrong"),
      )
    }
    assertThrowsSuspending(DownloadResolutionError.SourceUnavailable) {
      service.downloadPlan(
        item, mediaSourceID = "33333333333333333333333333333333",
        head = { throw DownloadResolutionError.UnsupportedSource },
      )
    }
  }

  @Test
  fun `remote download rejects unsafe or non finite upstream responses`() = runTest {
    val service = mockService(mode = "remote-allowed")
    for (length in listOf(null, "", "0", "-1", "invalid")) {
      assertThrowsSuspending(DownloadResolutionError.UnsupportedSource) {
        service.downloadPlan(item, mediaSourceID = alternateID, head = remoteHead(length = length))
      }
    }
    for (mime in listOf("text/html", "application/json", "application/vnd.apple.mpegurl", "video/mpegurl")) {
      assertThrowsSuspending(DownloadResolutionError.UnsupportedSource) {
        service.downloadPlan(item, mediaSourceID = alternateID, head = remoteHead(mime = mime))
      }
    }
    assertThrowsSuspending(DownloadResolutionError.UnsupportedSource) {
      service.downloadPlan(
        item, mediaSourceID = alternateID,
        head = remoteHead(providerLocation = "http://cdn.example.test/video.mkv"),
      )
    }
    assertThrowsSuspending(DownloadResolutionError.UnsupportedSource) {
      service.downloadPlan(
        item, mediaSourceID = alternateID,
        head = remoteHead(providerLocation = "https://cdn.example.test/video.mkv?key=fixture%2Dtoken"),
      )
    }
  }

  @Test
  fun `download plan merges selected provider metadata and credential free artwork`() = runTest {
    val service = mockService(mode = "enabled")
    val metadataHttp = StubHttp { request ->
      if (request.url.encodedPath.contains("tt1234567")) {
        StubResponse(
          200,
          """
          {
            "meta": {
              "id": "tt1234567",
              "type": "movie",
              "name": "Provider Title",
              "description": "Provider synopsis",
              "releaseInfo": "2024",
              "genres": ["Sci-Fi", "Drama"],
              "poster": "https://images.metahub.space/poster/medium/tt1234567/img",
              "background": "https://images.metahub.space/background/medium/tt1234567/img",
              "logo": "https://images.metahub.space/logo/medium/tt1234567/img",
              "imdbRating": "8.4"
            }
          }
          """.trimIndent(),
        )
      } else {
        StubResponse(404)
      }
    }
    val providerClient = MetadataClient(
      preferences = MetadataPreferences(provider = MetadataProvider.cinemeta),
      session = metadataHttp.client,
    )
    val plan = service.downloadPlan(item, mediaSourceID = primaryID, metadata = providerClient)
    expect(plan.item.name == "Provider Title", "provider name, got ${plan.item.name}")
    expect(plan.item.overview == "Provider synopsis", "provider overview")
    expect(plan.item.year == 2024, "provider year")
    expect(plan.item.genres == listOf("Sci-Fi", "Drama"), "provider genres")
    expect(plan.item.communityRating == 8.4, "provider rating")
    val backdrop = plan.artworkRequests[DownloadArtwork.backdrop]
    expect(backdrop != null && backdrop.url.host == "images.metahub.space", "provider backdrop url")
    expect(backdrop?.header("Authorization") == null, "provider artwork has no auth header")
    val logo = plan.artworkRequests[DownloadArtwork.logo]
    expect(logo != null && logo.url.host == "images.metahub.space", "provider logo url")
    expect(logo?.header("Authorization") == null, "provider logo has no auth header")

    val libraryClient = MetadataClient(
      preferences = MetadataPreferences(provider = MetadataProvider.jellyfin),
      session = metadataHttp.client,
    )
    val libraryPlan = service.downloadPlan(item, mediaSourceID = primaryID, metadata = libraryClient)
    expect(libraryPlan.item.name == item.name, "jellyfin provider keeps library name")
    expect(libraryPlan.artworkRequests[DownloadArtwork.poster]?.url?.host == "jellyfin.example.test", "jellyfin provider keeps server artwork")
  }

  @Test
  fun `sidecar artwork policy allows credential free https and blocks off origin auth`() {
    val server = "https://jellyfin.example.test/enabled"
    val sameOriginAuth = okhttp3.Request.Builder()
      .url("https://jellyfin.example.test/Items/$primaryID/Images/Primary")
      .header("Authorization", "MediaBrowser Token=\"secret\"")
      .build()
    val providerHttps = okhttp3.Request.Builder()
      .url("https://image.tmdb.org/t/p/w1280/abc.jpg")
      .build()
    val offOriginAuth = okhttp3.Request.Builder()
      .url("https://image.tmdb.org/t/p/w1280/abc.jpg")
      .header("Authorization", "MediaBrowser Token=\"secret\"")
      .build()
    val offOriginHttp = okhttp3.Request.Builder()
      .url("http://image.tmdb.org/t/p/w1280/abc.jpg")
      .build()
    expect(DownloadManager.isAllowedArtworkRequest(server, sameOriginAuth), "same origin with auth")
    expect(DownloadManager.isAllowedArtworkRequest(server, providerHttps), "credential free https provider")
    expect(!DownloadManager.isAllowedArtworkRequest(server, offOriginAuth), "off origin with auth rejected")
    expect(!DownloadManager.isAllowedArtworkRequest(server, offOriginHttp), "off origin plain http rejected")
  }

  private fun remoteHead(
    authorizationStatus: Int = 302,
    authorizedLocation: String = providerURL,
    providerLocation: String = finalURL,
    length: String? = "12345678",
    mime: String = "application/octet-stream",
  ): DownloadHead = { request ->
    val url = request.url
    expect(request.method == "HEAD", "HEAD method, got ${request.method}")
    // swift also checks httpShouldHandleCookies; okhttp has no such flag, so the cookie header check stands for it.
    expect(request.header("Cookie") == null, "no cookie header")
    expect(request.header("Accept-Encoding") == "identity", "identity encoding")
    val status: Int
    val headers = mutableMapOf<String, String>()
    when (url.host) {
      "jellyfin.example.test" -> {
        expect(url.encodedPath == "/remote-allowed/Items/$primaryID/Download", "download path ${url.encodedPath}")
        expect(
          url.querySize == 1 && url.queryParameterName(0) == "MediaSourceId" && url.queryParameterValue(0) == alternateID,
          "download query ${url.query}",
        )
        expect(request.header("Authorization")?.contains(token) == true, "authorized download HEAD")
        status = authorizationStatus
        headers["Location"] = authorizedLocation
      }
      "provider.example.test" -> {
        expect(url.toString() == providerURL, "provider url $url")
        expect(authorizationStatus == 302, "provider reached only after a redirect")
        expect(authorizedLocation == providerURL, "provider reached only at the selected url")
        expect(request.header("Authorization") == null, "no provider authorization")
        status = 302
        headers["Location"] = providerLocation
      }
      "cdn.example.test" -> {
        expect(url.toString() == finalURL, "cdn url $url")
        expect(request.header("Authorization") == null, "no cdn authorization")
        status = 200
        if (length != null) headers["Content-Length"] = length
        headers["Content-Type"] = mime
      }
      else -> throw DownloadResolutionError.UnsupportedSource
    }
    Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(status)
      .message("fixture")
      .headers(headers.toHeaders())
      .body(ByteArray(0).toResponseBody())
      .build()
  }

  private fun mockService(mode: String = "enabled"): JellyfinService {
    val base = "https://jellyfin.example.test/$mode"
    val session = StoredSession(
      server = base, serverName = "Fixture Jellyfin", userID = userID,
      userName = "Fixture", accessToken = token, deviceID = "fixture-device",
    )
    val http = StubHttp { request -> fixture(request) }
    return JellyfinService(
      session = session,
      clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "1", deviceName = "Tests"),
      http = http.client,
    )
  }

  private fun source(
    protocol: MediaProtocol,
    id: String,
    path: String? = null,
    videoType: VideoType? = null,
    container: String? = null,
    name: String? = null,
    size: Long? = null,
    runTimeTicks: Long? = null,
    mediaStreams: List<MediaStream>? = null,
  ): MediaSourceInfo = MediaSourceInfo(
    protocol = protocol, id = id, path = path, videoType = videoType, container = container, name = name,
    size = size, runTimeTicks = runTimeTicks, mediaStreams = mediaStreams,
    // the kotlin sdk makes these flags non-null; false stands for the swift fixture's nil.
    isRemote = false, readAtNativeFramerate = false, ignoreDts = false, ignoreIndex = false, genPtsInput = false,
    supportsTranscoding = false, supportsDirectStream = false, supportsDirectPlay = false, isInfiniteStream = false,
    requiresOpening = false, requiresClosing = false, requiresLooping = false, supportsProbing = false,
    type = MediaSourceType.DEFAULT, transcodingSubProtocol = MediaStreamProtocol.HTTP, hasSegments = false,
  )

  private fun stream(
    codec: String,
    index: Int,
    type: MediaStreamType,
    height: Int? = null,
    isExternal: Boolean = false,
    isTextSubtitleStream: Boolean = false,
    language: String? = null,
  ): MediaStream = MediaStream(
    codec = codec, index = index, type = type, height = height, isExternal = isExternal,
    isTextSubtitleStream = isTextSubtitleStream, language = language,
    // the kotlin sdk makes these flags non-null; false stands for the swift fixture's nil.
    isInterlaced = false, isDefault = false, isForced = false, isHearingImpaired = false,
    supportsExternalStream = false, isOriginal = false,
  )

  private fun policy(enableContentDownloading: Boolean): UserPolicy = UserPolicy(
    authenticationProviderId = "fixture", enableContentDownloading = enableContentDownloading,
    passwordResetProviderId = "fixture",
    // the kotlin sdk requires every policy field; the swift fixture leaves them out.
    isAdministrator = false, isHidden = false, isDisabled = false, enableUserPreferenceAccess = false,
    enableRemoteControlOfOtherUsers = false, enableSharedDeviceControl = false, enableRemoteAccess = false,
    enableLiveTvManagement = false, enableLiveTvAccess = false, enableMediaPlayback = false,
    enableAudioPlaybackTranscoding = false, enableVideoPlaybackTranscoding = false, enablePlaybackRemuxing = false,
    forceRemoteSourceTranscoding = false, enableContentDeletion = false, enableSyncTranscoding = false,
    enableMediaConversion = false, enableAllDevices = false, enableAllChannels = false, enableAllFolders = false,
    invalidLoginAttemptCount = 0, loginAttemptsBeforeLockout = 0, maxActiveSessions = 0, enablePublicSharing = false,
    remoteClientBitrateLimit = 0, syncPlayAccess = SyncPlayUserAccessType.NONE,
  )

  private fun compact(segment: String): String =
    if (Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$").matches(segment)) {
      segment.replace("-", "").lowercase()
    } else {
      segment
    }

  private fun fixture(request: StubRequest): StubResponse {
    val url = request.url
    val parts = url.pathSegments.filter { it.isNotEmpty() }
    if (parts.size < 3 || request.method != "GET") return StubResponse(500)
    val mode = parts[0]
    // the kotlin sdk may write ids with dashes; the swift fixture compares compact ids.
    val route = parts.drop(1).map { compact(it) }
    if (route == listOf("Users", userID)) {
      val user = UserDto(
        id = (if (mode == "wrong-user") "77777777777777777777777777777777" else userID).toUUID(),
        policy = if (mode == "missing-policy") null else policy(enableContentDownloading = mode != "denied"),
      )
      return StubResponse(200, fixtureJson.encodeToString(UserDto.serializer(), user))
    }
    // Denied accounts must never reach these metadata requests.
    if (mode in listOf("denied", "missing-policy", "wrong-user") ||
      url.queryParameterValues("userId").none { it != null && compact(it) == userID }
    ) {
      return StubResponse(500)
    }
    if (route == listOf("Items", primaryID, "PlaybackInfo")) {
      val sources = mutableListOf(
        source(
          protocol = MediaProtocol.FILE, container = "mp4", id = primaryID, name = "1080p",
          path = "/server-media-secret/primary.mp4", size = 1_234_567, videoType = VideoType.VIDEO_FILE,
        ),
        source(
          protocol = MediaProtocol.FILE, container = "mkv", id = alternateID,
          mediaStreams = listOf(
            stream(codec = "hevc", height = 2160, index = 0, type = MediaStreamType.VIDEO),
            stream(codec = "aac", index = 1, type = MediaStreamType.AUDIO),
            stream(
              codec = "subrip", index = 2, isExternal = true,
              isTextSubtitleStream = true, language = "eng", type = MediaStreamType.SUBTITLE,
            ),
            stream(codec = "pgs", index = 3, isExternal = true, isTextSubtitleStream = false, type = MediaStreamType.SUBTITLE),
            stream(codec = "ass", index = 4, isExternal = false, isTextSubtitleStream = true, type = MediaStreamType.SUBTITLE),
          ),
          name = "4K", path = "/server-media-secret/alternate.mkv",
          runTimeTicks = 1_800_000_000, size = 9_876_543, videoType = VideoType.VIDEO_FILE,
        ),
      )
      if (mode.startsWith("remote-")) {
        val path = if (mode == "remote-token") "https://provider.example.test/file?key=fixture%2Dtoken" else providerURL
        sources[1] = sources[1].copy(protocol = MediaProtocol.HTTP, isRemote = true, path = path, name = path, container = null)
      }
      return StubResponse(200, fixtureJson.encodeToString(PlaybackInfoResponse.serializer(), PlaybackInfoResponse(mediaSources = sources)))
    }
    if (route == listOf("Items", primaryID) || route == listOf("Items", alternateID)) {
      val id = route[1]
      if (mode.startsWith("remote-") && id == alternateID) return StubResponse(500)
      val denied = ((mode == "item-denied" || mode == "remote-item-denied") && id == primaryID) ||
        (mode == "alternate-denied" && id == alternateID)
      // the kotlin sdk requires a chapter image date; jellyfin sends DateTime.MinValue when it has none.
      val unsetDate = LocalDateTime.of(1, 1, 1, 0, 0)
      val detail = BaseItemDto(
        canDownload = !denied,
        chapters = listOf(
          ChapterInfo(imageTag = "chapter-tag", name = "Second", startPositionTicks = 600_000_000, imagePath = null, imageDateModified = unsetDate),
          ChapterInfo(name = "First", startPositionTicks = 0, imagePath = null, imageDateModified = unsetDate, imageTag = null),
        ),
        id = id.toUUID(), locationType = LocationType.FILE_SYSTEM, name = "Fixture",
        providerIds = mapOf("Imdb" to "tt1234567"),
        type = BaseItemKind.MOVIE,
        userData = UserItemDataDto(
          key = "fixture", playbackPositionTicks = 100_000_000,
          // the kotlin sdk requires these user data fields; the swift fixture leaves them out.
          playCount = 0, isFavorite = false, played = false, itemId = id.toUUID(),
        ),
        videoType = VideoType.VIDEO_FILE,
      )
      return StubResponse(200, fixtureJson.encodeToString(BaseItemDto.serializer(), detail))
    }
    return StubResponse(500)
  }
}
