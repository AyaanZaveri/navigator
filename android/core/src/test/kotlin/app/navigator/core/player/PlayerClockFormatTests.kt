package app.navigator.core.player

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** Ported from `PlayerClockTests` in `PlayerTimelineTests.swift`. */
class PlayerClockFormatTests {
  @Test
  fun `time labels keep the duration shape`() {
    assertEquals("1:38", PlayerClockFormat.clock(98.0, 185.0))
    assertEquals("01:38", PlayerClockFormat.clock(98.0, 2700.0))
    assertEquals("0:01:38", PlayerClockFormat.clock(98.0, 6814.0))
    assertEquals("1:53:34", PlayerClockFormat.clock(6814.0, 6814.0))
    assertEquals("00:01:38", PlayerClockFormat.clock(98.0, 36000.0))
    // an unknown duration falls back to the plain shape.
    assertEquals("1:38", PlayerClockFormat.clock(98.0, 0.0))
    // a position past a stale duration keeps every field.
    assertEquals("1:06:40", PlayerClockFormat.clock(4000.0, 185.0))
  }

  @Test
  fun `remaining time keeps the hour in the last hour`() {
    assertEquals("-2:00", PlayerClockFormat.remaining(65.0, 185.0))
    assertEquals("-1:01:05", PlayerClockFormat.remaining(60.0, 3725.0))
    assertEquals("-0:12:05", PlayerClockFormat.remaining(3000.0, 3725.0))
    assertEquals("-0:00", PlayerClockFormat.remaining(10.0, 0.0))
  }

  @Test
  fun `columns fit their own labels`() {
    fun widths(duration: Double, scale: Double): List<Double> {
      val result = PlayerClockFormat.columnWidths(duration, scale)
      return listOf(result.elapsed, result.trailing)
    }
    assertEquals(listOf(31.0, 37.0), widths(185.0, 1.0))
    assertEquals(listOf(51.0, 57.0), widths(6814.0, 1.0))
    assertEquals(listOf(64.0, 71.0), widths(6814.0, 1.25))
    assertTrue(widths(360_000.0, 1.0)[0] > widths(6814.0, 1.0)[0])
    for (duration in listOf(185.0, 2700.0, 6814.0)) {
      assertEquals(PlayerClockFormat.clock(0.0, duration).length, PlayerClockFormat.clock(duration, duration).length)
      assertEquals(PlayerClockFormat.remaining(0.0, duration).length, PlayerClockFormat.remaining(duration - 1, duration).length)
      assertTrue(widths(duration, 1.0)[1] > widths(duration, 1.0)[0])
    }
  }

  // android only: foundation's formatter has no jvm twin, so pin the spoken shape.
  @Test
  fun `spoken time drops leading zero units like foundation`() {
    assertEquals("0 seconds", PlayerClockFormat.spoken(0.0))
    assertEquals("1 second", PlayerClockFormat.spoken(1.9))
    assertEquals("1 minute, 0 seconds", PlayerClockFormat.spoken(60.0))
    assertEquals("2 minutes, 5 seconds", PlayerClockFormat.spoken(125.0))
    assertEquals("1 hour, 2 minutes, 3 seconds", PlayerClockFormat.spoken(3723.0))
    assertEquals("0 seconds", PlayerClockFormat.spoken(Double.NaN))
  }

  @Test
  fun `playback time drops the hour when there is none`() {
    assertEquals("4:05", PlayerClockFormat.playbackTime(245.0))
    assertEquals("1:02:03", PlayerClockFormat.playbackTime(3723.0))
  }
}
