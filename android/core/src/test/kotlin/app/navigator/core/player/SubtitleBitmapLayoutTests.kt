package app.navigator.core.player

import app.navigator.core.Rect
import app.navigator.core.Size
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

/** Ported from `bitmapCuesSitInThePicture` in `PlayerPresentationTests.swift`. */
class SubtitleBitmapLayoutTests {
  @Test
  fun `bitmap cues sit in the picture`() {
    // a 16:9 picture letterboxed in a 4:3 view.
    val picture = SubtitleBitmapLayout.pictureRect(Rect(0.0, 0.0, 1200.0, 900.0), Size(1920.0, 1080.0), fill = false)
    assertEquals(Rect(0.0, 112.5, 1200.0, 675.0), picture)
    val filled = SubtitleBitmapLayout.pictureRect(Rect(0.0, 0.0, 1200.0, 900.0), Size(1920.0, 1080.0), fill = true)
    assertEquals(900.0, filled.height)
    assertEquals(1600.0, filled.width)

    // a cue in the bottom tenth of a canvas the size of the video.
    val cue = SubtitleBitmapLayout.frame(
      position = Rect(0.25, 0.9, 0.5, 0.1),
      canvasSize = Size(1920.0, 1080.0),
      codedSize = Size(1920.0, 1080.0),
      picture = picture,
    )
    assertEquals(300.0, cue.minX)
    assertEquals(112.5 + 607.5, cue.minY, 1e-9)
    assertEquals(600.0, cue.width)
    assertEquals(67.5, cue.height, 1e-9)

    // a 1080p canvas over a cropped 1920x800 encode overhangs the picture.
    val cropped = SubtitleBitmapLayout.frame(
      position = Rect(0.0, 0.0, 1.0, 1.0),
      canvasSize = Size(1920.0, 1080.0),
      codedSize = Size(1920.0, 800.0),
      picture = Rect(0.0, 0.0, 960.0, 400.0),
    )
    assertEquals(540.0, cropped.height)
    assertEquals(-70.0, cropped.minY)
  }
}
