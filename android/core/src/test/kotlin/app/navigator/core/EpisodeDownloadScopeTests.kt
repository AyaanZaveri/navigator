package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.jellyfin.sdk.model.serializer.toUUID
import org.junit.jupiter.api.Test

class EpisodeDownloadScopeTests {
  private fun episode(
    id: String,
    season: Int,
    number: Int,
    played: Boolean = false,
    position: Long = 0,
    location: LocationType = LocationType.FILE_SYSTEM,
  ): SeriesEpisode {
    val episode = SeriesEpisode(
      BaseItemDto(
        id = jf(id).toUUID(), indexNumber = number, locationType = location, name = "Episode $number",
        parentIndexNumber = season, seriesId = jf("show").toUUID(), type = BaseItemKind.EPISODE,
        // the kotlin sdk requires play count, favorite and item id, which the swift fixture leaves out.
        userData = UserItemDataDto(
          played = played, key = id, playbackPositionTicks = position,
          playCount = 0, isFavorite = false, itemId = jf(id).toUUID(),
        ),
      ),
    )
    return assertNotNull(episode)
  }

  @Test
  fun `season downloads only playable episodes in that season in order`() {
    val first = episode("first", season = 1, number = 1, played = true)
    val second = episode("second", season = 1, number = 2)
    val virtual = episode("virtual", season = 1, number = 3, location = LocationType.VIRTUAL)
    val later = episode("later", season = 2, number = 1)
    val special = episode("special", season = 0, number = 1)
    val episodes = listOf(later, second, virtual, first, second, special)
    assertEquals(listOf(jf("first"), jf("second")), EpisodeDownloadScope.Season(1).select(episodes).map { it.id })
    assertEquals(listOf(jf("special")), EpisodeDownloadScope.Season(0).select(episodes).map { it.id })
    assertTrue(EpisodeDownloadScope.Season(3).select(episodes).isEmpty())
    assertEquals(1, EpisodeDownloadScope.Season(1).seasonNumber)
    assertNull(EpisodeDownloadScope.All.seasonNumber)
  }

  @Test
  fun `unwatched includes partially watched but not played or existing episodes`() {
    val played = episode("played", season = 1, number = 1, played = true)
    val partial = episode("partial", season = 1, number = 2, position = 60_000_000)
    val existing = episode("existing", season = 1, number = 3)
    val later = episode("later", season = 2, number = 1)
    val virtual = episode("virtual", season = 2, number = 2, location = LocationType.VIRTUAL)
    val episodes = listOf(later, played, existing, partial, virtual)
    assertEquals(
      listOf(jf("partial"), jf("later")),
      EpisodeDownloadScope.Unwatched.select(episodes, existingItemIDs = setOf(jf("existing"))).map { it.id },
    )
    assertEquals(
      listOf(jf("played"), jf("partial"), jf("later")),
      EpisodeDownloadScope.All.select(episodes, existingItemIDs = setOf(jf("existing"))).map { it.id },
    )
    assertTrue(
      EpisodeDownloadScope.Unwatched.select(listOf(played, virtual, existing), existingItemIDs = setOf(jf("existing"))).isEmpty(),
    )
  }
}
