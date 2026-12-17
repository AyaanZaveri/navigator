package app.navigator.core

import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.serializer.toUUID
import org.junit.jupiter.api.Test

class DownloadPresentationTests {
  @Test
  fun `addon names become one clean line`() {
    // An AIOStreams-style name: line breaks, emoji and a provider tag.
    val summary = MediaVersionSummary(
      title = "HD\n· 204 MB\n🔊 AAC 2.0\n🏷️ [TB] Meteor",
      technical = "720p HEVC AAC 2.0",
    )
    assertEquals("720p", summary.resolution)
    assertEquals(listOf("720p", "HEVC", "AAC"), summary.parts())
    assertEquals(listOf("720p"), summary.parts(badgeLimit = 0))
    assertFalse(summary.parts(badgeLimit = 9).joinToString("").contains("Meteor"))
  }

  @Test
  fun `remux keeps its source and range`() {
    val summary = MediaVersionSummary(title = "4K DV / HDR\nBluRay Remux 69 GB\nTrueHD Atmos", technical = null)
    assertEquals(listOf("2160p", "Remux", "Dolby Vision", "Dolby Atmos"), summary.parts())
  }

  @Test
  fun `cached summary matches parsed summary`() {
    val title = "1080p WEB-DL\nAAC 2.0"
    assertEquals(MediaVersionSummary(title = title, technical = null), MediaVersionSummary.cached(title = title, technical = null))
    assertEquals(MediaVersionSummary(title = title, technical = null), MediaVersionSummary.cached(title = title, technical = null))
  }

  @Test
  fun `episodes save their still and the shows artwork`() {
    val seriesPoster = ImageRef(itemID = jf("series"), kind = ImageRef.Kind.primary, tag = "series-tag")
    val seriesBackdrop = ImageRef(itemID = jf("series"), kind = ImageRef.Kind.backdrop, tag = "backdrop-tag")
    val seriesLogo = ImageRef(itemID = jf("series"), kind = ImageRef.Kind.logo, tag = "logo-tag")
    val episode = MediaItem(
      id = jf("episode"), kind = MediaKind.episode, name = "Pilot",
      backdrop = seriesBackdrop, poster = seriesPoster, logo = seriesLogo,
    )
    val withStill = BaseItemDto(
      id = jf("episode").toUUID(), imageTags = mapOf(ImageType.PRIMARY to "still-tag"), type = BaseItemKind.EPISODE,
    )
    val artwork = JellyfinService.downloadArtwork(episode, withStill)
    assertEquals(ImageRef(itemID = jf("episode"), kind = ImageRef.Kind.primary, tag = "still-tag"), artwork[DownloadArtwork.still])
    assertEquals(seriesPoster, artwork[DownloadArtwork.poster])
    assertEquals(seriesBackdrop, artwork[DownloadArtwork.backdrop])
    assertEquals(seriesLogo, artwork[DownloadArtwork.logo])

    val withoutStill = BaseItemDto(id = jf("episode").toUUID(), type = BaseItemKind.EPISODE)
    assertNull(JellyfinService.downloadArtwork(episode, withoutStill)[DownloadArtwork.still])

    val moviePoster = ImageRef(itemID = jf("movie"), kind = ImageRef.Kind.primary, tag = "poster-tag")
    val movie = MediaItem(id = jf("movie"), kind = MediaKind.movie, name = "Film", poster = moviePoster)
    val movieDetail = BaseItemDto(
      id = jf("movie").toUUID(), imageTags = mapOf(ImageType.PRIMARY to "other-tag"), type = BaseItemKind.MOVIE,
    )
    val movieArtwork = JellyfinService.downloadArtwork(movie, movieDetail)
    assertEquals(moviePoster, movieArtwork[DownloadArtwork.poster])
    assertNull(movieArtwork[DownloadArtwork.still])
  }

  @Test
  fun `older manifests without artwork still decode`() {
    val plan = JellyfinDownloadPlan(
      account = DownloadAccount(server = "https://jellyfin.example.test", userID = "user"),
      item = MediaItem(id = "item", kind = MediaKind.movie, name = "Movie"), mediaSourceID = "source",
      container = "mkv", technicalLine = null, expectedBytes = 10, durationSeconds = null,
      streams = emptyList(), chapters = emptyList(),
      request = Request.Builder().url("https://jellyfin.example.test/Items/source/Download").build(),
    )
    val record = DownloadRecord(plan)
    val encoded = NavigatorJson.encodeToString(DownloadRecord.serializer(), record)
    val json = NavigatorJson.parseToJsonElement(encoded).jsonObject.toMutableMap()
    json.remove("artwork")
    val decoded = NavigatorJson.decodeFromString(DownloadRecord.serializer(), JsonObject(json).toString())
    assertNull(decoded.artwork)
    assertEquals(record.id, decoded.id)
  }

  @Test
  fun `a plan carries the slim artwork title and older manifests without it still decode`() {
    val full = CatalogTitle(
      id = "tt1", kind = CatalogKind.movie, name = "Film", tmdbID = 7, poster = "https://img.test/p.jpg",
      textlessPoster = "https://img.test/tp.jpg", textlessBackdrop = "https://img.test/tb.jpg",
      logo = "https://img.test/l.png", backdrop = "https://img.test/b.jpg", overview = "Long text",
      year = 2020, genres = listOf("Drama"), castNames = listOf("A"),
    )
    val plan = JellyfinDownloadPlan(
      account = DownloadAccount(server = "https://jellyfin.example.test", userID = "user"),
      item = MediaItem(id = "item", kind = MediaKind.movie, name = "Movie"), mediaSourceID = "source",
      container = "mkv", technicalLine = null, expectedBytes = 10, durationSeconds = null,
      streams = emptyList(), chapters = emptyList(),
      request = Request.Builder().url("https://jellyfin.example.test/Items/source/Download").build(),
      artworkTitle = full,
    )
    val slim = plan.artworkTitle!!
    assertEquals(full.textlessPoster, slim.textlessPoster)
    assertEquals(full.logo, slim.logo)
    assertEquals(listOf("Drama"), slim.genres)
    assertNull(slim.overview)
    assertNull(slim.backdrop)
    assertNull(slim.castNames)

    val record = DownloadRecord(plan)
    val encoded = NavigatorJson.encodeToString(DownloadRecord.serializer(), record)
    assertEquals(slim, NavigatorJson.decodeFromString(DownloadRecord.serializer(), encoded).artworkTitle)

    val json = NavigatorJson.parseToJsonElement(encoded).jsonObject.toMutableMap()
    json.remove("artworkTitle")
    val old = NavigatorJson.decodeFromString(DownloadRecord.serializer(), JsonObject(json).toString())
    assertNull(old.artworkTitle)
  }

  @Test
  fun `preview samples replace the library in memory`() {
    val directory = Files.createTempDirectory("downloads").toFile()
    try {
      val manager = DownloadManager(directory, configuration = DownloadTransportConfiguration.ephemeral)
      val poster = "https://images.example.test/poster.jpg"
      manager.showPreview(
        listOf(
          DownloadPreviewSample(
            item = MediaItem(id = "ready", kind = MediaKind.movie, name = "Ready"), expectedBytes = 100,
            artwork = mapOf(DownloadArtwork.poster to poster),
          ),
          DownloadPreviewSample(
            item = MediaItem(id = "moving", kind = MediaKind.movie, name = "Moving"), state = DownloadState.transferring,
            expectedBytes = 100, received = 0.5, bytesPerSecond = 50.0,
          ),
          DownloadPreviewSample(
            item = MediaItem(id = "next", kind = MediaKind.movie, name = "Next"), state = DownloadState.queued,
            expectedBytes = 100, received = 0.0,
          ),
        ),
      )
      assertTrue(manager.isPreviewing.value)
      assertEquals(3, manager.records.value.size)
      val ready = assertNotNull(manager.records.value.firstOrNull { it.item.id == "ready" })
      assertEquals(poster, manager.artworkURL(ready.id))
      assertNull(manager.localURL(ready.id))

      // The transfer finishes, then the queued sample starts.
      manager.advancePreview(1.0)
      assertEquals(DownloadState.ready, manager.records.value.firstOrNull { it.item.id == "moving" }?.state)
      assertEquals(DownloadState.transferring, manager.records.value.firstOrNull { it.item.id == "next" }?.state)

      manager.remove(ready.id)
      assertEquals(2, manager.records.value.size)
      // Nothing reaches the manifest.
      assertTrue(DownloadManager(directory, configuration = DownloadTransportConfiguration.ephemeral).records.value.isEmpty())
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `downloaded episodes become episode cards`() {
    val plan = JellyfinDownloadPlan(
      account = DownloadAccount(server = "https://jellyfin.example.test", userID = "user"),
      item = MediaItem(id = "episode", kind = MediaKind.episode, name = "Pilot", seriesID = "show", seasonNumber = 2, episodeNumber = 3),
      mediaSourceID = "source", container = "mkv", technicalLine = null, expectedBytes = 10, durationSeconds = 600.0,
      streams = emptyList(), chapters = emptyList(),
      request = Request.Builder().url("https://jellyfin.example.test/Items/source/Download").build(),
    )
    var record = DownloadRecord(plan)
    record = record.copy(positionSeconds = 150.0)
    val transferring = assertNotNull(SeriesEpisode(download = record))
    assertEquals(EpisodeCoordinates(season = 2, episode = 3), transferring.coordinates)
    assertFalse(transferring.isPlayable)
    assertEquals(0.25, transferring.userData.progress)
    assertEquals("8m left", transferring.timeLeft?.label)

    record = record.copy(state = DownloadState.ready, isPlayed = true)
    val watched = assertNotNull(SeriesEpisode(download = record))
    assertTrue(watched.isPlayable)
    assertNull(watched.timeLeft)

    val movie = JellyfinDownloadPlan(
      account = plan.account, item = MediaItem(id = "movie", kind = MediaKind.movie, name = "Film"), mediaSourceID = "source",
      container = null, technicalLine = null, expectedBytes = null, durationSeconds = null, streams = emptyList(),
      chapters = emptyList(), request = plan.request,
    )
    assertNull(SeriesEpisode(download = DownloadRecord(movie)))
  }
}
