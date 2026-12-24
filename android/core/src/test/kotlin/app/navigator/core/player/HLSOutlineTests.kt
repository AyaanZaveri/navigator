package app.navigator.core.player

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class HLSOutlineTests {
  private val base = "https://tv.test/live/1.m3u8?token=a"

  @Test
  fun `the largest version wins`() {
    val outline = assertNotNull(
      HLSOutline(
        """
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS="avc1.4d401f,mp4a.40.2",RESOLUTION=640x360,FRAME-RATE=30.000
        low/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=6000000,CODECS="avc1.640028,mp4a.40.2",RESOLUTION=1920x1080,FRAME-RATE=59.940
        /high/index.m3u8
        """.trimIndent(),
        at = base,
      ),
    )
    val best = assertNotNull(outline.best)
    assertEquals("https://tv.test/high/index.m3u8", best.url)
    assertEquals(1920, best.width)
    assertEquals(1080, best.height)
    assertEquals(59.94, best.frameRate)
    assertNull(outline.segment)
  }

  @Test
  fun `a plain playlist gives its newest segment`() {
    val outline = assertNotNull(HLSOutline("#EXTM3U\r\n#EXTINF:8.0,\r\n/hls/1.ts\r\n#EXTINF:8.0,\r\n/hls/2.ts?k=1\r\n", at = base))
    assertNull(outline.best)
    assertEquals("https://tv.test/hls/2.ts?k=1", outline.segment)
  }

  @Test
  fun `a segment that needs more is no use`() {
    for (tag in listOf("#EXT-X-MAP:URI=\"init.mp4\"", "#EXT-X-KEY:METHOD=AES-128,URI=\"key\"")) {
      val outline = HLSOutline("#EXTM3U\n$tag\n#EXTINF:4,\n1.m4s", at = base)
      assertNotNull(outline)
      assertNull(outline.segment)
    }
    assertNotNull(HLSOutline("#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:4,\n1.ts", at = base)?.segment)
    assertNull(HLSOutline("<html></html>", at = base))
  }
}
