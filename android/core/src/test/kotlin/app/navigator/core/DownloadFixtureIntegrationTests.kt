package app.navigator.core

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jellyfin.sdk.api.client.extensions.userDataApi
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.jellyfin.sdk.model.serializer.toUUID
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Real HTTP and transfer callbacks against the local synthetic server.
 * Run apple/scripts/download-fixture.py first, then set NAVIGATOR_DOWNLOAD_FIXTURE.
 */
class DownloadFixtureIntegrationTests {
  private val primary = "22222222222222222222222222222222"
  private val alternate = "33333333333333333333333333333333"

  // runBlocking, not runTest: the transfer runs on real threads, so the waits need real time.
  @Test
  fun `selected version pauses resumes and reopens without network`() = runBlocking {
    val address = System.getenv("NAVIGATOR_DOWNLOAD_FIXTURE")
    assumeTrue(address != null, "set NAVIGATOR_DOWNLOAD_FIXTURE to run the download fixture test")
    address!!
    val fixtureURL = address.toHttpUrl()
    assertTrue(fixtureURL.host == "127.0.0.1" || fixtureURL.host == "localhost")
    val clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "test", deviceName = "download fixture")
    val session = JellyfinService.signIn(
      address = address, username = "fixture", password = "", deviceID = "navigator-download-test",
      clientInfo = clientInfo,
    )
    val service = JellyfinService(session = session, clientInfo = clientInfo)
    val root = Files.createTempDirectory("downloads").toFile()
    try {
      val item = service.loadItem(id = primary)
      val plan = service.downloadPlan(item, mediaSourceID = alternate)
      assertEquals(alternate, plan.mediaSourceID)
      assertEquals("/Items/$alternate/Download", plan.request.url.encodedPath)
      val expectedSize = assertNotNull(plan.expectedBytes)

      // A strong server validator with the synthetic fixture's known hash.
      val head = plan.request.newBuilder().head().build()
      val expectedHash = NavigatorHttp.default.send(head).use { http ->
        assertEquals(200, http.code)
        assertNotNull(http.header("ETag")).trim('"')
      }

      val manager = DownloadManager(root, configuration = DownloadTransportConfiguration.ephemeral)
      manager.activate(service.downloadAccount)
      manager.enqueue(plan)
      val id = assertNotNull(manager.records.value.firstOrNull()?.id)
      wait("transfer started") {
        (manager.records.value.firstOrNull()?.receivedBytes ?: 0) >= 64 * 1024
      }
      assertNull(manager.localURL(id))
      manager.pause(id)
      wait("transfer paused") { manager.records.value.firstOrNull()?.state == DownloadState.paused }
      // Let the native cancellation callback deliver its opaque resume data.
      delay(400)
      val record = assertNotNull(manager.records.value.firstOrNull())
      val request = service.downloadRequest(record)
      manager.resume(id, request)
      wait("download ready", timeoutSeconds = 45) {
        manager.records.value.firstOrNull()?.state == DownloadState.ready
      }
      wait("offline artwork and subtitle") {
        manager.artworkURL(id) != null &&
          manager.localPlaybackSession(id)?.externalSubtitles?.size == 1
      }

      val file = assertNotNull(manager.localURL(id))
      val data = file.readBytes()
      assertEquals(expectedSize, data.size.toLong())
      assertEquals(expectedHash, data.sha256Hex())

      val subtitle = assertNotNull(manager.localPlaybackSession(id)?.externalSubtitles?.firstOrNull())
      assertTrue(subtitle.url.startsWith("file:"))
      assertTrue(File(URI(subtitle.url)).readText().contains("Offline subtitle fixture"))
      manager.saveProgress(id = id, position = 7.0, played = false)

      // Reopen from disk without asking Jellyfin for a playback session.
      manager.activate(null)
      assertTrue(manager.records.value.isEmpty())
      assertNull(manager.localURL(id))
      val reopened = DownloadManager(root, configuration = DownloadTransportConfiguration.ephemeral)
      reopened.activate(service.downloadAccount)
      val playback = assertNotNull(reopened.localPlaybackSession(id))
      assertTrue(playback.url.startsWith("file:"))
      assertTrue(playback.httpHeaders.isEmpty())
      assertNull(playback.playSessionID)
      assertEquals(7.0, playback.startSeconds)
      assertEquals(alternate, playback.mediaSourceID)
      assertEquals(true, reopened.artworkURL(id)?.startsWith("file:"))

      // Reconcile a local position, then verify that a newer remote
      // playback is not overwritten by an older offline update.
      val pending = assertNotNull(reopened.pendingProgressRecords.firstOrNull())
      val playedAt = assertNotNull(pending.lastPlayedAt)
      service.syncDownloadProgress(pending)
      reopened.markProgressSynced(id = id, playedAt = playedAt)
      assertTrue(reopened.pendingProgressRecords.isEmpty())
      assertEquals(PlaybackTicks.ticks(7.0), service.loadItem(id = primary).playbackPositionTicks)

      reopened.saveProgress(id = id, position = 8.0, played = false)
      val newer = LocalDateTime.ofInstant(Instant.now().plusSeconds(60), ZoneId.systemDefault())
      service.client.userDataApi.updateItemUserData(
        itemId = primary.toUUID(), userId = service.session.userID.toUUID(),
        data = UpdateUserItemDataDto(lastPlayedDate = newer, playbackPositionTicks = PlaybackTicks.ticks(11.0)),
      )
      service.syncDownloadProgress(assertNotNull(reopened.pendingProgressRecords.firstOrNull()))
      assertEquals(PlaybackTicks.ticks(11.0), service.loadItem(id = primary).playbackPositionTicks)
      // Reset the synthetic fixture so the test can run again.
      service.client.userDataApi.updateItemUserData(
        itemId = primary.toUUID(), userId = service.session.userID.toUUID(),
        // swift's Date.distantPast is the first day of year 1.
        data = UpdateUserItemDataDto(lastPlayedDate = LocalDateTime.of(1, 1, 1, 0, 0), playbackPositionTicks = 0),
      )
      reopened.remove(id)
      assertTrue(reopened.records.value.isEmpty())
      assertFalse(file.exists())
    } finally {
      root.deleteRecursively()
    }
  }

  private suspend fun wait(description: String, timeoutSeconds: Long = 10, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + timeoutSeconds * 1_000_000_000
    while (!predicate()) {
      if (System.nanoTime() >= deadline) fail("Timed out waiting for $description")
      delay(50)
    }
  }
}
