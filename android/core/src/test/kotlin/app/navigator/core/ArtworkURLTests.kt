package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

/**
 * Expected values follow `displayArtworkUrl` and `heroArtworkCandidates` in
 * `mobile/lib/artwork-quality.ts`.
 */
class ArtworkURLTests {
  @Test
  fun `phone posters ask metahub for medium and wide cards for large`() {
    val small = "https://images.metahub.space/poster/small/tt34691287/img"
    assertEquals("https://images.metahub.space/poster/medium/tt34691287/img", ArtworkURL.display(small, usage = ArtworkURL.Usage.poster, pixelWidth = 366.0))
    assertEquals("https://images.metahub.space/poster/large/tt34691287/img", ArtworkURL.display(small, usage = ArtworkURL.Usage.poster, pixelWidth = 600.0))
    assertEquals("https://images.metahub.space/poster/original/tt34691287/img", ArtworkURL.display(small, usage = ArtworkURL.Usage.poster, pixelWidth = 900.0))
  }

  @Test
  fun `backdrops and logos keep their metahub size except full bleed`() {
    val background = "https://images.metahub.space/background/medium/tt1/img"
    assertEquals(background, ArtworkURL.display(background, usage = ArtworkURL.Usage.episode))
    assertEquals("https://images.metahub.space/background/original/tt1/img", ArtworkURL.display(background, usage = ArtworkURL.Usage.full))
    val logo = "https://images.metahub.space/logo/medium/tt1/img"
    assertEquals(logo, ArtworkURL.display(logo, usage = ArtworkURL.Usage.full))
  }

  @Test
  fun `card logos load tmdb originals at 500 pixels and keep other hosts`() {
    assertEquals("https://image.tmdb.org/t/p/w500/logo.png", ArtworkURL.cardLogo("https://image.tmdb.org/t/p/original/logo.png"))
    assertEquals("https://image.tmdb.org/t/p/w300/logo.png", ArtworkURL.cardLogo("https://image.tmdb.org/t/p/w300/logo.png"))
    val metahub = "https://images.metahub.space/logo/medium/tt1/img"
    assertEquals(metahub, ArtworkURL.cardLogo(metahub))
  }

  @Test
  fun `tmdb and episode sizes only grow`() {
    assertEquals("https://image.tmdb.org/t/p/w1280/a.jpg", ArtworkURL.display("https://image.tmdb.org/t/p/w300/a.jpg", usage = ArtworkURL.Usage.episode))
    assertEquals("https://image.tmdb.org/t/p/original/a.jpg", ArtworkURL.display("https://image.tmdb.org/t/p/original/a.jpg", usage = ArtworkURL.Usage.poster))
    assertEquals("https://episodes.metahub.space/tt1/1/2/w1280.jpg", ArtworkURL.display("https://episodes.metahub.space/tt1/1/2/w780.jpg", usage = ArtworkURL.Usage.episode))
    val other = "https://example.com/poster/small/x.jpg"
    assertEquals(other, ArtworkURL.display(other, usage = ArtworkURL.Usage.full))
  }

  @Test
  fun `hero tries original then medium backdrop then a large poster`() {
    val title = CatalogTitle(id = "tt16995302", kind = CatalogKind.movie, name = "The Man with the Bag").copy(
      backdrop = "https://images.metahub.space/background/medium/tt16995302/img",
      poster = "https://images.metahub.space/poster/small/tt16995302/img",
    )
    assertEquals(
      listOf(
        "https://images.metahub.space/background/original/tt16995302/img",
        "https://images.metahub.space/background/medium/tt16995302/img",
        "https://images.metahub.space/poster/large/tt16995302/img",
        "https://images.metahub.space/poster/small/tt16995302/img",
      ),
      ArtworkURL.hero(title),
    )
  }

  @Test
  fun `title headers keep only language free artwork`() {
    var title = CatalogTitle(
      id = "tt22084616", kind = CatalogKind.movie, name = "Movie",
      backdrop = "https://images.metahub.space/background/medium/tt22084616/img",
      poster = "https://images.metahub.space/poster/small/tt22084616/img",
    )
    assertEquals(emptyList(), ArtworkURL.textlessHeader(title))
    assertEquals(true, ArtworkURL.titleCandidates(title).all { "/background/" in it })
    title = title.copy(backdrop = null)
    assertEquals(emptyList(), ArtworkURL.titleCandidates(title))
    title = title.copy(textlessPoster = "https://image.tmdb.org/t/p/w500/clean.jpg")
    assertEquals("clean.jpg", ArtworkURL.textlessHeader(title).first().substringAfterLast('/'))
    val card = CardArtwork(textlessBackdrop = "https://image.tmdb.org/t/p/w1280/scene.jpg")
    assertEquals(listOf("scene.jpg", "scene.jpg"), ArtworkURL.textlessHeader(title, card).map { it.substringAfterLast('/') })
    title = title.copy(textlessBackdrop = "https://image.tmdb.org/t/p/w1280/other.jpg")
    assertEquals("other.jpg", ArtworkURL.textlessHeader(title, card).first().substringAfterLast('/'))
  }

  @Test
  fun `backdrop text includes studio credits but ignores noise`() {
    assertEquals(true, ArtworkURL.hasProminentText(0.089, 0.027, "Studios"))
    assertEquals(true, ArtworkURL.hasProminentText(0.18, 0.021, "A new day"))
    assertEquals(false, ArtworkURL.hasProminentText(0.08, 0.01, "Street"))
    assertEquals(false, ArtworkURL.hasProminentText(0.3, 0.1, "*r"))
  }

  @Test
  fun `a preview is the smaller copy of a full size backdrop`() {
    assertEquals("https://image.tmdb.org/t/p/w1280/a.jpg", ArtworkURL.preview("https://image.tmdb.org/t/p/original/a.jpg"))
    // already small, so there is nothing quicker to draw first.
    assertNull(ArtworkURL.preview("https://image.tmdb.org/t/p/w780/a.jpg"))
    // Metahub serves one file for every backdrop size.
    assertNull(ArtworkURL.preview("https://images.metahub.space/background/original/tt1/img"))
    assertEquals(
      "https://library.example.test/Items/a/Images/Backdrop?tag=t&maxWidth=1280",
      ArtworkURL.preview("https://library.example.test/Items/a/Images/Backdrop?tag=t&maxWidth=2752"),
    )
    assertNull(ArtworkURL.preview("https://library.example.test/Items/a/Images/Backdrop?tag=t&maxWidth=1000"))
  }
}
