package app.navigator.core

import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class PlaybackPreferencesTests {
  // a fresh in-memory store stands in for a uuid-named UserDefaults suite.
  private fun defaults(): SettingsStore = InMemorySettingsStore()

  @Test
  fun `defaults match the plan`() {
    val preferences = PlaybackPreferences(defaults = defaults())
    assertEquals(SkipSegmentAction.ask, preferences.action(SkipSegment.Kind.intro))
    assertEquals(SkipSegmentAction.ask, preferences.action(SkipSegment.Kind.recap))
    assertEquals(SkipSegmentAction.ask, preferences.action(SkipSegment.Kind.credits))
    assertEquals(SkipSegmentAction.off, preferences.action(SkipSegment.Kind.preview))
    assertEquals(SkipSegmentAction.off, preferences.action(SkipSegment.Kind.commercial))
    assertEquals(StillWatchingPreset.threeEpisodes, preferences.stillWatching.value)
    assertTrue(preferences.onlineSkipTimingsEnabled.value)
    assertTrue(preferences.preferTrickplay.value)
    assertTrue(preferences.values.preferTrickplay)
    assertEquals(
      setOf(SkipSegment.Source.theIntroDB, SkipSegment.Source.skipDB, SkipSegment.Source.introDB),
      preferences.values.activeOnlineSources,
    )
    assertEquals(PlaybackPreferenceValues(), preferences.values)
    assertEquals(setOf(SkipSegment.Kind.intro, SkipSegment.Kind.recap, SkipSegment.Kind.credits), preferences.values.wantedKinds)
    assertEquals(
      listOf(SkipSegment.Source.skipDB, SkipSegment.Source.theIntroDB, SkipSegment.Source.introDB),
      preferences.onlineSourceOrder.value,
    )
  }

  @Test
  fun `provider order saves and restores`() {
    val store = defaults()
    val preferences = PlaybackPreferences(defaults = store)
    preferences.moveOnlineSource(SkipSegment.Source.introDB, -2)
    assertEquals(
      listOf(SkipSegment.Source.introDB, SkipSegment.Source.skipDB, SkipSegment.Source.theIntroDB),
      preferences.onlineSourceOrder.value,
    )
    preferences.moveOnlineSource(SkipSegment.Source.skipDB, 5)
    assertEquals(
      listOf(SkipSegment.Source.introDB, SkipSegment.Source.theIntroDB, SkipSegment.Source.skipDB),
      preferences.onlineSourceOrder.value,
    )
    assertEquals(listOf("introDB", "theIntroDB", "skipDB"), store.getStringList("navigator.playback.onlineSkipTimings.order"))

    val restored = PlaybackPreferences(defaults = store)
    val expected = listOf(SkipSegment.Source.introDB, SkipSegment.Source.theIntroDB, SkipSegment.Source.skipDB)
    assertEquals(expected, restored.onlineSourceOrder.value)
    assertEquals(expected, restored.values.onlineSourceOrder)
  }

  @Test
  fun `stale provider order is repaired`() {
    val store = defaults()
    store.setStringList("navigator.playback.onlineSkipTimings.order", listOf("introDB", "jellyfin", "nonsense", "introDB"))
    val preferences = PlaybackPreferences(defaults = store)
    assertEquals(
      listOf(SkipSegment.Source.introDB, SkipSegment.Source.skipDB, SkipSegment.Source.theIntroDB),
      preferences.onlineSourceOrder.value,
    )
    preferences.setOnlineSourceOrder(listOf(SkipSegment.Source.theIntroDB, SkipSegment.Source.jellyfin))
    assertEquals(
      listOf(SkipSegment.Source.theIntroDB, SkipSegment.Source.skipDB, SkipSegment.Source.introDB),
      preferences.onlineSourceOrder.value,
    )
  }

  @Test
  fun `saves and restores`() {
    val store = defaults()
    val preferences = PlaybackPreferences(defaults = store)
    preferences.setAction(SkipSegmentAction.skip, SkipSegment.Kind.intro)
    preferences.setAction(SkipSegmentAction.off, SkipSegment.Kind.credits)
    preferences.setStillWatching(StillWatchingPreset.fiveEpisodes)
    preferences.setOnlineSkipTimingsEnabled(false)
    preferences.setPreferTrickplay(false)
    preferences.setEnabled(false, SkipSegment.Source.skipDB)
    preferences.setEnabled(false, SkipSegment.Source.jellyfin)
    assertEquals("skip", store.getString("navigator.playback.skip.intro"))

    val restored = PlaybackPreferences(defaults = store)
    assertEquals(SkipSegmentAction.skip, restored.action(SkipSegment.Kind.intro))
    assertEquals(SkipSegmentAction.off, restored.action(SkipSegment.Kind.credits))
    assertEquals(StillWatchingPreset.fiveEpisodes, restored.stillWatching.value)
    assertFalse(restored.onlineSkipTimingsEnabled.value)
    assertFalse(restored.preferTrickplay.value)
    assertFalse(restored.values.preferTrickplay)
    assertTrue(restored.values.activeOnlineSources.isEmpty())
    assertEquals(setOf(SkipSegment.Source.theIntroDB, SkipSegment.Source.introDB), restored.enabledOnlineSources.value)
    restored.setOnlineSkipTimingsEnabled(true)
    assertEquals(setOf(SkipSegment.Source.theIntroDB, SkipSegment.Source.introDB), restored.values.activeOnlineSources)
    assertEquals(setOf(SkipSegment.Kind.intro, SkipSegment.Kind.recap), restored.values.wantedKinds)
  }

  @Test
  fun `skip intervals default save and restore`() {
    val store = defaults()
    val initial = PlaybackPreferences(defaults = store)
    assertEquals(SkipInterval.ten, initial.skipBackward.value)
    assertEquals(SkipInterval.ten, initial.skipForward.value)
    assertEquals(SkipInterval.ten, initial.values.skipBackward)
    assertEquals(SkipInterval.ten, initial.values.skipForward)

    initial.setSkipBackward(SkipInterval.fifteen)
    initial.setSkipForward(SkipInterval.thirty)
    assertEquals(15, store.getInt(PlaybackPreferences.Key.skipBackward))
    assertEquals(30, store.getInt(PlaybackPreferences.Key.skipForward))

    val restored = PlaybackPreferences(defaults = store)
    assertEquals(SkipInterval.fifteen, restored.skipBackward.value)
    assertEquals(SkipInterval.thirty, restored.skipForward.value)
    assertEquals(SkipInterval.fifteen, restored.values.skipBackward)
    assertEquals(SkipInterval.thirty, restored.values.skipForward)

    store.setInt(PlaybackPreferences.Key.skipBackward, 999)
    store.setInt(PlaybackPreferences.Key.skipForward, -5)
    val repaired = PlaybackPreferences(defaults = store)
    assertEquals(SkipInterval.ten, repaired.skipBackward.value)
    assertEquals(SkipInterval.ten, repaired.skipForward.value)
  }
}

// MARK: Still watching

class StillWatchingTests {
  private val start: Instant = Instant.ofEpochSecond(1_800_000_000)

  private fun Instant.addingTimeInterval(seconds: Double): Instant = plusNanos((seconds * 1_000_000_000).toLong())

  @ParameterizedTest
  @MethodSource("presets")
  fun `preset thresholds`(preset: StillWatchingPreset, episodes: Int, minutes: Int) {
    assertEquals(episodes, preset.episodeLimit)
    assertEquals(minutes, preset.minuteLimit)
    val check = StillWatching(preset = preset, now = start)
    for (i in 1 until episodes) check.recordAutoAdvance()
    assertFalse(check.shouldPrompt(start.addingTimeInterval(60.0)))
    check.recordAutoAdvance()
    assertTrue(check.shouldPrompt(start.addingTimeInterval(60.0)))

    val idle = StillWatching(preset = preset, now = start)
    assertFalse(idle.shouldPrompt(start.addingTimeInterval(minutes.toDouble() * 60 - 1)))
    assertTrue(idle.shouldPrompt(start.addingTimeInterval(minutes.toDouble() * 60)))
  }

  @Test
  fun `input resets and off never prompts`() {
    val check = StillWatching(now = start)
    assertEquals(StillWatchingPreset.threeEpisodes, check.preset)
    check.recordAutoAdvance()
    check.recordAutoAdvance()
    check.recordAutoAdvance()
    assertTrue(check.shouldPrompt(start))
    val later = start.addingTimeInterval(80.0 * 60)
    check.recordInput(later)
    assertEquals(0, check.autoAdvancedCount)
    assertFalse(check.shouldPrompt(later.addingTimeInterval(89.0 * 60)))

    val off = StillWatching(preset = StillWatchingPreset.off, now = start)
    for (i in 0 until 20) off.recordAutoAdvance()
    assertFalse(off.shouldPrompt(start.addingTimeInterval(1_000.0 * 60)))
  }

  companion object {
    @JvmStatic
    fun presets(): List<Arguments> = listOf(
      Arguments.of(StillWatchingPreset.twoEpisodes, 2, 60),
      Arguments.of(StillWatchingPreset.threeEpisodes, 3, 90),
      Arguments.of(StillWatchingPreset.fiveEpisodes, 5, 150),
    )
  }
}
