package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class StreamingQualityTests {
  @Test
  fun ladder() {
    assertEquals(StreamingQuality.original, StreamingQuality.entries.first())
    assertNull(StreamingQuality.original.maxBitrate)
    assertEquals("Original", StreamingQuality.original.title)
    assertEquals("8 Mbps", StreamingQuality.mbps8.title)
    val caps = StreamingQuality.entries.mapNotNull { it.maxBitrate }
    assertEquals(
      listOf(
        40_000_000, 20_000_000, 15_000_000, 10_000_000, 8_000_000,
        6_000_000, 4_000_000, 3_000_000, 2_000_000, 1_500_000,
        1_000_000, 720_000, 420_000,
      ),
      caps,
    )
  }

  @Test
  fun `preference defaults and persistence`() {
    // a fresh in-memory store stands in for a UserDefaults suite with a random name.
    val defaults = InMemorySettingsStore()
    val preferences = PlaybackPreferences(defaults = defaults)

    assertEquals(StreamingQuality.original, PlaybackPreferenceValues().streamingQuality)
    assertEquals(StreamingQuality.original, preferences.streamingQuality.value)
    preferences.setStreamingQuality(StreamingQuality.mbps0_42)
    assertEquals(StreamingQuality.mbps0_42, preferences.values.streamingQuality)
    assertEquals(420_000, defaults.getInt(PlaybackPreferences.Key.streamingQuality))
    assertEquals(StreamingQuality.mbps0_42, PlaybackPreferences(defaults = defaults).streamingQuality.value)
    preferences.setStreamingQuality(StreamingQuality.original)
    assertEquals(StreamingQuality.original, PlaybackPreferences(defaults = defaults).streamingQuality.value)

    defaults.setInt(PlaybackPreferences.Key.streamingQuality, 123)
    assertEquals(StreamingQuality.original, PlaybackPreferences(defaults = defaults).streamingQuality.value)
  }

  @ParameterizedTest
  @EnumSource(PlaybackClient::class, names = ["aether", "avPlayer"])
  fun `playback info request`(client: PlaybackClient) {
    val original = JellyfinService.playbackInfoRequest(client = client, userID = jf("user"), streamingQuality = StreamingQuality.original)
    assertEquals(
      PlaybackInfoDto(
        deviceProfile = DeviceProfiles.profile(client),
        enableDirectPlay = true,
        enableDirectStream = true,
        enableTranscoding = true,
        maxStreamingBitrate = 200_000_000,
        userId = jf("user").jellyfinUUID(),
      ),
      original,
    )
    for (quality in StreamingQuality.entries) {
      val cap = quality.maxBitrate ?: 200_000_000
      val request = JellyfinService.playbackInfoRequest(client = client, userID = jf("user"), streamingQuality = quality)
      assertEquals(cap, request.maxStreamingBitrate)
      assertEquals(cap, request.deviceProfile?.maxStreamingBitrate)
      assertEquals(200_000_000, request.deviceProfile?.maxStaticBitrate)
    }
  }

  @Test
  fun `capped session uses server hls only when needed`() {
    val direct = mediaSourceFixture("""{"Bitrate":800000,"SupportsDirectPlay":true,"SupportsDirectStream":true,"SupportsTranscoding":true}""")
    val converted = mediaSourceFixture("""{"Bitrate":800000,"SupportsDirectPlay":false,"SupportsDirectStream":false,"TranscodingUrl":"/Videos/movie/master.m3u8"}""")
    val remux = mediaSourceFixture("""{"Bitrate":800000,"SupportsDirectPlay":false,"SupportsDirectStream":true,"TranscodingUrl":"/Videos/movie/master.m3u8"}""")
    assertEquals(PlaybackMethod.directPlay, JellyfinService.playbackMethod(converted, client = PlaybackClient.aether, streamingQuality = StreamingQuality.original))
    assertEquals(PlaybackMethod.transcode, JellyfinService.playbackMethod(converted, client = PlaybackClient.avPlayer, streamingQuality = StreamingQuality.original))
    for (client in listOf(PlaybackClient.aether, PlaybackClient.avPlayer)) {
      assertEquals(PlaybackMethod.directPlay, JellyfinService.playbackMethod(direct, client = client, streamingQuality = StreamingQuality.mbps1))
      assertEquals(PlaybackMethod.transcode, JellyfinService.playbackMethod(converted, client = client, streamingQuality = StreamingQuality.mbps0_42))
      assertEquals(PlaybackMethod.directStream, JellyfinService.playbackMethod(remux, client = client, streamingQuality = StreamingQuality.mbps1))
      assertEquals(PlaybackMethod.transcode, JellyfinService.playbackMethod(remux, client = client, streamingQuality = StreamingQuality.mbps0_42))
      val error = assertFailsWith<JellyfinService.ServiceError> {
        JellyfinService.playbackMethod(direct, client = client, streamingQuality = StreamingQuality.mbps0_42)
      }
      assertEquals(JellyfinService.ServiceError.NoPlayableSource, error)
    }
  }

  @Test
  fun `capped session plays the original when the server never converts`() {
    // what aiostreams answers for every source, whatever the cap.
    val fixed = mediaSourceFixture("""{"Bitrate":65000000,"SupportsDirectPlay":true,"SupportsDirectStream":false,"SupportsTranscoding":false}""")
    val refused = mediaSourceFixture("""{"Bitrate":65000000,"SupportsDirectPlay":false,"SupportsDirectStream":false,"SupportsTranscoding":false}""")
    for (client in listOf(PlaybackClient.aether, PlaybackClient.avPlayer)) {
      assertEquals(PlaybackMethod.directPlay, JellyfinService.playbackMethod(fixed, client = client, streamingQuality = StreamingQuality.mbps2))
    }
    assertEquals(PlaybackMethod.directPlay, JellyfinService.playbackMethod(refused, client = PlaybackClient.aether, streamingQuality = StreamingQuality.mbps2))
    assertFailsWith<JellyfinService.ServiceError> {
      JellyfinService.playbackMethod(refused, client = PlaybackClient.avPlayer, streamingQuality = StreamingQuality.mbps2)
    }
  }
}
