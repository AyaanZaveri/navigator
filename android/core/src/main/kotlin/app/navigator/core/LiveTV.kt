package app.navigator.core

import java.text.Normalizer
import java.time.Instant
import java.util.Locale

/** A TV channel on the server. */
public data class LiveChannel(
  val id: String,
  val name: String,
  val number: String? = null,
  val logo: ImageRef? = null,
  val isFavorite: Boolean = false,
  /** What is on, when the reply that made the channel asked for it. */
  val current: LiveProgram? = null,
  /** The provider's group the channel is in. */
  val group: String? = null,
) {
  internal fun isIn(groups: Set<String>): Boolean = group != null && group in groups
}

/**
 * Names that start with the search, then names with a word that does,
 * then the rest. Each part keeps its order.
 */
// "tsn" is also inside "Sportsnet", which must not come before TSN.
public fun List<LiveChannel>.bestMatches(term: String): List<LiveChannel> {
  val wanted = searchWords(term)
  if (wanted.isEmpty()) return this
  val parts = List(3) { mutableListOf<LiveChannel>() }
  for (channel in this) {
    val name = searchWords(channel.name)
    parts[if (name.startsWith(wanted)) 0 else if (name.contains(" $wanted")) 1 else 2].add(channel)
  }
  return parts.flatten()
}

/** The words of a name, without case, accents or full width forms. */
private fun searchWords(text: String): String {
  val folded = Normalizer.normalize(text, Normalizer.Form.NFKD).uppercase(Locale.ROOT).lowercase(Locale.ROOT)
  val words = StringBuilder()
  var gap = false
  var index = 0
  while (index < folded.length) {
    val point = folded.codePointAt(index)
    index += Character.charCount(point)
    val type = Character.getType(point)
    // the accents that decomposing split off.
    if (type == Character.NON_SPACING_MARK.toInt()) continue
    val isWord = Character.isLetterOrDigit(point) || type == Character.LETTER_NUMBER.toInt() ||
      type == Character.OTHER_NUMBER.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()
    if (!isWord) {
      gap = true
      continue
    }
    if (gap && words.isNotEmpty()) words.append(' ')
    gap = false
    words.appendCodePoint(point)
  }
  return words.toString()
}

/** One program in a channel's schedule. */
public data class LiveProgram(
  val id: String,
  val channelID: String,
  val name: String,
  val episodeTitle: String? = null,
  val overview: String? = null,
  val start: Instant,
  val end: Instant,
) {
  public fun isAiring(at: Instant): Boolean = start <= at && at < end

  /** How much of the program has aired, from 0 to 1. */
  public fun progress(at: Instant): Double {
    val length = seconds(start, end)
    if (length <= 0) return 0.0
    return (seconds(start, at) / length).coerceIn(0.0, 1.0)
  }

  private fun seconds(from: Instant, to: Instant): Double = java.time.Duration.between(from, to).toMillis() / 1000.0
}

/**
 * What the guide lists: every channel, the favorites, one of the
 * provider's groups, or the channels airing one kind of program.
 */
public sealed interface LiveChannelGroup {
  public data object All : LiveChannelGroup

  public data object Favorites : LiveChannelGroup

  /** A provider's own group, such as "NETWORK TV". */
  public data class Named(val name: String) : LiveChannelGroup

  /** Swift's `.category(_)`. The enum `Category` already has that name. */
  public data class InCategory(val category: Category) : LiveChannelGroup

  public enum class Category(public val rawValue: String) {
    news("news"),
    sports("sports"),
    movies("movies"),
    kids("kids"),
    ;

    public val label: String
      get() = when (this) {
        news -> "News"
        sports -> "Sports"
        movies -> "Movies"
        kids -> "Kids"
      }

    /** The channel list's own filter for it. */
    internal val parameter: String
      get() = when (this) {
        news -> "isNews"
        sports -> "isSports"
        movies -> "isMovie"
        kids -> "isKids"
      }

    public companion object {
      public fun fromRawValue(raw: String): Category? = entries.firstOrNull { it.rawValue == raw }
    }
  }

  /** Stable across launches, so the last group can be saved. */
  public val id: String
    get() = when (this) {
      All -> "all"
      Favorites -> "favorites"
      is Named -> "group:$name"
      is InCategory -> "category:${category.rawValue}"
    }

  public val label: String
    get() = when (this) {
      All -> "All channels"
      Favorites -> "Favorites"
      is Named -> name
      is InCategory -> category.label
    }
}

internal val LiveChannelGroup.query: List<Pair<String, String?>>
  get() = when (this) {
    LiveChannelGroup.All -> emptyList()
    LiveChannelGroup.Favorites -> listOf("isFavorite" to "true")
    is LiveChannelGroup.Named -> listOf("genres" to name)
    is LiveChannelGroup.InCategory -> listOf(category.parameter to "true")
  }

public data class LiveChannelPage(val channels: List<LiveChannel>, val total: Int)

/** One way to open a channel. A channel can have several, best first. */
// never log the url: a provider puts the account's name and password in it.
public data class LiveStream(val url: String, val headers: Map<String, String> = emptyMap()) {
  // a data class would print the url.
  override fun toString(): String = "LiveStream"
}

public data class LivePlayback(
  val streams: List<LiveStream>,
  /** Set when the server holds a tuner open until the player closes it. */
  val liveStreamID: String? = null,
)

/**
 * The live TV calls the guide and player make, so tests can stand in for
 * the server.
 */
public interface LiveTVSource {
  public suspend fun hasLiveTV(): Boolean

  public suspend fun liveGroups(): List<LiveChannelGroup>

  public suspend fun liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int): LiveChannelPage

  public suspend fun livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram>

  public suspend fun setLiveFavorite(favorite: Boolean, channelID: String)
}

// MARK: Guide layout

/** One cell of a channel's row in the guide. */
public data class LiveGuideBlock(
  val id: String,
  val content: Content,
  /** The part of it inside the guide. */
  val start: Instant,
  val end: Instant,
) {
  public sealed interface Content {
    public data class Program(val program: LiveProgram) : Content

    /** The server has no schedule for this time. */
    public data object Unknown : Content

    /** The schedule for this time has not arrived. */
    public data object Loading : Content
  }

  val program: LiveProgram? get() = (content as? Content.Program)?.program
}

/** The rules for the guide's time axis, apart from any view. */
public object LiveGuideTimeline {
  /** The time between two labels in the header, in seconds. */
  public const val slot: Double = 30.0 * 60

  /** How far ahead the guide goes, in seconds. */
  public const val length: Double = 24.0 * 60 * 60

  /** Schedules load this much at a time, in seconds. */
  public const val chunk: Double = 6.0 * 60 * 60

  private const val slotSeconds: Long = 30L * 60
  private const val chunkSeconds: Long = 6L * 60 * 60

  public data class Interval(val start: Instant, val end: Instant)

  /**
   * The guide starts at the last half hour, so what is on now begins at
   * the leading edge.
   */
  public fun start(now: Instant): Instant = Instant.ofEpochSecond(Math.floorDiv(now.epochSecond, slotSeconds) * slotSeconds)

  /**
   * The chunk a time falls in. Counted from 1970, not from the guide's
   * start, so a chunk stays loaded when the guide moves on.
   */
  public fun chunk(at: Instant): Int = Math.floorDiv(at.epochSecond, chunkSeconds).toInt()

  public fun interval(ofChunk: Int): Interval =
    Interval(Instant.ofEpochSecond(ofChunk * chunkSeconds), Instant.ofEpochSecond((ofChunk + 1) * chunkSeconds))

  /** The chunks two times span. */
  public fun chunks(from: Instant, to: Instant): IntRange {
    val first = chunk(at = from)
    // the end itself is outside, so a range ending on a boundary does not load one more chunk.
    return first..maxOf(first, chunk(at = to.minusSeconds(1)))
  }

  /**
   * A channel's row from [from] to [to], with no holes and no overlaps:
   * programs clipped to the guide, and filler where there are none.
   * Providers' schedules often overlap by a few minutes; the earlier
   * program keeps its time and the later one starts after it.
   */
  public fun blocks(
    channelID: String,
    programs: List<LiveProgram>,
    loaded: Set<Int>,
    from: Instant,
    to: Instant,
  ): List<LiveGuideBlock> {
    val blocks = ArrayList<LiveGuideBlock>()
    var cursor = from
    for (program in programs) {
      if (!(program.end > from && program.start < to)) continue
      val begin = maxOf(program.start, cursor)
      val stop = minOf(program.end, to)
      // what is left of an overlapped program is not worth a cell under a minute.
      if (stop < begin.plusSeconds(60)) continue
      fill(blocks, channelID, loaded, cursor, begin)
      blocks.add(LiveGuideBlock(program.id, LiveGuideBlock.Content.Program(program), begin, stop))
      cursor = stop
    }
    fill(blocks, channelID, loaded, cursor, to)
    return blocks
  }

  /** Fills a hole with one cell per run of loaded or loading chunks. */
  private fun fill(blocks: MutableList<LiveGuideBlock>, channelID: String, loaded: Set<Int>, from: Instant, to: Instant) {
    if (to <= from) return
    var cursor = from
    while (cursor < to) {
      val isLoaded = chunk(at = cursor) in loaded
      var edge = interval(ofChunk = chunk(at = cursor)).end
      while (edge < to && (chunk(at = edge) in loaded) == isLoaded) edge = interval(ofChunk = chunk(at = edge)).end
      val stop = minOf(edge, to)
      val content = if (isLoaded) LiveGuideBlock.Content.Unknown else LiveGuideBlock.Content.Loading
      blocks.add(LiveGuideBlock("$channelID-${cursor.epochSecond}", content, cursor, stop))
      cursor = stop
    }
  }
}
