package app.navigator.core

import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.UserDto
import org.junit.jupiter.api.Test

class TrackPreferenceServiceTests {
  private val service: JellyfinService
    get() {
      val base = "https://tracks.example.test"
      val session = StoredSession(
        server = base,
        serverName = null,
        userID = jf("user"),
        userName = "Fixture",
        accessToken = "token",
        deviceID = "test",
      )
      return JellyfinService(
        session = session,
        clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "1", deviceName = "Tests"),
        http = TrackPreferenceFixture.http.client,
      )
    }

  @Test
  fun `reads preferences and posts only the changed fields`() = runTest {
    val service = service
    val preferences = service.trackPreferences()
    assertEquals(
      TrackPreferences(
        audioLanguage = "jpn",
        playDefaultAudio = false,
        subtitleLanguage = "fre",
        subtitleMode = SubtitleMode.always,
        rememberAudio = false,
        rememberSubtitles = true,
      ),
      preferences,
    )
    // the mock rejects a post that would reset unrelated user config.
    service.setTrackPreference(TrackPreferenceChange.AudioLanguage("de"))
    service.setTrackPreference(TrackPreferenceChange.AudioLanguage(null))
    service.setTrackPreference(TrackPreferenceChange.SubtitleLanguage("en"))
    service.setTrackPreference(TrackPreferenceChange.SubtitleMode(SubtitleMode.onlyForced))
    service.setTrackPreference(TrackPreferenceChange.Remember(false))
  }

  @Test
  fun `playback info defaults and selected indices survive on the wire`() = runTest {
    val service = service
    val playback = service.playbackSession(
      item = MediaItem(id = jf("episode"), kind = MediaKind.episode, name = "Episode"),
      client = PlaybackClient.aether,
    )
    assertEquals(ServerTrackDefaults(audioIndex = 8, subtitleIndex = 0), playback.trackDefaults)
    assertEquals(0, playback.externalSubtitles.firstOrNull()?.streamIndex)
    service.reportPlayback(
      PlaybackReportSchedule.Event.start,
      session = playback,
      positionSeconds = 1.0,
      isPaused = false,
      audioStreamIndex = 8,
      subtitleStreamIndex = 0,
    )
    service.reportPlayback(
      PlaybackReportSchedule.Event.progress,
      session = playback,
      positionSeconds = 2.0,
      isPaused = false,
      audioStreamIndex = 4,
      subtitleStreamIndex = -1,
    )
  }
}

private object TrackPreferenceFixture {
  val http = StubHttp { request -> response(request) }

  private fun response(request: StubRequest): StubResponse {
    if (request.url.host != "tracks.example.test") return StubResponse(422, "{}")
    val body = request.body?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
    fun bool(key: String): Boolean? = body?.get(key)?.jsonPrimitive?.booleanOrNull
    fun string(key: String): String? = body?.get(key)?.jsonPrimitive?.takeIf { it.isString }?.content
    fun int(key: String): Int? = body?.get(key)?.jsonPrimitive?.intOrNull
    return when (request.method to undashed(request.path)) {
      "GET" to "/Users/Me" -> StubResponse(
        200,
        JellyfinSdkFixtures.complete(
          """{"Id":"${jf("user")}","Configuration":{"EnableNextEpisodeAutoPlay":false,"AudioLanguagePreference":"jpn","PlayDefaultAudioTrack":false,"SubtitleLanguagePreference":"fre","SubtitleMode":"Always","RememberAudioSelections":false,"RememberSubtitleSelections":true,"DisplayMissingEpisodes":true}}""",
          UserDto.serializer(),
        ),
      )
      "POST" to "/Users/Configuration" -> {
        if (body == null || bool("EnableNextEpisodeAutoPlay") != false || bool("DisplayMissingEpisodes") != true ||
          bool("RememberAudioSelections") != false
        ) {
          return StubResponse(422, "{}")
        }
        val audio = string("AudioLanguagePreference") ?: return StubResponse(422, "{}")
        val playDefault = bool("PlayDefaultAudioTrack") ?: return StubResponse(422, "{}")
        val subtitle = string("SubtitleLanguagePreference") ?: return StubResponse(422, "{}")
        val mode = string("SubtitleMode") ?: return StubResponse(422, "{}")
        val rememberSubtitle = bool("RememberSubtitleSelections") ?: return StubResponse(422, "{}")
        // Every write begins with the same fixture values, so exactly one
        // row must change while all other fields stay intact.
        val baseline = audio == "jpn" && !playDefault && subtitle == "fre" && mode == "Always"
        val audioChanged = (audio == "deu" && !playDefault || audio == "" && playDefault) &&
          subtitle == "fre" && mode == "Always" && rememberSubtitle
        val subtitleChanged = audio == "jpn" && !playDefault && subtitle == "eng" && mode == "Always" && rememberSubtitle
        val modeChanged = audio == "jpn" && !playDefault && subtitle == "fre" && mode == "OnlyForced" && rememberSubtitle
        val rememberChanged = baseline && !rememberSubtitle
        if (audioChanged || subtitleChanged || modeChanged || rememberChanged) StubResponse(204, "") else StubResponse(422, "{}")
      }
      "POST" to "/Items/${jf("episode")}/PlaybackInfo" -> StubResponse(
        200,
        JellyfinSdkFixtures.complete(
          """{"PlaySessionId":"play","MediaSources":[{"Id":"source","DefaultAudioStreamIndex":8,"DefaultSubtitleStreamIndex":0,"MediaStreams":[{"Index":4,"Type":"Audio","Language":"jpn"},{"Index":8,"Type":"Audio","Language":"eng"},{"Index":0,"Type":"Subtitle","Language":"eng","IsExternal":true,"IsTextSubtitleStream":true}]}]}""",
          PlaybackInfoResponse.serializer(),
        ),
      )
      "GET" to "/Items/${jf("episode")}" -> StubResponse(
        200,
        JellyfinSdkFixtures.complete("""{"Id":"${jf("episode")}","RunTimeTicks":1000000000}""", BaseItemDto.serializer()),
      )
      "POST" to "/Sessions/Playing" ->
        if (int("AudioStreamIndex") == 8 && int("SubtitleStreamIndex") == 0 && string("MediaSourceId") == "source") {
          StubResponse(204, "")
        } else {
          StubResponse(422, "{}")
        }
      "POST" to "/Sessions/Playing/Progress" ->
        if (int("AudioStreamIndex") == 4 && int("SubtitleStreamIndex") == -1 && string("MediaSourceId") == "source") {
          StubResponse(204, "")
        } else {
          StubResponse(422, "{}")
        }
      else -> StubResponse(404, "{}")
    }
  }
}

private val dashedUUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

/** The kotlin sdk writes uuid ids with dashes; the fixtures compare the 32 digit form jf() returns. */
internal fun undashed(text: String): String = dashedUUID.replace(text) { it.value.replace("-", "").lowercase() }
