package app.navigator.ui.live

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.navigator.core.LiveGuideBlock
import app.navigator.core.LiveProgram
import app.navigator.core.LogoTile
import app.navigator.core.WordmarkBounds
import app.navigator.ui.theme.Palette
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class LiveGuideColorTest {
  private val start = Instant.EPOCH
  private val end = start.plusSeconds(1800)
  private val program = LiveProgram("1", "channel", "News", start = start, end = end)
  private val block = LiveGuideBlock("1", LiveGuideBlock.Content.Program(program), start, end)

  @Test
  fun `only the cell on now reads the logo and only a color reads its fade`() {
    val palette = Palette.dark
    val unused = { error("Unexpected logo read") }
    assertEquals(palette.muted, block.programColor(false, palette, unused, unused))
    assertEquals(palette.muted, block.copy(content = LiveGuideBlock.Content.Loading).programColor(true, palette, unused, unused))
    // a channel without a schedule is still on now.
    val unknown = block.copy(content = LiveGuideBlock.Content.Unknown)
    assertEquals(Color.Red, unknown.programColor(true, palette, { Color.Red }, { 1f }))
    assertEquals(palette.muted, unknown.programColor(false, palette, unused, unused))
    assertEquals(palette.muted, block.programColor(true, palette, { null }, unused))
  }

  @Test
  fun `the channel name stays legible on both sides of the aired edge throughout the reveal`() {
    val brands = listOf(LogoTile.RGB(255, 0, 0), LogoTile.RGB(0, 255, 0), LogoTile.RGB(0, 0, 255), LogoTile.RGB(255, 230, 0))
    for (palette in listOf(Palette.light, Palette.dark)) {
      for (brand in brands) {
        val tile = LogoTile(LogoTile.Route.redrawn, brand, width = 60, height = 30, ink = WordmarkBounds.full)
        val tint = requireNotNull(tile.guideTint(palette.isDark)).toColor()
        for (step in 0..20) {
          val fill = block.programColor(true, palette, { tint }, { step / 20f })
          if (step == 0) assertEquals(palette.muted, fill)
          if (step == 20) assertEquals(tint, fill)
          for (alpha in listOf(0f, AIRED_ALPHA)) {
            val ratio = contrast(palette.mutedForeground, fill, palette.foreground.copy(alpha = alpha))
            assertTrue(ratio >= 4.5f, "Contrast $ratio for $brand, dark ${palette.isDark}, step $step, overlay $alpha")
          }
        }
      }
    }
  }

  // The aired overlay covers the text and the fill.
  private fun contrast(text: Color, fill: Color, overlay: Color): Float {
    fun blend(ink: Float, base: Float) = ink * overlay.alpha + base * (1f - overlay.alpha)
    fun light(base: Color) =
      Color(blend(overlay.red, base.red), blend(overlay.green, base.green), blend(overlay.blue, base.blue)).luminance()
    val a = light(text)
    val b = light(fill)
    return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
  }
}
