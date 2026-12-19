package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.LocationType
import org.junit.jupiter.api.Test

class ReleaseMatchTests {
  private fun file(
    id: String,
    filename: String,
    resolution: String? = "2160p",
    source: String? = "WEB-DL",
    codec: String? = "HEVC",
    range: String? = "DV",
  ): ReleaseFingerprint =
    ReleaseFingerprint(id = id, filename = filename, resolution = resolution, source = source, videoCodec = codec, dynamicRange = range)

  @Test
  fun `same group and format wins across episode titles`() {
    val reference = file("ref", "Severance.S01E01.Good.News.About.Hell.2160p.ATVP.WEB-DL.DDP5.1.DV.HEVC-FLUX.mkv")
    val candidates = listOf(
      file("other", "Severance.S01E02.2160p.ATVP.WEB-DL.DDP5.1.DV.HEVC-NTb.mkv"),
      file("flux", "Severance.S01E02.Half.Loop.2160p.ATVP.WEB-DL.DDP5.1.DV.HEVC-FLUX.mkv"),
    )
    assertEquals(ReleaseMatch.Same("flux"), ReleaseMatcher.match(reference, candidates))
  }

  @Test
  fun `identical naming is the strongest match`() {
    val reference = file("ref", "Show.S02E04.1080p.WEB-DL.DDP5.1.H.264-GRP.mkv", resolution = "1080p", codec = "H.264", range = null)
    val candidates = listOf(
      file("near", "Show.S02E05.1080p.WEB-DL.DDP5.1.H.264.REPACK-GRP.mkv", resolution = "1080p", codec = "H.264", range = null),
      file("exact", "Show.S02E05.1080p.WEB-DL.DDP5.1.H.264-GRP.mkv", resolution = "1080p", codec = "H.264", range = null),
    )
    assertEquals(ReleaseMatch.Same("exact"), ReleaseMatcher.match(reference, candidates))
  }

  @Test
  fun `different resolution or hdr is never matched`() {
    val reference = file("ref", "Show.S01E01.2160p.WEB-DL.DV.HEVC-GRP.mkv")
    val lower = file("1080", "Show.S01E02.1080p.WEB-DL.HEVC-GRP.mkv", resolution = "1080p", range = null)
    val hdr = file("hdr", "Show.S01E02.2160p.WEB-DL.HDR.HEVC-GRP.mkv", range = "HDR10")
    assertEquals(ReleaseMatch.NeedsSelection, ReleaseMatcher.match(reference, listOf(lower, hdr)))
    assertEquals(ReleaseMatch.NeedsSelection, ReleaseMatcher.match(reference, listOf(lower)))
  }

  @Test
  fun `close candidates without a clear winner need selection`() {
    val reference = ReleaseFingerprint(id = "ref", resolution = "1080p", source = "WEB-DL", videoCodec = "H.264")
    val first = ReleaseFingerprint(id = "a", resolution = "1080p", source = "WEB-DL", videoCodec = "H.264")
    val second = ReleaseFingerprint(id = "b", resolution = "1080p", source = "WEB-DL", videoCodec = "H.264")
    assertEquals(ReleaseMatch.NeedsSelection, ReleaseMatcher.match(reference, listOf(first, second)))
    assertEquals(ReleaseMatch.Similar("a"), ReleaseMatcher.match(reference, listOf(first)))
  }

  @Test
  fun `probed facts pick the clearly closest version`() {
    val reference = ReleaseFingerprint(
      id = "ref", resolution = "2160p", source = "BluRay", videoCodec = "HEVC",
      audioFormat = "TrueHD Atmos 7.1", dynamicRange = "HDR10", bitDepth = 10,
    )
    val full = ReleaseFingerprint(
      id = "full", resolution = "2160p", source = "BluRay", videoCodec = "HEVC",
      audioFormat = "TrueHD Atmos 7.1", dynamicRange = "HDR10", bitDepth = 10,
    )
    val partial = ReleaseFingerprint(id = "partial", resolution = "2160p")
    assertEquals(ReleaseMatch.Similar("full"), ReleaseMatcher.match(reference, listOf(partial, full)))
  }

  @Test
  fun `a unique version name matches local libraries`() {
    val reference = ReleaseFingerprint(id = "ref", name = "2160p Remux")
    val candidates = listOf(ReleaseFingerprint(id = "a", name = "1080p"), ReleaseFingerprint(id = "b", name = "2160p remux"))
    assertEquals(ReleaseMatch.Similar("b"), ReleaseMatcher.match(reference, candidates))
    val duplicate = candidates + listOf(ReleaseFingerprint(id = "c", name = "2160p Remux"))
    assertEquals(ReleaseMatch.NeedsSelection, ReleaseMatcher.match(reference, duplicate))
  }

  @Test
  fun `a different release group or show is not the same release`() {
    val reference = file("ref", "Show.S01E01.2160p.WEB-DL.DDP5.1.DV.HEVC-FLUX.mkv")
    val group = file("group", "Show.S01E02.2160p.WEB-DL.DDP5.1.DV.HEVC-NTb.mkv")
    val show = file("show", "Other.S01E02.2160p.WEB-DL.DDP5.1.DV.HEVC-FLUX.mkv")
    assertEquals(ReleaseMatch.NeedsSelection, ReleaseMatcher.match(reference, listOf(group, show)))
  }

  @Test
  fun `upcoming scope keeps a fixed window from the start episode`() {
    fun episode(id: String, season: Int, number: Int): SeriesEpisode =
      assertNotNull(
        SeriesEpisode(
          BaseItemDto(
            id = jf(id).jellyfinUUID(), indexNumber = number, locationType = LocationType.FILE_SYSTEM, name = id,
            parentIndexNumber = season, seriesId = jf("show").jellyfinUUID(), type = BaseItemKind.EPISODE,
          ),
        ),
      )
    val episodes = listOf(episode("s0", 0, 1), episode("e1", 1, 1), episode("e2", 1, 2), episode("e3", 1, 3), episode("e4", 1, 4), episode("s2", 2, 1))
    val start = assertNotNull(EpisodeCoordinates(season = 1, episode = 2))
    val scope = EpisodeDownloadScope.Upcoming(from = start, count = 3)
    assertEquals(listOf(jf("e2"), jf("e3"), jf("e4")), scope.select(episodes).map { it.id })
    assertEquals(listOf(jf("e2"), jf("e4")), scope.select(episodes, existingItemIDs = setOf(jf("e3"))).map { it.id })
    val late = assertNotNull(EpisodeCoordinates(season = 1, episode = 4))
    assertEquals(listOf(jf("e4"), jf("s2")), EpisodeDownloadScope.Upcoming(from = late, count = 3).select(episodes).map { it.id })
  }
}
