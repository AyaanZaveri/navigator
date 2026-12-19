package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.jellyfin.sdk.model.api.TrickplayInfoDto
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class TrickplayTests {
  private val sample = TrickplayInfo(
    width = 320,
    height = 180,
    tileWidth = 10,
    tileHeight = 10,
    thumbnailCount = 190,
    intervalMs = 10_000,
    bandwidth = 7_193,
  )

  @Test
  fun `tile math maps position to sheet, cell and pixel rect`() {
    assertEquals(100, sample.tilesPerSheet)
    assertEquals(2, sample.sheetCount)

    // first frame of sheet 0.
    val first = assertNotNull(sample.tileAt(0.0))
    assertEquals(0, first.index)
    assertEquals(0, first.sheetIndex)
    assertEquals(0, first.column)
    assertEquals(0, first.row)
    assertEquals(0, first.left)
    assertEquals(0, first.top)
    assertEquals(320, first.right)
    assertEquals(180, first.bottom)
    assertEquals(0.0, first.startSeconds)
    assertEquals(10.0, first.endSeconds)

    // just before the boundary stays in index 0; on the boundary advances to index 1.
    assertEquals(0, sample.tileAt(9.999)?.index)
    val second = assertNotNull(sample.tileAt(10.0))
    assertEquals(1, second.index)
    assertEquals(0, second.sheetIndex)
    assertEquals(1, second.column)
    assertEquals(0, second.row)
    assertEquals(320, second.left)
    assertEquals(0, second.top)

    // index 23 -> row 2, column 3 on sheet 0.
    val mid = assertNotNull(sample.tileAt(235.0))
    assertEquals(23, mid.index)
    assertEquals(0, mid.sheetIndex)
    assertEquals(3, mid.column)
    assertEquals(2, mid.row)
    assertEquals(960, mid.left)
    assertEquals(360, mid.top)
    assertEquals(1280, mid.right)
    assertEquals(540, mid.bottom)

    // index 100 -> first cell of sheet 1.
    val sheet1 = assertNotNull(sample.tileAt(1000.0))
    assertEquals(100, sheet1.index)
    assertEquals(1, sheet1.sheetIndex)
    assertEquals(0, sheet1.column)
    assertEquals(0, sheet1.row)
    assertEquals(0, sheet1.left)
    assertEquals(0, sheet1.top)
  }

  @Test
  fun `last partial sheet and out-of-range times clamp safely`() {
    // 190 thumbs on 10x10 sheets: index 189 is row 8, col 9 on sheet 1.
    val last = assertNotNull(sample.tileAt(1899.0))
    assertEquals(189, last.index)
    assertEquals(1, last.sheetIndex)
    assertEquals(9, last.column)
    assertEquals(8, last.row)
    assertEquals(2880, last.left)
    assertEquals(1440, last.top)
    assertEquals(3200, last.right)
    assertEquals(1620, last.bottom)

    // past the end clamps to the final thumbnail; negative clamps to 0.
    assertEquals(189, sample.tileAt(9999.0)?.index)
    assertEquals(0, sample.tileAt(-15.0)?.index)
    assertNull(sample.tileAt(Double.NaN))
    assertNull(sample.tileAt(Double.POSITIVE_INFINITY))
  }

  @Test
  fun `invalid metadata is rejected`() {
    assertFalse(sample.copy(intervalMs = 0).isValid)
    assertFalse(sample.copy(thumbnailCount = 0).isValid)
    assertFalse(sample.copy(tileWidth = 0).isValid)
    assertFalse(sample.copy(tileHeight = -1).isValid)
    assertFalse(sample.copy(width = 0).isValid)
    assertNull(sample.copy(intervalMs = 0).tileAt(10.0))
    assertEquals(0, sample.copy(thumbnailCount = 0).sheetCount)
  }

  @Test
  fun `width choice picks closest to 320 and prefers wider on ties`() {
    val small = sample.copy(width = 160, height = 90)
    val medium = sample.copy(width = 320, height = 180)
    val large = sample.copy(width = 640, height = 360)
    assertEquals(medium, Trickplay.chooseWidth(listOf(small, large, medium)))

    // 240 and 400 are equidistant from 320: prefer 400.
    val w240 = sample.copy(width = 240, height = 135)
    val w400 = sample.copy(width = 400, height = 225)
    assertEquals(w400, Trickplay.chooseWidth(listOf(w240, w400)))

    // skips invalid entries.
    assertEquals(small, Trickplay.chooseWidth(listOf(medium.copy(intervalMs = 0), small)))
    assertNull(Trickplay.chooseWidth(emptyList()))
  }

  @Test
  fun `parsing base item trickplay matches media source id with or without dashes`() {
    val dto320 = TrickplayInfoDto(
      width = 320,
      height = 180,
      tileWidth = 10,
      tileHeight = 10,
      thumbnailCount = 190,
      interval = 10_000,
      bandwidth = 7_193,
    )
    val dto160 = TrickplayInfoDto(
      width = 160,
      height = 90,
      tileWidth = 10,
      tileHeight = 10,
      thumbnailCount = 190,
      interval = 10_000,
      bandwidth = 2_400,
    )
    val raw = mapOf(
      "0123456789abcdef0123456789abcdef" to mapOf("160" to dto160, "320" to dto320),
      "other-source" to mapOf("160" to dto160),
    )

    val exact = assertNotNull(Trickplay.select(raw, mediaSourceID = "0123456789abcdef0123456789abcdef"))
    assertEquals(sample, exact)

    // normalized dashed UUID matches undashed map key.
    val dashed = assertNotNull(Trickplay.select(raw, mediaSourceID = "01234567-89ab-cdef-0123-456789abcdef"))
    assertEquals(sample, dashed)

    assertNull(Trickplay.select(raw, mediaSourceID = "missing"))
    assertNull(Trickplay.select(null, mediaSourceID = "0123456789abcdef0123456789abcdef"))
  }

  @Test
  fun `tile url builder produces jellyfin trickplay endpoint`() {
    assertEquals(
      "https://jelly.example/Videos/item-1/Trickplay/320/0.jpg?MediaSourceId=src-1",
      JellyfinService.trickplayTileURL(
        server = "https://jelly.example",
        itemID = "item-1",
        mediaSourceID = "src-1",
        width = 320,
        sheetIndex = 0,
      ),
    )
    assertNull(JellyfinService.trickplayTileURL("https://jelly.example", "", "src-1", 320, 0))
    assertNull(JellyfinService.trickplayTileURL("https://jelly.example", "item-1", "src-1", 320, -1))
    assertNull(JellyfinService.trickplayTileURL("https://jelly.example", "item-1", "src-1", 0, 0))
  }

  @Test
  fun `public demo server returns trickplay metadata and jpeg tile sheet`() = runBlocking {
    val info = JellyfinService.ClientInfo(name = "Navigator", version = "0.1.0", deviceName = "jvm-test")
    val service = try {
      val session = JellyfinService.signIn(
        address = "demo.jellyfin.org/stable",
        username = "demo",
        password = "",
        deviceID = "navigator-trickplay-test",
        clientInfo = info,
      )
      JellyfinService(session = session, clientInfo = info)
    } catch (_: Throwable) {
      assumeTrue(false, "demo.jellyfin.org unreachable; skipping live trickplay check")
      return@runBlocking
    }

    try {
      val home = runCatchingCancellable { service.loadHome() }.getOrNull()
      assumeTrue(home != null, "demo server home unreachable")
      val movies = (home!!.recentMovies + home.featured).filter { it.kind == MediaKind.movie }.distinctBy { it.id }
      // prefer well-known demo titles that carry trickplay, then check any movie.
      val prioritized = movies.sortedBy {
        val name = it.name.lowercase()
        when {
          "night of the living dead" in name -> 0
          "dracula" in name -> 1
          else -> 2
        }
      }
      var matched: Pair<PlaybackSession, TrickplayInfo>? = null
      for (movie in prioritized.take(5)) {
        val playback = runCatchingCancellable { service.playbackSession(movie, PlaybackClient.aether) }.getOrNull() ?: continue
        val trickplay = playback.trickplay
        if (trickplay != null) {
          matched = playback to trickplay
          break
        }
      }
      assumeTrue(matched != null, "demo server returned no movie with trickplay")
      val (playback, trickplay) = matched!!
      assertTrue(trickplay.isValid)
      assertTrue(trickplay.thumbnailCount > 0)
      assertTrue(trickplay.intervalMs > 0)

      val tileUrl = assertNotNull(service.trickplayTileURL(playback.itemID, playback.mediaSourceID, trickplay.width, 0))
      val request = Request.Builder()
        .url(tileUrl)
        .header("Authorization", service.authorizationHeader)
        .build()
      NavigatorHttp.default.newCall(request).execute().use { response ->
        assertEquals(200, response.code)
        val bytes = assertNotNull(response.body?.bytes())
        assertTrue(bytes.size > 1_000, "expected JPEG bytes, got ${bytes.size}")
        // JPEG SOI marker 0xFF 0xD8.
        assertEquals(0xFF.toByte(), bytes[0])
        assertEquals(0xD8.toByte(), bytes[1])
      }
    } finally {
      runCatchingCancellable { service.signOut() }
    }
  }
}
