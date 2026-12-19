package app.navigator.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class PlayerSyncRenderersTests {
  /** 48 kHz mono 16 bit: two bytes a frame, 48 frames a millisecond. */
  private val mono = AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT)

  private fun processor(delayUs: Long = 0L): AudioDelayProcessor = AudioDelayProcessor().apply {
    this.delayUs = delayUs
    configure(mono)
    flush()
  }

  /** [frames] frames whose two bytes both hold the frame's number, wrapping at 100. */
  private fun sound(frames: Int): ByteBuffer {
    val bytes = ByteArray(frames * 2) { index -> (index / 2 % 100 + 1).toByte() }
    return ByteBuffer.wrap(bytes)
  }

  /** Feeds [input] until the processor takes all of it, and returns what came out. */
  private fun AudioDelayProcessor.run(input: ByteBuffer): ByteArray {
    val out = ByteArrayOutputStream()
    var calls = 0
    while (input.hasRemaining()) {
      queueInput(input)
      val output = getOutput()
      out.write(ByteArray(output.remaining()).also(output::get))
      check(++calls < 1000) { "the processor stopped taking input" }
    }
    return out.toByteArray()
  }

  @Test
  fun `a positive delay plays silence before the sound`() {
    val input = sound(1000)
    val expected = input.array().copyOf()
    val output = processor(delayUs = 250_000).run(input)
    // a quarter second at 48 kHz is 12,000 frames of silence, then the sound unchanged
    assertEquals((12_000 + 1000) * 2, output.size)
    assertTrue(output.copyOfRange(0, 24_000).all { it == 0.toByte() })
    assertContentEquals(expected, output.copyOfRange(24_000, output.size))
  }

  @Test
  fun `silence comes a tenth of a second at a time`() {
    val delay = processor(delayUs = 1_000_000)
    delay.queueInput(sound(10))
    assertEquals(4800 * 2, delay.getOutput().remaining())
  }

  @Test
  fun `a negative delay drops the start of the sound`() {
    val input = sound(1000)
    val expected = input.array().copyOfRange(480 * 2, 1000 * 2)
    // ten milliseconds early drops 480 frames
    assertContentEquals(expected, processor(delayUs = -10_000).run(input))
  }

  @Test
  fun `a drop longer than one buffer carries into the next`() {
    val delay = processor(delayUs = -10_000)
    assertEquals(0, delay.run(sound(300)).size)
    // 180 frames are still owed
    assertEquals((300 - 180) * 2, delay.run(sound(300)).size)
    assertEquals(300 * 2, delay.run(sound(300)).size)
  }

  @Test
  fun `a seek applies the delay again from the new position`() {
    val delay = processor(delayUs = 10_000)
    assertEquals((480 + 100) * 2, delay.run(sound(100)).size)
    assertEquals(100 * 2, delay.run(sound(100)).size)
    delay.flush()
    assertEquals((480 + 100) * 2, delay.run(sound(100)).size)
  }

  @Test
  fun `a change during playback moves the sound by the difference`() {
    val delay = processor(delayUs = 10_000)
    delay.run(sound(100))
    delay.delayUs = 30_000
    // twenty milliseconds more: 960 frames of silence
    assertEquals((960 + 100) * 2, delay.run(sound(100)).size)
    delay.delayUs = 0
    // back to none: the 1440 frames of silence played are taken back from the sound
    assertEquals(0, delay.run(sound(1000)).size)
    assertEquals((1000 - 440) * 2, delay.run(sound(1000)).size)
  }

  @Test
  fun `no delay passes the sound through unchanged`() {
    val input = sound(1000)
    val expected = input.array().copyOf()
    assertContentEquals(expected, processor().run(input))
  }

  @Test
  fun `eight bit sound is left alone`() {
    val delay = AudioDelayProcessor()
    delay.configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_8BIT))
    assertFalse(delay.isActive)
  }

  @Test
  fun `the text clock runs behind by the subtitle delay`() {
    assertEquals(8_000_000, DelayedTextRenderer.shifted(10_000_000, 2_000_000))
    // a negative delay asks for lines ahead of the picture
    assertEquals(12_000_000, DelayedTextRenderer.shifted(10_000_000, -2_000_000))
    // never before the start
    assertEquals(0, DelayedTextRenderer.shifted(1_000_000, 2_000_000))
  }

  @Test
  fun `delays convert to whole microseconds`() {
    assertEquals(-300_000, ExoPlayerEngine.microseconds(-0.3))
    assertEquals(1_200_000, ExoPlayerEngine.microseconds(1.2))
  }
}
