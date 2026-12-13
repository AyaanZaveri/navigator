package app.navigator.core

import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType

public data class JellyfinMediaSource(
  val id: String,
  val itemID: String,
  val serverName: String,
  val name: String?,
  val versionTitle: String?,
  val technicalLine: String?,
  val container: String?,
  val sizeBytes: Long?,
  val filename: String?,
  val resolution: String?,
  val source: String?,
  val sizeLabel: String?,
  val videoCodec: String?,
  val audioFormat: String?,
  val dynamicRange: String?,
  val bitDepth: Int?,
  val badges: List<String>,
  val details: List<String>,
  val summary: List<String>,
  val stars: List<Boolean>,
  val hasLightning: Boolean,
  val filterTags: Set<String>,
) {
  public companion object {
    internal operator fun invoke(
      id: String,
      itemID: String,
      serverName: String,
      itemName: String?,
      source: MediaSourceInfo,
      showVersionTitle: Boolean,
    ): JellyfinMediaSource {
      val versionTitle = if (showVersionTitle) source.name?.nonBlank ?: itemName?.nonBlank else null
      val sizeBytes = source.size?.let { if (it > 0) it else null }
      val facts = SourceFacts(source)
      val card = StreamCard(title = versionTitle, technical = facts.line, file = basename(source.path), bytes = sizeBytes)
      return JellyfinMediaSource(
        id = id,
        itemID = itemID,
        serverName = serverName,
        name = source.name?.nonBlank,
        versionTitle = versionTitle,
        technicalLine = facts.line,
        container = source.container,
        sizeBytes = sizeBytes,
        filename = card.filename,
        resolution = card.resolution,
        source = card.source,
        sizeLabel = card.size,
        videoCodec = facts.videoCodec,
        audioFormat = facts.audioFormat,
        dynamicRange = facts.dynamicRange,
        bitDepth = facts.bitDepth,
        badges = card.badges,
        details = card.details,
        summary = card.summary,
        stars = card.stars,
        hasLightning = card.lightning,
        filterTags = card.tags,
      )
    }

    private fun basename(path: String?): String? {
      var value = path?.nonBlank ?: return null
      if (value.lowercase().startsWith("https://") || value.lowercase().startsWith("http://")) {
        // URLComponents(string:) rejects text that is not a valid URL; java.net.URI is as strict.
        val rawPath = runCatching { URI(value) }.getOrNull()?.rawPath ?: return null
        value = percentDecoded(rawPath) ?: return null
      }
      return value.split('/', '\\').last().nonBlank
    }

    /** `removingPercentEncoding`: nil for a broken escape or bytes that are not UTF-8. */
    private fun percentDecoded(text: String): String? {
      val bytes = ByteArrayOutputStream()
      var index = 0
      while (index < text.length) {
        val character = text[index]
        if (character == '%') {
          val high = text.getOrNull(index + 1)?.digitToIntOrNull(16) ?: return null
          val low = text.getOrNull(index + 2)?.digitToIntOrNull(16) ?: return null
          bytes.write(high * 16 + low)
          index += 3
        } else {
          bytes.write(character.toString().toByteArray(Charsets.UTF_8))
          index += 1
        }
      }
      return try {
        Charsets.UTF_8.newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes.toByteArray()))
          .toString()
      } catch (error: CharacterCodingException) {
        null
      }
    }
  }
}

/**
 * A file version in one short line for compact rows (Downloads, the
 * version list): the resolution, the release source and the first format
 * badges. Provider names, emoji, stars and line breaks are left out, so it
 * renders in any font and never wraps into a list of fragments.
 */
public data class MediaVersionSummary internal constructor(
  val resolution: String?,
  val source: String?,
  val badges: List<String>,
) {
  /** The parts to join with " · ", with at most `badgeLimit` badges. */
  public fun parts(badgeLimit: Int = 2): List<String> =
    listOfNotNull(resolution, source) + badges.take(max(0, badgeLimit))

  public companion object {
    public operator fun invoke(title: String?, technical: String?, filename: String? = null): MediaVersionSummary {
      val card = StreamCard(title = title, technical = technical, file = filename, bytes = null)
      return MediaVersionSummary(card.resolution, card.source, card.badges)
    }

    /**
     * Download rows redraw on every progress update. Parsing runs once for
     * each distinct version.
     */
    private val cache = HashMap<String, MediaVersionSummary>()

    internal fun cached(title: String?, technical: String?): MediaVersionSummary {
      val key = (title ?: "") + "\u001F" + (technical ?: "")
      synchronized(cache) { cache[key] }?.let { return it }
      val summary = MediaVersionSummary(title = title, technical = technical)
      synchronized(cache) {
        if (cache.size > 256) cache.clear()
        cache[key] = summary
      }
      return summary
    }
  }
}

/** The same short line a saved download shows for this version. */
public val JellyfinMediaSource.versionSummary: MediaVersionSummary
  get() = MediaVersionSummary(resolution, source, badges)

/** The saved version in one clean line, from the stored title and facts. */
public val DownloadRecord.versionSummary: MediaVersionSummary
  get() = MediaVersionSummary.cached(title = versionTitle, technical = technicalLine)

public data class StreamFilterGroup(
  val label: String,
  val options: List<Option>,
) {
  public data class Option(
    val id: String,
    val label: String,
  ) {
    internal constructor(id: String) : this(id, id)
  }

  public companion object {
    internal val all: List<StreamFilterGroup> = listOf(
      StreamFilterGroup("Resolution", listOf(Option("2160p"), Option("1440p"), Option("1080p"), Option("720p"))),
      StreamFilterGroup(
        "Source",
        listOf(
          Option("bluray", "Blu-ray"), Option("remux", "Remux"), Option("webdl", "WEB-DL"),
          Option("webrip", "WEBRip"), Option("hdtv", "HDTV"), Option("dvd", "DVD"),
        ),
      ),
      StreamFilterGroup(
        "Dynamic range",
        listOf(
          Option("dolby-vision", "Dolby Vision"), Option("hdr10plus", "HDR10+"),
          Option("hdr10", "HDR10"), Option("hdr", "HDR"), Option("sdr", "SDR"),
        ),
      ),
      StreamFilterGroup(
        "Audio",
        listOf(
          Option("atmos", "Dolby Atmos"), Option("truehd", "TrueHD"), Option("dts-x", "DTS:X"),
          Option("dts-hd", "DTS-HD"), Option("ddp", "DD+"), Option("dd", "DD"), Option("dts", "DTS"), Option("aac", "AAC"),
        ),
      ),
      StreamFilterGroup("Video codec", listOf(Option("hevc", "HEVC / H.265"), Option("h264", "H.264"), Option("av1", "AV1"))),
      StreamFilterGroup("Presentation", listOf(Option("imax", "IMAX"))),
    )
  }
}

public data class StreamSelection(
  val serverName: String,
  val sources: List<JellyfinMediaSource>,
) {
  val filterGroups: List<StreamFilterGroup>
    get() {
      val available = sources.flatMapTo(HashSet()) { it.filterTags }
      return StreamFilterGroup.all.map { group ->
        StreamFilterGroup(label = group.label, options = group.options.filter { it.id in available })
      }.filter { it.options.isNotEmpty() }
    }

  /**
   * Jellyfin supplies one provider and already orders its file versions.
   * Filters preserve that order. Choices within a group match with OR.
   */
  public fun filtered(query: String = "", options: Set<String> = emptySet()): List<JellyfinMediaSource> {
    val term = query.nonBlank?.lowercase()
    val groups = StreamFilterGroup.all.map { group -> group.options.map { it.id }.toSet().intersect(options) }.filter { it.isNotEmpty() }
    return sources.filter { source ->
      if (!groups.all { group -> group.any { it in source.filterTags } }) return@filter false
      if (term == null) return@filter true
      val aliases = if ("2160p" in source.filterTags) "2160p 4k uhd" else null
      listOfNotNull(source.versionTitle, source.technicalLine, source.serverName, source.filename, aliases)
        .joinToString(" ").lowercase().contains(term)
    }
  }

  public companion object {
    public const val providerID: String = "jellyfin"
  }
}

/**
 * `reload` skips the local URL cache, so Refresh asks the server again.
 */
public suspend fun JellyfinService.loadMediaSources(itemID: String, itemName: String? = null, reload: Boolean = false): StreamSelection {
  // the okhttp clients behind the sdk keep no http cache, so every load already asks the
  // server again; `reload` stays for callers written against the swift api.
  val response = clientWithTimeout(JellyfinService.playbackInfoTimeout).mediaInfoApi
    .getPlaybackInfo(itemId = itemID.jellyfinUUID(), userId = session.userID.jellyfinUUID())
    .content
  return JellyfinService.streamSelection(
    response.mediaSources,
    itemID = itemID,
    itemName = itemName,
    serverName = session.serverName ?: "Jellyfin",
  )
}

public suspend fun JellyfinService.loadMediaSources(item: MediaItem, reload: Boolean = false): StreamSelection =
  loadMediaSources(itemID = item.id, itemName = item.name, reload = reload)

public suspend fun JellyfinService.loadMediaSources(
  entry: CatalogEntry,
  episode: EpisodeCoordinates? = null,
  index: JellyfinLibraryIndex? = null,
): StreamSelection {
  val empty = StreamSelection(serverName = session.serverName ?: "Jellyfin", sources = emptyList())
  val id = entry.libraryItemID ?: findLibraryItem(kind = entry.title.kind, imdbID = entry.title.id, index = index)
  if (id == null) return empty
  if (entry.title.kind == CatalogKind.series) {
    if (episode == null) return empty
    val found = loadEpisode(seriesID = id, coordinates = episode) ?: return empty
    return loadMediaSources(item = found.item)
  }
  val item = client.libraryApi.getItem(itemId = id.jellyfinUUID(), userId = session.userID.jellyfinUUID()).content
  if (item.type != BaseItemKind.MOVIE || item.locationType == LocationType.VIRTUAL) return empty
  return loadMediaSources(itemID = id, itemName = item.name)
}

internal fun JellyfinService.Companion.streamSelection(
  sources: List<MediaSourceInfo>,
  itemID: String,
  itemName: String?,
  serverName: String,
): StreamSelection {
  val usable = sources.filter { it.id != null }
  return StreamSelection(
    serverName = serverName,
    sources = usable.mapNotNull { source ->
      val id = source.id ?: return@mapNotNull null
      JellyfinMediaSource(
        id = id,
        itemID = itemID,
        serverName = serverName,
        itemName = itemName,
        source = source,
        showVersionTitle = usable.size > 1,
      )
    },
  )
}

private class SourceFacts(source: MediaSourceInfo) {
  val resolution: String?
  val dynamicRange: String?
  val videoCodec: String?
  val bitDepth: Int?
  val audioFormat: String?

  val line: String?
    get() = listOfNotNull(resolution, dynamicRange, videoCodec, bitDepth?.let { if (it > 8) "${it}bit" else null }, audioFormat)
      .joinToString(" ").nonBlank

  init {
    val video = source.mediaStreams?.firstOrNull { it.type == MediaStreamType.VIDEO }
    val audio = source.mediaStreams?.firstOrNull { it.type == MediaStreamType.AUDIO }
    val width = video?.width ?: 0
    val height = video?.height ?: 0
    resolution = when {
      height >= 1800 || width >= 3400 -> "2160p"
      height >= 900 || width >= 1700 -> "1080p"
      height >= 650 || width >= 1200 -> "720p"
      height >= 540 -> "576p"
      height >= 1 -> "480p"
      else -> null
    }
    val range = video?.videoRangeType?.serialName?.uppercase() ?: ""
    dynamicRange = when {
      range.startsWith("DOVI") -> if (range.contains("HDR10")) "DV HDR10" else "DV"
      range == "HDR10PLUS" -> "HDR10+"
      range in listOf("HDR10", "HLG") -> range
      else -> null
    }
    val codecs = mapOf("hevc" to "HEVC", "h265" to "HEVC", "h264" to "H.264", "avc" to "H.264", "av1" to "AV1", "vp9" to "VP9", "mpeg2video" to "MPEG-2")
    videoCodec = video?.codec?.let { codecs[it.lowercase()] ?: it.uppercase() }
    bitDepth = video?.bitDepth
    audioFormat = audioLabel(audio)
  }

  private companion object {
    fun audioLabel(audio: MediaStream?): String? {
      if (audio == null) return null
      val codec = audio.codec?.lowercase()?.nonBlank ?: return null
      val profile = audio.profile ?: ""
      val names = mapOf(
        "truehd" to "TrueHD", "eac3" to "EAC3", "ac3" to "AC3", "aac" to "AAC", "flac" to "FLAC", "opus" to "Opus",
        "mp3" to "MP3", "pcm_s16le" to "PCM", "pcm_s24le" to "PCM",
      )
      val label = if (codec == "dts") {
        if (StreamPattern("""x\b|dts:x""").test(profile)) {
          "DTS:X"
        } else {
          if (StreamPattern("hd|ma").test(profile)) "DTS-HD" else "DTS"
        }
      } else {
        names[codec] ?: codec.uppercase()
      }
      val atmos = if (profile.lowercase().contains("atmos")) " Atmos" else ""
      return label + atmos + (mapOf(8 to " 7.1", 6 to " 5.1", 2 to " 2.0")[audio.channels ?: 0] ?: "")
    }
  }
}

/** An ICU-style regex: case-insensitive, with Unicode `\w`, `\b`, `\d` and `\s`, as NSRegularExpression reads them. */
internal class StreamPattern(pattern: String) {
  /** A match's UTF-16 offsets in the searched text. */
  data class Bounds(val lowerBound: Int, val upperBound: Int)

  val regex: Pattern = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE or Pattern.UNICODE_CHARACTER_CLASS)

  fun first(text: String, group: Int = 0): Bounds? {
    val matcher = regex.matcher(text)
    if (!matcher.find()) return null
    val start = matcher.start(group)
    if (start < 0) return null
    return Bounds(start, matcher.end(group))
  }

  fun value(text: String, group: Int = 0): String? = first(text, group)?.let { text.substring(it.lowerBound, it.upperBound) }

  fun test(text: String): Boolean = first(text) != null

  fun strip(text: String): String = regex.matcher(text).replaceAll("")

  fun stripFirst(text: String): String {
    val range = first(text) ?: return text
    return text.removeRange(range.lowerBound, range.upperBound)
  }

  fun transform(text: String, group: Int = 0, replace: (String) -> String): String {
    val matcher = regex.matcher(text)
    val ranges = ArrayList<Bounds>()
    while (matcher.find()) {
      val start = matcher.start(group)
      if (start >= 0) ranges += Bounds(start, matcher.end(group))
    }
    val result = StringBuilder()
    var start = 0
    for (range in ranges) {
      result.append(text, start, range.lowerBound)
      result.append(replace(text.substring(range.lowerBound, range.upperBound)))
      start = range.upperBound
    }
    return result.append(text, start, text.length).toString()
  }

  fun values(text: String, group: Int = 0): List<String> {
    val matcher = regex.matcher(text)
    val values = ArrayList<String>()
    while (matcher.find()) {
      val start = matcher.start(group)
      if (start >= 0) values += text.substring(start, matcher.end(group))
    }
    return values
  }
}

private typealias StreamLabel = Pair<StreamPattern, String>

private class StreamCard(title: String?, technical: String?, file: String?, bytes: Long?) {
  val resolution: String?
  val source: String?
  val filename: String?
  val size: String?
  val tags: Set<String>
  val badges: List<String>
  val details: List<String>
  val summary: List<String>
  val stars: List<Boolean>
  val lightning: Boolean

  init {
    val lines = unique(listOfNotNull(title, technical).flatMap { splitLines(it) }) { it }
    val filename = file?.let { splitLines(it).joinToString("\n").nonBlank }
      ?: lines.asSequence().mapNotNull { filePart(it) }.firstOrNull()?.first
    this.filename = filename
    val textSize = lines.asSequence().mapNotNull { displaySize.value(it) }.firstOrNull()
    size = bytes?.let { fileSize(it) } ?: textSize
    val standalone = lines.filter { isTechnical(it) }.joinToString(" ")
    val contexts = listOfNotNull(filename, title, technical).map { releaseContext(it) } + standalone
    val matchedResolution = contexts.asSequence().mapNotNull { normalizedResolution(it) }.firstOrNull()
    val sourceTags = matches(sourcePatterns, contexts)
    val ranges = matches(rangePatterns, contexts).toMutableList()
    if ("hdr" in ranges && "sdr" !in ranges && "hdr10" !in ranges && "hdr10plus" !in ranges) {
      val explicit = rangePatterns.firstOrNull { it.second in listOf("hdr10", "hdr10plus") && it.first.test(standalone) }
      if (explicit != null) ranges += explicit.second
    }
    if (ranges.any { it != "sdr" } && "hdr" !in ranges) ranges += "hdr"
    val audio = matches(audioPatterns, contexts)
    val video = matches(videoPatterns, contexts)
    val imax = contexts.any { imaxPattern.test(it) }
    tags = (listOfNotNull(matchedResolution) + sourceTags + ranges + audio + video + (if (imax) listOf("imax") else emptyList())).toSet()
    val searchable = (lines + listOfNotNull(filename)).joinToString("\n")
    resolution = matchedResolution ?: normalizedResolution(searchable)
    val presentationSource = sourcePattern.value(searchable, group = 1)?.let { separators.strip(it.lowercase()) }
    val sourceTag = if ("remux" in sourceTags) "remux" else sourceTags.firstOrNull()
    source = if (presentationSource != null && sourceTag == "bluray" && presentationSource in listOf("bdrip", "brrip")) {
      releaseLabels[presentationSource]
    } else {
      sourceTag?.let { label(it) } ?: presentationSource?.let { if (it == "webdl") "WEB-DL" else releaseLabels[it] }
    }
    val specificRange = ranges.any { it in listOf("dolby-vision", "hdr10", "hdr10plus") }
    val rangeBadges = StreamFilterGroup.all[2].options.filter {
      it.id in ranges && (!specificRange || it.id != "hdr")
    }.map { it.label }
    val videoBadges = matches(displayVideo, contexts).map { videoLabels[it] ?: it }
    val audioBadges = matches(displayAudio, contexts).toMutableList()
    if ("dts-hd" in audioBadges || "dts-x" in audioBadges) audioBadges.removeAll { it == "dts" }
    val channels = contexts.asSequence()
      .filter { context -> displayAudio.any { it.first.test(context) } }
      .mapNotNull { channelsPattern.value(it, group = 1) }
      .firstOrNull()
    badges = (if (imax) listOf("IMAX") else emptyList()) + rangeBadges + videoBadges + audioBadges.map { label(it) } + listOfNotNull(channels)
    val starLine = starsPattern.value(lines.filter { !filePattern.test(it) }.joinToString("\n"))
    // swift reads Characters, so a star and its emoji presentation selector count once.
    stars = graphemes(starLine ?: "").mapNotNull { character ->
      when (character) {
        "☆", "☆️" -> false
        "★", "★️", "⭐", "⭐️" -> true
        else -> null
      }
    }
    lightning = lines.any { it.contains("⚡") }
    details = cardDetails(lines, filename = filename, sizes = listOfNotNull(textSize, size))
    summary = details.filter { !isTechnical(it) }
  }

  private companion object {
    val resolutionPattern = StreamPattern("""(?<![a-z0-9])(4320p|2160p|1440p|1080p|720p|576p|480p|360p|8k|4k|uhd)(?![a-z0-9])""")
    val sourcePattern = StreamPattern(
      """(?<![a-z0-9])(web[ ._-]*dl|web[ ._-]*rip|blu[ ._-]*ray|bd[ ._-]*rip|br[ ._-]*rip|dvd[ ._-]*rip|hdtv|remux|hdcam|cam|telesync|telecine)(?![a-z0-9])""",
    )
    val releaseStart = StreamPattern(
      """\b(?:\d{3,4}p|4k|8k|uhd|blu[ .-]?ray|bd[ .-]?rip|br[ .-]?rip|web[ .-]?(?:dl|rip)|hdtv|remux|dvd[ .-]?rip)\b""",
    )
    val starsPattern = StreamPattern("""[★☆⭐](?:[️ \t]*[★☆⭐])*️?""")
    val filePattern = StreamPattern("""\.(mkv|mp4|webm|avi|mov|m4v|m2ts|ts)\b""")
    val filePrefix = StreamPattern("""^(?:(?:📄|📑|📁|📂|🗎|📃)\s*|(?:file(?:name)?\s*:\s*))""")
    val channelsPattern = StreamPattern("""(?<!\d)([1-7]\.[01])(?!\d|\s*(?:[KMGT]i?B|Mbps)\b)""")
    val displaySize = StreamPattern("""(?<![\w.])\d+(?:[.,]\d+)?\s*(?:[KMGT]i?B)(?![\w/]|\s*/\s*s\b)""")
    val imaxPattern = StreamPattern("""\bimax(?:[ ._-]+enhanced)?\b""")
    val videoToken = StreamPattern("""\b(?:[hx][ .-]?26[45]|avc|hevc|av1|vp9|mpeg[ .-]?2|xvid|divx|vc[ .-]?1)\b""")
    val audioToken = StreamPattern(
      """\b(?:aac|opus|vorbis|mp3|flac|pcm|dts(?:[ .:-]?(?:hd|ma|hra|x))?|true[ .-]?hd|e?[ .-]?ac[ .-]?3|ddp?|atmos)\b""",
    )
    val codecTokens = StreamPattern(
      """\b(?:[hx][ .-]?26[45]|avc|hevc|av1|vp9|mpeg[ .-]?2|xvid|divx|vc[ .-]?1|aac|opus|vorbis|mp3|flac|pcm|dts(?:[ .:-]?(?:hd|ma|hra|x))?|true[ .-]?hd|e?[ .-]?ac[ .-]?3|ddp?|atmos|dv|dovi|hdr10\+?|hdr|dolby[ .-]?vision|[0-9][ .][01]|(?:8|10|12)[ .-]?bit)\b""",
    )
    val sourcePatterns: List<StreamLabel> = listOf(
      StreamPattern("""\b(?:blu[ .-]?ray|bd[ .-]?rip|br[ .-]?rip)\b""") to "bluray",
      StreamPattern("""\bremux\b""") to "remux",
      StreamPattern("""\bweb[ .-]?dl\b""") to "webdl",
      StreamPattern("""\bweb[ .-]?rip\b""") to "webrip",
      StreamPattern("""\bhdtv(?:rip)?\b""") to "hdtv",
      StreamPattern("""\bdvd[ .-]?(?:rip|mux)\b""") to "dvd",
    )
    val rangePatterns: List<StreamLabel> = listOf(
      StreamPattern("""\b(?:dv|dovi|dolby[ ._-]?vision)\b""") to "dolby-vision",
      StreamPattern("""\bhdr10(?:\+|[ ._-]?plus)""") to "hdr10plus",
      StreamPattern("""\bhdr10\b(?!\+|[ ._-]?plus)""") to "hdr10",
      StreamPattern("""\b(?:hdr|hlg)\b""") to "hdr",
      StreamPattern("""\bsdr\b""") to "sdr",
    )
    val audioPatterns: List<StreamLabel> = listOf(
      StreamPattern("""\batmos\b""") to "atmos",
      StreamPattern("""\btrue[ ._-]?hd\b""") to "truehd",
      StreamPattern("""\bdts[ ._:-]?x\b""") to "dts-x",
      StreamPattern("""\bdts[ ._-]?hd\b""") to "dts-hd",
      StreamPattern("""\bddp(?=\b|\d)|\bdd\s*\+|\bdolby[ ._-]?digital[ ._-]?plus\b|\be[ ._-]?ac[ ._-]?3\b""") to "ddp",
      StreamPattern("""(?<!\be[ ._-])(?<!\be)\bac[ ._-]?3\b|\bdd(?!\s*\+|p|[ ._-]+digital[ ._-]+plus)(?=\b|\d)""") to "dd",
      StreamPattern("""\bdts\b(?![ ._:-]?(?:hd|x)\b)""") to "dts",
      StreamPattern("""\baac(?=\b|\d)""") to "aac",
    )
    val videoPatterns: List<StreamLabel> = listOf(
      StreamPattern("""\b(?:hevc|[hx][ ._-]?265)\b""") to "hevc",
      StreamPattern("""\b(?:avc|[hx][ ._-]?264)\b""") to "h264",
      StreamPattern("""\bav1\b""") to "av1",
    )
    val displayAudio: List<StreamLabel> = audioPatterns.take(7).filter { it.second != "dts" } + listOf(
      StreamPattern("""\baac\b""") to "aac",
      StreamPattern("""\bopus\b""") to "Opus",
      StreamPattern("""\bflac\b""") to "FLAC",
      StreamPattern("""\bdts\b""") to "dts",
    )
    val displayVideo: List<StreamLabel> = videoPatterns + listOf(StreamPattern("""\bvp9\b""") to "VP9")
    val releaseLabels: Map<String, String> = mapOf(
      "webdl" to "WebDL", "webrip" to "WebRip", "bluray" to "Blu-ray", "bdrip" to "BDRip", "brrip" to "BRRip",
      "dvdrip" to "DVDRip", "hdtv" to "HDTV", "remux" to "Remux", "hdcam" to "HDCAM", "cam" to "CAM",
      "telesync" to "Telesync", "telecine" to "Telecine",
    )
    val zeroWidth = StreamPattern("""[​-‏⁠﻿]""")
    val lightningPattern = StreamPattern("""⚡️?""")
    val technicalNoise = StreamPattern("""[\s\p{P}\p{S}]|\b(?:8|10|12)[ ._-]?bit\b|\b(?:audio|video|codecs?)\s*:|️""")
    val separators = StreamPattern("""[ ._-]""")
    val underscores = StreamPattern("""_+""")
    val bracketTags = StreamPattern("""\[([^\]]+)\]""")
    val imaxBeforeRelease = StreamPattern("""\bimax(?:[ .-]+enhanced)?[ .-]+$""")
    val tagPunctuation = StreamPattern("""[\s.\-+:\[\](),|/]""")
    val streamHeading = StreamPattern("""^\s*(?:audio|video|codecs?)\s*:""")
    val channelLayout = StreamPattern("""\b[1-7][ .][01]\b""")
    val identityNoise = StreamPattern("""[\s._-]+""")
    val sizeMarker = StreamPattern("""(?:📦|💾|💽)️?|\b(?:file\s+)?size\s*:""")
    val emptyBrackets = StreamPattern("""\[\s*\]|\(\s*\)|\{\s*\}""")
    val headingNoise = StreamPattern("""[\s\p{P}️]""")
    val newlines = Regex("[\\n\\u000B\\u000C\\r\\u0085\\u2028\\u2029]")

    val videoLabels: Map<String, String> = mapOf("hevc" to "HEVC", "h264" to "H.264", "av1" to "AV1")
    val labels: Map<String, String> = StreamFilterGroup.all.flatMap { it.options }.associate { it.id to it.label }

    fun label(value: String): String = labels[value] ?: value

    fun matches(labels: List<StreamLabel>, contexts: List<String>): List<String> {
      for (context in contexts) {
        val values = labels.filter { it.first.test(context) }.map { it.second }
        if (values.isNotEmpty()) return values
      }
      return emptyList()
    }

    fun normalizedResolution(text: String): String? {
      val value = resolutionPattern.value(text, group = 1)?.lowercase() ?: return null
      return if (value == "8k") "4320p" else if (value in listOf("4k", "uhd")) "2160p" else value
    }

    fun splitLines(text: String): List<String> =
      zeroWidth.strip(text).split(newlines).mapNotNull { it.collapsedWhitespace().nonBlank }

    fun releaseContext(raw: String): String {
      val text = underscores.regex.matcher(zeroWidth.strip(raw)).replaceAll(" ")
      val tags = bracketTags.values(text, group = 1)
      var start = releaseStart.first(text)?.lowerBound
      val current = start
      if (current != null) {
        val prefix = text.substring(0, current)
        val match = imaxBeforeRelease.value(prefix)
        if (match != null) start = current - match.length
      }
      val video = videoToken.first(text)?.lowerBound
      if (video != null && video < (start ?: text.length)) {
        val prefix = text.substring(video, start ?: text.length)
        val onlyTags = tagPunctuation.strip(codecTokens.strip(prefix)).isEmpty()
        if (onlyTags && (start != null || audioToken.test(prefix) || tags.isNotEmpty())) start = video
      }
      val tail = when {
        start != null -> text.substring(start)
        streamHeading.test(text) || (audioToken.test(text) && channelLayout.test(text)) -> text
        else -> ""
      }
      return (tags + tail).joinToString(" ")
    }

    /** The file name in a line and the text after it. */
    fun filePart(original: String): Pair<String, String>? {
      val line = filePrefix.strip(original).trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }
      val match = filePattern.first(line) ?: return null
      return line.substring(0, match.upperBound) to line.substring(match.upperBound).trimDecorations()
    }

    fun fileIdentity(file: String): String = identityNoise.strip(Normalizer.normalize(file.lowercase(), Normalizer.Form.NFC))

    fun fileSize(bytes: Long): String? {
      if (bytes <= 0) return null
      val units = listOf("B", "KB", "MB", "GB", "TB")
      val index = min(units.size - 1, floor(log2(bytes.toDouble()) / 10).toInt())
      val value = bytes.toDouble() / 1024.0.pow(index)
      return posixDecimal(value, minimumFractionDigits = 0, maximumFractionDigits = 2) + " " + units[index]
    }

    fun isTechnical(line: String): Boolean {
      val patterns = listOf(resolutionPattern, sourcePattern, starsPattern, lightningPattern) +
        (displayAudio + displayVideo + rangePatterns).map { it.first } + listOf(imaxPattern)
      val hasTechnicalMarker = patterns.any { it.test(line) }
      val channelFree = channelsPattern.stripFirst(line)
      val cleaned = patterns.fold(channelFree) { text, pattern -> pattern.stripFirst(text) }
      return hasTechnicalMarker && technicalNoise.strip(cleaned).isEmpty()
    }

    fun cardDetails(lines: List<String>, filename: String?, sizes: List<String>): List<String> {
      val identity = filename?.let { fileIdentity(it) }
      val sizeIDs = sizes.map { size -> size.uppercase().filter { !it.isWhitespace() } }.toSet()
      val values = lines.mapNotNull { original ->
        var line = original
        if (identity != null) {
          val part = filePart(line)
          if (part != null && fileIdentity(part.first) == identity) line = part.second
        }
        val withoutSize = displaySize.transform(line) { size ->
          if (size.uppercase().filter { !it.isWhitespace() } in sizeIDs) "" else size
        }
        if (withoutSize != line) line = sizeMarker.strip(withoutSize)
        stripHeading(line.collapsedWhitespace().trimDecorations())
      }
      return unique(values) { it }
    }

    fun stripHeading(line: String): String? {
      if (filePattern.test(line)) return line
      val lead = resolutionPattern.first(line)?.lowerBound
      // swift tests whole Characters: "⚡️" with its selector counts, a bare "⚡" does not.
      val leadingResolution = lead?.let { start ->
        graphemes(line.substring(0, start)).all { it.isWhitespaceCharacter() || it in listOf("⚡️", "[", "(", "{") }
      } ?: false
      val patterns = listOf(resolutionPattern, sourcePattern, starsPattern, lightningPattern)
      val removed = patterns.fold(line) { text, pattern -> pattern.stripFirst(text) }
      val remainder = emptyBrackets.strip(removed).collapsedWhitespace().trimDecorations()
      if (patterns.any { it.test(line) } && headingNoise.strip(remainder).isEmpty()) return null
      return if (leadingResolution) remainder.nonBlank else line.nonBlank
    }

    /** `trimmingCharacters(in:)` with whitespace, newlines and the "·|:–-" decorations. */
    fun String.trimDecorations(): String = trim { it.isWhitespace() || it in "·|:–-" }

    /** Whitespace runs as single spaces, with none at either end, as `split(whereSeparator:)` and `joined` give. */
    fun String.collapsedWhitespace(): String {
      val builder = StringBuilder()
      var pending = false
      for (character in this) {
        if (character.isWhitespace()) {
          if (builder.isNotEmpty()) pending = true
        } else {
          if (pending) builder.append(' ')
          pending = false
          builder.append(character)
        }
      }
      return builder.toString()
    }

    fun String.isWhitespaceCharacter(): Boolean {
      val first = codePointAt(0)
      return Character.isWhitespace(first) || Character.isSpaceChar(first)
    }

    /** The text as Swift Characters (extended grapheme clusters). */
    fun graphemes(text: String): List<String> {
      if (text.isEmpty()) return emptyList()
      val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
      iterator.setText(text)
      val result = ArrayList<String>()
      var start = iterator.first()
      var end = iterator.next()
      while (end != BreakIterator.DONE) {
        result += text.substring(start, end)
        start = end
        end = iterator.next()
      }
      return result
    }
  }
}
