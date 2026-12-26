package app.navigator.ui.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import app.navigator.core.LogoTile
import app.navigator.core.WordmarkBounds
import app.navigator.ui.live.toColor
import app.navigator.ui.player.components.PlayerColors
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class LiveLightTest {
  @Test
  fun `the first frame stays covered by a dim shade of the guide color`() {
    val backdrop = liveLoadingBackdrop(Color(100, 50, 25))
    assertEquals(Color(40, 20, 10), backdrop)
    assertEquals(backdrop, backdrop.compositeOver(Color.White))
  }

  @Test
  fun `the channel and loading time stay readable from the dim top to the bottom glow`() {
    val brands = listOf(LogoTile.RGB(200, 0, 0), LogoTile.RGB(0, 160, 208), LogoTile.RGB(255, 210, 0), LogoTile.RGB(0, 160, 60))
    val tints = brands.map { brand ->
      val tile = LogoTile(LogoTile.Route.redrawn, brand, width = 60, height = 30, ink = WordmarkBounds.full)
      requireNotNull(tile.guideTint(dark = true)).toColor()
    } + Color(0.15f, 0.15f, 0.15f)
    for (tint in tints) {
      for (step in 0..10) {
        val background = tint.copy(alpha = step / 10f).compositeOver(liveLoadingBackdrop(tint))
        for (ink in listOf(PlayerColors.metadata, PlayerColors.time, Color.White.copy(alpha = 0.6f))) {
          val contrast = (ink.compositeOver(background).luminance() + 0.05f) / (background.luminance() + 0.05f)
          assertTrue(contrast >= 4.5f, "Contrast $contrast on $background")
        }
      }
    }
  }
}
