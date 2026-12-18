package app.navigator.ui.components

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import app.navigator.core.CatalogKind
import app.navigator.core.InMemorySettingsStore
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class MediaComponentsTest {
  @Test
  fun `poster crop urls round trip their backdrop`() {
    val backdrop = "https://image.tmdb.org/t/p/original/abc.jpg?x=1&y=2"
    val crop = assertNotNull(PosterCrop.url(backdrop))
    assertTrue(crop.startsWith("${PosterCrop.scheme}://"))
    assertEquals(backdrop, PosterCrop.source(crop))
    assertNull(PosterCrop.source(backdrop))
    assertNull(PosterCrop.url(" "))
  }

  @Test
  fun `poster crop focus follows the detailed side of a frame`() {
    val width = 90
    val height = 48
    // flat gray, with a checkered patch near the right edge.
    val pixels = IntArray(width * height) { index ->
      val x = index % width
      val y = index / width
      if (x in 66..78 && (x + y) % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF404040.toInt()
    }
    val focus = assertNotNull(PosterCrop.focus(pixels, width, height))
    assertTrue(focus > 0.7 && focus < 0.9, "focus was $focus")
    assertNull(PosterCrop.focus(IntArray(width * height) { 0xFF404040.toInt() }, width, height))
  }

  @Test
  fun `plain logo titles need an imdb id`() {
    assertNull(PlainLogoTitle(kind = CatalogKind.movie, imdbID = null))
    assertNull(PlainLogoTitle(kind = CatalogKind.movie, imdbID = "12345"))
    assertEquals("series:tt0903747", PlainLogoTitle(kind = CatalogKind.series, imdbID = "tt0903747")?.key)
  }

  @Test
  fun `plain logos read stored answers without a request`() {
    val store = InMemorySettingsStore()
    store.setStringList("plain-logos.v1", listOf("movie:tt1\t/logo.png", "movie:tt2\t"))
    val logos = PlainLogos(store = store)
    val found = assertNotNull(PlainLogoTitle(kind = CatalogKind.movie, imdbID = "tt1"))
    val none = assertNotNull(PlainLogoTitle(kind = CatalogKind.movie, imdbID = "tt2"))
    val unknown = assertNotNull(PlainLogoTitle(kind = CatalogKind.movie, imdbID = "tt3"))
    assertEquals("https://image.tmdb.org/t/p/w500/logo.png", logos.cached(found))
    assertTrue(logos.isKnown(none))
    assertNull(logos.cached(none))
    assertTrue(!logos.isKnown(unknown))
  }

  @Test
  fun `blur derivatives keep flat color and spread a bright point`() {
    val width = 21
    val height = 21
    val gray = 0xFF808080.toInt()
    val flat = IntArray(width * height) { gray }
    ImagePipeline.boxBlur(flat, width, height, sigma = 2f)
    assertTrue(flat.all { it == gray })

    // a 3 by 3 white block on black.
    val block = IntArray(width * height) { index ->
      if (index % width in 9..11 && index / width in 9..11) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    }
    ImagePipeline.boxBlur(block, width, height, sigma = 2f)
    val center = block[10 * width + 10] and 0xFF
    val edge = block[10 * width + 12] and 0xFF
    val outside = block[10 * width + 14] and 0xFF
    assertTrue(center in 1..254 && outside in 1 until edge && edge <= center, "center $center, edge $edge, outside $outside")
  }

  @Test
  fun `blur copies stay at least a third of their drawn width`() {
    // a poster card's widest plane: sigma 10 over a 160 by 240 point card at 3x.
    val (shrink, sigma) = ImagePipeline.workingScale(640, 960, 10f, DpSize(160.dp, 240.dp), 3f)
    assertTrue(640 * shrink >= 480f / 3f - 0.5f, "copy ${640 * shrink} pixels wide")
    assertTrue(sigma * shrink > 2.5f)
    // a light blur still shrinks only until its sigma is small, never past the source.
    val (light, _) = ImagePipeline.workingScale(640, 960, 0.5f, DpSize(160.dp, 240.dp), 3f)
    assertEquals(1f, light)
  }

  @Test
  fun `blur sizes round to 160dp buckets`() {
    assertEquals(160f, ImagePipeline.bucket(40f))
    assertEquals(320f, ImagePipeline.bucket(300f))
    assertEquals(480f, ImagePipeline.bucket(402f))
  }
}
