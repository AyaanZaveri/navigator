package app.navigator.core

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.ChapterInfo
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.RepeatMode

// MARK: Playback session

/**
 * Asks the server how to play an item on the given player, and gathers
 * what the player shows around the video: streams, external subtitles,
 * chapters, file versions and the resume point.
 *
 * AetherEngine direct plays the original file unless a quality cap
 * requires HLS. AVPlayer direct plays what Apple decodes and takes the
 * server's HLS otherwise.
 *
 * `mediaSourceID` picks one of the item's versions (see
 * `mediaVersions(item)`). Nil, or an ID the server no longer lists,
 * plays the server's first source, which is its default.
 */
public suspend fun JellyfinService.playbackSession(
  item: MediaItem,
  client: PlaybackClient,
  mediaSourceID: String? = null,
  streamingQuality: StreamingQuality = StreamingQuality.original,
): PlaybackSession {
  val playerClient = client
  val body = JellyfinService.playbackInfoRequest(
    client = playerClient,
    userID = session.userID,
    streamingQuality = streamingQuality,
  )
  val (info, detail) = coroutineScope {
    val infoRequest = async {
      clientWithTimeout(JellyfinService.playbackInfoTimeout).mediaInfoApi
        .getPostedPlaybackInfo(itemId = item.id.jellyfinUUID(), data = body).content
    }
    val detailRequest = async { playbackDetail(itemID = item.id) }
    infoRequest.await() to detailRequest.await()
  }

  val sources = info.mediaSources
  val source = JellyfinService.source(sources, id = mediaSourceID) ?: throw JellyfinService.ServiceError.NoPlayableSource
  val sourceID = source.id ?: throw JellyfinService.ServiceError.NoPlayableSource

  val streams = JellyfinService.streams(source)
  val resumeTicks = detail?.userData?.playbackPositionTicks ?: item.playbackPositionTicks
  val duration = PlaybackTicks.seconds(source.runTimeTicks ?: detail?.runTimeTicks)

  val url: String
  val headers: Map<String, String>
  val method = JellyfinService.playbackMethod(source, client = playerClient, streamingQuality = streamingQuality)
  if (method == PlaybackMethod.directPlay) {
    val usesHeader = playerClient == PlaybackClient.aether
    url = JellyfinService.staticStreamURL(
      server = session.server,
      itemID = item.id,
      sourceID = sourceID,
      playSessionID = info.playSessionId,
      apiKey = if (usesHeader) null else session.accessToken,
    )
    headers = if (usesHeader) mapOf("Authorization" to authorizationHeader) else emptyMap()
  } else {
    val path = source.transcodingUrl ?: throw JellyfinService.ServiceError.NoPlayableSource
    val transcode = session.server + path
    if (transcode.toHttpUrlOrNull() == null) throw JellyfinService.ServiceError.NoPlayableSource
    url = transcode
    headers = emptyMap()
  }

  return PlaybackSession(
    itemID = item.id,
    mediaSourceID = sourceID,
    playSessionID = info.playSessionId,
    url = url,
    httpHeaders = headers,
    method = method,
    startSeconds = PlaybackTicks.seconds(resumeTicks),
    durationSeconds = if (duration > 0) duration else null,
    container = source.container,
    streams = streams,
    externalSubtitles = JellyfinService.externalSubtitles(
      streams,
      server = session.server,
      itemID = item.id,
      sourceID = sourceID,
      apiKey = session.accessToken,
    ),
    textSubtitleURLs = JellyfinService.textSubtitleURLs(
      streams,
      server = session.server,
      itemID = item.id,
      sourceID = sourceID,
      apiKey = session.accessToken,
    ),
    chapters = JellyfinService.chapters(detail?.chapters ?: emptyList(), server = session.server, itemID = item.id),
    versions = JellyfinService.versions(sources, itemName = item.name),
    technicalLine = JellyfinService.technicalLine(streams),
    hasSegments = source.hasSegments,
    trackDefaults = ServerTrackDefaults(
      audioIndex = source.defaultAudioStreamIndex,
      subtitleIndex = source.defaultSubtitleStreamIndex,
    ),
    streamingQuality = streamingQuality,
    canConvert = source.supportsTranscoding,
    trickplay = Trickplay.select(detail?.trickplay, mediaSourceID = sourceID),
  )
}

/**
 * The item's file versions, in the server's order, for a version
 * picker. Pass a version's `id` to `playbackSession(item, client, mediaSourceID)`.
 * An item can have many: a Stremio-backed server lists dozens of
 * releases for one movie.
 */
public suspend fun JellyfinService.mediaVersions(item: MediaItem): List<MediaVersion> {
  val info = clientWithTimeout(JellyfinService.playbackInfoTimeout).mediaInfoApi
    .getPlaybackInfo(itemId = item.id.jellyfinUUID(), userId = session.userID.jellyfinUUID()).content
  return JellyfinService.versions(info.mediaSources, itemName = item.name)
}

internal fun JellyfinService.Companion.playbackInfoRequest(
  client: PlaybackClient,
  userID: String,
  streamingQuality: StreamingQuality,
): PlaybackInfoDto = PlaybackInfoDto(
  deviceProfile = DeviceProfiles.profile(client, streamingQuality = streamingQuality),
  enableDirectPlay = true,
  enableDirectStream = true,
  enableTranscoding = true,
  maxStreamingBitrate = streamingQuality.maxBitrate ?: DeviceProfiles.maxBitrate,
  userId = userID.jellyfinUUID(),
)

/**
 * Honor the server's decision when capped, but keep Aether's original
 * path unchanged even for formats the server thinks it cannot play.
 */
internal fun JellyfinService.Companion.playbackMethod(
  source: MediaSourceInfo,
  client: PlaybackClient,
  streamingQuality: StreamingQuality,
): PlaybackMethod {
  if (client == PlaybackClient.aether && streamingQuality == StreamingQuality.original) return PlaybackMethod.directPlay
  val cap = streamingQuality.maxBitrate
  val bitrate = source.bitrate
  val exceedsCap = cap != null && bitrate != null && bitrate > cap
  if (source.supportsDirectPlay && !exceedsCap) return PlaybackMethod.directPlay
  if (source.transcodingUrl == null) {
    // some servers never convert (aiostreams). the cap cannot be met there,
    // so play the original instead of failing.
    val playsOriginal = client == PlaybackClient.aether || source.supportsDirectPlay
    if (!source.supportsTranscoding && playsOriginal) return PlaybackMethod.directPlay
    throw JellyfinService.ServiceError.NoPlayableSource
  }
  // a remux cannot lower the bitrate, so an over-cap file needs a transcode.
  return if (source.supportsDirectStream && !exceedsCap) PlaybackMethod.directStream else PlaybackMethod.transcode
}

/**
 * How long a playback lookup may wait for the server's first byte.
 */
// a stremio-backed server gathers every add-on's releases on the first
// lookup for a title: 6 to 11 s measured, more with many add-ons. the
// session's 15 s idle timeout made play fail on those titles.
public val JellyfinService.Companion.playbackInfoTimeout: Double
  get() = 60.0

/**
 * The requested source, or the server's first when the ID is nil or
 * gone. Sources without an ID cannot be played and are skipped.
 */
internal fun JellyfinService.Companion.source(sources: List<MediaSourceInfo>, id: String?): MediaSourceInfo? {
  val playable = sources.filter { it.id != null }
  if (id != null) playable.firstOrNull { it.id == id }?.let { return it }
  return playable.firstOrNull()
}

/**
 * The item with chapters and the latest resume point. Playback still
 * opens without it.
 */
private suspend fun JellyfinService.playbackDetail(itemID: String): BaseItemDto? =
  runCatchingCancellable {
    client.libraryApi.getItem(itemId = itemID.jellyfinUUID(), userId = session.userID.jellyfinUUID()).content
  }.getOrNull()

/** The header that signs media requests, in Jellyfin's `MediaBrowser` form. */
public val JellyfinService.authorizationHeader: String
  get() = JellyfinService.authorization(
    client = client.clientInfo.name,
    device = client.deviceInfo.name,
    deviceID = client.deviceInfo.id,
    version = client.clientInfo.version,
    token = session.accessToken,
  )

internal fun JellyfinService.Companion.authorization(
  client: String,
  device: String,
  deviceID: String,
  version: String,
  token: String?,
): String {
  // swift's filter compares grapheme clusters, so it only drops "\r\n" as a pair; this
  // drops each quote, backslash, carriage return and line feed, which is what it means.
  fun quote(value: String): String = "\"" + value.filterNot { it in "\"\\\r\n" } + "\""
  var header = "MediaBrowser Client=${quote(client)}, Device=${quote(device)}, DeviceId=${quote(deviceID)}, Version=${quote(version)}"
  if (token != null) header += ", Token=${quote(token)}"
  return header
}

// MARK: Reporting

/**
 * Tells the server where playback is, so Continue Watching, other apps
 * and the dashboard see the position.
 */
public suspend fun JellyfinService.reportPlayback(
  event: PlaybackReportSchedule.Event,
  session: PlaybackSession,
  positionSeconds: Double,
  isPaused: Boolean,
  audioStreamIndex: Int? = null,
  subtitleStreamIndex: Int? = null,
  failed: Boolean = false,
) {
  val playback = session
  val ticks = PlaybackTicks.ticks(positionSeconds)
  // the kotlin sdk has no shared PlaybackStateInfo and requires the repeat mode,
  // order and mute flag that swift leaves out; these are the server's defaults.
  val playMethod = when (playback.method) {
    PlaybackMethod.directPlay -> PlayMethod.DIRECT_PLAY
    PlaybackMethod.directStream -> PlayMethod.DIRECT_STREAM
    PlaybackMethod.transcode -> PlayMethod.TRANSCODE
  }
  when (event) {
    PlaybackReportSchedule.Event.start -> client.sessionApi.reportPlaybackStart(
      PlaybackStartInfo(
        audioStreamIndex = audioStreamIndex,
        canSeek = true,
        isPaused = isPaused,
        isMuted = false,
        itemId = playback.itemID.jellyfinUUID(),
        mediaSourceId = playback.mediaSourceID,
        playMethod = playMethod,
        playSessionId = playback.playSessionID,
        positionTicks = ticks,
        subtitleStreamIndex = subtitleStreamIndex,
        repeatMode = RepeatMode.REPEAT_NONE,
        playbackOrder = PlaybackOrder.DEFAULT,
      ),
    )
    PlaybackReportSchedule.Event.progress -> client.sessionApi.reportPlaybackProgress(
      PlaybackProgressInfo(
        audioStreamIndex = audioStreamIndex,
        canSeek = true,
        isPaused = isPaused,
        isMuted = false,
        itemId = playback.itemID.jellyfinUUID(),
        mediaSourceId = playback.mediaSourceID,
        playMethod = playMethod,
        playSessionId = playback.playSessionID,
        positionTicks = ticks,
        subtitleStreamIndex = subtitleStreamIndex,
        repeatMode = RepeatMode.REPEAT_NONE,
        playbackOrder = PlaybackOrder.DEFAULT,
      ),
    )
    PlaybackReportSchedule.Event.stop -> {
      client.sessionApi.reportPlaybackStopped(
        PlaybackStopInfo(
          failed = failed,
          itemId = playback.itemID.jellyfinUUID(),
          mediaSourceId = playback.mediaSourceID,
          playSessionId = playback.playSessionID,
          positionTicks = ticks,
        ),
      )
      // the resume point moved, so a title page asks again.
      titleItems.clear()
    }
  }
}

// MARK: Mapping

internal fun JellyfinService.Companion.staticStreamURL(
  server: String,
  itemID: String,
  sourceID: String,
  playSessionID: String?,
  apiKey: String?,
): String {
  val query = mutableListOf<Pair<String, String?>>(
    "static" to "true",
    "mediaSourceId" to sourceID,
  )
  if (playSessionID != null) query.add("playSessionId" to playSessionID)
  if (apiKey != null) query.add("ApiKey" to apiKey)
  return jellyfinURL(server, "Videos/$itemID/stream", query) ?: throw JellyfinService.ServiceError.NoPlayableSource
}

internal fun JellyfinService.Companion.streams(source: MediaSourceInfo): List<PlaybackStream> =
  (source.mediaStreams ?: emptyList()).mapNotNull { stream ->
    val kind = when (stream.type) {
      MediaStreamType.VIDEO -> PlaybackStream.Kind.video
      MediaStreamType.AUDIO -> PlaybackStream.Kind.audio
      MediaStreamType.SUBTITLE -> PlaybackStream.Kind.subtitle
      else -> return@mapNotNull null
    }
    PlaybackStream(
      index = stream.index,
      kind = kind,
      codec = stream.codec,
      profile = stream.profile,
      language = stream.language,
      title = stream.title,
      displayTitle = stream.displayTitle,
      channels = stream.channels,
      width = stream.width,
      height = stream.height,
      bitDepth = stream.bitDepth,
      // the kotlin sdk reads a missing range type as Unknown where swift has nil.
      videoRange = stream.videoRangeType.serialName,
      isDefault = stream.isDefault,
      isForced = stream.isForced,
      isHearingImpaired = stream.isHearingImpaired,
      isExternal = stream.isExternal,
      isTextSubtitle = stream.isTextSubtitleStream,
    )
  }

/**
 * Text subtitle files next to the video, served as WebVTT. They load
 * without custom headers, so the key travels in the URL.
 */
internal fun JellyfinService.Companion.externalSubtitles(
  streams: List<PlaybackStream>,
  server: String,
  itemID: String,
  sourceID: String,
  apiKey: String,
): List<ExternalSubtitle> =
  streams
    .filter { it.kind == PlaybackStream.Kind.subtitle && it.isExternal && it.isTextSubtitle }
    .mapNotNull { stream ->
      val url = subtitleVTTURL(server, itemID, sourceID, stream.index, apiKey) ?: return@mapNotNull null
      ExternalSubtitle(
        streamIndex = stream.index,
        url = url,
        language = stream.language,
        title = stream.title ?: stream.displayTitle,
        codec = stream.codec,
        isForced = stream.isForced,
        isDefault = stream.isDefault,
      )
    }

/** One text subtitle stream as WebVTT. The server converts any text format, embedded or not. */
internal fun JellyfinService.Companion.subtitleVTTURL(
  server: String,
  itemID: String,
  sourceID: String,
  streamIndex: Int,
  apiKey: String,
): String? = jellyfinURL(
  server,
  "Videos/$itemID/$sourceID/Subtitles/$streamIndex/Stream.vtt",
  listOf("ApiKey" to apiKey),
)

/** WebVTT urls for every text subtitle stream, for the second subtitle track. */
internal fun JellyfinService.Companion.textSubtitleURLs(
  streams: List<PlaybackStream>,
  server: String,
  itemID: String,
  sourceID: String,
  apiKey: String,
): Map<Int, String> =
  streams
    .filter { it.kind == PlaybackStream.Kind.subtitle && it.isTextSubtitle }
    .mapNotNull { stream -> subtitleVTTURL(server, itemID, sourceID, stream.index, apiKey)?.let { stream.index to it } }
    .toMap()

internal fun JellyfinService.Companion.chapters(
  chapters: List<ChapterInfo>,
  server: String,
  itemID: String,
): List<PlaybackChapter> =
  chapters.mapIndexed { index, chapter ->
    val imageURL = chapter.imageTag?.let { tag ->
      jellyfinURL(
        server,
        "Items/$itemID/Images/Chapter/$index",
        listOf("tag" to tag, "maxWidth" to "480", "quality" to "85"),
      )
    }
    PlaybackChapter(name = chapter.name, startSeconds = PlaybackTicks.seconds(chapter.startPositionTicks), imageURL = imageURL)
  }.sortedBy { it.startSeconds }

/**
 * Each file version becomes one choice. A version is named only when the
 * item has more than one.
 */
internal fun JellyfinService.Companion.versions(sources: List<MediaSourceInfo>, itemName: String): List<MediaVersion> {
  val playable = sources.filter { it.id != null }
  return playable.mapNotNull { source ->
    val id = source.id ?: return@mapNotNull null
    val line = technicalLine(streams(source))
    val name = source.name?.trim()
    MediaVersion(
      id = id,
      title = if (playable.size > 1) (if (!name.isNullOrEmpty()) name else itemName) else null,
      technicalLine = line.ifEmpty { null },
      filename = basename(source.path),
      size = source.size?.takeIf { it > 0 },
    )
  }
}

internal fun JellyfinService.Companion.basename(path: String?): String? {
  if (path.isNullOrEmpty()) return null
  var value: String = path
  // okhttp parses only http and https urls, which are the ones swift reads the path from.
  val url = path.toHttpUrlOrNull()
  if (url != null) value = "/" + url.pathSegments.joinToString("/")
  val name = value.split('/', '\\').lastOrNull { it.isNotEmpty() }
  return if (!name.isNullOrEmpty()) name else null
}

// MARK: Technical line

private val videoCodecNames = mapOf(
  "hevc" to "HEVC", "h265" to "HEVC", "h264" to "H.264", "avc" to "H.264", "av1" to "AV1", "vp9" to "VP9",
  "mpeg2video" to "MPEG-2",
)
private val audioCodecNames = mapOf(
  "truehd" to "TrueHD", "eac3" to "EAC3", "ac3" to "AC3", "aac" to "AAC", "flac" to "FLAC", "opus" to "Opus",
  "mp3" to "MP3", "pcm_s16le" to "PCM", "pcm_s24le" to "PCM",
)
private val dtsXProfile = Regex("x\\b|dts:x", RegexOption.IGNORE_CASE)
private val dtsHDProfile = Regex("hd|ma", RegexOption.IGNORE_CASE)

/** A release-style line, such as `2160p DV HDR10 HEVC 10bit TrueHD Atmos 7.1`. */
internal fun JellyfinService.Companion.technicalLine(streams: List<PlaybackStream>): String {
  val video = streams.firstOrNull { it.kind == PlaybackStream.Kind.video }
  val audio = streams.firstOrNull { it.kind == PlaybackStream.Kind.audio }
  val codec = video?.codec?.let { videoCodecNames[it.lowercase()] ?: it.uppercase() }
  val bitDepth = video?.bitDepth?.let { if (it > 8) "${it}bit" else null }
  return listOfNotNull(resolution(video), dynamicRange(video), codec, bitDepth, audioLabel(audio)).joinToString(" ")
}

internal fun JellyfinService.Companion.resolution(video: PlaybackStream?): String? {
  val width = video?.width ?: 0
  val height = video?.height ?: 0
  if (height >= 1800 || width >= 3400) return "2160p"
  if (height >= 900 || width >= 1700) return "1080p"
  if (height >= 650 || width >= 1200) return "720p"
  if (height >= 540) return "576p"
  return if (height > 0) "480p" else null
}

internal fun JellyfinService.Companion.dynamicRange(video: PlaybackStream?): String? {
  val range = video?.videoRange?.uppercase() ?: ""
  if (range.startsWith("DOVI")) return if (range.contains("HDR10")) "DV HDR10" else "DV"
  return when (range) {
    "HDR10PLUS" -> "HDR10+"
    "HDR10" -> "HDR10"
    "HLG" -> "HLG"
    else -> null
  }
}

internal fun JellyfinService.Companion.audioLabel(audio: PlaybackStream?): String? {
  if (audio == null) return null
  val codec = audio.codec?.lowercase() ?: return null
  val profile = audio.profile ?: ""
  val name = if (codec == "dts") {
    when {
      dtsXProfile.containsMatchIn(profile) -> "DTS:X"
      dtsHDProfile.containsMatchIn(profile) -> "DTS-HD"
      else -> "DTS"
    }
  } else {
    audioCodecNames[codec] ?: codec.uppercase()
  }
  val atmos = if (profile.contains("atmos", ignoreCase = true)) " Atmos" else ""
  val channels = when (audio.channels) {
    8 -> " 7.1"
    6 -> " 5.1"
    2 -> " 2.0"
    else -> ""
  }
  return name + atmos + channels
}
