package app.navigator.core

import java.time.Instant
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A TV channel. Providers list the same channel many times, once per
 * picture size and once per provider, so one channel can stand for several
 * of the server's: the first one, and its [copies].
 */
// the primary constructor holds every field, so `copy` works for all of them. build a new channel with the invoke below.
public data class LiveChannel(
  val id: String,
  /** What the app calls it. */
  val name: String,
  /** The provider's own name for it, with its marks: "CA | Maple Pulse 31 (MP31) [HD]". */
  val serverName: String,
  /** The server's name without the marks. */
  internal val plainName: String,
  /** The same for every copy of a channel. See [ChannelIdentity]. */
  val identity: String,
  /** What the server's name says about the picture. */
  val quality: ChannelQuality,
  val number: String? = null,
  val logo: ImageRef? = null,
  val isFavorite: Boolean = false,
  /** What is on, when the reply that made the channel asked for it. */
  val current: LiveProgram? = null,
  /** The provider's group the channel is in. */
  val group: String? = null,
  /** The server has guide data for it. */
  internal val airs: Boolean = false,
  /** The channel in IPTV-EPG's guide, when that is the source. */
  val listing: EPGListing? = null,
  /** The server's other channels that show the same thing. */
  val copies: List<LiveChannel> = emptyList(),
  /** The game that this row is, with every channel that has it. This channel is then the first of them. */
  // parity: search.live-games
  val game: LiveGame? = null,
) {
  public companion object {
    public operator fun invoke(
      id: String,
      name: String,
      number: String? = null,
      logo: ImageRef? = null,
      isFavorite: Boolean = false,
      current: LiveProgram? = null,
      group: String? = null,
    ): LiveChannel {
      val parsed = ChannelIdentity(name, group = group)
      return LiveChannel(
        id = id, name = name, serverName = name, plainName = parsed.title, identity = parsed.key ?: "id:$id", quality = parsed.quality,
        number = number, logo = logo, isFavorite = isFavorite, current = current, group = group, airs = current != null,
      )
    }
  }

  /** Every one of the server's channels behind this one, in the server's order. */
  public val versions: List<LiveChannel>
    get() = if (copies.isEmpty()) listOf(this) else listOf(copy(copies = emptyList())) + copies

  /** The versions in the order to try them in. */
  public val bestFirst: List<LiveChannel>
    get() = versions.withIndex().sortedWith(compareByDescending<IndexedValue<LiveChannel>> { it.value.quality.rank }.thenBy { it.index })
      .map { it.value }

  /** The server's pictures of it, one for each file. A copy can have one where the first is dead. */
  public val logos: List<ImageRef>
    get() {
      // The tile key needs these on every draw. Stop at the third file without copying the whole list.
      val images = ArrayList<ImageRef>(3)
      if (logo != null) images.add(logo)
      for (copy in copies) {
        val image = copy.logo ?: continue
        if (images.any { it.tag == image.tag }) continue
        images.add(image)
        if (images.size == 3) break
      }
      return images
    }

  /** The viewer marked this one or a copy. */
  public val hasFavorite: Boolean get() = isFavorite || copies.any { it.isFavorite }

  /** Whether anything knows what is on it, so a title without a program is only late. */
  public val hasSchedule: Boolean get() = listing != null || versions.any { it.hasGuide }

  /** Both names of a feed for one event, as in "NHL 11: 10pm Red Wings @ Kings". */
  public data class Event(val feed: String, val name: String)

  public val event: Event?
    get() {
      if (!identity.startsWith("id:") && !eventWords.containsMatchIn(serverName)) return null
      val mark = eventMark.find(name) ?: return null
      if (mark.range.first == 0 || mark.range.last + 1 >= name.length) return null
      return Event(name.substring(0, mark.range.first), name.substring(mark.range.last + 1))
    }

  /** The country in the server's name for it, as the viewer calls it. Null for a channel from home. */
  public val country: String? get() = country(Locale.getDefault())

  /** Its name beside another channel with the same one: "VORN · Spain". */
  public val nameWithCountry: String get() = country?.let { "$name · $it" } ?: name

  /** It is known to be another country's. */
  internal fun isAbroad(home: Locale): Boolean {
    val slash = if (identity.startsWith("id:")) -1 else identity.indexOf('/')
    return slash > 0 && region(identity.substring(0, slash)) != home.country
  }

  private fun region(code: String): String = when (code) {
    "uk" -> "GB"
    "car" -> "029"
    "lam" -> "419"
    else -> code.uppercase(Locale.ROOT)
  }

  internal fun country(locale: Locale): String? {
    if (identity.startsWith("id:")) return null
    val slash = identity.indexOf('/')
    if (slash < 0) return null
    val region = region(identity.substring(0, slash))
    if (region == locale.country) return null
    return Locale("", region).getDisplayCountry(locale).takeIf { it.isNotEmpty() && it != region }
  }

  /** The server's channel to read the schedule of: some copies have none. */
  // a program of the server's set on a copy of the channel counts as guide data, as in swift's didSet.
  // one from iptv-epg says nothing about the server.
  internal val scheduleID: String get() = if (hasGuide) id else copies.firstOrNull { it.hasGuide }?.id ?: id

  internal val hasGuide: Boolean get() = airs || current?.isListed == false

  internal fun isIn(groups: Set<String>): Boolean = group != null && group in groups
}

private val eventWords = Regex(" vs\\.? | @ |\\d ?[ap]m .+ at ", RegexOption.IGNORE_CASE)
private val eventMark = Regex("\\s*[|:]\\s+")

/**
 * Folds copies of a channel into the first of them, so no row moves while
 * a list is read. Swift's struct is changed in place here.
 */
internal class LiveChannelMerger(channels: List<LiveChannel> = emptyList()) {
  private val _rows = ArrayList<LiveChannel>()
  private val places = HashMap<String, Int>()
  private val ids = HashSet<String>()

  val rows: List<LiveChannel> get() = _rows

  init {
    for (channel in channels) add(channel)
  }

  /** Adds a channel and returns its row. The same one twice counts once. */
  fun add(channel: LiveChannel): Int {
    val place = places[channel.identity]
    if (place == null) {
      places[channel.identity] = _rows.size
      ids.addAll(channel.versions.map { it.id })
      _rows.add(channel)
      return _rows.size - 1
    }
    for (copy in channel.versions) {
      if (!ids.add(copy.id)) continue
      var row = _rows[place]
      row = row.copy(copies = row.copies + copy, logo = row.logo ?: copy.logo)
      // one provider writes "HARBOR LIFE" and the next "Harbor Life".
      if (row.listing == null && (copy.listing != null || (shouts(row.name) && !shouts(copy.name)))) {
        row = row.copy(listing = copy.listing, name = copy.name)
      }
      _rows[place] = row
    }
    return place
  }

  fun row(of: String): LiveChannel? = places[of]?.let { _rows[it] }

  /** Changes every copy of one of the server's channels. */
  fun setFavorite(favorite: Boolean, channelID: String) {
    for (index in _rows.indices) {
      var row = _rows[index]
      if (row.id == channelID) row = row.copy(isFavorite = favorite)
      if (row.copies.any { it.id == channelID }) {
        row = row.copy(copies = row.copies.map { if (it.id == channelID) it.copy(isFavorite = favorite) else it })
      }
      _rows[index] = row
    }
  }

  /** A word of capitals only that is too long for initials. */
  private fun shouts(name: String): Boolean =
    name == name.uppercase(Locale.ROOT) && name.split(' ').any { word -> word.count { it.isLetter() } > 4 }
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

  public fun isOver(at: Instant): Boolean = end <= at

  /** It is from IPTV-EPG and not from the server. */
  internal val isListed: Boolean get() = id.startsWith(listedPrefix)

  internal fun on(channelID: String): LiveProgram = copy(channelID = channelID)

  /** How much of the program has aired, from 0 to 1. */
  public fun progress(at: Instant): Double {
    val length = seconds(start, end)
    if (length <= 0) return 0.0
    return (seconds(start, at) / length).coerceIn(0.0, 1.0)
  }

  private fun seconds(from: Instant, to: Instant): Double = java.time.Duration.between(from, to).toMillis() / 1000.0

  internal companion object {
    const val listedPrefix: String = "epg:"
  }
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

public data class LiveChannelPage(
  val channels: List<LiveChannel>,
  val total: Int,
  /** How far the server's answer went. One without a name is not in `channels`. */
  val read: Int = channels.size,
)

/** One way to open a channel. A channel can have several, best first. */
// never log the url: a provider puts the account's name and password in it.
public data class LiveStream(
  val url: String,
  val headers: Map<String, String> = emptyMap(),
  /** The server makes this stream itself, so its picture is not the channel's own. */
  val isConverted: Boolean = false,
) {
  public val isPlaylist: Boolean
    get() = (url.toHttpUrlOrNull()?.encodedPath ?: url.substringBefore('?')).substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT) == "m3u8"

  // a data class would print the url.
  override fun toString(): String = "LiveStream"
}

/** Where a channel's stream comes from, as far as the server says. */
public data class LiveOrigin(
  val name: String,
  /** The name of the provider, not only of this one stream. */
  val isProvider: Boolean,
)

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

  /**
   * The same for channels with copies: the programs name the channel itself.
   * Swift overloads `livePrograms`; the two lists share one JVM signature.
   */
  public suspend fun liveProgramsFor(channels: List<LiveChannel>, from: Instant, to: Instant): List<LiveProgram> {
    val ids = channels.associate { it.scheduleID to it.id }
    return livePrograms(channels.map { it.scheduleID }, from = from, to = to).map { it.on(ids[it.channelID] ?: it.channelID) }
  }

  /** The channels as the app calls them. */
  public suspend fun named(channels: List<LiveChannel>): List<LiveChannel> = channels

  public suspend fun setLiveFavorite(favorite: Boolean, channelID: String)

  /** Channels whose name matches, in the server's order. */
  public suspend fun searchLiveChannels(term: String): List<LiveChannel> = emptyList()

  /** The programs the server finds by name. Many servers find none. */
  public suspend fun searchLivePrograms(term: String): List<LiveProgram> = emptyList()

  /** The provider behind a channel, when the server says. */
  public suspend fun liveOrigin(channelID: String): LiveOrigin? = null

  /** The first channels the group had the last time, to show until the server answers. */
  public suspend fun savedLiveChannels(group: LiveChannelGroup): List<LiveChannel> = emptyList()

  public suspend fun saveLiveChannels(channels: List<LiveChannel>, group: LiveChannelGroup) {}
}

/** A channel as the server listed it, for the next launch. */
// the name is read again when it comes back, so a better reader of names needs no new file.
@Serializable
private class SavedLiveChannel(
  val id: String,
  val name: String,
  val number: String? = null,
  val logo: ImageRef? = null,
  val isFavorite: Boolean = false,
  val group: String? = null,
  val airs: Boolean = false,
  val current: Program? = null,
) {
  @Serializable
  class Program(
    val id: String,
    val name: String,
    val episodeTitle: String? = null,
    val overview: String? = null,
    @Serializable(with = StartupCache.InstantSerializer::class)
    val start: Instant,
    @Serializable(with = StartupCache.InstantSerializer::class)
    val end: Instant,
  )

  constructor(channel: LiveChannel) : this(
    id = channel.id, name = channel.serverName, number = channel.number, logo = channel.logo, isFavorite = channel.isFavorite,
    group = channel.group, airs = channel.airs,
    current = channel.current?.let { Program(it.id, it.name, it.episodeTitle, it.overview, it.start, it.end) },
  )

  val channel: LiveChannel
    get() = LiveChannel(
      id = id, name = name, number = number, logo = logo, isFavorite = isFavorite, group = group,
      current = current?.let { LiveProgram(it.id, channelID = id, name = it.name, episodeTitle = it.episodeTitle, overview = it.overview, start = it.start, end = it.end) },
    ).copy(airs = airs)
}

public suspend fun StartupCache.liveChannels(group: LiveChannelGroup, scope: StartupCache.Scope, now: Instant = Instant.now()): List<LiveChannel> =
  screen("live.${group.id}", ListSerializer(SavedLiveChannel.serializer()), scope, now).orEmpty().map { it.channel }

public suspend fun StartupCache.saveLiveChannels(
  channels: List<LiveChannel>,
  group: LiveChannelGroup,
  scope: StartupCache.Scope,
  now: Instant = Instant.now(),
): Unit = saveScreen(channels.map(::SavedLiveChannel), "live.${group.id}", ListSerializer(SavedLiveChannel.serializer()), scope, now)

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
