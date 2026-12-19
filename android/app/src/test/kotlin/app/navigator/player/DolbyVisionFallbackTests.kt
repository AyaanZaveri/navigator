package app.navigator.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import org.junit.jupiter.api.Test

class DolbyVisionFallbackTests {
  private fun dolbyVision(codecs: String) =
    Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs(codecs).setWidth(3840).setHeight(2160).build()

  @Test
  fun `profile 7 plays as hevc on a device without it`() {
    val format = DolbyVisionFallback.rewrite(dolbyVision("dvhe.07.06"), deviceShowsProfile7 = false)
    assertEquals(MimeTypes.VIDEO_H265, format.sampleMimeType)
    assertNull(format.codecs)
    assertEquals(3840, format.width)
  }

  @Test
  fun `profile 7 stays dolby vision on a device that shows it`() {
    val format = dolbyVision("dvhe.07.06")
    assertSame(format, DolbyVisionFallback.rewrite(format, deviceShowsProfile7 = true))
  }

  @Test
  fun `other profiles and codecs are left to media3`() {
    for (format in listOf(
      dolbyVision("dvhe.08.06"),
      dolbyVision("dvhe.05.06"),
      dolbyVision("dvav.09.05"),
      Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs("hvc1.2.4.L153").build(),
    )) {
      assertSame(format, DolbyVisionFallback.rewrite(format, deviceShowsProfile7 = false))
    }
  }

  @Test
  fun `profile reads the codecs string`() {
    assertEquals(7, DolbyVisionFallback.profile(dolbyVision("dvhe.07.06")))
    assertEquals(8, DolbyVisionFallback.profile(dolbyVision("dvh1.08.07")))
    assertNull(DolbyVisionFallback.profile(dolbyVision("dvhe")))
  }

  @Test
  fun `the factory rewrites video tracks only and passes setters on`() {
    val delegate = FakeExtractorsFactory()
    val factory = DolbyVisionFallback.extractorsFactory(delegate) { false }
    factory.setSubtitleParserFactory(DefaultSubtitleParserFactory())
    assertEquals(1, delegate.parserFactoriesSet)

    val output = RecordingOutput()
    factory.createExtractors().single().init(output)
    assertEquals(MimeTypes.VIDEO_H265, output.formats[C.TRACK_TYPE_VIDEO]?.sampleMimeType)
    assertEquals(MimeTypes.AUDIO_TRUEHD, output.formats[C.TRACK_TYPE_AUDIO]?.sampleMimeType)
  }

  private inner class FakeExtractorsFactory : ExtractorsFactory {
    var parserFactoriesSet = 0

    override fun setSubtitleParserFactory(subtitleParserFactory: androidx.media3.extractor.text.SubtitleParser.Factory): ExtractorsFactory =
      apply { parserFactoriesSet++ }

    override fun createExtractors(): Array<Extractor> = arrayOf(object : Extractor {
      override fun sniff(input: ExtractorInput) = true
      override fun init(output: ExtractorOutput) {
        output.track(0, C.TRACK_TYPE_VIDEO).format(dolbyVision("dvhe.07.06"))
        output.track(1, C.TRACK_TYPE_AUDIO).format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_TRUEHD).build())
        output.endTracks()
      }
      override fun read(input: ExtractorInput, seekPosition: PositionHolder) = Extractor.RESULT_END_OF_INPUT
      override fun seek(position: Long, timeUs: Long) = Unit
      override fun release() = Unit
    })
  }

  private class RecordingOutput : ExtractorOutput {
    val formats = HashMap<Int, Format>()

    override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
      override fun format(format: Format) {
        formats[type] = format
      }
      override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) = 0
      override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = Unit
      override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) = Unit
    }

    override fun endTracks() = Unit
    override fun seekMap(seekMap: SeekMap) = Unit
  }
}
