package app.navigator.core.player

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class PlayerSyncMathTests {
  @Test fun `normalize clamps rounds and folds negative zero`() {
    assertEquals(0.3, PlayerSyncMath.normalize(0.30000000000000004))
    assertEquals(30.0, PlayerSyncMath.normalize(45.0))
    assertEquals(-30.0, PlayerSyncMath.normalize(-45.0))
    // 0.0 == -0.0 in swift; kotlin's boxed equality tells them apart, so this checks the fold too.
    assertEquals(0.0, PlayerSyncMath.normalize(-0.04))
    assertEquals(0.0, PlayerSyncMath.normalize(Double.NaN))
    assertEquals(0.0, PlayerSyncMath.normalize(Double.POSITIVE_INFINITY))
  }

  @Test fun `small steps do not drift`() {
    var value = 0.0
    repeat(7) { value = PlayerSyncMath.stepped(value, direction = 1) }
    assertEquals(0.7, value)
    repeat(10) { value = PlayerSyncMath.stepped(value, direction = -1) }
    assertEquals(-0.3, value)
  }

  @Test fun `large steps land on whole seconds`() {
    assertEquals(1.0, PlayerSyncMath.stepped(0.3, direction = 1, large = true))
    assertEquals(2.0, PlayerSyncMath.stepped(1.0, direction = 1, large = true))
    assertEquals(-1.0, PlayerSyncMath.stepped(-0.3, direction = -1, large = true))
    assertEquals(0.0, PlayerSyncMath.stepped(0.3, direction = -1, large = true))
  }

  @Test fun `steps stop at the limit`() {
    assertEquals(30.0, PlayerSyncMath.stepped(29.95, direction = 1))
    assertFalse(PlayerSyncMath.canStep(30.0, direction = 1))
    assertTrue(PlayerSyncMath.canStep(30.0, direction = -1))
    assertFalse(PlayerSyncMath.canStep(-30.0, direction = -1))
  }

  @Test fun `labels use signs and one decimal`() {
    assertEquals("0.0 s", PlayerSyncMath.label(0.0))
    assertEquals("+0.5 s", PlayerSyncMath.label(0.5))
    assertEquals("−1.2 s", PlayerSyncMath.label(-1.2))
    assertEquals("Original timing", PlayerSyncMath.spokenValue(0.0, audio = false))
    assertEquals("Subtitles appear 0.5 seconds earlier", PlayerSyncMath.spokenValue(-0.5, audio = false))
    assertEquals("Audio plays 2.0 seconds later", PlayerSyncMath.spokenValue(2.0, audio = true))
  }

  @Test fun `cue reach follows the offset direction`() {
    assertEquals(0.0 to 0.0, PlayerSyncMath.cueReach(0.0))
    assertEquals(3.5 to 0.0, PlayerSyncMath.cueReach(2.5))
    assertEquals(0.0 to 5.0, PlayerSyncMath.cueReach(-4.0))
  }
}
