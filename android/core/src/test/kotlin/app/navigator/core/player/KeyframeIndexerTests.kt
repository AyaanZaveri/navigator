package app.navigator.core.player

import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * Fixtures: ffmpeg 8 testsrc, 128x72, 10 fps, 5 s, a keyframe every second
 * (`-g 10 -keyint_min 10 -sc_threshold 0`, x265 `keyint=10`). The expected
 * keyframe times, positions and sizes come from
 * `ffprobe -select_streams v -show_frames -skip_frame nokey`, and the packet
 * hashes from `ffmpeg -i <file> -map 0:v -c copy -f framehash -hash md5 -`.
 */
class KeyframeIndexerTests {
  private val h264Times = listOf(0L, 1000, 2000, 3000, 4000)

  // x264 packets are the same in the mkv and the faststart mp4 (same encoder settings).
  private val h264Sizes = listOf(1716, 1069, 1133, 1153, 1103)
  private val h264Hashes = listOf(
    "507460a7b17d787978b1f9e26963819b",
    "c90df1dd9ba782f217cca103632fb441",
    "1f37aa9f5370bad9bd26696b9a6cd871",
    "c64da43524c45ae66fba6f767e5f2dd0",
    "69a819b170c134c7ebecbbb2ac2c1369",
  )

  @Test fun `indexes an h264 matroska file from its cues`() = runBlocking {
    val file = resource("/keyframes-h264.mkv")
    val index = assertNotNull(KeyframeIndexer.build(reader(file)))
    assertEquals(KeyframeContainer.matroska, index.kind)
    assertEquals(KeyframeCodec.h264, index.track.codec)
    assertEquals(128 to 72, index.track.pixelWidth to index.track.pixelHeight)
    assertEquals(128 to 72, index.track.displayWidth to index.track.displayHeight)
    assertEquals(1, index.track.codecPrivate[0].toInt(), "avcC configurationVersion")
    assertEquals(0, index.track.headerStrip.size)
    assertEquals(1_000_000L, index.scaleNs)
    assertEquals(5000L, index.durationMs)
    assertEquals(h264Times, index.entries.map { it.timeMs })
    // ffmpeg writes CueRelativePosition, and matroska entries have no size.
    assertTrue(index.entries.all { it.relative != null && it.size == null })

    for ((i, entry) in index.entries.withIndex()) {
      val frame = assertNotNull(KeyframeIndexer.frame(index, entry, 256 * 1024, reader(file)))
      assertEquals(h264Sizes[i], frame.size)
      assertEquals(h264Hashes[i], md5(frame))
      assertLengthPrefixed(frame, KeyframeCodec.h264)
    }
  }

  @Test fun `indexes an hevc matroska file`() = runBlocking {
    val file = resource("/keyframes-hevc.mkv")
    val index = assertNotNull(KeyframeIndexer.build(reader(file)))
    assertEquals(KeyframeCodec.hevc, index.track.codec)
    assertEquals(1, index.track.codecPrivate[0].toInt(), "hvcC configurationVersion")
    assertEquals(h264Times, index.entries.map { it.timeMs })
    val sizes = listOf(929, 908, 974, 964, 944)
    val hashes = listOf(
      "465e5378190a0fd7af15e219f92a0363",
      "faf52c987d6b0b05a0a5654267d4b56c",
      "4512bbf2f63b741fed151ee75ab8ae99",
      "38e0d1d2cb7ce6ec2d5b608982e36d1b",
      "555c9e6c9956898d72c97afc2606469e",
    )
    for ((i, entry) in index.entries.withIndex()) {
      val frame = assertNotNull(KeyframeIndexer.frame(index, entry, 256 * 1024, reader(file)))
      assertEquals(sizes[i], frame.size)
      assertEquals(hashes[i], md5(frame))
      assertLengthPrefixed(frame, KeyframeCodec.hevc)
    }
  }

  @Test fun `reads the rest of a block when the guessed size is short`() = runBlocking {
    val file = resource("/keyframes-h264.mkv")
    val index = assertNotNull(KeyframeIndexer.build(reader(file)))
    val reads = mutableListOf<Pair<Long, Long>>()
    val frame = assertNotNull(KeyframeIndexer.frame(index, index.entries[2], 16, reader(file, reads)))
    assertEquals(h264Hashes[2], md5(frame))
    // one guessed read with the cluster header, then exactly the rest of the block.
    assertEquals(2, reads.size)
    assertEquals(reads[0].first + reads[0].second, reads[1].first)
  }

  @Test fun `scans the cluster when the cues have no relative position`() = runBlocking {
    val file = resource("/keyframes-h264.mkv")
    val index = assertNotNull(KeyframeIndexer.build(reader(file)))
    for ((i, entry) in index.entries.withIndex()) {
      val frame = assertNotNull(KeyframeIndexer.frame(index, entry.copy(relative = null), 16, reader(file)))
      assertEquals(h264Hashes[i], md5(frame))
    }
  }

  @Test fun `puts matroska header stripping bytes back in front of the frame`() = runBlocking {
    val file = resource("/keyframes-h264.mkv")
    val index = assertNotNull(KeyframeIndexer.build(reader(file)))
    val t = index.track
    val strip = byteArrayOf(0x00, 0x00, 0x06)
    val stripped = KeyframeIndex(
      index.kind,
      KeyframeTrack(
        t.number, t.codec, t.codecPrivate, strip, t.pixelWidth, t.pixelHeight,
        t.displayWidth, t.displayHeight, t.matrix, t.range, t.transfer, t.primaries,
      ),
      index.durationMs,
      index.scaleNs,
      index.entries,
    )
    val plain = assertNotNull(KeyframeIndexer.frame(index, index.entries[1], 4096, reader(file)))
    val restored = assertNotNull(KeyframeIndexer.frame(stripped, index.entries[1], 4096, reader(file)))
    assertContentEquals(strip + plain, restored)
  }

  @Test fun `indexes a faststart mp4 from its sample tables`() = runBlocking {
    val file = resource("/keyframes-h264-faststart.mp4")
    val index = assertNotNull(KeyframeIndexer.build(reader(file)))
    assertEquals(KeyframeContainer.mp4, index.kind)
    assertEquals(KeyframeCodec.h264, index.track.codec)
    assertEquals(1L, index.track.number)
    assertEquals(128 to 72, index.track.pixelWidth to index.track.pixelHeight)
    assertEquals(5000L, index.durationMs)
    // this file has b-frames: ctts shifts every pts by 2048/10240 s and an
    // edit list shifts it back. like swift, the index ignores edit lists, so
    // its times are ffprobe's plus 200 ms.
    assertEquals(h264Times.map { it + 200 }, index.entries.map { it.timeMs })
    assertEquals(listOf(1458L, 3634, 5151, 6710, 8291), index.entries.map { it.offset })
    assertEquals(h264Sizes.map { it.toLong() }, index.entries.map { it.size })
    for ((i, entry) in index.entries.withIndex()) {
      val frame = assertNotNull(KeyframeIndexer.frame(index, entry, 0, reader(file)))
      assertEquals(h264Hashes[i], md5(frame))
      assertLengthPrefixed(frame, KeyframeCodec.h264)
    }
  }

  @Test fun `indexes an mp4 with the moov at the end`() = runBlocking {
    val file = resource("/keyframes-h264-moov-end.mp4")
    assertMoovEnd(file, KeyframeIndexer.build(reader(file)), offsetShift = 0)
  }

  @Test fun `reaches a moov past the head read with header-only reads`() = runBlocking {
    val padding = 300 * 1024
    val file = padAfterFtyp(resource("/keyframes-h264-moov-end.mp4"), padding)
    val reads = mutableListOf<Pair<Long, Long>>()
    assertMoovEnd(file, KeyframeIndexer.build(reader(file, reads)), offsetShift = padding.toLong())
    // the head, then a 16-byte header for each box past it (free, mdat, moov), then the moov.
    assertEquals(listOf(16L, 16L, 16L), reads.drop(1).dropLast(1).map { it.second })
    assertEquals(1025L, reads.last().second)
  }

  private suspend fun assertMoovEnd(file: ByteArray, built: KeyframeIndex?, offsetShift: Long) {
    val index = assertNotNull(built)
    assertEquals(5000L, index.durationMs)
    assertEquals(h264Times, index.entries.map { it.timeMs })
    val offsets = listOf(48L, 2375, 4134, 5923, 7739).map { it + offsetShift }
    val sizes = listOf(1648L, 1060, 1121, 1132, 1083)
    assertEquals(offsets, index.entries.map { it.offset })
    assertEquals(sizes, index.entries.map { it.size })
    for ((i, entry) in index.entries.withIndex()) {
      val frame = assertNotNull(KeyframeIndexer.frame(index, entry, 0, reader(file)))
      val start = offsets[i].toInt()
      assertContentEquals(file.copyOfRange(start, start + sizes[i].toInt()), frame)
      assertLengthPrefixed(frame, KeyframeCodec.h264)
    }
  }

  @Test fun `returns null for unsupported or malformed files`() = runBlocking {
    assertNull(KeyframeIndexer.build(reader(ByteArray(0))))
    assertNull(KeyframeIndexer.build(reader(ByteArray(4096) { 7 })))
    // truncated before the cues and the moov.
    assertNull(KeyframeIndexer.build(reader(resource("/keyframes-h264.mkv").copyOf(2000))))
    assertNull(KeyframeIndexer.build(reader(resource("/keyframes-h264-moov-end.mp4").copyOf(5000))))
    // a corrupt box size makes the top-level walk run off the end.
    val mp4 = resource("/keyframes-h264-moov-end.mp4")
    mp4[3] = 0x7F
    assertNull(KeyframeIndexer.build(reader(mp4)))
  }

  @Test fun `returns null for a frame that does not point at a block`() = runBlocking {
    val file = resource("/keyframes-h264.mkv")
    val index = assertNotNull(KeyframeIndexer.build(reader(file)))
    assertNull(KeyframeIndexer.frame(index, index.entries[1].copy(offset = 3), 4096, reader(file)))
    assertNull(KeyframeIndexer.frame(index, index.entries[1].copy(relative = 1), 4096, reader(file)))
  }

  @Test fun `lets reader errors propagate`() {
    val failing = KeyframeByteReader { _, _ -> throw IOException("offline") }
    assertFailsWith<IOException> { runBlocking { KeyframeIndexer.build(failing) } }
  }

  @Test fun `finds the keyframe at or before a time`() {
    val index = KeyframeIndex(
      KeyframeContainer.mp4,
      KeyframeTrack(1, KeyframeCodec.h264, ByteArray(1), ByteArray(0), 16, 16, 16, 16, 2, 0, 2, 2),
      durationMs = 3500,
      scaleNs = 1_000_000,
      entries = listOf(0L, 1000, 2000, 3000).map { KeyframeEntry(it, it, null, 1) },
    )
    assertEquals(0, index.index(at = -5.0))
    assertEquals(0, index.index(at = 0.0))
    assertEquals(0, index.index(at = 0.999))
    assertEquals(1, index.index(at = 1.0))
    assertEquals(2, index.index(at = 2.5))
    assertEquals(3, index.index(at = 3.0))
    assertEquals(3, index.index(at = 100.0))
    assertEquals(1.0..2.0, index.span(1))
    assertEquals(3.0..4.0, index.span(3))

    val late = KeyframeIndex(index.kind, index.track, 3500, 1_000_000, listOf(KeyframeEntry(500, 0, null, 1)))
    assertEquals(0, late.index(at = 0.2))
  }

  /** Checks that [frame] is a run of 4-byte length-prefixed NAL units that ends exactly and holds a random access picture. */
  private fun assertLengthPrefixed(frame: ByteArray, codec: KeyframeCodec) {
    var i = 0
    val types = mutableListOf<Int>()
    while (i < frame.size) {
      assertTrue(i + 4 <= frame.size, "length prefix runs past the frame")
      val length = ByteBuffer.wrap(frame, i, 4).int
      assertTrue(length > 0 && i + 4 + length <= frame.size, "nal of $length bytes at $i runs past ${frame.size}")
      val header = frame[i + 4].toInt() and 0xFF
      assertEquals(0, header and 0x80, "forbidden_zero_bit")
      types += if (codec == KeyframeCodec.h264) header and 0x1F else (header shr 1) and 0x3F
      i += 4 + length
    }
    assertEquals(frame.size, i)
    if (codec == KeyframeCodec.h264) {
      assertTrue(5 in types, "no idr slice in $types")
    } else {
      assertTrue(types.any { it in 16..21 }, "no irap picture in $types")
    }
  }

  /** Inserts a free box after ftyp and moves the chunk offsets with it. */
  private fun padAfterFtyp(file: ByteArray, padding: Int): ByteArray {
    val ftypSize = ByteBuffer.wrap(file, 0, 4).int
    val free = ByteBuffer.allocate(padding).putInt(padding).put("free".toByteArray()).array()
    val out = file.copyOf(ftypSize) + free + file.copyOfRange(ftypSize, file.size)
    val stco = indexOf(out, "stco".toByteArray())
    val buffer = ByteBuffer.wrap(out)
    val count = buffer.getInt(stco + 8)
    for (k in 0 until count) {
      val at = stco + 12 + 4 * k
      buffer.putInt(at, buffer.getInt(at) + padding)
    }
    return out
  }

  private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
    outer@ for (i in 0..haystack.size - needle.size) {
      for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
      return i
    }
    error("not found")
  }

  private fun resource(name: String): ByteArray =
    requireNotNull(javaClass.getResourceAsStream(name)) { name }.use { it.readBytes() }

  private fun reader(file: ByteArray, log: MutableList<Pair<Long, Long>>? = null) = KeyframeByteReader { position, length ->
    log?.add(position to length)
    val start = position.coerceAtMost(file.size.toLong()).toInt()
    val end = (position + length).coerceAtMost(file.size.toLong()).toInt()
    file.copyOfRange(start, end)
  }

  private fun md5(bytes: ByteArray): String =
    MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
}
