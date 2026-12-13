package app.navigator.core.player

import app.navigator.core.Size
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Ported from `PlayerTimelineTests` in `PlayerTimelineTests.swift`, itself
 * from `mobile/tests/player-presentation.test.mjs`. The video framing test
 * belongs with `PlayerVideoFit`, which the engine port owns.
 */
class PlayerTimelineMathTests {
  @Test
  fun `seeks stay inside playback bounds`() {
    assertEquals(0.0, PlayerTimelineMath.clampSeekTime(-5.0, 120.0))
    assertEquals(119.9, PlayerTimelineMath.clampSeekTime(150.0, 120.0))
    assertNull(PlayerTimelineMath.clampSeekTime(40.0, 0.0))
    assertEquals(15.0, PlayerTimelineMath.seekByDelta(25.0, -10.0, 120.0))
    assertEquals(0.0, PlayerTimelineMath.seekByDelta(5.0, -10.0, 120.0))
    assertEquals(119.9, PlayerTimelineMath.seekByDelta(115.0, 10.0, 120.0))
    assertNull(PlayerTimelineMath.seekByDelta(Double.NaN, 10.0, 120.0))
    assertEquals(50.0, PlayerTimelineMath.seekTarget(100.0, 0.5))
    assertEquals(99.9, PlayerTimelineMath.seekTarget(100.0, 1.2))
    assertNull(PlayerTimelineMath.seekTarget(0.0, 0.5))
  }

  @Test
  fun `end time follows rate and rejects invalid input`() {
    val base = Instant.ofEpochSecond(1_790_000_000)
    val normal = assertNotNull(PlayerTimelineMath.endTime(0.0, 3600.0, base, 1.0))
    val fast = assertNotNull(PlayerTimelineMath.endTime(0.0, 3600.0, base, 2.0))
    assertEquals(3600, Duration.between(base, normal).seconds)
    assertEquals(1800, Duration.between(base, fast).seconds)
    assertNull(PlayerTimelineMath.endTime(0.0, 0.0, base))
    assertNull(PlayerTimelineMath.endTime(-1.0, 100.0, base))
  }

  @Test
  fun `active chapter is the latest at or before playback`() {
    val chapters = listOf(
      PlayerChapter("Cold open", 0.0),
      PlayerChapter("Act 1", 120.0),
      PlayerChapter("Credits", 2400.0),
    )
    assertNull(PlayerTimelineMath.activeChapterIndex(emptyList(), 10.0))
    assertEquals(0, PlayerTimelineMath.activeChapterIndex(chapters, 0.0))
    assertEquals(0, PlayerTimelineMath.activeChapterIndex(chapters, 119.0))
    assertEquals(1, PlayerTimelineMath.activeChapterIndex(chapters, 120.0))
    assertEquals(2, PlayerTimelineMath.activeChapterIndex(chapters, 2500.0))
  }

  @Test
  fun `chapter notches skip the ends and count crossings`() {
    val chapters = listOf(
      PlayerChapter("Start", 0.0),
      PlayerChapter("Middle", 50.0),
      PlayerChapter("Late", 75.0),
      PlayerChapter("End", 99.5),
    )
    val marks = PlayerTimelineMath.chapterMarks(chapters, 100.0)
    assertEquals(listOf(0.5, 0.75), marks)
    assertTrue(PlayerTimelineMath.chapterMarks(listOf(chapters[1]), 100.0).isEmpty())
    assertEquals(0, PlayerTimelineMath.chapterSegment(0.2, marks))
    assertEquals(1, PlayerTimelineMath.chapterSegment(0.5, marks))
    assertEquals(2, PlayerTimelineMath.chapterSegment(0.9, marks))
  }

  @Test
  fun `controls auto hide only during uninterrupted playback`() {
    val playing = PlayerTimelineMath.AutoHideInput(
      firstFrame = true, isPlaying = true, ended = false, failed = false,
      isBuffering = false, isScrubbing = false, hasOpenPanel = false, isSpeedBoost = false,
    )
    assertTrue(PlayerTimelineMath.shouldAutoHide(playing))
    val blocked = listOf(
      playing.copy(ended = true),
      playing.copy(failed = true),
      playing.copy(isBuffering = true),
      playing.copy(isScrubbing = true),
      playing.copy(hasOpenPanel = true),
      playing.copy(isSpeedBoost = true),
    )
    for (state in blocked) assertFalse(PlayerTimelineMath.shouldAutoHide(state))
    assertFalse(PlayerTimelineMath.shouldAutoHide(playing.copy(isPlaying = false)))
    assertFalse(PlayerTimelineMath.shouldAutoHide(playing.copy(firstFrame = false)))
  }

  @Test
  fun `double tap zones split the screen in thirds`() {
    assertEquals(PlayerTimelineMath.TapZone.backward, PlayerTimelineMath.doubleTapZone(80.0, 400.0))
    assertEquals(PlayerTimelineMath.TapZone.center, PlayerTimelineMath.doubleTapZone(200.0, 400.0))
    assertEquals(PlayerTimelineMath.TapZone.forward, PlayerTimelineMath.doubleTapZone(340.0, 400.0))
    assertEquals(PlayerTimelineMath.TapZone.center, PlayerTimelineMath.doubleTapZone(10.0, 0.0))
  }

  @Test
  fun `scrub preview fits the frame and the space`() {
    fun size(track: Double, window: Double, w: Double, h: Double): Size =
      PlayerTimelineMath.scrubPreviewSize(track, window, w, h)
    assertEquals(Size(320.0, 180.0), size(1000.0, 800.0, 16.0, 9.0))
    assertEquals(Size(320.0, 240.0), size(1000.0, 800.0, 4.0, 3.0))
    assertEquals(Size(160.0, 120.0), size(600.0, 360.0, 4.0, 3.0))
    assertEquals(Size(100.0, 50.0), size(100.0, 800.0, 2.0, 1.0))
  }

  @Test
  fun `scrub tooltip stays inside the timeline`() {
    assertEquals(0.0, PlayerTimelineMath.scrubTooltipOffset(0.0, 300.0, 120.0))
    assertEquals(90.0, PlayerTimelineMath.scrubTooltipOffset(0.5, 300.0, 120.0))
    assertEquals(180.0, PlayerTimelineMath.scrubTooltipOffset(1.0, 300.0, 120.0))
    assertEquals(0.0, PlayerTimelineMath.scrubTooltipOffset(0.5, 0.0, 120.0))
    // phone 8dp and tablet 12dp edge insets clamp inside the track ends.
    assertEquals(8.0, PlayerTimelineMath.scrubTooltipOffset(0.0, 300.0, 120.0, inset = 8.0))
    assertEquals(172.0, PlayerTimelineMath.scrubTooltipOffset(1.0, 300.0, 120.0, inset = 8.0))
    assertEquals(90.0, PlayerTimelineMath.scrubTooltipOffset(0.5, 300.0, 120.0, inset = 8.0))
    assertEquals(12.0, PlayerTimelineMath.scrubTooltipOffset(0.0, 500.0, 240.0, inset = 12.0))
    assertEquals(248.0, PlayerTimelineMath.scrubTooltipOffset(1.0, 500.0, 240.0, inset = 12.0))
    // track narrower than tooltip + 2*inset never overflows.
    assertEquals(0.0, PlayerTimelineMath.scrubTooltipOffset(1.0, 100.0, 100.0, inset = 8.0))
  }

  @Test
  fun `speeds match apple`() {
    assertEquals(listOf(0.5, 1.0, 1.25, 1.5, 2.0), PlayerTimelineMath.speeds)
    assertEquals(listOf("0.5×", "1×", "1.25×", "1.5×", "2×"), PlayerTimelineMath.speeds.map(PlayerTimelineMath::speedLabel))
    assertEquals(10.0, PlayerTimelineMath.seekStep)
    assertEquals(8.0, PlayerTimelineMath.timeGap)
  }
}
