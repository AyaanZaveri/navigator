package app.navigator.ui.live

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import app.navigator.core.LogoTile
import app.navigator.core.WordmarkBounds
import app.navigator.ui.theme.Palette
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class LiveGuideColorTest {
  private val palettes = listOf(Palette.light, Palette.dark)
  private val brands = listOf(LogoTile.RGB(255, 0, 0), LogoTile.RGB(0, 255, 0), LogoTile.RGB(0, 0, 255), LogoTile.RGB(255, 230, 0))

  private fun tint(brand: LogoTile.RGB, dark: Boolean): LiveLogoTile.Tint {
    val tile = LogoTile(LogoTile.Route.redrawn, brand, width = 60, height = 30, ink = WordmarkBounds.full)
    return LiveLogoTile.Tint(requireNotNull(tile.guideTint(dark)).toColor(), requireNotNull(tile.guideTint(dark, aired = true)).toColor())
  }

  @Test
  fun `the program on now has the whole color and the rest of the row about half`() {
    for (palette in palettes) {
      val tint = tint(brands.first(), palette.isDark)
      assertEquals(tint.color, guideColor(palette, tint, lit = true, aired = false))
      assertEquals(tint.aired, guideColor(palette, tint, lit = true, aired = true))
      assertNotEquals(tint.color, guideColor(palette, tint, lit = false, aired = false))
      // a channel without a color is gray, and its part that has aired stands apart.
      assertEquals(palette.muted, guideColor(palette, null, lit = true, aired = false))
      assertNotEquals(palette.muted, guideColor(palette, null, lit = true, aired = true))
    }
  }

  @Test
  fun `a row starts gray as its logo arrives`() {
    for (palette in palettes) {
      val tint = tint(brands.first(), palette.isDark)
      for (lit in listOf(true, false)) {
        for (aired in listOf(true, false)) {
          assertEquals(guideColor(palette, null, lit, aired), guideColor(palette, tint, lit, aired, reveal = 0f))
        }
      }
    }
  }

  @Test
  fun `the words stay legible on every cell throughout the reveal`() {
    for (palette in palettes) {
      // the name and the time of what is on now.
      val name = palette.foreground.copy(alpha = 0.72f)
      for (tint in brands.map { tint(it, palette.isDark) } + null) {
        for (step in 0..20) {
          for (aired in listOf(true, false)) {
            val on = guideColor(palette, tint, lit = true, aired = aired, reveal = step / 20f)
            val later = guideColor(palette, tint, lit = false, aired = aired, reveal = step / 20f)
            for ((ink, fill) in listOf(name to on, palette.foreground to on, name to later, palette.mutedForeground to later)) {
              val ratio = contrast(ink, fill)
              assertTrue(ratio >= 4.5f, "Contrast $ratio, dark ${palette.isDark}, tint ${tint?.color}, step $step, aired $aired")
            }
          }
        }
      }
    }
  }

  private fun contrast(ink: Color, fill: Color): Float {
    val a = ink.compositeOver(fill).luminance()
    val b = fill.luminance()
    return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
  }
}
