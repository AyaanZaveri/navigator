package app.navigator.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo.CodecProfileLevel
import android.net.Uri
import android.view.Display
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput

/**
 * Plays Dolby Vision profile 7 (UHD Blu-ray remuxes) from its HDR10 base
 * layer on a device that cannot show profile 7.
 *
 * Media3 1.9 already falls back to the HEVC decoder for profiles 4 and 8, but
 * not for 7, so on a phone without a profile 7 decoder (every Pixel) the video
 * track had no decoder and the file did not play. A Blu-ray profile 7 base
 * layer is plain HEVC Main 10 HDR10, and HEVC decoders skip the enhancement
 * layer and RPU NAL units (types 62 and 63). So this marks the track as HEVC
 * before a renderer sees it. The picture is HDR10, not Dolby Vision.
 *
 * Profile 5 has no base layer another decoder can show, so it is left alone
 * and still fails as unsupported video (see [ExoPlayerEngine]).
 */
internal object DolbyVisionFallback {
  /** The Dolby Vision profile in a `dvhe.07.06` codecs string, or null. */
  fun profile(format: Format): Int? {
    if (format.sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION) return null
    val parts = format.codecs?.split('.') ?: return null
    if (parts.size < 2 || parts[0] !in setOf("dvhe", "dvh1")) return null
    return parts[1].toIntOrNull()
  }

  /**
   * [format] as plain HEVC when it is profile 7 and the device cannot show
   * that profile, else [format] unchanged.
   */
  fun rewrite(format: Format, deviceShowsProfile7: Boolean): Format {
    if (deviceShowsProfile7 || profile(format) != 7) return format
    // the codecs string names the dolby vision profile, which an hevc decoder
    // does not list, so drop it: an unknown profile counts as supported.
    return format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs(null).build()
  }

  /**
   * True when the screen shows Dolby Vision and a decoder lists profile 7, the
   * same two things Media3 checks before it keeps a Dolby Vision decoder.
   */
  fun deviceShowsProfile7(context: Context): Boolean {
    val decoders = runCatching {
      MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
    }.getOrDefault(emptyList())
    val decodes = decoders.any { decoder ->
      decoder.capabilities?.profileLevels.orEmpty().any { it.profile == CodecProfileLevel.DolbyVisionProfileDvheDtb }
    }
    return decodes && displayShowsDolbyVision(context)
  }

  @Suppress("DEPRECATION") // Display.Mode.getSupportedHdrTypes is api 34+.
  private fun displayShowsDolbyVision(context: Context): Boolean {
    val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
    if (!display.isHdr) return false
    return display.hdrCapabilities?.supportedHdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
  }

  /** [delegate]'s extractors, with each video format passed through [rewrite]. */
  fun extractorsFactory(delegate: ExtractorsFactory, deviceShowsProfile7: () -> Boolean): ExtractorsFactory =
    RewritingExtractorsFactory(delegate) { format -> rewrite(format, deviceShowsProfile7()) }
}

// the setters reach the delegate, so subtitle parsing during extraction (the
// media3 default) keeps working.
private class RewritingExtractorsFactory(
  private val delegate: ExtractorsFactory,
  private val rewrite: (Format) -> Format,
) : ExtractorsFactory {
  @Deprecated("Deprecated in Media3")
  @Suppress("DEPRECATION")
  override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory =
    apply { delegate.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled) }

  override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory =
    apply { delegate.setSubtitleParserFactory(subtitleParserFactory) }

  override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory =
    apply { delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies) }

  override fun createExtractors(): Array<Extractor> = delegate.createExtractors().map(::wrap).toTypedArray()

  override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
    delegate.createExtractors(uri, responseHeaders).map(::wrap).toTypedArray()

  private fun wrap(extractor: Extractor): Extractor = object : ForwardingExtractor(extractor) {
    override fun init(output: ExtractorOutput) = super.init(object : ForwardingExtractorOutput(output) {
      override fun track(id: Int, type: Int): TrackOutput {
        val track = super.track(id, type)
        if (type != C.TRACK_TYPE_VIDEO) return track
        return object : ForwardingTrackOutput(track) {
          override fun format(format: Format) = super.format(rewrite(format))
        }
      }
    })
  }
}
