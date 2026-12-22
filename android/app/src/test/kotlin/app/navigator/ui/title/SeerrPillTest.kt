package app.navigator.ui.title

import app.navigator.core.Lucide
import app.navigator.core.SeerrMediaType
import app.navigator.core.SeerrSeason
import app.navigator.core.SeerrState
import app.navigator.core.SeerrTitleStatus
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SeerrPillTest {
  private fun ready(state: SeerrState, canRequest: Boolean = true, seasons: List<SeerrSeason>? = null) =
    SeerrTitleStatus.Ready(state = state, canRequest = canRequest, seasons = seasons, url = "http://seerr.test/x/1")

  private fun season(number: Int, state: SeerrState) = SeerrSeason(number, "Season $number", 10, state)

  @Test
  fun `a title on the server hides the pill`() {
    assertNull(SeerrPill.of(ready(SeerrState.available), SeerrMediaType.movie))
    assertNull(SeerrPill.of(SeerrTitleStatus.NotConnected, SeerrMediaType.movie))
    assertNull(SeerrPill.of(SeerrTitleStatus.Failed("Couldn’t reach Seerr."), SeerrMediaType.movie))
  }

  @Test
  fun `each state reads with its label and icon`() {
    val cases = listOf(
      Triple(SeerrState.requestable, SeerrPill.Label.request, Lucide.plus),
      Triple(SeerrState.partial, SeerrPill.Label.requestMore, Lucide.plus),
      Triple(SeerrState.declined, SeerrPill.Label.request, Lucide.plus),
      Triple(SeerrState.failed, SeerrPill.Label.request, Lucide.plus),
      Triple(SeerrState.pending, SeerrPill.Label.requested, Lucide.clock),
      Triple(SeerrState.processing, SeerrPill.Label.requested, Lucide.clock),
      Triple(SeerrState.downloading, SeerrPill.Label.downloading, Lucide.download),
      Triple(SeerrState.blocked, SeerrPill.Label.blocked, Lucide.circleSlash),
    )
    for ((state, label, icon) in cases) {
      val pill = assertNotNull(SeerrPill.of(ready(state), SeerrMediaType.movie), "$state")
      assertEquals(label, pill.label, "$state")
      assertEquals(icon, pill.icon, "$state")
    }
  }

  @Test
  fun `only a state that can ask again sends a request`() {
    assertTrue(SeerrPill.of(ready(SeerrState.requestable), SeerrMediaType.movie)!!.requestable)
    assertTrue(SeerrPill.of(ready(SeerrState.declined), SeerrMediaType.movie)!!.requestable)
    assertFalse(SeerrPill.of(ready(SeerrState.pending), SeerrMediaType.movie)!!.requestable)
    assertFalse(SeerrPill.of(ready(SeerrState.blocked), SeerrMediaType.movie)!!.requestable)
    // a user without the permission sees the state, dimmed
    assertFalse(SeerrPill.of(ready(SeerrState.requestable, canRequest = false), SeerrMediaType.movie)!!.requestable)
  }

  @Test
  fun `a show with every open season asked for reads as requested`() {
    val seasons = listOf(season(1, SeerrState.available), season(2, SeerrState.pending), season(3, SeerrState.available))
    val pill = assertNotNull(SeerrPill.of(ready(SeerrState.partial, seasons = seasons), SeerrMediaType.tv))
    assertEquals(SeerrState.pending, pill.state)
    assertEquals(SeerrPill.Label.requested, pill.label)
    assertFalse(pill.requestable)

    val downloading = seasons + season(4, SeerrState.downloading)
    assertEquals(SeerrState.downloading, SeerrPill.of(ready(SeerrState.partial, seasons = downloading), SeerrMediaType.tv)!!.state)
  }

  @Test
  fun `a show with an open season can request more`() {
    val seasons = listOf(season(1, SeerrState.available), season(2, SeerrState.requestable), season(3, SeerrState.declined))
    val pill = assertNotNull(SeerrPill.of(ready(SeerrState.partial, seasons = seasons), SeerrMediaType.tv))
    assertEquals(SeerrPill.Label.requestMore, pill.label)
    assertTrue(pill.requestable)
    assertEquals(listOf(2, 3), pill.openSeasons.map { it.seasonNumber })
  }
}
