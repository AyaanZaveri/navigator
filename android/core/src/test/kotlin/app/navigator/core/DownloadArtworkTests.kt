package app.navigator.core

import java.nio.file.Files
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test

/** The pictures saved with a download, from a server that only says where they are. */
class DownloadArtworkTests {
  private val server = "https://library.example.test/jellyfin"
  private val source = "22222222222222222222222222222222"

  private fun onServer(path: String): Request =
    Request.Builder().url("$server/$path").header("Authorization", "Token test-credential").build()

  @Test
  fun `pictures behind a redirect are saved without the account's token`() {
    // aiostreams keeps no images. every request for one gets a redirect to its public address.
    val redirects = mapOf(
      "/jellyfin/poster" to "https://image.tmdb.org/t/p/original/poster.jpg",
      "/jellyfin/backdrop" to "https://images.metahub.space/background/medium/tt1/img",
      "/jellyfin/logo" to "http://insecure.example.test/logo.png",
      "/jellyfin/Videos/item/Stream.vtt" to "https://elsewhere.example.test/Stream.vtt",
    )
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00)
    val seen = Collections.synchronizedList(mutableListOf<Request>())
    val http = OkHttpClient.Builder().addInterceptor { chain ->
      val request = chain.request()
      seen += request
      val target = redirects[request.url.encodedPath]
      val answer = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
      if (target != null) {
        answer.code(302).message("Found").header("Location", target).body(ByteArray(0).toResponseBody()).build()
      } else {
        val body = if (request.url.encodedPath.endsWith("/Download")) ByteArray(64) { 0x42 } else png
        answer.code(200).message("OK").header("Content-Length", "${body.size}").body(body.toResponseBody()).build()
      }
    }.build()

    val directory = Files.createTempDirectory("downloads").toFile()
    try {
      val account = DownloadAccount(server = server, userID = "A")
      val manager = DownloadManager(directory, configuration = DownloadTransportConfiguration.ephemeral, http = http)
      manager.activate(account)
      manager.enqueue(
        JellyfinDownloadPlan(
          account = account, item = MediaItem(id = "item", kind = MediaKind.movie, name = "Pictures"),
          mediaSourceID = source, container = "mkv", technicalLine = null, expectedBytes = 64, durationSeconds = 600.0,
          streams = emptyList(), chapters = emptyList(), request = onServer("Items/$source/Download"),
          artworkRequests = mapOf(
            DownloadArtwork.poster to onServer("poster"),
            DownloadArtwork.backdrop to onServer("backdrop"),
            DownloadArtwork.logo to onServer("logo"),
          ),
          subtitleRequests = listOf(
            DownloadSubtitlePlan(
              streamIndex = 2, language = null, title = null, codec = "webvtt",
              isForced = false, isDefault = false, request = onServer("Videos/item/Stream.vtt"),
            ),
          ),
        ),
      )
      val id = manager.records.value.first().id
      val deadline = System.nanoTime() + 5_000_000_000
      // the subtitle is asked for last.
      while (seen.none { it.url.encodedPath.endsWith(".vtt") } && System.nanoTime() < deadline) Thread.sleep(20)
      Thread.sleep(100)

      assertNotNull(manager.artworkURL(id, DownloadArtwork.poster))
      assertNotNull(manager.artworkURL(id, DownloadArtwork.backdrop))
      assertNull(manager.artworkURL(id, DownloadArtwork.logo))
      val elsewhere = seen.filter { it.url.host != "library.example.test" }
      // the original is megabytes, and the server cannot pass our width on.
      assertEquals(
        setOf("https://image.tmdb.org/t/p/w500/poster.jpg", "https://images.metahub.space/background/medium/tt1/img"),
        elsewhere.map { it.url.toString() }.toSet(),
      )
      assertTrue(elsewhere.all { it.header("Authorization") == null })
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `a redirect keeps the server's headers on the server only`() {
    val request = onServer("poster")
    val moved = DownloadManager.artworkRedirect(server, request, "$server/moved".toHttpUrl(), 480)
    assertEquals("Token test-credential", moved?.header("Authorization"))
    val elsewhere = DownloadManager.artworkRedirect(server, request, "https://image.tmdb.org/t/p/original/logo.svg".toHttpUrl(), 640)
    assertEquals("https://image.tmdb.org/t/p/original/logo.svg", elsewhere?.url.toString())
    assertNull(elsewhere?.header("Authorization"))
    assertNull(DownloadManager.artworkRedirect(server, request, "http://image.tmdb.org/t/p/w500/poster.jpg".toHttpUrl(), 480))
  }
}
