package app.navigator.player

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/** One packet of a transport stream, with the clock in it when [seconds] is set. */
private fun packet(seconds: Double? = null, key: Boolean = false, pid: Int = 256): ByteArray {
  val bytes = Random(pid).nextBytes(188)
  bytes[0] = 0x47
  bytes[1] = (pid shr 8).toByte()
  bytes[2] = pid.toByte()
  bytes[3] = if (seconds == null) 0x10 else 0x30
  if (seconds != null) {
    val clock = Math.floorMod((seconds * 90_000).toLong(), 1L shl 33)
    bytes[4] = 7
    bytes[5] = ((if (key) 0x40 else 0) or 0x10).toByte()
    bytes[6] = (clock shr 25).toByte()
    bytes[7] = (clock shr 17).toByte()
    bytes[8] = (clock shr 9).toByte()
    bytes[9] = (clock shr 1).toByte()
    bytes[10] = (clock shl 7).toByte()
  }
  return bytes
}

/** [length] seconds of a stream with ten clock packets a second and a keyframe every two. */
private fun stream(length: Int, from: Double = 100.0): ByteArray {
  val out = Buffer()
  for (tick in 0 until length * 10) {
    out.write(packet(from + tick / 10.0, key = tick % 20 == 0))
    repeat(4) { out.write(packet()) }
  }
  return out.readByteArray()
}

class TransportStreamIndexTests {
  private fun feed(index: TransportStreamIndex, bytes: ByteArray, chunk: Int) {
    for (at in bytes.indices step chunk) {
      val part = bytes.copyOfRange(at, minOf(bytes.size, at + chunk))
      index.feed(part, part.size, at.toLong())
    }
  }

  @Test
  fun findsTheKeyframeBeforeATimeHoweverTheBytesArrive() {
    val bytes = stream(30)
    for (chunk in listOf(100, 188, 1000, bytes.size)) {
      val index = TransportStreamIndex()
      feed(index, bytes, chunk)
      assertEquals(29.9, index.edge, 0.01, "chunk $chunk")
      val (seconds, offset) = index.point(21.0)!!
      assertEquals(20.0, seconds, 0.01, "chunk $chunk")
      assertEquals(200L * 5 * 188, offset, "chunk $chunk")
    }
  }

  @Test
  fun theClockStartsAgainAfterItsLastValue() {
    val index = TransportStreamIndex()
    feed(index, stream(20, from = (1L shl 33) / 90_000.0 - 5), 1000)
    assertEquals(19.9, index.edge, 0.01)
    assertFalse(index.broken)
  }

  @Test
  fun aClockThatJumpsBreaksTheStream() {
    val index = TransportStreamIndex()
    feed(index, stream(5) + stream(5, from = 9000.0), 1000)
    assertTrue(index.broken)
  }

  @Test
  fun aStreamWithoutMarkedKeyframesStartsEarly() {
    val index = TransportStreamIndex()
    val out = Buffer()
    for (tick in 0 until 300) out.write(packet(tick / 10.0))
    feed(index, out.readByteArray(), 1000)
    val (seconds, _) = index.point(20.0)!!
    assertTrue(seconds in 14.0..16.0, "$seconds")
  }

  @Test
  fun findsItsPlaceAgainAfterDamage() {
    val index = TransportStreamIndex()
    feed(index, stream(3) + ByteArray(50) + stream(3, from = 103.0), 1000)
    assertEquals(5.9, index.edge, 0.01)
  }

  @Test
  fun aTimeThatIsGoneGivesTheOldestPoint() {
    val index = TransportStreamIndex()
    feed(index, stream(30), 1000)
    index.dropBefore(100L * 5 * 188)
    assertEquals(10.0, index.start, 0.01)
    assertEquals(10.0, index.point(2.0)!!.first, 0.01)
  }
}

class LiveRecordingTests {
  private val server = MockWebServer().also { it.start() }
  private val folder: File = Files.createTempDirectory("live").toFile()

  @AfterEach
  fun tearDown() {
    server.close()
    folder.deleteRecursively()
  }

  private fun record(body: ByteArray, contentType: String = "video/mp2t", maxBytes: Long = 1L shl 30): LiveRecording {
    server.enqueue(MockResponse.Builder().addHeader("Content-Type", contentType).body(Buffer().write(body)).build())
    return LiveRecording(OkHttpClient(), server.url("/live").toString(), mapOf("X-Test" to "1"), folder, "Navigator", maxBytes, partBytes = 50_000)
      .also { it.start() }
  }

  private fun readAll(recording: LiveRecording, from: Long): ByteArray {
    val reader = recording.Reader()
    val out = Buffer()
    val buffer = ByteArray(7000)
    while (true) {
      val count = reader.read(from + out.size, buffer, 0, buffer.size)
      if (count < 0) break
      out.write(buffer, 0, count)
    }
    reader.close()
    return out.readByteArray()
  }

  @Test
  fun readsBackWhatArrivedAcrossFiles() = runBlocking {
    val body = stream(40)
    val recording = record(body)
    assertEquals(LiveRecording.Kind.transport, recording.kind.await())
    assertContentEquals(body, readAll(recording, 0))
    assertContentEquals(body.copyOfRange(123_456, body.size), readAll(recording, 123_456))
    assertEquals("1", server.takeRequest().headers["X-Test"])
    recording.close()
    assertEquals(0, folder.listFiles().orEmpty().size)
  }

  @Test
  fun dropsTheOldestFilesWhenThereIsTooMuch() = runBlocking {
    val body = stream(120)
    val recording = record(body, maxBytes = 200_000)
    // a reader at the end waits for the whole answer.
    assertEquals(-1, recording.Reader().read(body.size.toLong(), ByteArray(1), 0, 1))
    assertTrue(recording.range.start > 60)
    assertFailsWith<IOException> { recording.Reader().read(0, ByteArray(10), 0, 10) }
    val held = folder.walk().filter { it.isFile }.sumOf { it.length() }
    assertTrue(held < 400_000, "$held")
    recording.close()
  }

  @Test
  fun leavesAPlaylistAlone() = runBlocking {
    val recording = record("#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray(), contentType = "text/plain")
    assertEquals(LiveRecording.Kind.playlist, recording.kind.await())
    recording.close()
  }

  @Test
  fun saysWhenTheChannelDoesNotAnswer() = runBlocking {
    server.enqueue(MockResponse.Builder().code(404).build())
    val recording = LiveRecording(OkHttpClient(), server.url("/live").toString(), emptyMap(), folder, "Navigator").also { it.start() }
    assertFailsWith<IOException> { recording.kind.await() }
    recording.close()
  }
}

class FrameRateMeterTests {
  @Test
  fun countsFramesAndIgnoresADroppedOne() {
    val meter = FrameRateMeter()
    var time = 0L
    repeat(40) {
      time += if (it == 10) 33_333 else 16_667
      meter.add(time)
    }
    assertEquals(60, Math.round(meter.rate!!))
  }

  @Test
  fun unevenStampsReadAsTheRateTheyAreNear() {
    val meter = FrameRateMeter()
    repeat(40) { meter.add(it * 16_900L) }
    assertEquals(60.0, meter.rate)
  }
}
