package app.navigator.core

import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SeerrTests {
  @Test
  fun `available media reads as available`() {
    assertEquals(SeerrState.available, seerrState(SeerrMedia.available))
    // an old request never hides what the server already has
    assertEquals(SeerrState.available, seerrState(SeerrMedia.available, listOf(SeerrRequest(id = 1, status = SeerrRequestStatus.declined))))
  }

  @Test
  fun `blocklisted media reads as blocked`() {
    assertEquals(SeerrState.blocked, seerrState(SeerrMedia.blocklisted))
  }

  @Test
  fun `a pending request wins over an older declined one`() {
    val requests = listOf(
      SeerrRequest(id = 2, status = SeerrRequestStatus.pending),
      SeerrRequest(id = 1, status = SeerrRequestStatus.declined),
    )
    // seerr may not have updated the media row yet
    assertEquals(SeerrState.pending, seerrState(SeerrMedia.unknown, requests))
    assertEquals(SeerrState.pending, seerrState(SeerrMedia.pending, requests))
  }

  @Test
  fun `an approved request reads as processing`() {
    val approved = listOf(SeerrRequest(id = 1, status = SeerrRequestStatus.approved))
    assertEquals(SeerrState.processing, seerrState(SeerrMedia.unknown, approved))
    assertEquals(SeerrState.processing, seerrState(SeerrMedia.processing, approved))
    assertEquals(SeerrState.processing, seerrState(SeerrMedia.processing))
  }

  @Test
  fun `a declined last request reads as declined`() {
    assertEquals(SeerrState.declined, seerrState(SeerrMedia.unknown, listOf(SeerrRequest(id = 1, status = SeerrRequestStatus.declined))))
    assertEquals(SeerrState.failed, seerrState(SeerrMedia.unknown, listOf(SeerrRequest(id = 1, status = SeerrRequestStatus.failed))))
    assertTrue(seerrStateRequestable(SeerrState.declined))
    assertTrue(seerrStateRequestable(SeerrState.failed))
    assertFalse(seerrStateRequestable(SeerrState.pending))
  }

  @Test
  fun `partial media reads as partial for the title`() {
    assertEquals(SeerrState.partial, seerrState(SeerrMedia.partial))
    assertTrue(seerrStateRequestable(SeerrState.partial))
    assertFalse(seerrStateRequestable(SeerrState.blocked))
  }

  @Test
  fun `a partly available season is not requestable`() {
    // seerr answers 202 and creates nothing for a season with some episodes on the server
    assertEquals(SeerrState.partial, seerrState(SeerrMedia.partial, emptyList(), season = 3))
    assertEquals(emptyList(), show(SeerrState.partial, SeerrState.partial).openSeasons)
    val requested = listOf(SeerrRequest(id = 1, status = SeerrRequestStatus.pending, seasons = listOf(3)))
    assertEquals(SeerrState.pending, seerrState(SeerrMedia.partial, requested, season = 3))
    // a request for season 3 says nothing about season 4
    assertEquals(SeerrState.partial, seerrState(SeerrMedia.partial, requested, season = 4))
  }

  private fun show(state: SeerrState, vararg seasons: SeerrState) = SeerrTitleStatus.Ready(
    state = state,
    canRequest = true,
    seasons = seasons.mapIndexed { index, season -> SeerrSeason(index + 1, "Season", 15, season) },
    url = "",
  )

  @Test
  fun `only a running download reads as downloading`() {
    // these lists are what Seerr 3.5.2 sent
    assertEquals(SeerrState.processing, seerrState(SeerrMedia.processing, season = 3))
    for (status in listOf("downloading", "completed")) {
      assertEquals(SeerrState.downloading, seerrState(SeerrMedia.processing, season = 3, downloads = listOf(SeerrDownload(status, 3))), status)
    }
    for (status in listOf("paused", "queued", "warning", "failed", "delay")) {
      assertEquals(SeerrState.processing, seerrState(SeerrMedia.processing, season = 3, downloads = listOf(SeerrDownload(status, 3))), status)
    }
    val third = listOf(SeerrDownload("downloading", 3))
    assertEquals(SeerrState.processing, seerrState(SeerrMedia.processing, season = 2, downloads = third))
    // the jellyfin scan resets a season to unknown while it downloads
    assertEquals(SeerrState.downloading, seerrState(SeerrMedia.unknown, season = 3, downloads = third))
    assertEquals(SeerrState.available, seerrState(SeerrMedia.available, downloads = third))
    // a movie has no episode
    assertEquals(SeerrState.downloading, seerrState(SeerrMedia.processing, downloads = listOf(SeerrDownload("downloading"))))
  }

  @Test
  fun `the pill follows the seasons`() {
    fun display(state: SeerrState, vararg seasons: SeerrState) = show(state, *seasons).displayState(SeerrMediaType.tv)
    assertEquals(SeerrState.processing, display(SeerrState.partial, SeerrState.available, SeerrState.available, SeerrState.processing))
    assertEquals(SeerrState.downloading, display(SeerrState.partial, SeerrState.available, SeerrState.available, SeerrState.downloading))
    // season 2 can still be requested after season 1
    assertEquals(SeerrState.partial, display(SeerrState.processing, SeerrState.processing, SeerrState.requestable))
    // nothing is left to request
    assertEquals(SeerrState.available, display(SeerrState.partial, SeerrState.available, SeerrState.partial))
    assertEquals(SeerrState.requestable, display(SeerrState.requestable, SeerrState.requestable))
  }

  @Test
  fun `ultra hd requests are ignored`() {
    val fourK = listOf(SeerrRequest(id = 1, status = SeerrRequestStatus.pending, is4k = true))
    assertEquals(SeerrState.requestable, seerrState(SeerrMedia.unknown, fourK))
  }

  @Test
  fun `unknown media with no requests is requestable`() {
    assertEquals(SeerrState.requestable, seerrState(null))
    assertEquals(SeerrState.requestable, seerrState(SeerrMedia.unknown))
    assertEquals(SeerrState.requestable, seerrState(SeerrMedia.deleted))
  }

  @Test
  fun `admins and requesters can request`() {
    assertTrue(seerrCanRequest(SeerrPermission.admin, SeerrMediaType.movie))
    assertTrue(seerrCanRequest(SeerrPermission.request, SeerrMediaType.tv))
    assertTrue(seerrCanRequest(SeerrPermission.requestMovie, SeerrMediaType.movie))
    assertFalse(seerrCanRequest(0, SeerrMediaType.movie))
  }

  @Test
  fun `movie only requesters cannot request shows`() {
    assertFalse(seerrCanRequest(SeerrPermission.requestMovie, SeerrMediaType.tv))
    assertTrue(seerrCanRequest(SeerrPermission.requestTV, SeerrMediaType.tv))
    assertFalse(seerrCanRequest(SeerrPermission.requestTV, SeerrMediaType.movie))
  }

  @Test
  fun `normalizing drops the api path and trailing slash`() {
    assertEquals("https://requests.example.com", normalizeSeerrServer("https://requests.example.com/"))
    assertEquals("https://requests.example.com", normalizeSeerrServer("https://requests.example.com/api/v1"))
    assertEquals("https://requests.example.com/seerr", normalizeSeerrServer("  https://requests.example.com/seerr/api/v1/status?x=1 "))
    assertEquals("http://192.168.1.20:5055", normalizeSeerrServer("http://192.168.1.20:5055/#top"))
  }

  @Test
  fun `a bare host gets http`() {
    assertEquals("http://192.168.1.20:5055", normalizeSeerrServer("192.168.1.20:5055"))
    assertEquals("http://requests.local", normalizeSeerrServer("requests.local/"))
  }

  /** The first case is what Seerr sent for one file at 40% with 12 minutes left. */
  @Test
  fun `progress covers every queued file`() {
    val gb = 1_073_741_824.0
    val now = Instant.ofEpochSecond(1_798_000_000)
    fun file(status: String, size: Double, left: Double, season: Int = 1, minutes: Long? = null) =
      SeerrDownload(status, season, size, left, minutes?.let { now.plusSeconds(it * 60) })
    fun progress(vararg files: SeerrDownload, season: Int? = null) = seerrProgress(files.toList(), season, now)
    assertEquals(SeerrProgress(40, 12), progress(file("downloading", 2_516_582_400.0, 1_509_949_440.0, minutes = 12)))
    // never 100 before the import
    assertEquals(SeerrProgress(99), progress(file("downloading", gb, 0.0)))
    // files that wait count too
    assertEquals(SeerrProgress(25, 20), progress(file("downloading", gb, gb / 2, minutes = 5), file("queued", gb, gb, minutes = 20)))
    assertEquals(SeerrProgress(50), progress(file("downloading", gb, gb / 2), file("downloading", gb, gb, season = 2), season = 1))
    // a past estimate and a failed file are left out
    assertEquals(SeerrProgress(50), progress(file("downloading", gb, gb / 2, minutes = -3), file("failed", gb, gb)))
    assertNull(progress(file("queued", gb, gb)))
    assertNull(progress(SeerrDownload("downloading")))
  }
}
