package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ChapterInfo
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.jellyfin.sdk.model.api.VideoRange
import org.jellyfin.sdk.model.api.VideoRangeType
import org.jellyfin.sdk.model.api.AudioSpatialFormat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.api.Test

// the kotlin sdk's generated models require fields the swift memberwise inits leave out.
// these helpers fill them with the values a server sends when it has nothing to say.

private fun sdkStream(
  index: Int,
  type: MediaStreamType,
  codec: String? = null,
  bitDepth: Int? = null,
  height: Int? = null,
  width: Int? = null,
  videoRangeType: VideoRangeType = VideoRangeType.UNKNOWN,
  channels: Int? = null,
  isDefault: Boolean = false,
  language: String? = null,
  profile: String? = null,
  isExternal: Boolean = false,
  isTextSubtitleStream: Boolean = false,
  title: String? = null,
): MediaStream = MediaStream(
  codec = codec,
  language = language,
  title = title,
  videoRange = VideoRange.UNKNOWN,
  videoRangeType = videoRangeType,
  audioSpatialFormat = AudioSpatialFormat.NONE,
  isInterlaced = false,
  isOriginal = false,
  bitDepth = bitDepth,
  channels = channels,
  height = height,
  width = width,
  isDefault = isDefault,
  isForced = false,
  isHearingImpaired = false,
  profile = profile,
  type = type,
  index = index,
  isExternal = isExternal,
  isTextSubtitleStream = isTextSubtitleStream,
  supportsExternalStream = false,
)

private fun sdkSource(
  id: String? = null,
  name: String? = null,
  path: String? = null,
  mediaStreams: List<MediaStream>? = null,
): MediaSourceInfo = MediaSourceInfo(
  protocol = MediaProtocol.FILE,
  id = id,
  path = path,
  type = MediaSourceType.DEFAULT,
  name = name,
  isRemote = false,
  readAtNativeFramerate = false,
  ignoreDts = false,
  ignoreIndex = false,
  genPtsInput = false,
  supportsTranscoding = false,
  supportsDirectStream = false,
  supportsDirectPlay = false,
  isInfiniteStream = false,
  useMostCompatibleTranscodingProfile = false,
  requiresOpening = false,
  requiresClosing = false,
  requiresLooping = false,
  supportsProbing = false,
  hasSegments = false,
  mediaStreams = mediaStreams,
  transcodingSubProtocol = org.jellyfin.sdk.model.api.MediaStreamProtocol.HTTP,
)

class PlaybackMappingTests {
  private val server = "https://demo.jellyfin.org/stable"

  private fun source(id: String = "source", name: String? = null, path: String? = null, streams: List<MediaStream>): MediaSourceInfo =
    sdkSource(id = id, mediaStreams = streams, name = name, path = path)

  private val hdrStreams: List<MediaStream>
    get() = listOf(
      sdkStream(bitDepth = 10, codec = "hevc", height = 2160, index = 0, type = MediaStreamType.VIDEO, videoRangeType = VideoRangeType.DOVI_WITH_HDR10, width = 3840),
      sdkStream(channels = 8, codec = "truehd", index = 1, isDefault = true, language = "eng", profile = "TrueHD + Dolby Atmos", type = MediaStreamType.AUDIO),
      sdkStream(channels = 6, codec = "ac3", index = 2, language = "fre", type = MediaStreamType.AUDIO),
      sdkStream(codec = "subrip", index = 3, isExternal = true, isTextSubtitleStream = true, language = "eng", title = "English SDH", type = MediaStreamType.SUBTITLE),
      sdkStream(codec = "pgssub", index = 4, isTextSubtitleStream = false, language = "jpn", type = MediaStreamType.SUBTITLE),
      sdkStream(index = 5, type = MediaStreamType.EMBEDDED_IMAGE),
    )

  @Test
  fun `technical line reads like a release`() {
    val streams = JellyfinService.streams(source(streams = hdrStreams))
    assertEquals("2160p DV HDR10 HEVC 10bit TrueHD Atmos 7.1", JellyfinService.technicalLine(streams))
  }

  @Test
  fun `technical line for a plain file`() {
    val streams = JellyfinService.streams(
      source(
        streams = listOf(
          sdkStream(bitDepth = 8, codec = "h264", height = 360, index = 0, type = MediaStreamType.VIDEO, videoRangeType = VideoRangeType.SDR, width = 640),
          sdkStream(channels = 2, codec = "aac", index = 1, type = MediaStreamType.AUDIO),
        ),
      ),
    )
    assertEquals("480p H.264 AAC 2.0", JellyfinService.technicalLine(streams))
  }

  @ParameterizedTest
  @CsvSource(
    "'DTS-HD MA', 'DTS-HD 5.1'",
    "'DTS:X', 'DTS:X 5.1'",
    "'', 'DTS 5.1'",
    emptyValue = "",
  )
  fun `dts profiles`(profile: String, label: String) {
    val audio = PlaybackStream(index = 1, kind = PlaybackStream.Kind.audio, codec = "dts", profile = profile, channels = 6)
    assertEquals(label, JellyfinService.audioLabel(audio))
  }

  @Test
  fun `streams keep only audio video and subtitles`() {
    val streams = JellyfinService.streams(source(streams = hdrStreams))
    assertEquals(listOf(0, 1, 2, 3, 4), streams.map { it.index })
    assertEquals(listOf(true, false), streams.filter { it.kind == PlaybackStream.Kind.subtitle }.map { it.isTextSubtitle })
    assertEquals("DOVIWithHDR10", streams[0].videoRange)
  }

  @Test
  fun `external text subtitles become vtt urls with the key`() {
    val streams = JellyfinService.streams(source(streams = hdrStreams))
    val subtitles = JellyfinService.externalSubtitles(streams, server = server, itemID = "item", sourceID = "src", apiKey = "token")
    val subtitle = assertNotNull(subtitles.firstOrNull())
    assertEquals(1, subtitles.size)
    assertEquals("https://demo.jellyfin.org/stable/Videos/item/src/Subtitles/3/Stream.vtt?ApiKey=token", subtitle.url)
    assertEquals("eng", subtitle.language)
    assertEquals("English SDH", subtitle.title)
  }

  @Test
  fun `static stream url matches the mobile app`() {
    val url = JellyfinService.staticStreamURL(server = server, itemID = "item", sourceID = "src", playSessionID = "play", apiKey = null)
    assertEquals("https://demo.jellyfin.org/stable/Videos/item/stream?static=true&mediaSourceId=src&playSessionId=play", url)
  }

  @Test
  fun `chapters are sorted with images when tagged`() {
    // swift also passes ChapterInfo(name: "No start") without a start and expects it dropped.
    // the kotlin sdk types startPositionTicks as a required Long, so that chapter cannot exist.
    // it also requires imageDateModified, which these chapters do not use.
    val chapters = JellyfinService.chapters(
      listOf(
        ChapterInfo(imageTag = "tag1", name = "Two", startPositionTicks = 600_000_000, imagePath = null, imageDateModified = java.time.LocalDateTime.MIN),
        ChapterInfo(name = "One", startPositionTicks = 0, imagePath = null, imageDateModified = java.time.LocalDateTime.MIN, imageTag = null),
      ),
      server = server,
      itemID = "item",
    )
    assertEquals(listOf("One", "Two"), chapters.map { it.name })
    assertEquals(listOf(0.0, 60.0), chapters.map { it.startSeconds })
    assertNull(chapters[0].imageURL)
    assertEquals("https://demo.jellyfin.org/stable/Items/item/Images/Chapter/0?tag=tag1&maxWidth=480&quality=85", chapters[1].imageURL)
  }

  @Test
  fun `versions are named only when there is more than one`() {
    val single = JellyfinService.versions(
      listOf(source(name = "Dracula", path = "/media/Movies/Dracula (1931).mp4", streams = emptyList())),
      itemName = "Dracula",
    )
    assertEquals(listOf<String?>(null), single.map { it.title })
    assertEquals("Dracula (1931).mp4", single.firstOrNull()?.filename)

    val several = JellyfinService.versions(
      listOf(
        source(id = "a", name = "[B&W]", streams = emptyList()),
        source(id = "b", name = null, streams = emptyList()),
      ),
      itemName = "Dracula",
    )
    assertEquals(listOf<String?>("[B&W]", "Dracula"), several.map { it.title })
  }

  @Test
  fun `many versions keep server order and trim names`() {
    // Shaped like a Stremio-backed server's movie: dozens of releases
    // with multi-line names, one of them without an ID.
    val sources = (0 until 50).map { index ->
      source(id = "s$index", name = "4K DV\n▫ BluRay Remux · ${60 + index} GB \n", streams = hdrStreams)
    }.toMutableList()
    sources.add(3, sdkSource(name = "broken"))
    val versions = JellyfinService.versions(sources, itemName = "F1")
    assertEquals(50, versions.size)
    assertEquals((0 until 50).map { "s$it" }, versions.map { it.id })
    assertEquals("4K DV\n▫ BluRay Remux · 60 GB", versions[0].title)
    assertNotNull(versions[0].technicalLine)
  }

  @Test
  fun `source choice falls back to the first playable`() {
    val sources = listOf(sdkSource(name = "no id"), source(id = "a", streams = emptyList()), source(id = "b", streams = emptyList()))
    assertEquals("b", JellyfinService.source(sources, id = "b")?.id)
    assertEquals("a", JellyfinService.source(sources, id = null)?.id)
    assertEquals("a", JellyfinService.source(sources, id = "gone")?.id)
    assertNull(JellyfinService.source(emptyList(), id = "a"))
  }

  @Test
  fun `next episode skips specials and played episodes`() {
    fun episode(id: String, season: Int?, played: Boolean = false): BaseItemDto =
      BaseItemDto(
        id = jf(id).jellyfinUUID(),
        type = BaseItemKind.EPISODE,
        parentIndexNumber = season,
        userData = UserItemDataDto(
          playbackPositionTicks = 0,
          playCount = 0,
          isFavorite = false,
          played = played,
          key = id,
          itemId = jf(id).jellyfinUUID(),
        ),
      )
    val show = listOf(episode("sneak", season = 0), episode("e1", season = 1, played = true), episode("e2", season = 1))
    assertEquals(jf("e2"), JellyfinService.nextEpisode(show)?.id?.jellyfinId())
    val watched = listOf(episode("sneak", season = 0), episode("e1", season = 1, played = true))
    assertEquals(jf("e1"), JellyfinService.nextEpisode(watched)?.id?.jellyfinId())
    assertEquals(jf("s2"), JellyfinService.nextEpisode(listOf(episode("s1", season = 0, played = true), episode("s2", season = 0)))?.id?.jellyfinId())
    assertEquals(jf("x"), JellyfinService.nextEpisode(listOf(episode("x", season = null)))?.id?.jellyfinId())
    assertNull(JellyfinService.nextEpisode(emptyList()))
  }

  @Test
  fun `authorization header quotes every field`() {
    val header = JellyfinService.authorization(client = "Navigator", device = "iPad \"Pro\"", deviceID = "abc", version = "0.1.0", token = "tok")
    assertEquals("""MediaBrowser Client="Navigator", Device="iPad Pro", DeviceId="abc", Version="0.1.0", Token="tok"""", header)
  }

  @Test
  fun `ticks round trip`() {
    assertEquals(125_000_000L, PlaybackTicks.ticks(12.5))
    assertEquals(12.5, PlaybackTicks.seconds(125_000_000))
    assertEquals(0L, PlaybackTicks.ticks(-3.0))
    assertEquals(0L, PlaybackTicks.ticks(Double.NaN))
    assertEquals(0.0, PlaybackTicks.seconds(null))
  }

  @Test
  fun `aether profile direct plays matroska and hdr codecs`() {
    val profile = assertNotNull(DeviceProfiles.aether.directPlayProfiles.firstOrNull())
    val containers = profile.container.split(",").toSet()
    val codecs = profile.videoCodec?.split(",")?.toSet() ?: emptySet()
    assertTrue(containers.containsAll(setOf("mkv", "mp4", "webm", "ts")))
    assertTrue(codecs.containsAll(setOf("hevc", "av1", "h264", "vp9")))
    assertTrue(DeviceProfiles.aether.subtitleProfiles.any { it.format == "pgssub" && it.method == SubtitleDeliveryMethod.EMBED })
  }
}

class PlaybackReportScheduleTests {
  private val start = PlaybackReportSchedule.Event.start
  private val progress = PlaybackReportSchedule.Event.progress
  private val stop = PlaybackReportSchedule.Event.stop

  @Test
  fun `events match the mobile app`() {
    assertEquals(listOf(start, progress), PlaybackReportSchedule.events(started = false, ended = false, closed = false))
    assertEquals(listOf(progress), PlaybackReportSchedule.events(started = true, ended = false, closed = false))
    assertEquals(listOf(stop), PlaybackReportSchedule.events(started = true, ended = true, closed = false))
    assertEquals(listOf(stop), PlaybackReportSchedule.events(started = true, ended = false, closed = true))
    assertEquals(emptyList(), PlaybackReportSchedule.events(started = false, ended = false, closed = true))
  }

  @Test
  fun `first tick starts then progress every fifteen seconds`() {
    val schedule = PlaybackReportSchedule()
    assertEquals(listOf(start, progress), schedule.update(position = 1.0, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 0.0))
    assertEquals(emptyList(), schedule.update(position = 5.0, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 14.9))
    assertEquals(listOf(progress), schedule.update(position = 16.0, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 15.0))
  }

  @Test
  fun `nothing before the first frame`() {
    val schedule = PlaybackReportSchedule()
    assertEquals(emptyList(), schedule.update(position = 3.0, duration = 100.0, ended = false, paused = false, firstFrame = false, now = 0.0))
    assertEquals(emptyList(), schedule.update(position = 0.0, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 0.0))
    assertNull(schedule.lastSample)
  }

  @Test
  fun `waits for the pending resume seek`() {
    val schedule = PlaybackReportSchedule(resumePosition = 600.0)
    assertEquals(emptyList(), schedule.update(position = 0.4, duration = 3600.0, ended = false, paused = false, firstFrame = true, now = 0.0))
    assertEquals(listOf(start, progress), schedule.update(position = 600.2, duration = 3600.0, ended = false, paused = false, firstFrame = true, now = 1.0))
  }

  @Test
  fun `pause and resume report at once`() {
    val schedule = PlaybackReportSchedule()
    schedule.update(position = 1.0, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 0.0)
    assertEquals(listOf(progress), schedule.update(position = 2.0, duration = 100.0, ended = false, paused = true, firstFrame = true, now = 2.0))
    assertEquals(emptyList(), schedule.update(position = 2.0, duration = 100.0, ended = false, paused = true, firstFrame = true, now = 3.0))
    assertEquals(listOf(progress), schedule.update(position = 2.5, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 4.0))
  }

  @Test
  fun `the end stops once and closing after it sends nothing`() {
    val schedule = PlaybackReportSchedule()
    schedule.update(position = 1.0, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 0.0)
    assertEquals(listOf(stop), schedule.update(position = 100.0, duration = 100.0, ended = true, paused = true, firstFrame = true, now = 3.0))
    assertEquals(emptyList(), schedule.update(position = 100.0, duration = 100.0, ended = true, paused = true, firstFrame = true, now = 4.0))
    val closed = schedule.close()
    val closing = assertNotNull(closed)
    assertEquals(emptyList(), closing.events)
  }

  @Test
  fun `closing stops at the last position`() {
    val schedule = PlaybackReportSchedule()
    schedule.update(position = 42.0, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 0.0)
    schedule.update(position = 47.0, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 5.0)
    val closed = schedule.close()
    val closing = assertNotNull(closed)
    assertEquals(listOf(stop), closing.events)
    assertEquals(47.0, closing.sample.position)
  }

  @Test
  fun `closing before any sample sends nothing`() {
    val schedule = PlaybackReportSchedule()
    val closed = schedule.close()
    assertNull(closed)
  }
}
