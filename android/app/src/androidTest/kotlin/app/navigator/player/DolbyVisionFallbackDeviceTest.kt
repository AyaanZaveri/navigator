package app.navigator.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Asks Media3's real video renderer, with this device's decoders, whether it
 * takes a Dolby Vision track. Runs only on a device that cannot show profile 7
 * (an emulator or a Pixel), which is the case the fallback is for.
 */
@RunWith(AndroidJUnit4::class)
class DolbyVisionFallbackDeviceTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val renderer = MediaCodecVideoRenderer.Builder(context).setMediaCodecSelector(MediaCodecSelector.DEFAULT).build()

  @Before
  fun deviceWithoutProfile7() {
    assumeFalse(DolbyVisionFallback.deviceShowsProfile7(context))
  }

  // 1080p keeps the check inside what emulator decoders accept.
  private fun dolbyVision(codecs: String) = Format.Builder()
    .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
    .setCodecs(codecs)
    .setWidth(1920)
    .setHeight(1080)
    .build()

  private fun support(format: Format) = RendererCapabilities.getFormatSupport(renderer.supportsFormat(format))

  // an emulator's hevc decoder lists only 8-bit main, so 10-bit tracks come
  // back as "exceeds capabilities": a decoder exists, and media3 still tries it.
  private fun hasDecoder(format: Format) = support(format) in setOf(C.FORMAT_HANDLED, C.FORMAT_EXCEEDS_CAPABILITIES)

  @Test
  fun profile7HadNoDecoderAndNowPlaysAsHevc() {
    val profile7 = dolbyVision("dvhe.07.06")
    assertEquals(C.FORMAT_UNSUPPORTED_SUBTYPE, support(profile7))
    assertTrue(hasDecoder(DolbyVisionFallback.rewrite(profile7, deviceShowsProfile7 = false)))
  }

  @Test
  fun profile8AlreadyPlaysWithoutTheFallback() {
    val profile8 = dolbyVision("dvhe.08.06")
    assertEquals(profile8, DolbyVisionFallback.rewrite(profile8, deviceShowsProfile7 = false))
    assertTrue(hasDecoder(profile8))
  }
}
