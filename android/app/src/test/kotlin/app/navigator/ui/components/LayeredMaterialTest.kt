package app.navigator.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.FixedPalette
import app.navigator.ui.theme.Palette
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LayeredMaterialTest {
  @Test
  fun `the light time strip keeps muted labels readable over black logos`() {
    val palette = Palette.light
    val frost = HeaderFrost.of(palette.isDark, HeaderEdge.pinned)
    val strip = palette.background.copy(alpha = frost.controlsAlpha).compositeOver(Color.Black)
    assertTrue(contrast(palette.mutedForeground, strip) >= 4.5f)
    assertTrue(frost.controlsAlpha < 1f)
  }

  @Test
  fun `light headers share a tighter blur and only pinned controls get extra cover`() {
    val hard = HeaderFrost.of(false, HeaderEdge.hard)
    val pinned = HeaderFrost.of(false, HeaderEdge.pinned)
    assertEquals(hard.radius, pinned.radius)
    assertTrue(hard.radius > 0.dp && hard.radius < HeaderFrost.dark.radius)
    assertTrue(pinned.controlsAlpha > hard.controlsAlpha)
    for (edge in HeaderEdge.entries) {
      assertEquals(HeaderFrost.dark, HeaderFrost.of(true, edge))
    }
  }

  @Test
  fun `the white Navigator mark stays legible over bright artwork`() {
    // Solid white is the brightest possible backdrop, even after blur.
    val tint = FixedPalette.detailControlTint
    fun overWhite(channel: Float) = channel * tint.alpha + (1f - tint.alpha)
    val pill = Color(overWhite(tint.red), overWhite(tint.green), overWhite(tint.blue))
    assertTrue(contrast(Color.White, pill) >= 4.5f)
  }

  @Test
  fun `sheet text keeps its contrast over any page color`() {
    for (palette in listOf(Palette.light, Palette.dark)) {
      val inks = mapOf(
        "foreground" to palette.foreground,
        "muted" to palette.glassMutedForeground,
        "destructive" to palette.glassDestructive,
      )
      for (page in pages) {
        val glass = glass(palette, page)
        for ((name, ink) in inks) {
          val ratio = contrast(ink, glass)
          assertTrue(ratio >= 4.5f, "$name over $page, dark ${palette.isDark}: $ratio")
        }
      }
    }
  }

  @Test
  fun `a gray page looks as it did under the plain tint`() {
    val glass = glass(Palette.dark, Color.White)
    val tint = Palette.dark.materialTint
    assertEquals(tint.red * tint.alpha + (1f - tint.alpha), glass.red, 0.01f)
    assertEquals(glass.red, glass.green, 0.01f)
    assertEquals(glass.red, glass.blue, 0.01f)
  }

  @Test
  fun `dark liquid glass lifts pure black and keeps tab labels legible over white`() {
    val dark = Palette.dark
    val overBlack = liquidGlassDarkTone(dark.background, dark.tabBarGlassTint)
    assertTrue(overBlack.red in 0.16f..0.24f, "expected iOS charcoal floor over black, got ${overBlack.red}")
    val overWhite = liquidGlassDarkTone(Color.White, dark.tabBarGlassTint)
    val label = dark.tabBarGlassLabel.compositeOver(overWhite)
    assertTrue(contrast(label, overWhite) >= 4.5f, "tab label over white dark glass: ${contrast(label, overWhite)}")
  }

  @Test
  fun `light liquid glass tab labels keep contrast over black posters`() {
    val light = Palette.light
    val overBlack = light.tabBarGlassTint.compositeOver(Color.Black)
    assertTrue(contrast(light.tabBarGlassLabel, overBlack) >= 4.5f)
  }

  private val pages = (0..6).flatMap { r -> (0..6).flatMap { g -> (0..6).map { b -> Color(r / 6f, g / 6f, b / 6f) } } }

  private fun glass(palette: Palette, page: Color): Color {
    val m = layeredMatrix(palette.materialTint).values
    fun channel(row: Int) =
      (m[row * 5] * page.red + m[row * 5 + 1] * page.green + m[row * 5 + 2] * page.blue + m[row * 5 + 4] / 255f).coerceIn(0f, 1f)
    return Color(channel(0), channel(1), channel(2))
  }

  private fun contrast(a: Color, b: Color): Float {
    val (low, high) = listOf(a.luminance(), b.luminance()).sorted()
    return (high + 0.05f) / (low + 0.05f)
  }
}
