package app.navigator.core

import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Test

class DownloadTransportTests {
  private companion object {
    val account = DownloadAccount(server = "https://library.example.test/jellyfin", userID = "A")
    const val source = "22222222222222222222222222222222"

    fun plan(
      account: DownloadAccount = this.account,
      source: String = this.source,
      size: Long? = 64,
      container: String = "mkv",
      delivery: DownloadDelivery = DownloadDelivery.serverFile,
    ): JellyfinDownloadPlan {
      val builder = Request.Builder().url(
        if (delivery == DownloadDelivery.serverFile) {
          downloadAppendingPath(account.server, "Items/$source/Download")!!
        } else {
          "https://media.example.test/video.mkv?signature=signed-value-never-save".toHttpUrl()
        },
      )
      if (delivery == DownloadDelivery.serverFile) {
        builder.header("Authorization", "Token test-credential-never-save")
      }
      return JellyfinDownloadPlan(
        account = account,
        item = MediaItem(
          id = "item", kind = MediaKind.movie, name = "Downloaded movie",
          playbackPositionTicks = 42 * PlaybackTicks.perSecond,
          poster = ImageRef(itemID = "poster", kind = ImageRef.Kind.primary, tag = "tag"),
        ),
        mediaSourceID = source,
        container = container,
        technicalLine = "HEVC",
        expectedBytes = size,
        durationSeconds = 600.0,
        streams = listOf(PlaybackStream(index = 0, kind = PlaybackStream.Kind.video, codec = "hevc")),
        chapters = listOf(
          PlaybackChapter(
            name = "Chapter", startSeconds = 10.0,
            imageURL = "https://library.example.test/secret?ApiKey=secret-never-save",
          ),
        ),
        request = builder.build(),
        delivery = delivery,
      )
    }

    fun temporaryDirectory(): File = File(System.getProperty("java.io.tmpdir"), UUID.randomUUID().toString())
  }

  @Test
  fun `task descriptions have strict identity`() {
    val attempt = DownloadAttempt(id = UUID.randomUUID().toString(), generation = UUID.randomUUID().toString())
    assertEquals(attempt, DownloadAttempt(attempt.description))
    // swift's uuidString is uppercase; the parser must reject a bare id in either case.
    assertNull(DownloadAttempt(attempt.id.uppercase()))
    assertNull(DownloadAttempt(attempt.description + ":unexpected"))
    assertNull(DownloadAttempt(null))
  }

  @Test
  fun `request must address selected original without query credentials`() {
    val plan = plan()
    assertTrue(DownloadValidation.isOriginalRequest(plan.request, plan.account, plan.mediaSourceID))
    assertFalse(DownloadValidation.isOriginalRequest(plan.request, plan.account, "another"))
    // okhttp requires a body for POST; an empty one stands in for swift's bodiless POST.
    var request = plan.request.newBuilder().method("POST", ByteArray(0).toRequestBody()).build()
    assertFalse(DownloadValidation.isOriginalRequest(request, plan.account, plan.mediaSourceID))
    request = plan.request.newBuilder().header("Range", "bytes=0-10").build()
    assertFalse(DownloadValidation.isOriginalRequest(request, plan.account, plan.mediaSourceID))
    request = plan.request.newBuilder().url(plan.request.url.newBuilder().addQueryParameter("api_key", "key").build()).build()
    assertFalse(DownloadValidation.isOriginalRequest(request, plan.account, plan.mediaSourceID))
    assertFalse(
      DownloadValidation.isOriginalRequest(
        plan.request,
        DownloadAccount(server = "https://different.example.test", userID = "A"),
        plan.mediaSourceID,
      ),
    )
  }

  @Test
  fun `remote delivery requires credential free HTTPS GET`() {
    val plan = plan(delivery = DownloadDelivery.authorizedRemote)
    assertTrue(
      DownloadValidation.isValidRequest(plan.request, plan.account, plan.mediaSourceID, DownloadDelivery.authorizedRemote),
    )
    assertFalse(
      DownloadValidation.isValidRequest(plan.request, plan.account, plan.mediaSourceID, DownloadDelivery.serverFile),
    )
    for (url in listOf(
      "http://media.example.test/video.mkv",
      "https://name:password@media.example.test/video.mkv",
      "https://media.example.test/video.mkv#fragment",
    )) {
      val invalid = plan.request.newBuilder().url(url).build()
      assertFalse(DownloadValidation.isAuthorizedRemoteRequest(invalid))
    }
    // an okhttp request holds only http and https urls, so a file url cannot reach the check at all.
    assertFailsWith<IllegalArgumentException> { plan.request.newBuilder().url("file:///tmp/video.mkv").build() }
    for (header in listOf("Authorization", "Cookie", "Proxy-Authorization", "X-Emby-Token", "X-MediaBrowser-Token")) {
      val invalid = plan.request.newBuilder().header(header, "do-not-forward").build()
      assertFalse(DownloadValidation.isAuthorizedRemoteRequest(invalid))
      assertFalse(DownloadValidation.isAuthorizedRemoteRequest(invalid, allowRange = true))
    }
    val withRange = plan.request.newBuilder().header("Range", "bytes=32-").build()
    assertFalse(DownloadValidation.isAuthorizedRemoteRequest(withRange))
    assertTrue(DownloadValidation.isAuthorizedRemoteRequest(withRange, allowRange = true))
    // okhttp refuses a GET with a body, so the closest request with a body keeps every other field.
    assertFailsWith<IllegalArgumentException> {
      plan.request.newBuilder().method("GET", byteArrayOf(0, 1, 2).toRequestBody()).build()
    }
    val withBody = plan.request.newBuilder().method("PUT", byteArrayOf(0, 1, 2).toRequestBody()).build()
    assertFalse(DownloadValidation.isAuthorizedRemoteRequest(withBody))
    val post = plan.request.newBuilder().method("POST", ByteArray(0).toRequestBody()).build()
    assertFalse(DownloadValidation.isAuthorizedRemoteRequest(post))
  }

  @Test
  fun `remote final response must be HTTPS and complete`() {
    val plan = plan(delivery = DownloadDelivery.authorizedRemote)
    val finalURL = "https://cdn.example.test/media.mkv"
    assertTrue(DownloadValidation.isValidResponseURL(finalURL, plan.account, DownloadDelivery.authorizedRemote))
    assertFalse(DownloadValidation.isValidResponseURL(finalURL, plan.account, DownloadDelivery.serverFile))
    assertFalse(
      DownloadValidation.isValidResponseURL("http://cdn.example.test/media.mkv", plan.account, DownloadDelivery.authorizedRemote),
    )
    val response = DownloadResponse(
      url = finalURL, statusCode = 200,
      headerFields = mapOf("Content-Type" to "video/x-matroska", "Content-Length" to "64"),
    )
    DownloadValidation.validate(response, fileSize = 64, expectedBytes = 64, delivery = DownloadDelivery.authorizedRemote)
    assertEquals(
      DownloadError.WrongSize,
      assertFailsWith<DownloadError> {
        DownloadValidation.validate(response, fileSize = 63, expectedBytes = 64, delivery = DownloadDelivery.authorizedRemote)
      },
    )
    assertEquals(
      DownloadError.InvalidResponse,
      assertFailsWith<DownloadError> {
        DownloadValidation.validate(response, fileSize = 64, expectedBytes = null, delivery = DownloadDelivery.authorizedRemote)
      },
    )
    val playlist = DownloadResponse(
      url = finalURL, statusCode = 200,
      headerFields = mapOf("Content-Type" to "application/vnd.apple.mpegurl", "Content-Length" to "64"),
    )
    assertEquals(
      DownloadError.InvalidResponse,
      assertFailsWith<DownloadError> {
        DownloadValidation.validate(playlist, fileSize = 64, expectedBytes = 64, delivery = DownloadDelivery.authorizedRemote)
      },
    )
  }

  @Test
  fun `remote manifest omits signed URL and changes invalidate resume identity`() {
    val plan = plan(delivery = DownloadDelivery.authorizedRemote)
    var record = DownloadRecord(plan)
    record = record.copy(credentialDigest = DownloadManager.credentialDigest(plan.request))
    val original = assertNotNull(record.credentialDigest)
    val json = NavigatorJson.encodeToString(DownloadRecord.serializer(), record)
    assertFalse(json.contains("signed-value-never-save"))
    assertFalse(json.contains("media.example.test"))
    val reopened = NavigatorJson.decodeFromString(DownloadRecord.serializer(), json)
    assertEquals(DownloadDelivery.authorizedRemote, reopened.delivery)
    assertEquals(original, reopened.credentialDigest)

    val refreshed = plan.request.newBuilder().url("https://media.example.test/video.mkv?signature=refreshed").build()
    assertNotEquals(original, DownloadManager.credentialDigest(refreshed))

    val oldRecord = DownloadRecord(plan())
    val oldJSON = NavigatorJson.parseToJsonElement(NavigatorJson.encodeToString(DownloadRecord.serializer(), oldRecord))
      .jsonObject.toMutableMap()
    oldJSON.remove("delivery")
    val oldManifest = JsonObject(oldJSON).toString()
    assertEquals(DownloadDelivery.serverFile, NavigatorJson.decodeFromString(DownloadRecord.serializer(), oldManifest).delivery)
  }

  @Test
  fun `remote download cannot start without known full size`() {
    val directory = temporaryDirectory()
    try {
      val manager = DownloadManager(directory, configuration = DownloadTransportConfiguration.ephemeral)
      manager.activate(account)
      val unknown = plan(size = null, delivery = DownloadDelivery.authorizedRemote)
      assertEquals(DownloadError.InvalidRequest, assertFailsWith<DownloadError> { manager.enqueue(unknown) })
      assertTrue(manager.records.value.isEmpty())
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `file publication requires full length and successful HTTP video response`() {
    val url = account.server
    fun response(status: Int, headers: Map<String, String> = emptyMap()): DownloadResponse =
      DownloadResponse(url = url, statusCode = status, headerFields = headers)
    fun expectError(expected: DownloadError, fileSize: Long, expectedBytes: Long?, response: DownloadResponse) {
      assertEquals(expected, assertFailsWith<DownloadError> { DownloadValidation.validate(response, fileSize, expectedBytes) })
    }
    val complete = response(200, mapOf("Content-Type" to "video/x-matroska", "Content-Length" to "64"))
    DownloadValidation.validate(complete, fileSize = 64, expectedBytes = 64)
    expectError(DownloadError.WrongSize, 63, 64, complete)
    expectError(DownloadError.WrongSize, 63, null, complete)
    expectError(DownloadError.EmptyFile, 0, null, complete)
    val resumed = response(206, mapOf("Content-Range" to "bytes 32-63/64", "Content-Length" to "32"))
    DownloadValidation.validate(resumed, fileSize = 64, expectedBytes = 64)
    expectError(DownloadError.WrongSize, 32, null, resumed)
    val bad = response(206, mapOf("Content-Range" to "bytes 32-63/*"))
    expectError(DownloadError.WrongSize, 64, 64, bad)
    val incompleteRange = response(206, mapOf("Content-Range" to "bytes 32-62/64"))
    expectError(DownloadError.WrongSize, 64, 64, incompleteRange)
    val denied = response(403)
    expectError(DownloadError.Unauthorized, 64, 64, denied)
    val html = response(200, mapOf("Content-Type" to "text/html"))
    expectError(DownloadError.InvalidResponse, 64, 64, html)
    val serverError = response(503)
    expectError(DownloadError.ServerStatus(503), 64, 64, serverError)
  }

  @Test
  fun `manifest contains no request credentials or remote artwork and uses safe paths`() {
    val directory = temporaryDirectory()
    try {
      val store = DownloadStorage(directory)
      store.prepare()
      val record = DownloadRecord(plan(container = "../unsafe"))
      store.prepareRecord(record.id)
      store.save(listOf(record))
      assertEquals(listOf(record), store.load())
      val json = File(directory, "manifest-v1.json").readText()
      assertFalse(json.contains("test-credential-never-save"))
      assertFalse(json.contains("secret-never-save"))
      assertNull(record.item.poster)
      assertNull(record.chapters.firstOrNull()?.imageURL)
      assertEquals("media.video", store.mediaURL(record).name)
      assertEquals(store.folder(record.id), store.mediaURL(record).parentFile)
      store.storeResume("opaque".toByteArray(), record)
      assertContentEquals("opaque".toByteArray(), store.loadResume(record))
      assertFalse(File(directory, "manifest-v1.json").readText().contains("opaque"))
      store.storeResume(null, record)
      assertNull(store.loadResume(record))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `ready files recover across relaunch remain account private and persist progress`() {
    val directory = temporaryDirectory()
    try {
      val store = DownloadStorage(directory)
      store.prepare()
      var record = DownloadRecord(plan())
      // A crash after moving a verified file but before manifest commit.
      record = record.copy(state = DownloadState.transferring, attempt = UUID.randomUUID().toString())
      store.prepareRecord(record.id)
      store.mediaURL(record).writeBytes(ByteArray(64) { 42 })
      record = record.copy(posterAvailable = true)
      store.posterURL(record).writeBytes("poster".toByteArray())
      record = record.copy(
        subtitles = listOf(
          SavedDownloadSubtitle(
            streamIndex = 2, language = "en", title = "English", codec = "webvtt",
            isForced = false, isDefault = true,
          ),
        ),
      )
      store.subtitleURL(record, index = 2).writeBytes("WEBVTT\n".toByteArray())
      store.save(listOf(record))

      val manager = DownloadManager(directory, configuration = DownloadTransportConfiguration.ephemeral)
      assertTrue(manager.records.value.isEmpty())
      assertNull(manager.localURL(record.id))
      manager.activate(record.account)
      assertEquals(DownloadState.ready, manager.records.value.firstOrNull()?.state)
      assertTrue(assertNotNull(manager.localURL(record.id)).isFile)
      assertTrue(assertNotNull(manager.artworkURL(record.id)).startsWith("file:"))
      val playback = assertNotNull(manager.localPlaybackSession(record.id))
      assertTrue(playback.url.startsWith("file:"))
      assertTrue(playback.httpHeaders.isEmpty())
      assertNull(playback.playSessionID)
      assertEquals(42.0, playback.startSeconds)
      assertTrue(playback.chapters.all { it.imageURL == null })
      assertEquals(true, playback.externalSubtitles.firstOrNull()?.url?.startsWith("file:"))
      manager.saveProgress(id = record.id, position = 123.0, played = false)
      assertEquals(123.0, manager.localPlaybackSession(record.id)?.startSeconds)
      val update = assertNotNull(manager.pendingProgressRecords.firstOrNull()?.lastPlayedAt)
      manager.saveProgress(id = record.id, position = 124.0, played = false)
      manager.markProgressSynced(id = record.id, playedAt = update)
      assertEquals(1, manager.pendingProgressRecords.size)
      val latest = assertNotNull(manager.pendingProgressRecords.firstOrNull()?.lastPlayedAt)
      manager.markProgressSynced(id = record.id, playedAt = latest)
      assertTrue(manager.pendingProgressRecords.isEmpty())
      assertEquals(124.0, store.load().firstOrNull()?.positionSeconds)

      manager.activate(DownloadAccount(server = record.account.server, userID = "B"))
      assertTrue(manager.records.value.isEmpty())
      assertNull(manager.localURL(record.id))
      manager.remove(record.id)
      assertTrue(store.mediaURL(record).exists())
      manager.activate(record.account)
      assertEquals(DownloadState.ready, manager.records.value.firstOrNull()?.state)
      manager.remove(record.id)
      assertTrue(manager.records.value.isEmpty())
      assertFalse(store.folder(record.id).exists())
      assertTrue(store.load().isEmpty())
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `missing ready file is not playable and unreadable manifest is not overwritten`() {
    val directory = temporaryDirectory()
    try {
      val store = DownloadStorage(directory)
      store.prepare()
      var record = DownloadRecord(plan())
      record = record.copy(state = DownloadState.ready, receivedBytes = 64)
      store.save(listOf(record))
      val manager = DownloadManager(directory, configuration = DownloadTransportConfiguration.ephemeral)
      manager.activate(record.account)
      assertEquals(DownloadState.failed, manager.records.value.firstOrNull()?.state)
      assertNull(manager.localURL(record.id))

      val brokenDirectory = File(directory, "broken")
      Files.createDirectories(brokenDirectory.toPath())
      val manifestURL = File(brokenDirectory, "manifest-v1.json")
      val corrupt = "broken manifest".toByteArray()
      manifestURL.writeBytes(corrupt)
      val broken = DownloadManager(brokenDirectory, configuration = DownloadTransportConfiguration.ephemeral)
      broken.activate(record.account)
      assertEquals(DownloadError.UnavailableStorage, assertFailsWith<DownloadError> { broken.enqueue(plan()) })
      assertContentEquals(corrupt, manifestURL.readBytes())
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `recovered queued job can resume and unreferenced folder is removed`() {
    val directory = temporaryDirectory()
    try {
      val store = DownloadStorage(directory)
      store.prepare()
      val record = DownloadRecord(plan())
      store.prepareRecord(record.id)
      store.save(listOf(record))

      val orphan = UUID.randomUUID().toString()
      store.prepareRecord(orphan)
      val other = File(directory, "unrelated")
      Files.createDirectories(other.toPath())

      val manager = DownloadManager(directory, configuration = DownloadTransportConfiguration.ephemeral)
      manager.activate(record.account)
      assertEquals(DownloadState.waiting, manager.records.value.firstOrNull()?.state)
      assertTrue(manager.canResume(record.id))
      assertFalse(store.folder(orphan).exists())
      assertTrue(other.exists())
      assertTrue(store.folder(record.id).exists())
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `cold sign in cancels unmatched restored jobs`() {
    val directory = temporaryDirectory()
    try {
      val store = DownloadStorage(directory)
      store.prepare()
      var record = DownloadRecord(plan())
      record = record.copy(state = DownloadState.transferring, attempt = UUID.randomUUID().toString())
      store.save(listOf(record))
      val manager = DownloadManager(directory, configuration = DownloadTransportConfiguration.ephemeral)
      manager.activate(DownloadAccount(server = record.account.server, userID = "B"))
      assertTrue(manager.records.value.isEmpty())
      assertEquals(DownloadState.paused, store.load().firstOrNull()?.state)
      manager.activate(record.account)
      assertEquals(DownloadState.paused, manager.records.value.firstOrNull()?.state)
    } finally {
      directory.deleteRecursively()
    }
  }
}
