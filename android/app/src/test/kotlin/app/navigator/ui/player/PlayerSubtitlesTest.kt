package app.navigator.ui.player

import androidx.annotation.OptIn
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

@OptIn(UnstableApi::class)
class PlayerSubtitlesTest {
  @Test
  fun `simultaneous text cues retain their order and line breaks`() {
    val first = Cue.Builder().setText("First line\nSecond line").setWindowColor(0xFF000000.toInt()).build()
    val blank = Cue.Builder().setText(" ").build()
    val second = Cue.Builder().setText("Another speaker").build()
    assertEquals("First line\nSecond line\nAnother speaker", plainSubtitleText(listOf(first, blank, second)))
  }

  @Test
  fun `empty cue groups clear subtitle text`() {
    assertEquals("", plainSubtitleText(emptyList()))
  }
}
