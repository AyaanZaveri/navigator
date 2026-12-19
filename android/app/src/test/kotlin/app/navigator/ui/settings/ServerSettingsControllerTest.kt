package app.navigator.ui.settings

import app.navigator.core.SubtitleMode
import app.navigator.core.TrackPreferenceChange
import app.navigator.core.TrackPreferences
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServerSettingsControllerTest {
  private class FakeServer(
    override val key: String = "token",
    var autoplay: Boolean = true,
    var tracks: TrackPreferences = TrackPreferences(),
    var failLoads: Boolean = false,
    var failSaves: Boolean = false,
    var quickConnect: Boolean = true,
  ) : ServerPreferences {
    val cached = mutableListOf<TrackPreferences>()
    val saved = mutableListOf<Any>()
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun nextEpisodeAutoplay(): Boolean {
      gate?.await()
      if (failLoads) throw IOException("offline")
      return autoplay
    }

    override suspend fun setNextEpisodeAutoplay(enabled: Boolean) {
      if (failSaves) throw IOException("offline")
      saved += enabled
    }

    override suspend fun trackPreferences(): TrackPreferences {
      if (failLoads) throw IOException("offline")
      return tracks
    }

    override suspend fun setTrackPreference(change: TrackPreferenceChange) {
      if (failSaves) throw IOException("offline")
      saved += change
    }

    override fun cacheTrackPreferences(preferences: TrackPreferences) {
      cached += preferences
    }

    override suspend fun isQuickConnectEnabled(): Boolean = quickConnect
  }

  @Test
  fun `binding a session loads every server setting`() = runTest {
    val server = FakeServer(autoplay = false, tracks = TrackPreferences(subtitleMode = SubtitleMode.smart))
    val controller = ServerSettingsController(backgroundScope)
    controller.bind(server)
    assertEquals(ServerSettingsController.Autoplay.Loading, controller.autoplay.value.load)
    runCurrent()

    assertEquals(ServerSettingsController.Autoplay.Loaded(false), controller.autoplay.value.load)
    assertEquals(SubtitleMode.smart, controller.tracks.value.value?.subtitleMode)
    assertEquals(listOf(server.tracks), server.cached)
    assertTrue(controller.quickConnectEnabled.value)
  }

  @Test
  fun `a failed load offers try again`() = runTest {
    val server = FakeServer(failLoads = true)
    val controller = ServerSettingsController(backgroundScope)
    controller.bind(server)
    runCurrent()
    assertEquals(ServerSettingsController.Autoplay.Failed, controller.autoplay.value.load)
    assertEquals(ServerSettingsController.Failure.load, controller.tracks.value.failure)

    server.failLoads = false
    controller.retryAutoplay()
    controller.retryTracks()
    runCurrent()
    assertEquals(ServerSettingsController.Autoplay.Loaded(true), controller.autoplay.value.load)
    assertNull(controller.tracks.value.failure)
  }

  @Test
  fun `a failed autoplay save puts the old value back`() = runTest {
    val server = FakeServer(autoplay = true, failSaves = true)
    val controller = ServerSettingsController(backgroundScope)
    controller.bind(server)
    runCurrent()

    controller.setAutoplay(false)
    assertEquals(ServerSettingsController.Autoplay.Loaded(false), controller.autoplay.value.load)
    assertTrue(controller.autoplay.value.saving)
    runCurrent()
    assertEquals(ServerSettingsController.Autoplay.Loaded(true), controller.autoplay.value.load)
    assertEquals(ServerSettingsController.Failure.save, controller.autoplay.value.failure)
  }

  @Test
  fun `an autoplay save keeps the new value`() = runTest {
    val server = FakeServer(autoplay = true)
    val controller = ServerSettingsController(backgroundScope)
    controller.bind(server)
    runCurrent()
    controller.setAutoplay(false)
    runCurrent()
    assertEquals(ServerSettingsController.AutoplayState(load = ServerSettingsController.Autoplay.Loaded(false)), controller.autoplay.value)
    assertEquals(listOf<Any>(false), server.saved)
  }

  @Test
  fun `a track change saves and caches, a failure restores`() = runTest {
    val server = FakeServer()
    val controller = ServerSettingsController(backgroundScope)
    controller.bind(server)
    runCurrent()

    assertTrue(controller.applyTrackChange(TrackPreferenceChange.SubtitleMode(SubtitleMode.always)))
    runCurrent()
    assertEquals(SubtitleMode.always, controller.tracks.value.value?.subtitleMode)
    assertEquals(SubtitleMode.always, server.cached.last().subtitleMode)

    // the same value again changes nothing.
    assertFalse(controller.applyTrackChange(TrackPreferenceChange.SubtitleMode(SubtitleMode.always)))

    server.failSaves = true
    controller.applyTrackChange(TrackPreferenceChange.SubtitleMode(SubtitleMode.none))
    runCurrent()
    assertEquals(SubtitleMode.always, controller.tracks.value.value?.subtitleMode)
    assertEquals(ServerSettingsController.Failure.save, controller.tracks.value.failure)
  }

  @Test
  fun `an answer for a signed out session is dropped`() = runTest {
    val server = FakeServer(autoplay = false).apply { gate = CompletableDeferred() }
    val controller = ServerSettingsController(backgroundScope)
    controller.bind(server)
    runCurrent()
    controller.bind(null)
    server.gate?.complete(Unit)
    runCurrent()
    assertEquals(ServerSettingsController.AutoplayState(), controller.autoplay.value)
    assertFalse(controller.quickConnectEnabled.value)
  }

  @Test
  fun `the same session does not load twice`() = runTest {
    val server = FakeServer()
    val controller = ServerSettingsController(backgroundScope)
    controller.bind(server)
    runCurrent()
    controller.setAutoplay(false)
    runCurrent()
    controller.bind(FakeServer(key = "token", autoplay = true))
    runCurrent()
    assertEquals(ServerSettingsController.Autoplay.Loaded(false), controller.autoplay.value.load)
  }
}
