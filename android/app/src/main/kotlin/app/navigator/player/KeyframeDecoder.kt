package app.navigator.player

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import app.navigator.core.player.KeyframeCodec
import app.navigator.core.player.KeyframeTrack
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Decodes single keyframes of one video track with MediaCodec, preferring a
 * hardware decoder. Ported from `HardwareKeyframeDecoder` in
 * `KeyframePreviewer.swift`.
 *
 * The input is one keyframe sample as stored in MKV or MP4: length-prefixed
 * NAL units, with any Matroska header stripping bytes already put back. The
 * output is an sRGB bitmap at most [maxWidthPx] wide, in the track's display
 * aspect.
 *
 * Colour: the decoder writes YUV to ByteBuffer/Image output, which this class
 * converts itself with the stream's matrix and range. For HDR it asks the
 * platform to tone-map on API 31+ (`KEY_COLOR_TRANSFER_REQUEST`); when the
 * codec does not accept that request, it tone-maps PQ and HLG in software.
 *
 * Dolby Vision profile 5 cannot be detected from [KeyframeTrack] alone (the
 * dvcC record is not part of it), so the index reader must reject it, as the
 * iOS reader does with `isDolbyVisionNoBaseLayer`. Profile 8 decodes as plain
 * HEVC from its HDR10 or HLG base layer.
 *
 * Not thread-safe: call [decode] and [release] from one thread or a
 * single-threaded dispatcher. [decode] blocks for at most about two seconds.
 */
class KeyframeDecoder(private val track: KeyframeTrack, private val maxWidthPx: Int) {
  private val config: KeyframeBitstream.CodecConfig? = KeyframeBitstream.parseConfig(track)
  private val mime = mimeType(track.codec)

  private var codec: MediaCodec? = null
  private var codecName: String? = null
  // the platform accepted the sdr tone-mapping request for the current codec.
  private var platformToneMap = false
  // after an end-of-stream frame the codec only takes input again after flush().
  private var needsFlush = false
  private var maxInputSize = defaultMaxInputSize(track)
  // decoders that threw or produced nothing twice; skipped until this object is dropped.
  private val failed = HashSet<String>()
  private val strikes = HashMap<String, Int>()

  /** Decodes one keyframe sample to an sRGB bitmap at most [maxWidthPx] wide, or null. */
  fun decode(sample: ByteArray): Bitmap? {
    val cfg = config ?: return null
    if (sample.isEmpty()) return null
    // parameter sets go in front of every sample, so a flush never leaves the codec without them.
    val data = KeyframeBitstream.toAnnexB(sample, cfg.nalLengthSize, cfg.parameterSets) ?: return null
    val deadline = SystemClock.elapsedRealtime() + DECODE_BUDGET_MS
    while (SystemClock.elapsedRealtime() < deadline) {
      val active = ensureCodec(cfg) ?: return null
      val name = codecName ?: return null
      val outcome = try {
        decodeOnce(active, data, deadline)
      } catch (e: CancellationException) {
        // a cancellation exception is an IllegalStateException, so keep it out of the catch below.
        throw e
      } catch (e: IllegalStateException) {
        Log.w(TAG, "decode failed in $name", e)
        Outcome.Broken
      } catch (e: IllegalArgumentException) {
        Log.w(TAG, "decode failed in $name", e)
        Outcome.Broken
      }
      when (outcome) {
        is Outcome.Frame -> {
          strikes.remove(name)
          return outcome.bitmap
        }
        Outcome.InputTooSmall -> {
          // reconfigure with room for this sample and try again.
          maxInputSize = data.size + data.size / 4
          releaseCodec()
        }
        Outcome.Broken -> {
          // a codec error: fall back to the next decoder (software after hardware) while time remains.
          failed += name
          releaseCodec()
        }
        Outcome.NoFrame -> {
          strike(name)
          return null
        }
        Outcome.Timeout -> {
          // a codec that never answered may be wedged, so start fresh next time.
          strike(name)
          releaseCodec()
          return null
        }
      }
    }
    return null
  }

  /** Releases the codec. A later [decode] configures a new one. */
  fun release() {
    releaseCodec()
  }

  private fun strike(name: String) {
    // one bad sample is not enough to drop a hardware decoder; two in a row is.
    val count = (strikes[name] ?: 0) + 1
    strikes[name] = count
    if (count >= 2) {
      failed += name
      releaseCodec()
    }
  }

  private fun ensureCodec(cfg: KeyframeBitstream.CodecConfig): MediaCodec? {
    codec?.let { return it }
    for (info in candidates(mime, track, cfg)) {
      if (info.name in failed) continue
      val created = try {
        MediaCodec.createByCodecName(info.name)
      } catch (e: IOException) {
        failed += info.name
        continue
      } catch (e: IllegalArgumentException) {
        failed += info.name
        continue
      }
      try {
        val format = inputFormat(cfg, info)
        created.configure(format, null, null, 0)
        created.start()
        platformToneMap = track.isHDR &&
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
          created.inputFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, 0) ==
          MediaFormat.COLOR_TRANSFER_SDR_VIDEO
        codec = created
        codecName = info.name
        needsFlush = false
        return created
      } catch (e: CancellationException) {
        created.release()
        throw e
      } catch (e: IllegalStateException) {
        Log.w(TAG, "configure failed in ${info.name}", e)
      } catch (e: IllegalArgumentException) {
        Log.w(TAG, "configure failed in ${info.name}", e)
      }
      failed += info.name
      runCatching { created.release() }
    }
    return null
  }

  private fun inputFormat(cfg: KeyframeBitstream.CodecConfig, info: MediaCodecInfo): MediaFormat =
    MediaFormat.createVideoFormat(mime, track.pixelWidth, track.pixelHeight).apply {
      cfg.csd.forEachIndexed { i, bytes -> setByteBuffer("csd-$i", ByteBuffer.wrap(bytes)) }
      setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInputSize)
      setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
      // container colour tags; decoders use them only when the bitstream has no vui.
      KeyframePixels.formatStandard(track.matrix, track.primaries)?.let { setInteger(MediaFormat.KEY_COLOR_STANDARD, it) }
      KeyframePixels.formatTransfer(track.transfer)?.let { setInteger(MediaFormat.KEY_COLOR_TRANSFER, it) }
      KeyframePixels.formatRange(track.range)?.let { setInteger(MediaFormat.KEY_COLOR_RANGE, it) }
      setInteger(MediaFormat.KEY_PRIORITY, 0)
      val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull()
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        caps?.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency) == true
      ) {
        // a single keyframe should come out without waiting for a reorder window.
        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
      }
      if (track.isHDR && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        // codecs that support it tone-map to sdr; the input format says after configure whether it took.
        setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
      }
    }

  private sealed interface Outcome {
    class Frame(val bitmap: Bitmap) : Outcome
    data object NoFrame : Outcome
    data object Timeout : Outcome
    data object Broken : Outcome
    data object InputTooSmall : Outcome
  }

  private fun decodeOnce(codec: MediaCodec, data: ByteArray, deadline: Long): Outcome {
    if (needsFlush) codec.flush()
    needsFlush = true
    var sampleQueued = false
    var eosQueued = false
    val info = MediaCodec.BufferInfo()
    while (SystemClock.elapsedRealtime() < deadline) {
      if (!eosQueued) {
        val inIndex = codec.dequeueInputBuffer(POLL_US)
        if (inIndex >= 0) {
          val buffer = codec.getInputBuffer(inIndex)
          if (!sampleQueued) {
            if (buffer == null || buffer.capacity() < data.size) {
              codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              return Outcome.InputTooSmall
            }
            buffer.clear()
            buffer.put(data)
            codec.queueInputBuffer(inIndex, 0, data.size, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME)
            sampleQueued = true
          } else {
            // end of stream makes the decoder emit the frame instead of holding it for reordering.
            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            eosQueued = true
          }
        }
      }
      val outIndex = codec.dequeueOutputBuffer(info, POLL_US)
      if (outIndex < 0) continue
      try {
        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
        if (info.size > 0 && !isConfig) {
          val bitmap = render(codec, outIndex, codec.getOutputFormat(outIndex))
          // a frame in a layout this class cannot read: let the next decoder try it.
          return if (bitmap != null) Outcome.Frame(bitmap) else Outcome.Broken
        }
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return Outcome.NoFrame
      } finally {
        codec.releaseOutputBuffer(outIndex, false)
      }
    }
    return Outcome.Timeout
  }

  private fun render(codec: MediaCodec, index: Int, format: MediaFormat): Bitmap? {
    val spec = KeyframePixels.resolve(
      track = track,
      outputStandard = format.intOrNull(MediaFormat.KEY_COLOR_STANDARD),
      outputTransfer = format.intOrNull(MediaFormat.KEY_COLOR_TRANSFER),
      outputRange = format.intOrNull(MediaFormat.KEY_COLOR_RANGE),
      platformToneMapped = platformToneMap,
    )
    val image = runCatching { codec.getOutputImage(index) }.getOrNull()
    if (image != null) {
      return image.use {
        val planes = it.planes
        if (planes.size < 3) return null
        val crop = it.cropRect.takeIf { r -> !r.isEmpty } ?: android.graphics.Rect(0, 0, it.width, it.height)
        // y samples are one byte in 8-bit yuv; a pixel stride of 2 means 16-bit (p010) samples.
        val wide = planes[0].pixelStride >= 2
        val yuv = KeyframePixels.YuvImage(
          y = planes[0].let { p -> KeyframePixels.YuvPlane(p.buffer, p.buffer.position(), p.rowStride, p.pixelStride) },
          u = planes[1].let { p -> KeyframePixels.YuvPlane(p.buffer, p.buffer.position(), p.rowStride, p.pixelStride) },
          v = planes[2].let { p -> KeyframePixels.YuvPlane(p.buffer, p.buffer.position(), p.rowStride, p.pixelStride) },
          width = it.width,
          height = it.height,
          cropLeft = crop.left,
          cropTop = crop.top,
          cropWidth = crop.width(),
          cropHeight = crop.height(),
          highBitDepth = wide,
        )
        toBitmap(yuv, spec)
      }
    }
    // some vendor formats have no image view; read the raw buffer for the common layouts.
    val buffer = codec.getOutputBuffer(index) ?: return null
    val yuv = KeyframePixels.rawImage(
      buffer = buffer,
      colorFormat = format.intOrNull(MediaFormat.KEY_COLOR_FORMAT) ?: return null,
      width = format.intOrNull(MediaFormat.KEY_WIDTH) ?: return null,
      height = format.intOrNull(MediaFormat.KEY_HEIGHT) ?: return null,
      stride = format.intOrNull(MediaFormat.KEY_STRIDE),
      sliceHeight = format.intOrNull(MediaFormat.KEY_SLICE_HEIGHT),
      cropLeft = format.intOrNull("crop-left"),
      cropTop = format.intOrNull("crop-top"),
      cropRight = format.intOrNull("crop-right"),
      cropBottom = format.intOrNull("crop-bottom"),
    ) ?: return null
    return toBitmap(yuv, spec)
  }

  private fun toBitmap(yuv: KeyframePixels.YuvImage, spec: KeyframePixels.PixelSpec): Bitmap? {
    val (width, height) = KeyframePixels.targetSize(
      displayWidth = track.displayWidth,
      displayHeight = track.displayHeight,
      frameWidth = yuv.cropWidth,
      frameHeight = yuv.cropHeight,
      maxWidth = maxWidthPx,
    )
    val pixels = KeyframePixels.toArgb(yuv, spec, width, height) ?: return null
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
  }

  private fun releaseCodec() {
    val current = codec ?: return
    codec = null
    codecName = null
    platformToneMap = false
    needsFlush = false
    runCatching { current.stop() }
    runCatching { current.release() }
  }

  companion object {
    private const val TAG = "KeyframeDecoder"
    // a decoder that never outputs gives up after this, so a scrub never waits on a stuck codec.
    private const val DECODE_BUDGET_MS = 2_000L
    private const val POLL_US = 10_000L

    /** True when this track's codec record parses and the device has a decoder for it. */
    fun supports(track: KeyframeTrack): Boolean {
      if (track.pixelWidth <= 0 || track.pixelHeight <= 0) return false
      val cfg = KeyframeBitstream.parseConfig(track) ?: return false
      return candidates(mimeType(track.codec), track, cfg).isNotEmpty()
    }

    private fun mimeType(codec: KeyframeCodec): String = when (codec) {
      KeyframeCodec.h264 -> MediaFormat.MIMETYPE_VIDEO_AVC
      // dolby vision 8.x carries an hdr10 or hlg base layer, so plain hevc decodes it.
      KeyframeCodec.hevc -> MediaFormat.MIMETYPE_VIDEO_HEVC
    }

    private fun defaultMaxInputSize(track: KeyframeTrack): Int {
      // a keyframe rarely exceeds one byte per pixel; decode() grows this when one does.
      val pixels = track.pixelWidth.toLong() * track.pixelHeight
      return pixels.coerceIn(1L shl 20, 16L shl 20).toInt()
    }

    private val decoderInfos: List<MediaCodecInfo> by lazy {
      MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && !it.isAlias }
    }

    /** Decoders for the track, hardware first, then those that list the stream's profile. */
    private fun candidates(
      mime: String,
      track: KeyframeTrack,
      cfg: KeyframeBitstream.CodecConfig,
    ): List<MediaCodecInfo> {
      val profile = KeyframeBitstream.codecProfile(track.codec, cfg.profileIdc)
      val ranked = ArrayList<Pair<MediaCodecInfo, Int>>()
      for (info in decoderInfos) {
        if (info.supportedTypes.none { it.equals(mime, ignoreCase = true) }) continue
        val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull() ?: continue
        if (caps.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback)) continue
        val video = caps.videoCapabilities
        if (video != null && !video.isSizeSupported(track.pixelWidth, track.pixelHeight)) continue
        val listsProfile = profile == null || caps.profileLevels.isEmpty() ||
          caps.profileLevels.any { it.profile == profile }
        // a decoder without the profile (10-bit h.264 on most phones) would only fail later.
        if (!listsProfile && cfg.bitDepth > 8) continue
        val hardware = info.isHardwareAccelerated && !info.isSoftwareOnly
        val rank = (if (hardware) 0 else 2) + (if (listsProfile) 0 else 1)
        ranked += info to rank
      }
      return ranked.sortedBy { it.second }.map { it.first }
    }

    private fun MediaFormat.intOrNull(key: String): Int? =
      if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null
  }
}

/** Codec configuration records and NAL framing. Pure, so JVM tests cover it. */
internal object KeyframeBitstream {
  private val START_CODE = byteArrayOf(0, 0, 0, 1)

  /**
   * @property nalLengthSize bytes in each NAL length prefix (1, 2 or 4).
   * @property csd MediaCodec csd buffers in Annex-B form: SPS and PPS for H.264, VPS+SPS+PPS for HEVC.
   * @property parameterSets every parameter set in Annex-B form, put in front of each sample.
   */
  class CodecConfig(
    val nalLengthSize: Int,
    val csd: List<ByteArray>,
    val parameterSets: ByteArray,
    val profileIdc: Int,
    val bitDepth: Int,
  )

  fun parseConfig(track: KeyframeTrack): CodecConfig? = when (track.codec) {
    KeyframeCodec.h264 -> parseAvcC(track.codecPrivate)
    KeyframeCodec.hevc -> parseHvcC(track.codecPrivate)
  }

  /** Parses an AVCDecoderConfigurationRecord (ISO/IEC 14496-15 5.3.3). */
  fun parseAvcC(record: ByteArray): CodecConfig? {
    if (record.size < 7 || record[0].toInt() != 1) return null
    val profile = record.u8(1)
    val lengthSize = (record.u8(4) and 0x03) + 1
    if (lengthSize == 3) return null
    var pos = 5
    val sps = ArrayList<ByteArray>()
    val spsCount = record.u8(pos++) and 0x1F
    repeat(spsCount) {
      val nal = record.lengthPrefixed16(pos) ?: return null
      sps += nal
      pos += 2 + nal.size
    }
    if (pos >= record.size) return null
    val pps = ArrayList<ByteArray>()
    val ppsCount = record.u8(pos++)
    repeat(ppsCount) {
      val nal = record.lengthPrefixed16(pos) ?: return null
      pps += nal
      pos += 2 + nal.size
    }
    if (sps.isEmpty() || pps.isEmpty()) return null
    // high profiles append chroma format and bit depths after the pps list.
    var bitDepth = if (profile == 110) 10 else 8
    if (profile in HIGH_AVC_PROFILES && pos + 3 <= record.size) {
      bitDepth = (record.u8(pos + 1) and 0x07) + 8
    }
    val spsBytes = annexB(sps)
    val ppsBytes = annexB(pps)
    return CodecConfig(lengthSize, listOf(spsBytes, ppsBytes), spsBytes + ppsBytes, profile, bitDepth)
  }

  /** Parses an HEVCDecoderConfigurationRecord (ISO/IEC 14496-15 8.3.3). */
  fun parseHvcC(record: ByteArray): CodecConfig? {
    if (record.size < 23 || record[0].toInt() != 1) return null
    val profile = record.u8(1) and 0x1F
    val bitDepth = (record.u8(17) and 0x07) + 8
    val lengthSize = (record.u8(21) and 0x03) + 1
    if (lengthSize == 3) return null
    val arrays = record.u8(22)
    var pos = 23
    val byType = HashMap<Int, MutableList<ByteArray>>()
    repeat(arrays) {
      if (pos + 3 > record.size) return null
      val type = record.u8(pos) and 0x3F
      val count = record.u16(pos + 1)
      pos += 3
      repeat(count) {
        val nal = record.lengthPrefixed16(pos) ?: return null
        byType.getOrPut(type) { ArrayList() } += nal
        pos += 2 + nal.size
      }
    }
    // sei arrays (dolby vision or hdr10+ metadata) are left out; the decoder only needs vps, sps and pps.
    val vps = byType[32].orEmpty()
    val sps = byType[33].orEmpty()
    val pps = byType[34].orEmpty()
    if (sps.isEmpty() || pps.isEmpty()) return null
    val params = annexB(vps + sps + pps)
    return CodecConfig(lengthSize, listOf(params), params, profile, bitDepth)
  }

  /**
   * Turns a length-prefixed sample into Annex-B with [prefix] in front, or null
   * when the lengths do not add up. A sample that already starts with a start
   * code passes through.
   */
  fun toAnnexB(sample: ByteArray, nalLengthSize: Int, prefix: ByteArray = ByteArray(0)): ByteArray? {
    if (nalLengthSize !in setOf(1, 2, 4)) return null
    val nals = ArrayList<IntRange>()
    var total = prefix.size
    var pos = 0
    var valid = true
    while (pos < sample.size) {
      if (pos + nalLengthSize > sample.size) { valid = false; break }
      var length = 0L
      for (i in 0 until nalLengthSize) length = (length shl 8) or sample.u8(pos + i).toLong()
      pos += nalLengthSize
      if (length == 0L) continue
      if (length > sample.size - pos) { valid = false; break }
      nals += pos until pos + length.toInt()
      total += START_CODE.size + length.toInt()
      pos += length.toInt()
    }
    if (!valid || nals.isEmpty()) {
      // some muxers store annex-b despite the record; pass that through unchanged.
      return if (startsWithStartCode(sample)) prefix + sample else null
    }
    val out = ByteArray(total)
    prefix.copyInto(out)
    var at = prefix.size
    for (range in nals) {
      START_CODE.copyInto(out, at)
      at += START_CODE.size
      sample.copyInto(out, at, range.first, range.last + 1)
      at += range.last - range.first + 1
    }
    return out
  }

  /** The MediaCodecInfo profile constant for a profile_idc, or null when unknown. */
  fun codecProfile(codec: KeyframeCodec, profileIdc: Int): Int? = when (codec) {
    KeyframeCodec.h264 -> when (profileIdc) {
      66 -> MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
      77 -> MediaCodecInfo.CodecProfileLevel.AVCProfileMain
      88 -> MediaCodecInfo.CodecProfileLevel.AVCProfileExtended
      100 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
      110 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10
      122 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh422
      244 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh444
      else -> null
    }
    KeyframeCodec.hevc -> when (profileIdc) {
      1 -> MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
      2 -> MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
      else -> null
    }
  }

  private val HIGH_AVC_PROFILES = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)

  private fun startsWithStartCode(b: ByteArray): Boolean =
    (b.size >= 4 && b[0].toInt() == 0 && b[1].toInt() == 0 && b[2].toInt() == 0 && b[3].toInt() == 1) ||
      (b.size >= 3 && b[0].toInt() == 0 && b[1].toInt() == 0 && b[2].toInt() == 1)

  private fun annexB(nals: List<ByteArray>): ByteArray {
    val out = ByteArray(nals.sumOf { START_CODE.size + it.size })
    var at = 0
    for (nal in nals) {
      START_CODE.copyInto(out, at)
      nal.copyInto(out, at + START_CODE.size)
      at += START_CODE.size + nal.size
    }
    return out
  }

  private fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF
  private fun ByteArray.u16(i: Int): Int = (u8(i) shl 8) or u8(i + 1)

  private fun ByteArray.lengthPrefixed16(pos: Int): ByteArray? {
    if (pos + 2 > size) return null
    val length = u16(pos)
    if (length == 0 || pos + 2 + length > size) return null
    return copyOfRange(pos + 2, pos + 2 + length)
  }
}

/** YUV to sRGB conversion, scaling and HDR tone mapping. Pure, so JVM tests cover it. */
internal object KeyframePixels {
  enum class Matrix(val kr: Double, val kb: Double) {
    BT601(0.299, 0.114),
    BT709(0.2126, 0.0722),
    BT2020(0.2627, 0.0593),
  }

  enum class Transfer { SDR, PQ, HLG }

  data class PixelSpec(
    val matrix: Matrix,
    val fullRange: Boolean,
    val transfer: Transfer,
    val bt2020Primaries: Boolean,
  )

  class YuvPlane(val buffer: ByteBuffer, val offset: Int, val rowStride: Int, val pixelStride: Int)

  /** A 4:2:0 frame. [highBitDepth] means 16-bit little-endian samples with the value in the top 10 bits (P010). */
  class YuvImage(
    val y: YuvPlane,
    val u: YuvPlane,
    val v: YuvPlane,
    val width: Int,
    val height: Int,
    val cropLeft: Int,
    val cropTop: Int,
    val cropWidth: Int,
    val cropHeight: Int,
    val highBitDepth: Boolean,
  )

  // mediaformat values, kept here so the jvm tests do not need android.jar constants.
  private const val STANDARD_BT709 = 1
  private const val STANDARD_BT601_PAL = 2
  private const val STANDARD_BT601_NTSC = 4
  private const val STANDARD_BT2020 = 6
  private const val TRANSFER_SDR = 3
  private const val TRANSFER_ST2084 = 6
  private const val TRANSFER_HLG = 7
  private const val RANGE_FULL = 1
  private const val RANGE_LIMITED = 2

  /** MediaFormat colour standard for ISO/IEC 23091-2 matrix and primaries codes. */
  fun formatStandard(matrix: Int, primaries: Int): Int? = when {
    matrix == 9 || matrix == 10 || primaries == 9 -> STANDARD_BT2020
    matrix == 1 || primaries == 1 -> STANDARD_BT709
    matrix == 5 || primaries == 5 -> STANDARD_BT601_PAL
    matrix == 6 || primaries == 6 -> STANDARD_BT601_NTSC
    else -> null
  }

  fun formatTransfer(transfer: Int): Int? = when (transfer) {
    16 -> TRANSFER_ST2084
    18 -> TRANSFER_HLG
    1, 6, 13, 14, 15 -> TRANSFER_SDR
    else -> null
  }

  /** Matroska range: 1 broadcast (limited), 2 full; 0 unknown. */
  fun formatRange(range: Int): Int? = when (range) {
    1 -> RANGE_LIMITED
    2 -> RANGE_FULL
    else -> null
  }

  /**
   * Picks the conversion for a decoded frame. The decoder's output format wins,
   * because it reflects the bitstream's vui with the container tags filled in,
   * then the container tags, then a guess from the size.
   */
  fun resolve(
    track: KeyframeTrack,
    outputStandard: Int?,
    outputTransfer: Int?,
    outputRange: Int?,
    platformToneMapped: Boolean,
  ): PixelSpec {
    val standard = outputStandard?.takeIf { it != 0 } ?: formatStandard(track.matrix, track.primaries)
    val transfer = when {
      platformToneMapped -> Transfer.SDR
      outputTransfer == TRANSFER_ST2084 -> Transfer.PQ
      outputTransfer == TRANSFER_HLG -> Transfer.HLG
      outputTransfer != null && outputTransfer != 0 -> Transfer.SDR
      track.transfer == 16 -> Transfer.PQ
      track.transfer == 18 -> Transfer.HLG
      else -> Transfer.SDR
    }
    val matrix = when (standard) {
      STANDARD_BT2020 -> Matrix.BT2020
      STANDARD_BT709 -> Matrix.BT709
      STANDARD_BT601_PAL, STANDARD_BT601_NTSC, 3, 5 -> Matrix.BT601
      else -> when {
        transfer != Transfer.SDR || track.isHDR -> Matrix.BT2020
        track.pixelHeight >= 720 || track.pixelWidth >= 1280 -> Matrix.BT709
        else -> Matrix.BT601
      }
    }
    val range = outputRange?.takeIf { it != 0 } ?: formatRange(track.range)
    return PixelSpec(
      matrix = matrix,
      fullRange = range == RANGE_FULL,
      transfer = transfer,
      bt2020Primaries = matrix == Matrix.BT2020,
    )
  }

  /** Output size: at most [maxWidth] wide, in display aspect, even on both sides. */
  fun targetSize(displayWidth: Int, displayHeight: Int, frameWidth: Int, frameHeight: Int, maxWidth: Int): Pair<Int, Int> {
    val aspect = if (displayWidth > 0 && displayHeight > 0) {
      displayWidth.toDouble() / displayHeight
    } else {
      max(1, frameWidth).toDouble() / max(1, frameHeight)
    }
    // the natural width comes from the frame height, so display sizes given as a ratio (16x9) still work.
    val natural = (max(1, frameHeight) * aspect).roundToInt()
    val width = max(2, (min(max(2, maxWidth), natural) / 2) * 2)
    val height = max(2, (((width / aspect).roundToInt() + 1) / 2) * 2)
    return width to height
  }

  /** Describes a raw MediaCodec output buffer for I420 (19), NV12 (21) or P010 (54), or null for other layouts. */
  fun rawImage(
    buffer: ByteBuffer,
    colorFormat: Int,
    width: Int,
    height: Int,
    stride: Int?,
    sliceHeight: Int?,
    cropLeft: Int?,
    cropTop: Int?,
    cropRight: Int?,
    cropBottom: Int?,
  ): YuvImage? {
    if (width <= 0 || height <= 0) return null
    val base = buffer.position()
    val left = cropLeft ?: 0
    val top = cropTop ?: 0
    val cw = if (cropRight != null) cropRight - left + 1 else width - left
    val ch = if (cropBottom != null) cropBottom - top + 1 else height - top
    if (cw <= 0 || ch <= 0) return null
    val rows = max(height, sliceHeight ?: 0)
    return when (colorFormat) {
      19 -> {
        val s = max(width, stride ?: 0)
        val uOffset = base + s * rows
        val vOffset = uOffset + (s / 2) * (rows / 2)
        YuvImage(
          YuvPlane(buffer, base, s, 1), YuvPlane(buffer, uOffset, s / 2, 1), YuvPlane(buffer, vOffset, s / 2, 1),
          width, height, left, top, cw, ch, highBitDepth = false,
        )
      }
      21 -> {
        val s = max(width, stride ?: 0)
        val uOffset = base + s * rows
        YuvImage(
          YuvPlane(buffer, base, s, 1), YuvPlane(buffer, uOffset, s, 2), YuvPlane(buffer, uOffset + 1, s, 2),
          width, height, left, top, cw, ch, highBitDepth = false,
        )
      }
      54 -> {
        val s = max(width * 2, stride ?: 0)
        val uOffset = base + s * rows
        YuvImage(
          YuvPlane(buffer, base, s, 2), YuvPlane(buffer, uOffset, s, 4), YuvPlane(buffer, uOffset + 2, s, 4),
          width, height, left, top, cw, ch, highBitDepth = true,
        )
      }
      else -> null
    }
  }

  /**
   * Converts the crop of [image] to [dstWidth] x [dstHeight] ARGB pixels. Each
   * output pixel averages up to 4x4 source samples, so a 4K frame shrinks
   * without aliasing and without a full-size intermediate. Null when the
   * planes are smaller than their strides claim.
   */
  fun toArgb(image: YuvImage, spec: PixelSpec, dstWidth: Int, dstHeight: Int): IntArray? {
    if (dstWidth <= 0 || dstHeight <= 0 || image.cropWidth <= 0 || image.cropHeight <= 0) return null
    if (image.cropLeft < 0 || image.cropTop < 0) return null
    if (image.cropLeft + image.cropWidth > image.width || image.cropTop + image.cropHeight > image.height) return null
    val bytes = if (image.highBitDepth) 2 else 1
    val chromaWidth = (image.width + 1) / 2
    val chromaHeight = (image.height + 1) / 2
    if (!fits(image.y, image.width, image.height, bytes) ||
      !fits(image.u, chromaWidth, chromaHeight, bytes) ||
      !fits(image.v, chromaWidth, chromaHeight, bytes)
    ) {
      return null
    }
    val scale = if (image.highBitDepth) 4.0 else 1.0
    val maxCode = if (image.highBitDepth) 1023.0 else 255.0
    val yOffset = if (spec.fullRange) 0.0 else 16.0 * scale
    val yScale = if (spec.fullRange) maxCode else 219.0 * scale
    val cOffset = 128.0 * scale
    val cScale = if (spec.fullRange) maxCode else 224.0 * scale

    val stepX = image.cropWidth.toDouble() / dstWidth
    val stepY = image.cropHeight.toDouble() / dstHeight
    val tapsX = ceil(stepX).toInt().coerceIn(1, 4)
    val tapsY = ceil(stepY).toInt().coerceIn(1, 4)
    val taps = (tapsX * tapsY).toDouble()
    val maxX = image.cropLeft + image.cropWidth - 1
    val maxY = image.cropTop + image.cropHeight - 1
    val xs = IntArray(dstWidth * tapsX) { i ->
      val dx = i / tapsX
      val t = i % tapsX
      (image.cropLeft + ((dx + (t + 0.5) / tapsX) * stepX).toInt()).coerceAtMost(maxX)
    }
    val out = IntArray(dstWidth * dstHeight)
    val rgb = DoubleArray(3)
    for (dy in 0 until dstHeight) {
      for (dx in 0 until dstWidth) {
        var sumY = 0
        var sumU = 0
        var sumV = 0
        for (ty in 0 until tapsY) {
          val sy = (image.cropTop + ((dy + (ty + 0.5) / tapsY) * stepY).toInt()).coerceAtMost(maxY)
          for (tx in 0 until tapsX) {
            val sx = xs[dx * tapsX + tx]
            sumY += sample(image.y, sx, sy, image.highBitDepth)
            sumU += sample(image.u, sx / 2, sy / 2, image.highBitDepth)
            sumV += sample(image.v, sx / 2, sy / 2, image.highBitDepth)
          }
        }
        val luma = (sumY / taps - yOffset) / yScale
        val cb = (sumU / taps - cOffset) / cScale
        val cr = (sumV / taps - cOffset) / cScale
        yuvToRgb(luma, cb, cr, spec.matrix, rgb)
        out[dy * dstWidth + dx] = encode(rgb, spec)
      }
    }
    return out
  }

  /** Non-linear Y'CbCr (Y' in 0..1, Cb and Cr in -0.5..0.5) to non-linear R'G'B'. */
  fun yuvToRgb(y: Double, cb: Double, cr: Double, matrix: Matrix, out: DoubleArray) {
    val kr = matrix.kr
    val kb = matrix.kb
    val kg = 1.0 - kr - kb
    val r = y + 2.0 * (1.0 - kr) * cr
    val b = y + 2.0 * (1.0 - kb) * cb
    out[0] = r
    out[1] = (y - kr * r - kb * b) / kg
    out[2] = b
  }

  /** Packs non-linear R'G'B' into an opaque sRGB pixel, tone-mapping and gamut-mapping as [spec] needs. */
  fun encode(rgb: DoubleArray, spec: PixelSpec): Int {
    var r = rgb[0].coerceIn(0.0, 1.0)
    var g = rgb[1].coerceIn(0.0, 1.0)
    var b = rgb[2].coerceIn(0.0, 1.0)
    when (spec.transfer) {
      Transfer.SDR -> if (spec.bt2020Primaries) {
        // sdr bt.2020 (rare): fix the gamut in linear light, keep the video gamma.
        val lr = r.pow(2.4)
        val lg = g.pow(2.4)
        val lb = b.pow(2.4)
        r = gamut(lr, lg, lb, 0).coerceIn(0.0, 1.0).pow(1 / 2.4)
        g = gamut(lr, lg, lb, 1).coerceIn(0.0, 1.0).pow(1 / 2.4)
        b = gamut(lr, lg, lb, 2).coerceIn(0.0, 1.0).pow(1 / 2.4)
      }
      Transfer.PQ, Transfer.HLG -> {
        // linear light relative to sdr reference white (203 nits = 1.0).
        var lr: Double
        var lg: Double
        var lb: Double
        if (spec.transfer == Transfer.PQ) {
          lr = pqToNits(r) / REFERENCE_WHITE_NITS
          lg = pqToNits(g) / REFERENCE_WHITE_NITS
          lb = pqToNits(b) / REFERENCE_WHITE_NITS
        } else {
          val sr = hlgToScene(r)
          val sg = hlgToScene(g)
          val sb = hlgToScene(b)
          // bt.2100 ootf for a 1000-nit display: gamma 1.2 on scene luminance.
          val ys = 0.2627 * sr + 0.6780 * sg + 0.0593 * sb
          val gain = if (ys > 0.0) HLG_PEAK_NITS * ys.pow(0.2) / REFERENCE_WHITE_NITS else 0.0
          lr = sr * gain
          lg = sg * gain
          lb = sb * gain
        }
        // compress by the brightest channel, so hues stay put while highlights roll off.
        val peak = max(lr, max(lg, lb))
        if (peak > 0.0) {
          val ratio = toneMap(peak) / peak
          lr *= ratio
          lg *= ratio
          lb *= ratio
        }
        r = srgbEncode(gamut(lr, lg, lb, 0))
        g = srgbEncode(gamut(lr, lg, lb, 1))
        b = srgbEncode(gamut(lr, lg, lb, 2))
      }
    }
    return (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
  }

  private const val REFERENCE_WHITE_NITS = 203.0
  private const val HLG_PEAK_NITS = 1000.0
  // the track has no mastering metadata here, so assume the common 1000-nit grade.
  private const val ASSUMED_PEAK = 1000.0 / REFERENCE_WHITE_NITS
  private const val KNEE = 0.5

  /**
   * Maps linear light (1.0 = sdr white) to 0..1. Below [KNEE] it is unchanged,
   * so shadows and mid-tones match an sdr grade; above it an extended Reinhard
   * curve rolls highlights off and reaches 1.0 at the assumed 1000-nit peak.
   */
  fun toneMap(x: Double): Double {
    if (x <= KNEE) return x
    val span = 1.0 - KNEE
    val u = (x - KNEE) / span
    val limit = (ASSUMED_PEAK - KNEE) / span
    val curved = u * (1.0 + u / (limit * limit)) / (1.0 + u)
    return min(1.0, KNEE + span * curved)
  }

  /** SMPTE ST 2084 EOTF: signal 0..1 to nits. */
  fun pqToNits(signal: Double): Double {
    val e = signal.coerceIn(0.0, 1.0).pow(1.0 / 78.84375)
    val num = max(e - 0.8359375, 0.0)
    val den = 18.8515625 - 18.6875 * e
    return 10_000.0 * (num / den).pow(1.0 / 0.1593017578125)
  }

  /** BT.2100 HLG inverse OETF: signal 0..1 to scene light 0..1. */
  fun hlgToScene(signal: Double): Double {
    val e = signal.coerceIn(0.0, 1.0)
    return if (e <= 0.5) e * e / 3.0 else (exp((e - 0.55991073) / 0.17883277) + 0.28466892) / 12.0
  }

  fun srgbEncode(linear: Double): Double {
    val v = linear.coerceIn(0.0, 1.0)
    return if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1.0 / 2.4) - 0.055
  }

  /** One output channel of linear BT.2020 to linear BT.709 (BT.2087). */
  private fun gamut(r: Double, g: Double, b: Double, channel: Int): Double = when (channel) {
    0 -> 1.6605 * r - 0.5876 * g - 0.0728 * b
    1 -> -0.1246 * r + 1.1329 * g - 0.0083 * b
    else -> -0.0182 * r - 0.1006 * g + 1.1187 * b
  }

  private fun channel(v: Double): Int = (v.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()

  private fun sample(plane: YuvPlane, x: Int, y: Int, wide: Boolean): Int {
    val index = plane.offset + y * plane.rowStride + x * plane.pixelStride
    if (!wide) return plane.buffer.get(index).toInt() and 0xFF
    val lo = plane.buffer.get(index).toInt() and 0xFF
    val hi = plane.buffer.get(index + 1).toInt() and 0xFF
    return ((hi shl 8) or lo) ushr 6
  }

  private fun fits(plane: YuvPlane, width: Int, height: Int, bytes: Int): Boolean {
    if (plane.offset < 0 || plane.rowStride <= 0 || plane.pixelStride <= 0) return false
    val last = plane.offset.toLong() + (height - 1).toLong() * plane.rowStride +
      (width - 1).toLong() * plane.pixelStride + bytes - 1
    return last < plane.buffer.limit()
  }
}
