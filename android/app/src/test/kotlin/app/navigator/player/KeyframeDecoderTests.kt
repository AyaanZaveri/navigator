package app.navigator.player

import app.navigator.core.player.KeyframeCodec
import app.navigator.core.player.KeyframeTrack
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class KeyframeDecoderTests {
  // made with ffmpeg (libx264 and libx265, 16x16, one frame) and read from the mp4 boxes.
  private val avcC = hex("0164000affe100176764000aacd95ec044000003000400000300c83c48965801000668ebe3cb22c0fdf8f800")
  private val avcSample = hex("00000014658884002bfffed8e7f32c93977ab7e834da44bd")
  private val hvcC = hex(
    "0102200000009000000000001ef000fcfdfafa00000f03200001001840010c01ffff02200000030090000003000003001e9598" +
      "09210001002a42010102200000030090000003000003001ea08844d96566abcaf016a122012080000003008000000c8422" +
      "000100064401c173d089",
  )
  private val hevcSample = hex("000000102801af1d80f00e08ff8979f7ea165878")

  private fun track(
    codec: KeyframeCodec = KeyframeCodec.hevc,
    width: Int = 3840,
    height: Int = 2160,
    matrix: Int = 2,
    range: Int = 0,
    transfer: Int = 2,
    primaries: Int = 2,
  ) = KeyframeTrack(
    number = 1,
    codec = codec,
    codecPrivate = if (codec == KeyframeCodec.h264) avcC else hvcC,
    headerStrip = ByteArray(0),
    pixelWidth = width,
    pixelHeight = height,
    displayWidth = width,
    displayHeight = height,
    matrix = matrix,
    range = range,
    transfer = transfer,
    primaries = primaries,
  )

  @Test
  fun avcCGivesSpsAndPpsWithStartCodes() {
    val cfg = assertNotNull(KeyframeBitstream.parseAvcC(avcC))
    assertEquals(4, cfg.nalLengthSize)
    assertEquals(100, cfg.profileIdc)
    assertEquals(8, cfg.bitDepth)
    assertEquals(2, cfg.csd.size)
    assertContentEquals(hex("00000001") + avcC.copyOfRange(8, 8 + 0x17), cfg.csd[0])
    assertContentEquals(hex("0000000168ebe3cb22c0"), cfg.csd[1])
    assertContentEquals(cfg.csd[0] + cfg.csd[1], cfg.parameterSets)
  }

  @Test
  fun hvcCGivesVpsSpsPpsInOneCsd() {
    val cfg = assertNotNull(KeyframeBitstream.parseHvcC(hvcC))
    assertEquals(4, cfg.nalLengthSize)
    assertEquals(2, cfg.profileIdc)
    assertEquals(10, cfg.bitDepth)
    assertEquals(1, cfg.csd.size)
    val csd = cfg.csd[0]
    // vps (type 32), sps (33), pps (34), each after a 4-byte start code.
    assertContentEquals(hex("000000014001"), csd.copyOfRange(0, 6))
    val spsAt = 4 + 0x18
    assertContentEquals(hex("000000014201"), csd.copyOfRange(spsAt, spsAt + 6))
    val ppsAt = spsAt + 4 + 0x2a
    assertContentEquals(hex("000000014401"), csd.copyOfRange(ppsAt, ppsAt + 6))
    assertEquals(ppsAt + 4 + 6, csd.size)
  }

  @Test
  fun truncatedRecordsAreRejected() {
    assertNull(KeyframeBitstream.parseAvcC(avcC.copyOf(20)))
    assertNull(KeyframeBitstream.parseHvcC(hvcC.copyOf(60)))
    assertNull(KeyframeBitstream.parseAvcC(ByteArray(0)))
    // a 3-byte nal length is not allowed.
    val badLength = hvcC.copyOf().also { it[21] = (it[21].toInt() and 0xFC or 0x02).toByte() }
    assertNull(KeyframeBitstream.parseHvcC(badLength))
  }

  @Test
  fun realSamplesBecomeAnnexBAfterTheParameterSets() {
    val avc = assertNotNull(KeyframeBitstream.parseAvcC(avcC))
    val out = assertNotNull(KeyframeBitstream.toAnnexB(avcSample, avc.nalLengthSize, avc.parameterSets))
    assertContentEquals(avc.parameterSets + hex("00000001") + avcSample.copyOfRange(4, avcSample.size), out)

    val hevc = assertNotNull(KeyframeBitstream.parseHvcC(hvcC))
    val hOut = assertNotNull(KeyframeBitstream.toAnnexB(hevcSample, hevc.nalLengthSize))
    assertContentEquals(hex("00000001") + hevcSample.copyOfRange(4, hevcSample.size), hOut)
  }

  @Test
  fun oneAndTwoByteLengthsSplitEveryNal() {
    val one = byteArrayOf(2, 0x65, 0x11, 1, 0x06)
    assertContentEquals(hex("00000001651100000001" + "06"), KeyframeBitstream.toAnnexB(one, 1))
    val two = byteArrayOf(0, 3, 0x65, 0x22, 0x33, 0, 1, 0x68)
    assertContentEquals(hex("0000000165223300000001" + "68"), KeyframeBitstream.toAnnexB(two, 2))
  }

  @Test
  fun badFramingIsRejectedButAnnexBPassesThrough() {
    // the length claims more bytes than the sample has.
    assertNull(KeyframeBitstream.toAnnexB(byteArrayOf(0, 0, 0, 9, 0x65, 0x11), 4))
    assertNull(KeyframeBitstream.toAnnexB(byteArrayOf(0x65), 3))
    val annexB = hex("0000000165aa")
    assertContentEquals(annexB, KeyframeBitstream.toAnnexB(annexB, 4))
  }

  @Test
  fun containerTagsMapToMediaFormatValues() {
    assertEquals(6, KeyframePixels.formatStandard(matrix = 9, primaries = 9))
    assertEquals(1, KeyframePixels.formatStandard(matrix = 1, primaries = 1))
    assertEquals(2, KeyframePixels.formatStandard(matrix = 5, primaries = 2))
    assertNull(KeyframePixels.formatStandard(matrix = 2, primaries = 2))
    assertEquals(6, KeyframePixels.formatTransfer(16))
    assertEquals(7, KeyframePixels.formatTransfer(18))
    assertEquals(3, KeyframePixels.formatTransfer(1))
    assertEquals(1, KeyframePixels.formatRange(2))
    assertEquals(2, KeyframePixels.formatRange(1))
    assertNull(KeyframePixels.formatRange(0))
  }

  @Test
  fun outputFormatWinsThenContainerThenSize() {
    val hdr = track(matrix = 9, transfer = 16, primaries = 9)
    val fromContainer = KeyframePixels.resolve(hdr, null, null, null, platformToneMapped = false)
    assertEquals(KeyframePixels.PixelSpec(KeyframePixels.Matrix.BT2020, false, KeyframePixels.Transfer.PQ, true), fromContainer)

    val toneMapped = KeyframePixels.resolve(hdr, outputStandard = 1, outputTransfer = 6, outputRange = 2, platformToneMapped = true)
    assertEquals(KeyframePixels.Transfer.SDR, toneMapped.transfer)
    assertEquals(KeyframePixels.Matrix.BT709, toneMapped.matrix)

    // an untagged hdr track still gets bt.2020 and pq.
    val untagged = KeyframePixels.resolve(track(transfer = 16), null, null, null, false)
    assertEquals(KeyframePixels.Matrix.BT2020, untagged.matrix)

    val hlgFromBitstream = KeyframePixels.resolve(track(), outputStandard = 6, outputTransfer = 7, outputRange = 1, platformToneMapped = false)
    assertEquals(KeyframePixels.Transfer.HLG, hlgFromBitstream.transfer)
    assertTrue(hlgFromBitstream.fullRange)

    assertEquals(KeyframePixels.Matrix.BT709, KeyframePixels.resolve(track(width = 1920, height = 1080), null, null, null, false).matrix)
    assertEquals(KeyframePixels.Matrix.BT601, KeyframePixels.resolve(track(width = 720, height = 480), null, null, null, false).matrix)
    assertTrue(KeyframePixels.resolve(track(range = 2), null, null, null, false).fullRange)
  }

  @Test
  fun targetSizeKeepsDisplayAspectAndEvenSides() {
    assertEquals(448 to 252, KeyframePixels.targetSize(3840, 2160, 3840, 2160, 448))
    // anamorphic dvd: 720x480 pixels shown at 16:9.
    assertEquals(448 to 252, KeyframePixels.targetSize(853, 480, 720, 480, 448))
    // display size given as a ratio.
    assertEquals(448 to 252, KeyframePixels.targetSize(16, 9, 1920, 1080, 448))
    // never upscales past the natural width.
    assertEquals(320 to 180, KeyframePixels.targetSize(320, 180, 320, 180, 448))
    // unknown display size falls back to the frame.
    assertEquals(448 to 188, KeyframePixels.targetSize(0, 0, 1920, 800, 448))
  }

  @Test
  fun bt709LimitedPrimariesConvert() {
    val spec = KeyframePixels.PixelSpec(KeyframePixels.Matrix.BT709, false, KeyframePixels.Transfer.SDR, false)
    assertEquals(0xFF000000.toInt(), pixel(16, 128, 128, spec))
    assertEquals(0xFFFFFFFF.toInt(), pixel(235, 128, 128, spec))
    assertRgb(255, 0, 0, pixel(63, 102, 240, spec))
    assertRgb(0, 255, 0, pixel(173, 42, 26, spec))
    // the same code read as bt.601 is a different colour, so the matrix matters.
    val bt601 = spec.copy(matrix = KeyframePixels.Matrix.BT601)
    assertTrue(((pixel(173, 42, 26, bt601) shr 16) and 0xFF) > 10)
  }

  @Test
  fun pqReferenceWhiteLandsNearSdrWhite() {
    assertTrue(abs(KeyframePixels.pqToNits(0.58069) - 203.0) < 1.0)
    assertTrue(abs(KeyframePixels.pqToNits(1.0) - 10_000.0) < 1.0)
    assertEquals(0.0, KeyframePixels.pqToNits(0.0))
    // shadows and mid-tones pass through; the assumed 1000-nit peak reaches 1.0.
    assertEquals(0.18, KeyframePixels.toneMap(0.18))
    assertTrue(abs(KeyframePixels.toneMap(1000.0 / 203.0) - 1.0) < 1e-9)
    assertEquals(1.0, KeyframePixels.toneMap(50.0))
    var last = 0.0
    for (i in 1..100) {
      val v = KeyframePixels.toneMap(i * 0.05)
      assertTrue(v >= last)
      last = v
    }
    // 203-nit grey in 10-bit limited pq: y = 64 + 876 * 0.58069.
    val spec = KeyframePixels.PixelSpec(KeyframePixels.Matrix.BT2020, false, KeyframePixels.Transfer.PQ, true)
    val white = pixel10(573, 512, 512, spec)
    val level = white and 0xFF
    assertTrue(level in 215..235, "pq reference white came out as $level")
    assertEquals(level, (white shr 8) and 0xFF)
    assertEquals(level, (white shr 16) and 0xFF)
  }

  @Test
  fun hlgSignalCurveMatchesBt2100() {
    assertTrue(abs(KeyframePixels.hlgToScene(0.5) - 1.0 / 12.0) < 1e-9)
    assertTrue(abs(KeyframePixels.hlgToScene(1.0) - 1.0) < 1e-6)
    // hlg reference white (75% signal) should look bright but not clipped.
    val spec = KeyframePixels.PixelSpec(KeyframePixels.Matrix.BT2020, false, KeyframePixels.Transfer.HLG, true)
    val level = pixel10((64 + 876 * 0.75).toInt(), 512, 512, spec) and 0xFF
    assertTrue(level in 200..245, "hlg reference white came out as $level")
  }

  @Test
  fun nv12FrameScalesInsideTheCrop() {
    // 8x4 frame cropped to the left 4x4: white there, red outside, so any red means the crop leaked.
    val width = 8
    val height = 4
    val stride = 8
    val buffer = ByteBuffer.allocate(stride * height + stride * height / 2)
    for (y in 0 until height) for (x in 0 until width) buffer.put(y * stride + x, (if (x < 4) 235 else 63).toByte())
    for (y in 0 until height / 2) for (x in 0 until width / 2) {
      val at = stride * height + y * stride + x * 2
      buffer.put(at, (if (x < 2) 128 else 102).toByte())
      buffer.put(at + 1, (if (x < 2) 128 else 240).toByte())
    }
    val image = assertNotNull(
      KeyframePixels.rawImage(buffer, 21, width, height, stride, height, 0, 0, 3, 3),
    )
    assertEquals(4, image.cropWidth)
    val spec = KeyframePixels.PixelSpec(KeyframePixels.Matrix.BT709, false, KeyframePixels.Transfer.SDR, false)
    val pixels = assertNotNull(KeyframePixels.toArgb(image, spec, 2, 2))
    assertTrue(pixels.all { it == 0xFFFFFFFF.toInt() })
  }

  @Test
  fun p010FrameReadsTheTopTenBits() {
    val width = 2
    val height = 2
    val stride = 4
    val buffer = ByteBuffer.allocate(stride * height + stride * height / 2)
    fun put16(at: Int, code: Int) {
      val v = code shl 6
      buffer.put(at, (v and 0xFF).toByte())
      buffer.put(at + 1, (v shr 8).toByte())
    }
    for (i in 0 until 4) put16(i * 2, 940)
    put16(stride * height, 512)
    put16(stride * height + 2, 512)
    val image = assertNotNull(KeyframePixels.rawImage(buffer, 54, width, height, stride, height, null, null, null, null))
    assertTrue(image.highBitDepth)
    val spec = KeyframePixels.PixelSpec(KeyframePixels.Matrix.BT2020, false, KeyframePixels.Transfer.SDR, false)
    assertContentEquals(intArrayOf(0xFFFFFFFF.toInt()), KeyframePixels.toArgb(image, spec, 1, 1))
  }

  @Test
  fun shortPlanesAreRejected() {
    val buffer = ByteBuffer.allocate(10)
    val plane = KeyframePixels.YuvPlane(buffer, 0, 8, 1)
    val image = KeyframePixels.YuvImage(plane, plane, plane, 8, 8, 0, 0, 8, 8, highBitDepth = false)
    val spec = KeyframePixels.PixelSpec(KeyframePixels.Matrix.BT709, false, KeyframePixels.Transfer.SDR, false)
    assertNull(KeyframePixels.toArgb(image, spec, 2, 2))
  }

  private fun pixel(y: Int, cb: Int, cr: Int, spec: KeyframePixels.PixelSpec): Int {
    val rgb = DoubleArray(3)
    val scale = if (spec.fullRange) 255.0 else 219.0
    val cScale = if (spec.fullRange) 255.0 else 224.0
    val offset = if (spec.fullRange) 0.0 else 16.0
    KeyframePixels.yuvToRgb((y - offset) / scale, (cb - 128) / cScale, (cr - 128) / cScale, spec.matrix, rgb)
    return KeyframePixels.encode(rgb, spec)
  }

  private fun pixel10(y: Int, cb: Int, cr: Int, spec: KeyframePixels.PixelSpec): Int {
    val rgb = DoubleArray(3)
    KeyframePixels.yuvToRgb((y - 64) / 876.0, (cb - 512) / 896.0, (cr - 512) / 896.0, spec.matrix, rgb)
    return KeyframePixels.encode(rgb, spec)
  }

  private fun assertRgb(r: Int, g: Int, b: Int, argb: Int) {
    val got = intArrayOf((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)
    val want = intArrayOf(r, g, b)
    for (i in 0..2) assertTrue(abs(got[i] - want[i]) <= 3, "want ${want.toList()} got ${got.toList()}")
  }

  private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
