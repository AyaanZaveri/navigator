package app.navigator.ui.components

import app.navigator.core.CardArtwork
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class CardArtWarmerTests {
  private val plain = CatalogTitle(id = "tt1", kind = CatalogKind.movie, name = "Plain", poster = "https://example.com/poster.jpg")

  @Test
  fun `a card that never looks up art shows its ordinary poster`() {
    assertTrue(showsOrdinaryPoster(plain, found = null, findsCardArtwork = false, lookedUp = false))
  }

  @Test
  fun `a card whose lookup may still find art only downloads its ordinary poster`() {
    assertFalse(showsOrdinaryPoster(plain, found = null, findsCardArtwork = true, lookedUp = false))
  }

  @Test
  fun `a finished lookup that found nothing leaves the ordinary poster`() {
    assertTrue(showsOrdinaryPoster(plain, found = null, findsCardArtwork = true, lookedUp = true))
  }

  @Test
  fun `a lookup that found art the card cannot compose leaves the ordinary poster`() {
    val backdropOnly = CardArtwork(textlessBackdrop = "https://example.com/backdrop.jpg")
    assertTrue(showsOrdinaryPoster(plain, found = backdropOnly, findsCardArtwork = true, lookedUp = false))
  }

  @Test
  fun `a title with a textless backdrop and no logo needs no lookup`() {
    val title = plain.copy(textlessBackdrop = "https://example.com/backdrop.jpg")
    assertTrue(showsOrdinaryPoster(title, found = null, findsCardArtwork = true, lookedUp = false))
  }

  @Test
  fun `a wide card draws its logo only over a textless backdrop`() {
    val lettered = "https://example.com/lettered.jpg"
    val whole = plain.copy(textlessBackdrop = "https://example.com/textless.jpg", logo = "https://example.com/logo.png")
    assertEquals(WideCardArt(listOf("https://example.com/textless.jpg"), "https://example.com/logo.png"), wideCardArt(whole, lettered, 600.0))
    val noLogo = wideCardArt(whole.copy(logo = null), lettered, 600.0)
    assertNull(noLogo.logo)
    assertEquals(lettered, noLogo.sources.first())
    val noTextless = wideCardArt(whole.copy(textlessBackdrop = null), lettered, 600.0)
    assertNull(noTextless.logo)
    assertEquals(lettered, noTextless.sources.first())
  }

  @Test
  fun `the ordinary poster is the first candidate the card loads`() {
    assertEquals(
      app.navigator.core.ArtworkURL.candidates(listOf(plain.poster), app.navigator.core.ArtworkURL.Usage.poster, 420.0).first(),
      ordinaryPoster(plain, 420.0),
    )
    assertNull(ordinaryPoster(plain.copy(poster = null), 420.0))
  }
}
