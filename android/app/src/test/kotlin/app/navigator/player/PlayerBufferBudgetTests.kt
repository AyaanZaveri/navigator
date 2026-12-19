package app.navigator.player

import androidx.media3.exoplayer.DefaultLoadControl
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class PlayerBufferBudgetTests {
  @Test
  fun aSmallHeapBuffersFortyPercentOfItself() {
    assertEquals(((192L shl 20) * 2 / 5).toInt(), PlayerBufferBudget.targetBytes(192L shl 20))
  }

  @Test
  fun aLargeHeapKeepsTheDefaultBuffer() {
    assertEquals(DefaultLoadControl.DEFAULT_VIDEO_BUFFER_SIZE, PlayerBufferBudget.targetBytes(512L shl 20))
  }

  @Test
  fun aTinyHeapStillBuffersTheFloor() {
    assertEquals(16 shl 20, PlayerBufferBudget.targetBytes(32L shl 20))
  }
}
