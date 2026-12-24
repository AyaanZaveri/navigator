package app.navigator.core.player

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class TransportFramesTests {
  private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

  private fun packet(id: Int, load: ByteArray, begins: Boolean = true): ByteArray =
    bytes(0x47, (id shr 8) or (if (begins) 0x40 else 0), id and 0xFF, 0x10) + load + ByteArray(184 - load.size) { 0xFF.toByte() }

  private fun picture(stamp: Long): ByteArray =
    bytes(
      0, 0, 1, 0xE0, 0, 0, 0x80, 0x80, 5, 0x21 or ((stamp shr 30 and 7).toInt() shl 1), (stamp shr 22 and 0xFF).toInt(),
      ((stamp shr 15 and 0x7F).toInt() shl 1) or 1, (stamp shr 7 and 0xFF).toInt(), ((stamp and 0x7F).toInt() shl 1) or 1,
    )

  /** Program 1 has its table at 0x100, sound at 0x101 and a picture at 0x102. */
  private fun stream(stamps: List<Long>): ByteArray {
    val programs = packet(0, bytes(0, 0, 0xB0, 13, 0, 1, 0xC1, 0, 0, 0, 1, 0xE1, 0x00, 1, 2, 3, 4))
    val table = packet(0x100, bytes(0, 2, 0xB0, 23, 0, 1, 0xC1, 0, 0, 0xE1, 0x02, 0xF0, 0, 0x0F, 0xE1, 0x01, 0xF0, 0, 0x1B, 0xE1, 0x02, 0xF0, 0, 1, 2, 3, 4))
    var data = bytes(1, 0x47, 2) + programs + table
    for (stamp in stamps) data += packet(0x102, picture(stamp)) + packet(0x101, picture(stamp + 7)) + packet(0x102, bytes(9), begins = false)
    return data
  }

  @ParameterizedTest
  @ValueSource(doubles = [25.0, 50.0, 59.94, 29.97])
  fun `the pictures of a second are counted`(rate: Double) {
    // in milliseconds, as some providers write them, and with later pictures first.
    val stamps = (0 until 180).map { (it * 1000 / rate).roundToLong() * 90 + 8_000_000_000 }.toMutableList()
    for (at in 1 until 178 step 3) {
      val first = stamps[at]
      stamps[at] = stamps[at + 1]
      stamps[at + 1] = first
    }
    // the clock jumps once.
    for (at in 90 until 180) stamps[at] += 900_000
    val frames = TransportFrames()
    val data = stream(stamps)
    // the pieces do not end where the packets do.
    for (start in data.indices step 1000) frames.read(data.copyOfRange(start, minOf(start + 1000, data.size)))
    assertTrue(frames.isDone)
    // 29.97 and 30 are too near each other to tell apart in milliseconds.
    assertTrue(frames.rate?.let { abs(it - rate) < 0.1 } == true)
  }

  @Test
  fun `other files have no count`() {
    val frames = TransportFrames()
    frames.read(ByteArray(5000) { 0x47 })
    frames.read("<html>".encodeToByteArray())
    assertNull(frames.rate)
    assertFalse(frames.isDone)
    assertTrue(frames.isEmpty)
  }
}
