package app.navigator.core

/**
 * The facts that identify one release of a show, read from one version.
 * "Match selected release" compares them to pick the same release for
 * other episodes. Ported from the web player's episode release matching
 * in `lib/media/resolve-playback.ts`, with probe facts as extra checks.
 */
public data class ReleaseFingerprint(
  val id: String,
  val name: String? = null,
  val filename: String? = null,
  val resolution: String? = null,
  val source: String? = null,
  val videoCodec: String? = null,
  val audioFormat: String? = null,
  val dynamicRange: String? = null,
  val bitDepth: Int? = null,
)

public val JellyfinMediaSource.releaseFingerprint: ReleaseFingerprint
  get() = ReleaseFingerprint(
    id = id,
    name = name,
    filename = filename,
    resolution = resolution,
    source = source,
    videoCodec = videoCodec,
    audioFormat = audioFormat,
    dynamicRange = dynamicRange,
    bitDepth = bitDepth,
  )

/** The result of matching one episode's versions to the selected release. */
public sealed interface ReleaseMatch {
  /** The same file naming, or the same release group and format. */
  public data class Same(val id: String) : ReleaseMatch

  /**
   * The clear best of the close versions, or the only version that
   * does not conflict.
   */
  public data class Similar(val id: String) : ReleaseMatch

  /** No version is close enough. The viewer must choose. */
  public data object NeedsSelection : ReleaseMatch

  public val sourceID: String?
    get() = when (this) {
      is Same -> id
      is Similar -> id
      NeedsSelection -> null
    }
}

public object ReleaseMatcher {
  internal const val exactFile = 1_000
  internal const val groupAndFormat = 900
  internal const val uniqueName = 850
  internal const val minimumSimilarity = 80
  internal const val minimumSpecs = 60
  internal const val margin = 10

  /**
   * The version of the next episode that is the same release as
   * `reference`. A difference in resolution, source, HDR, bit depth,
   * codecs or release group rules a version out. Close versions must
   * win by a clear margin, so the result never guesses.
   */
  public fun match(reference: ReleaseFingerprint, candidates: List<ReleaseFingerprint>): ReleaseMatch {
    val referenceProfile = FileProfile(reference.filename)
    val referenceName = normalized(reference.name)
    val nameCount = candidates.count { referenceName != null && normalized(it.name) == referenceName }
    val scored = candidates.map { candidate ->
      candidate.id to score(reference, referenceProfile, candidate, nameIsUnique = nameCount == 1)
    }
    val ranked = scored.filter { it.second > 0 }.sortedByDescending { it.second }
    val best = ranked.firstOrNull() ?: return ReleaseMatch.NeedsSelection
    if (best.second >= groupAndFormat) return ReleaseMatch.Same(best.first)
    if (best.second >= uniqueName) return ReleaseMatch.Similar(best.first)
    if (candidates.size == 1) return ReleaseMatch.Similar(best.first)
    val runnerUp = ranked.drop(1).firstOrNull()?.second ?: 0
    if (best.second - runnerUp < margin) return ReleaseMatch.NeedsSelection
    return ReleaseMatch.Similar(best.first)
  }

  /** 0 means not the same release. */
  internal fun score(
    reference: ReleaseFingerprint,
    referenceProfile: FileProfile?,
    candidate: ReleaseFingerprint,
    nameIsUnique: Boolean,
  ): Int {
    if (conflicts(reference, candidate)) return 0
    val candidateProfile = FileProfile(candidate.filename)
    if (referenceProfile != null && candidateProfile != null) {
      val a = referenceProfile
      val b = candidateProfile
      if (a.show != b.show) return 0
      if (a.group != null && b.group != null && a.group != b.group) return 0
      if (a.template == b.template) return exactFile
      if (a.group != null && a.group == b.group && a.format == b.format) return groupAndFormat
      val shared = a.tokens.intersect(b.tokens).size
      if (shared >= 4 && (a.format == b.format || a.format.isEmpty() || b.format.isEmpty())) {
        val similarity = 100 * shared / (a.tokens.size + b.tokens.size - shared)
        if (similarity >= minimumSimilarity) return similarity
      }
    }
    // Jellyfin names local versions after the file's quality suffix,
    // so the same name usually means the same release.
    if (nameIsUnique) {
      val name = normalized(reference.name)
      if (name != null && normalized(candidate.name) == name) return uniqueName
    }
    // No usable file names: match the probed facts. The resolution must
    // be known on both sides, and more agreement ranks higher.
    val resolution = normalized(reference.resolution)
    if (resolution == null || normalized(candidate.resolution) != resolution) {
      return if (candidateCountsAsUnknown(reference, candidate)) 1 else 0
    }
    val pairs: List<Pair<String?, String?>> = listOf(
      reference.source to candidate.source,
      reference.videoCodec to candidate.videoCodec,
      reference.audioFormat to candidate.audioFormat,
      reference.dynamicRange to candidate.dynamicRange,
      reference.bitDepth?.toString() to candidate.bitDepth?.toString(),
    )
    val agreeing = pairs.count { normalized(it.first) != null && normalized(it.first) == normalized(it.second) }
    return minOf(minimumSimilarity - 1, minimumSpecs + 4 * agreeing)
  }

  /** True when a known fact differs on both sides. */
  internal fun conflicts(a: ReleaseFingerprint, b: ReleaseFingerprint): Boolean {
    val pairs: List<Pair<String?, String?>> = listOf(
      a.resolution to b.resolution,
      a.source to b.source,
      a.videoCodec to b.videoCodec,
      a.audioFormat to b.audioFormat,
      a.dynamicRange to b.dynamicRange,
      a.bitDepth?.toString() to b.bitDepth?.toString(),
    )
    return pairs.any { pair ->
      val left = normalized(pair.first) ?: return@any false
      val right = normalized(pair.second) ?: return@any false
      left != right
    }
  }

  /**
   * With no resolution on either side and nothing else to compare, a
   * lone version still counts, at the lowest score. `match` accepts it
   * only when it is the only candidate.
   */
  private fun candidateCountsAsUnknown(a: ReleaseFingerprint, b: ReleaseFingerprint): Boolean =
    normalized(a.resolution) == null || normalized(b.resolution) == null

  internal fun normalized(text: String?): String? = text?.trim()?.lowercase()?.nonBlank
}

/**
 * The parts of a release file name that stay the same from episode to
 * episode: the show, the text after the episode number, the release group
 * and the technical tags.
 */
internal data class FileProfile private constructor(
  val show: String,
  val group: String?,
  val template: String,
  val tokens: Set<String>,
  val format: Set<String>,
) {
  companion object {
    private val fileExtension = StreamPattern("""\.(mkv|mp4|m4v|webm|avi|mov|ts)$""")
    private val episode = StreamPattern("""(^|[^a-z0-9])(?:s\d{1,3}[ ._-]*e\d{1,4}|\d{1,3}x\d{1,4})(?![a-z0-9])""")
    private val multiEpisode = StreamPattern("""^[ ._-]*e\d""")
    private val technical = StreamPattern("""\b(?:\d{3,4}p|4k|web[ .-]?(?:dl|rip)|blu[ .-]?ray|hdtv|remux)\b""")
    private val groupTag = StreamPattern("""-([a-z0-9]{2,})$""")
    private val notGroup = StreamPattern(
      """^(?:dl|rip|ray|hdr\d*|sdr|dv|hevc|avc|[hx]26[45]|aac|atmos|opus|proper|repack\d*|internal|\d+p)$""",
    )
    private val word = StreamPattern("[a-z0-9]+")

    /** Tags that describe the format, with their common spellings joined. */
    private val formatTags: Map<String, String> = mapOf(
      "2160p" to "2160p", "4k" to "2160p", "uhd" to "2160p", "1080p" to "1080p", "720p" to "720p", "576p" to "576p", "480p" to "480p",
      "web" to "web", "webdl" to "web", "webrip" to "webrip", "bluray" to "bluray", "blu" to "bluray", "remux" to "remux", "hdtv" to "hdtv",
      "hevc" to "hevc", "x265" to "hevc", "h265" to "hevc", "avc" to "avc", "x264" to "avc", "h264" to "avc", "av1" to "av1",
      "dv" to "dv", "dovi" to "dv", "hdr" to "hdr", "hdr10" to "hdr", "hdr10plus" to "hdr10plus", "sdr" to "sdr",
      "10bit" to "10bit", "atmos" to "atmos", "truehd" to "truehd", "dts" to "dts", "ddp" to "eac3", "ddp5" to "eac3",
      "eac3" to "eac3", "dd" to "ac3", "dd5" to "ac3", "ac3" to "ac3", "aac" to "aac", "flac" to "flac", "opus" to "opus",
    )

    private fun Char.isASCIILetterOrNumber(): Boolean = code < 128 && isLetterOrDigit()

    operator fun invoke(filename: String?): FileProfile? {
      var name = filename?.lowercase()?.nonBlank ?: return null
      name = fileExtension.strip(name)
      val marker = episode.first(name) ?: return null
      val show = name.substring(0, marker.lowerBound).filter { it.isASCIILetterOrNumber() }
      val suffix = name.substring(marker.upperBound).replace("_", ".")
      if (show.isEmpty() || multiEpisode.test(suffix)) return null
      val technicalRange = technical.first(suffix) ?: return null
      val tag = groupTag.value(suffix, group = 1)
      val group = tag?.let { if (notGroup.test(it)) null else it }
      var end = suffix.length
      if (group != null) end -= group.length + 1
      val tags = if (technicalRange.lowerBound <= end) suffix.substring(technicalRange.lowerBound, end) else ""
      val tokens = word.values(tags).toSet()
      return FileProfile(
        show = show,
        group = group,
        template = suffix.filter { it.isASCIILetterOrNumber() },
        tokens = tokens,
        format = tokens.mapNotNull { formatTags[it] }.toSet(),
      )
    }
  }
}
