package app.navigator.ui.title

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class EpisodeGlassWarmerTests {
  @Test
  fun `warms the focused card first then outward favoring the right`() {
    assertEquals(listOf(2, 3, 1, 4, 0, 5, 6), EpisodeGlassWarmer.order(count = 7, focus = 2))
  }

  @Test
  fun `warms from the first card when nothing is focused`() {
    assertEquals(listOf(0, 1, 2, 3), EpisodeGlassWarmer.order(count = 4, focus = 0))
  }

  @Test
  fun `clamps a focus past the end to the last card`() {
    assertEquals(listOf(2, 1, 0), EpisodeGlassWarmer.order(count = 3, focus = 9))
  }

  @Test
  fun `warms nothing for an empty season`() {
    assertEquals(emptyList(), EpisodeGlassWarmer.order(count = 0, focus = 0))
  }

  @Test
  fun `sizes a card as the renderer does`() {
    // 264 by 300 at 3x: the scale stops at 520 / 264 pixels per dp.
    val scale = 520f / 264f
    val expected = Math.round(264 * scale) * Math.round(300 * scale) * 4
    assertEquals(expected, EpisodeGlassWarmer.materialBytes(264f, 300f, 3f))
    assertEquals(0, EpisodeGlassWarmer.materialBytes(0f, 300f, 3f))
  }

  @Test
  fun `renders ahead only what three quarters of the cache holds`() {
    assertEquals(24, EpisodeGlassWarmer.budget(capacityBytes = 32 shl 20, materialBytes = 1 shl 20))
    // a cache too small for a screen still renders the cards on screen.
    assertEquals(4, EpisodeGlassWarmer.budget(capacityBytes = 2 shl 20, materialBytes = 1 shl 20))
    assertEquals(0, EpisodeGlassWarmer.budget(capacityBytes = 32 shl 20, materialBytes = 0))
  }
}
