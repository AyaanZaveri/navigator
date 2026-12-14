package app.navigator.player

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class RangeReadAheadTests {
  @Test
  fun theFirstReadFetchesOneChunk() {
    assertEquals(1, RangeReadAhead.chunks(nextSequential = -1L, lastRun = 0, chunkIndex = 0L))
  }

  @Test
  fun aForwardScanDoublesUpToTheCap() {
    // the mkv reader's opening scan: each read continues the last fetch.
    var next = 1L
    var run = 1
    val runs = mutableListOf<Int>()
    repeat(8) {
      run = RangeReadAhead.chunks(nextSequential = next, lastRun = run, chunkIndex = next)
      runs += run
      next += run
    }
    assertEquals(listOf(2, 4, 8, 16, 16, 16, 16, 16), runs)
  }

  @Test
  fun aJumpStartsSmallAgain() {
    // a seek to one keyframe far into the file needs only a few chunks.
    assertEquals(1, RangeReadAhead.chunks(nextSequential = 64L, lastRun = 16, chunkIndex = 14_025L))
  }
}
