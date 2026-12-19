package app.navigator.core.player

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * The skip pill, Up Next and next-episode rules in `PlayerContinuationMath`.
 * The thumb anchor tests belong to `PlayerLayoutMetrics`, which the chrome ports.
 */
class PlayerContinuationTests {
  @Test fun `preload starts five minutes before the card`() {
    // A 45-minute episode with Up Next at 44:25.
    val duration = 45.0 * 60
    val card = duration - 35
    assertFalse(PlayerContinuationMath.shouldPreloadNext(position = card - 301, duration = duration, cardTime = card))
    assertTrue(PlayerContinuationMath.shouldPreloadNext(position = card - 299, duration = duration, cardTime = card))
    assertTrue(PlayerContinuationMath.shouldPreloadNext(position = card + 5, duration = duration, cardTime = card))
    assertFalse(PlayerContinuationMath.shouldPreloadNext(position = duration, duration = duration, cardTime = card))
    assertFalse(PlayerContinuationMath.shouldPreloadNext(position = 0.0, duration = duration, cardTime = card))
  }

  @Test fun `short runtimes preload in the last quarter`() {
    // 12 minutes: a quarter is 3 minutes, shorter than 5.
    val duration = 12.0 * 60
    val card = duration - 30
    assertFalse(PlayerContinuationMath.shouldPreloadNext(position = card - 181, duration = duration, cardTime = card))
    assertTrue(PlayerContinuationMath.shouldPreloadNext(position = card - 179, duration = duration, cardTime = card))
  }

  @Test fun countdown() {
    assertEquals(0.5, PlayerContinuationMath.countdownFraction(remaining = 5.0, total = 10.0))
    assertEquals(0.0, PlayerContinuationMath.countdownFraction(remaining = -1.0, total = 10.0))
    assertEquals(0.0, PlayerContinuationMath.countdownFraction(remaining = 3.0, total = 0.0))
    assertEquals(10, PlayerContinuationMath.countdownSeconds(remaining = 9.2))
    assertEquals(1, PlayerContinuationMath.countdownSeconds(remaining = 0.1))
    assertEquals(0, PlayerContinuationMath.countdownSeconds(remaining = 0.0))
  }

  @Test fun `version matches by name then technical line`() {
    val next = listOf(
      PlayerContinuationMath.Version(id = "a", title = "Theatrical", technicalLine = "1080p H.264 AAC 2.0"),
      PlayerContinuationMath.Version(id = "b", title = "Director's cut", technicalLine = "2160p HDR10 HEVC EAC3 5.1"),
    )
    fun version(title: String?, line: String?) = PlayerContinuationMath.Version(id = "x", title = title, technicalLine = line)
    assertEquals("b", PlayerContinuationMath.matchingVersion(version("director's cut ", null), next))
    assertEquals("a", PlayerContinuationMath.matchingVersion(version("4K", "1080p H.264 AAC 2.0"), next))
    assertNull(PlayerContinuationMath.matchingVersion(version("4K", "720p"), next))
    assertNull(PlayerContinuationMath.matchingVersion(version("Theatrical", null), listOf(next[0])))
  }

  @Test fun `fake segments parse`() {
    val segments = PlayerContinuationMath.fakeSegments("intro:5-40, credits:-60,recap:bad,preview:50-20,outro:3", duration = 600.0)
    assertEquals(
      listOf(
        PlayerContinuationMath.FakeSegment("intro", 5.0, 40.0),
        PlayerContinuationMath.FakeSegment("credits", 540.0, 600.0),
        PlayerContinuationMath.FakeSegment("outro", 3.0, 600.0),
      ),
      segments,
    )
    assertEquals(
      listOf(PlayerContinuationMath.FakeSegment("credits", 510.0, 570.0)),
      PlayerContinuationMath.fakeSegments("credits:-90--30", duration = 600.0),
    )
    assertTrue(PlayerContinuationMath.fakeSegments("intro:5-40", duration = 0.0).isEmpty())
  }
}
