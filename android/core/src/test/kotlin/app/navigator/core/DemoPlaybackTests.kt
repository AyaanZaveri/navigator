package app.navigator.core

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Opens a playback session on Jellyfin's public demo server and reports a
 * short play. Opt in with `NAVIGATOR_LIVE_DEMO=1`. Reports write
 * to the shared demo account, which resets daily.
 */
class DemoPlaybackTests {
  private val info = JellyfinService.ClientInfo(name = "Navigator", version = "0.1.0", deviceName = "swift test")

  @Test
  fun `aether session direct plays and reports`() = runBlocking {
    assumeTrue(Live.enabled)
    val session = JellyfinService.signIn(
      address = "demo.jellyfin.org/stable",
      username = "demo",
      password = "",
      deviceID = "navigator-swift-test",
      clientInfo = info,
    )
    val service = JellyfinService(session = session, clientInfo = info)
    val movie = assertNotNull(service.loadHome().recentMovies.firstOrNull())

    val playback = service.playbackSession(movie, client = PlaybackClient.aether)
    assertEquals(PlaybackMethod.directPlay, playback.method)
    assertTrue(playback.url.toHttpUrl().encodedPath.endsWith("/Videos/${movie.id}/stream"))
    assertEquals(true, playback.httpHeaders["Authorization"]?.contains("Token="))
    assertTrue(playback.versions.size >= 1)
    println("aether: ${playback.url} ${playback.technicalLine ?: "-"} versions: ${playback.versions.map { it.title ?: "-" }}")

    val probe = Request.Builder().url(playback.url).head()
    for ((field, value) in playback.httpHeaders) probe.header(field, value)
    val status = NavigatorHttp.default.send(probe.build()).use { it.code }
    assertEquals(200, status)

    service.reportPlayback(PlaybackReportSchedule.Event.start, session = playback, positionSeconds = 30.0, isPaused = false)
    service.reportPlayback(PlaybackReportSchedule.Event.progress, session = playback, positionSeconds = 45.0, isPaused = true)
    service.reportPlayback(PlaybackReportSchedule.Event.stop, session = playback, positionSeconds = 60.0, isPaused = true)

    val avPlayer = service.playbackSession(movie, client = PlaybackClient.avPlayer)
    println("avplayer: ${avPlayer.method.rawValue} ${avPlayer.url.toHttpUrl().encodedPath}")
  }

  @Test
  fun `capped session returns hls and reports`() = runBlocking {
    assumeTrue(Live.enabled)
    val session = JellyfinService.signIn(
      address = "demo.jellyfin.org/stable",
      username = "demo",
      password = "",
      deviceID = "navigator-quality-swift-test",
      clientInfo = info,
    )
    val service = JellyfinService(session = session, clientInfo = info)
    val movie = assertNotNull(service.loadHome().recentMovies.firstOrNull())

    val playback = service.playbackSession(movie, client = PlaybackClient.aether, streamingQuality = StreamingQuality.mbps0_42)
    assertEquals(PlaybackMethod.transcode, playback.method)
    assertEquals(StreamingQuality.mbps0_42, playback.streamingQuality)
    assertNotNull(playback.playSessionID)
    assertEquals("m3u8", playback.url.toHttpUrl().pathSegments.last().substringAfterLast('.', ""))

    // Stop even if the playlist request fails, since it may have started a transcode.
    try {
      val request = Request.Builder().url(playback.url).header("User-Agent", "Navigator/0.1.0")
      for ((field, value) in playback.httpHeaders) request.header(field, value)
      val (status, text) = NavigatorHttp.default.sendForText(request.build())
      assertEquals(200, status)
      assertTrue(text.startsWith("#EXTM3U"))
      service.reportPlayback(PlaybackReportSchedule.Event.start, session = playback, positionSeconds = 1.0, isPaused = false)
      service.reportPlayback(PlaybackReportSchedule.Event.progress, session = playback, positionSeconds = 2.0, isPaused = true)
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Throwable) {
      runCatchingCancellable {
        service.reportPlayback(PlaybackReportSchedule.Event.stop, session = playback, positionSeconds = 2.0, isPaused = true, failed = true)
      }
      throw error
    }
    service.reportPlayback(PlaybackReportSchedule.Event.stop, session = playback, positionSeconds = 2.0, isPaused = true)

    val original = service.playbackSession(movie, client = PlaybackClient.aether, streamingQuality = StreamingQuality.original)
    assertEquals(PlaybackMethod.directPlay, original.method)
    assertTrue(original.url.toHttpUrl().encodedPath.endsWith("/Videos/${movie.id}/stream"))
  }
}
