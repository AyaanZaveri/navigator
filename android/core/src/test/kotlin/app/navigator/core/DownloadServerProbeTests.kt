package app.navigator.core

import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Opt-in, authenticated metadata/HEAD probe only. Never downloads the media
 * body or prints a signed URL or access token.
 */
class DownloadServerProbeTests {
  // runBlocking, not runTest: this talks to a real server in real time.
  @Test
  fun `resolves an authorized original file`() = runBlocking {
    val server = System.getenv("NAVIGATOR_DOWNLOAD_PROBE_SERVER")
    assumeTrue(server != null, "set NAVIGATOR_DOWNLOAD_PROBE_SERVER to run the download probe")
    server!!
    val username = assertNotNull(System.getenv("NAVIGATOR_DOWNLOAD_PROBE_USERNAME"))
    val password = assertNotNull(System.getenv("NAVIGATOR_DOWNLOAD_PROBE_PASSWORD"))
    val info = JellyfinService.ClientInfo(name = "Navigator", version = "0.1.0", deviceName = "Download probe")
    val session = JellyfinService.signIn(
      address = server, username = username, password = password,
      deviceID = UUID.randomUUID().toString(), clientInfo = info,
    )
    val service = JellyfinService(session = session, clientInfo = info)
    try {
      val items = service.loadRecent(BaseItemKind.MOVIE)
      val item = assertNotNull(items.firstOrNull())
      val versions = service.loadMediaSources(item)
      val candidates = versions.sources.filter { (it.sizeBytes ?: 0) > 0 }.sortedBy { it.sizeBytes ?: 0 }
      var resolved: JellyfinDownloadPlan? = null
      for (source in candidates.take(3)) {
        val plan = runCatchingCancellable { service.downloadPlan(item, mediaSourceID = source.id) }.getOrNull()
        if (plan != null) {
          resolved = plan
          break
        }
      }
      assertNotNull(resolved)
      // No diagnostic may expose the signed URL or authentication header.
      val size = resolved.expectedBytes ?: 0
      val validRemote = resolved.delivery != DownloadDelivery.authorizedRemote ||
        (resolved.request.url.scheme == "https" && resolved.request.header("Authorization") == null)
      assertTrue(validRemote)
      assertTrue(size > 0)
      println("Authorized original-file plan resolved; delivery: ${resolved.delivery.rawValue}; bytes: $size")
      service.signOut()
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Throwable) {
      service.signOut()
      // Avoid printing errors containing an authenticated URL.
      throw ProbeFailure()
    }
  }

  private class ProbeFailure : Exception("The download probe failed.")
}
