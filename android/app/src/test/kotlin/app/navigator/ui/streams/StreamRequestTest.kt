package app.navigator.ui.streams

import app.navigator.core.ImageRef
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.SeriesSeason
import app.navigator.core.StreamSelection
import app.navigator.ui.title.TitleBadge
import app.navigator.ui.title.TitleState
import app.navigator.ui.title.previewEpisode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class StreamRequestTest {
  private val selection = StreamSelection(serverName = "Living room", sources = listOf(previewSource("a"), previewSource("b")))
  private val backdrop = ImageRef(itemID = "show", kind = ImageRef.Kind.backdrop, tag = "tag")

  @Test
  fun `a movie keeps the title page backdrop and its own facts`() {
    val movie = MediaItem(id = "movie", kind = MediaKind.movie, name = "Dune: Part Two", overview = "Paul unites with the Fremen.", runtimeMinutes = 166, officialRating = "PG-13")
    val state = TitleState(summary = movie)
    val request = StreamRequest.of(movie, state, selection, logoURL = "logo", plainTitle = null, fallbackArtworkURL = "backdrop")
    assertTrue(request.isMovie)
    assertNull(request.episodeCode)
    assertNull(request.artwork)
    assertEquals("backdrop", request.fallbackArtworkURL)
    assertTrue(request.hasArtwork)
    assertEquals("Paul unites with the Fremen.", request.synopsis)
    assertFalse(request.synopsisIsShow)
    assertEquals(listOf(TitleBadge.Runtime("2h 46m", "2 hours 46 minutes"), TitleBadge.Certification("PG-13")), request.facts.filterNot { it is TitleBadge.Release })
    assertEquals("movie", request.id)
  }

  @Test
  fun `an episode shows its code, title and still, with the show's synopsis when it has none`() {
    val episode = previewEpisode(3, "The Signal").let { it.copy(item = it.item.copy(overview = " ")) }
    val show = MediaItem(id = "show", kind = MediaKind.series, name = "Silo", overview = "A community lives underground.", backdrop = backdrop, officialRating = "TV-14")
    val state = TitleState(
      summary = show,
      seasons = emptyList<SeriesSeason>(),
      episodesBySeason = mapOf(1 to listOf(episode)),
    )
    val request = StreamRequest.of(episode.item, state, selection, logoURL = null, plainTitle = null, fallbackArtworkURL = null)
    assertFalse(request.isMovie)
    assertEquals("S01E03", request.episodeCode)
    assertEquals("The Signal", request.episodeTitle)
    assertEquals("Silo", request.title)
    assertEquals("A community lives underground.", request.synopsis)
    assertTrue(request.synopsisIsShow)
    // the preview episode has no still, so the show's backdrop stands in.
    assertEquals(backdrop, request.artwork)
    assertEquals(listOf(TitleBadge.Release("Mar 3, 2024"), TitleBadge.Certification("TV-14")), request.facts)
  }

  @Test
  fun `an episode outside the loaded seasons still gets its code from the item`() {
    val show = MediaItem(id = "show", kind = MediaKind.series, name = "Silo")
    val target = MediaItem(id = "e9", kind = MediaKind.episode, name = "Ninth", overview = "Its own synopsis.", seasonNumber = 2, episodeNumber = 9, runtimeMinutes = 50)
    val request = StreamRequest.of(target, TitleState(summary = show), selection, logoURL = null, plainTitle = null, fallbackArtworkURL = null)
    assertEquals("S02E09", request.episodeCode)
    assertEquals("Its own synopsis.", request.synopsis)
    assertFalse(request.synopsisIsShow)
    assertNull(request.artwork)
    assertFalse(request.hasArtwork)
    assertEquals(listOf(TitleBadge.Runtime("50m", "50 minutes")), request.facts)
  }
}
