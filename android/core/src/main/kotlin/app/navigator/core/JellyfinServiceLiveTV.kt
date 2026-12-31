package app.navigator.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jellyfin.sdk.api.client.extensions.get
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.model.api.MediaSourceInfo

/**
 * Live TV replies, read loosely: one odd field on one of thousands of
 * channels must not fail the page.
 */
@Serializable
internal class LiveRows(
  @SerialName("Items") val items: List<Row>? = null,
  @SerialName("TotalRecordCount") val total: Int? = null,
) {
  @Serializable
  class Row(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("ChannelNumber") val number: String? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String>? = null,
    @SerialName("UserData") val userData: UserState? = null,
    @SerialName("ChannelId") val channelID: String? = null,
    @SerialName("EpisodeTitle") val episodeTitle: String? = null,
    @SerialName("Overview") val overview: String? = null,
    // text, because the sdk's decoder has no rule for Instant and a bad date drops only its row.
    @SerialName("StartDate") val start: String? = null,
    @SerialName("EndDate") val end: String? = null,
    @SerialName("CurrentProgram") val current: Airing? = null,
    @SerialName("Genres") val genres: List<String>? = null,
  ) {
    val channel: LiveChannel?
      get() {
        val id = id ?: return null
        val name = name?.nonBlank ?: return null
        return LiveChannel(
          id = id,
          name = name,
          number = number?.nonBlank,
          logo = imageTags?.get("Primary")?.let { ImageRef(itemID = id, kind = ImageRef.Kind.primary, tag = it) },
          isFavorite = userData?.isFavorite ?: false,
          current = current?.program(channelID = id),
          group = genres?.firstOrNull()?.nonBlank,
        )
      }

    val program: LiveProgram?
      get() = liveProgram(id, channelID, name, episodeTitle, overview, start, end)
  }

  @Serializable
  class UserState(@SerialName("IsFavorite") val isFavorite: Boolean? = null)

  /** What a channel in the list has on now. */
  @Serializable
  class Airing(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("EpisodeTitle") val episodeTitle: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("StartDate") val start: String? = null,
    @SerialName("EndDate") val end: String? = null,
  ) {
    fun program(channelID: String): LiveProgram? = liveProgram(id, channelID, name, episodeTitle, overview, start, end)
  }
}

private fun liveProgram(
  id: String?,
  channelID: String?,
  name: String?,
  episodeTitle: String?,
  overview: String?,
  start: String?,
  end: String?,
): LiveProgram? {
  val programName = name?.nonBlank ?: return null
  val from = liveDate(start) ?: return null
  val to = liveDate(end) ?: return null
  if (id == null || channelID == null || to <= from) return null
  return LiveProgram(
    id = id,
    channelID = channelID,
    name = programName,
    episodeTitle = episodeTitle?.nonBlank,
    overview = overview?.nonBlank,
    start = from,
    end = to,
  )
}

// servers write three or seven decimals, and some leave the zone out, which means utc.
private fun liveDate(text: String?): Instant? {
  if (text == null) return null
  return runCatching { OffsetDateTime.parse(text).toInstant() }
    .recoverCatching { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC) }
    .getOrNull()
}

/** What a channel's streams are called. */
@Serializable
internal class LiveSources(
  @SerialName("MediaSources") val sources: List<Source>? = null,
) {
  @Serializable
  class Source(
    @SerialName("Name") val name: String? = null,
    @SerialName("aiostreams") val extra: Extra? = null,
  ) {
    @Serializable
    class Extra(val addon: String? = null)
  }

  val origin: LiveOrigin?
    get() {
      val source = sources?.firstOrNull() ?: return null
      source.extra?.addon?.nonBlank?.let { return LiveOrigin(name = it, isProvider = true) }
      // a name of several lines is a whole description.
      return source.name?.nonBlank?.let { if (it.any { character -> character == '\n' || character == '\r' }) null else LiveOrigin(it, isProvider = false) }
    }
}

/** The server's ID for each channel group's name. */
internal class LiveGroupMemory {
  private val ids = ConcurrentHashMap<String, String>()

  fun id(of: String): String? = ids[of]

  fun keep(rows: List<LiveRows.Row>) {
    for (row in rows) {
      val id = row.id ?: continue
      val name = row.name?.nonBlank ?: continue
      ids[name] = id
    }
  }
}

/** Swift conforms `JellyfinService` to `LiveTVSource`; this wraps the service and forwards. */
public class JellyfinLiveTVSource(public val service: JellyfinService) : LiveTVSource {
  override suspend fun hasLiveTV(): Boolean = service.hasLiveTV()

  override suspend fun liveGroups(): List<LiveChannelGroup> = service.liveGroups()

  override suspend fun liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int): LiveChannelPage =
    service.liveChannels(group, startIndex = startIndex, limit = limit)

  override suspend fun livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram> =
    service.livePrograms(channelIDs, from = from, to = to)

  override suspend fun savedLiveChannels(group: LiveChannelGroup): List<LiveChannel> =
    StartupCache.shared.liveChannels(group, StartupCache.Scope(service.session))

  override suspend fun saveLiveChannels(channels: List<LiveChannel>, group: LiveChannelGroup) {
    // a failed save only means the next launch waits for the server again.
    runCatchingCancellable { StartupCache.shared.saveLiveChannels(channels, group, StartupCache.Scope(service.session)) }
  }

  override suspend fun setLiveFavorite(favorite: Boolean, channelID: String) {
    service.setLiveFavorite(favorite, channelID = channelID)
  }

  override suspend fun searchLiveChannels(term: String): List<LiveChannel> = service.searchLiveChannels(term)

  override suspend fun searchLivePrograms(term: String): List<LiveProgram> = service.searchLivePrograms(term)

  override suspend fun liveOrigin(channelID: String): LiveOrigin? = service.liveOrigin(channelID)
}

// the replies are long, and the callers are on the main thread, so these decode off it.
private suspend fun JellyfinService.liveRows(path: String, query: Map<String, Any?>): LiveRows =
  withContext(Dispatchers.Default) { client.get<LiveRows>(path, queryParameters = query).content }

/** Whether the server shows this user a Live TV library. */
// the library list, not the user policy: aiostreams serves live tv while
// its policy says the user may not use it.
public suspend fun JellyfinService.hasLiveTV(): Boolean {
  val rows = client.get<LibraryViewRows>("/UserViews", queryParameters = mapOf("userId" to session.userID)).content
  return rows.items?.any { it.collectionType?.lowercase() == "livetv" } ?: false
}

/**
 * The groups the guide can filter by, checked against the server.
 *
 * A server that serves a playlist keeps the provider's groups as the
 * channels' genres. One with a tuner has no groups, but can filter by
 * what is on. A server ignores a filter it does not know and returns
 * every channel, so the groups count only when a name that no group has
 * finds nothing, and a category only when it shortens the list.
 *
 * Throws when the server does not answer, so that nobody takes a bad
 * moment for a server without groups.
 */
public suspend fun JellyfinService.liveGroups(): List<LiveChannelGroup> = coroutineScope {
  val names = liveGenres().mapNotNull { it.name?.nonBlank }
  val first = names.firstOrNull()
  if (first != null) {
    // not the totals: aiostreams only counts one page ahead until it has read
    // its whole list, so one group and every channel can both say 101.
    val known = async { liveCount(LiveChannelGroup.Named(first)) }
    val unknown = async { liveCount(LiveChannelGroup.Named(MISSING_GROUP)) }
    if (known.await() > 0 && unknown.await() == 0) {
      return@coroutineScope names.distinct().map { LiveChannelGroup.Named(it) }
    }
  }
  val total = liveCount(LiveChannelGroup.All)
  val counts = LiveChannelGroup.Category.entries.map { category ->
    category to async { runCatchingCancellable { liveCount(LiveChannelGroup.InCategory(category)) }.getOrNull() ?: 0 }
  }
  counts.filter { (_, count) -> count.await() in 1 until maxOf(1, total) }
    .map { (category, _) -> LiveChannelGroup.InCategory(category) }
}

/** A name no provider uses, to see if the server filters by names at all. */
private const val MISSING_GROUP = "navigator-no-such-group"

private suspend fun JellyfinService.liveGenres(): List<LiveRows.Row> {
  val rows = liveRows("/Genres", mapOf("userId" to session.userID, "includeItemTypes" to "TvChannel")).items.orEmpty()
  liveGroupMemory.keep(rows)
  return rows
}

/** The channel list's filter for a group. */
// a server splits the names it gets at each "|", so a group called
// "24/7 | A-D" is only found by its ID. The last group opens at launch,
// before the list of groups has come, so the ID may need its own request.
private suspend fun JellyfinService.filter(group: LiveChannelGroup): List<Pair<String, String?>> {
  if (group !is LiveChannelGroup.Named || !group.name.contains("|")) return group.query
  if (liveGroupMemory.id(of = group.name) == null) liveGenres()
  return liveGroupMemory.id(of = group.name)?.let { listOf("genreIds" to it) } ?: group.query
}

private suspend fun JellyfinService.liveCount(group: LiveChannelGroup): Int =
  liveChannels(group, startIndex = 0, limit = 1).total

public suspend fun JellyfinService.liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int): LiveChannelPage {
  val filter = filter(group)
  val query = mapOf<String, Any?>(
    "userId" to session.userID,
    "startIndex" to startIndex,
    "limit" to limit,
    "enableUserData" to true,
    // a row can then say what is on before its schedule arrives.
    "addCurrentProgram" to true,
    // a playlist server keeps the provider's group here, for the hidden ones.
    "fields" to "Genres",
  ) + filter
  val reply = liveRows("/LiveTv/Channels", query)
  val channels = reply.items.orEmpty().mapNotNull { it.channel }
  val read = reply.items?.size ?: 0
  return LiveChannelPage(channels = channels, total = reply.total ?: (startIndex + read), read = read)
}

public suspend fun JellyfinService.livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram> {
  if (channelIDs.isEmpty()) return emptyList()
  // everything that airs at some point between the two times.
  val query = mapOf<String, Any?>(
    "userId" to session.userID,
    "channelIds" to channelIDs.joinToString(","),
    "minEndDate" to from.truncatedTo(ChronoUnit.SECONDS).toString(),
    "maxStartDate" to to.truncatedTo(ChronoUnit.SECONDS).toString(),
    "sortBy" to "StartDate",
    "fields" to "Overview",
    "enableImages" to false,
    "enableUserData" to false,
    "enableTotalRecordCount" to true,
    "limit" to 2000,
  )
  return withContext(Dispatchers.Default) {
    // whole days of many channels can take a server a while.
    val patient = clientWithTimeout(30.0)
    val rows = mutableListOf<LiveRows.Row>()
    // a server can cut a long answer. sorted by start, what a cut one lacks
    // is the latest programs of every channel.
    for (page in 0 until 20) {
      val reply = patient.get<LiveRows>("/LiveTv/Programs", queryParameters = query + ("startIndex" to rows.size)).content
      val items = reply.items.orEmpty()
      rows += items
      if (items.isEmpty() || rows.size >= (reply.total ?: 0)) break
    }
    rows.mapNotNull { it.program }
  }
}

public suspend fun JellyfinService.setLiveFavorite(favorite: Boolean, channelID: String) {
  setFavorite(favorite, itemID = channelID)
}

/** Channels whose name matches, in the server's order. */
// the channel list has no search of its own; the item search covers channels.
public suspend fun JellyfinService.searchLiveChannels(term: String): List<LiveChannel> = withContext(Dispatchers.Default) {
  val query = mapOf<String, Any?>(
    "userId" to session.userID,
    "searchTerm" to term,
    "includeItemTypes" to "TvChannel",
    "recursive" to true,
    "fields" to "Genres",
    // the server's own order is not by match, so the best ones can be far down.
    "limit" to 500,
    "enableTotalRecordCount" to false,
  )
  liveRows("/Items", query).items.orEmpty().mapNotNull { it.channel }
}

/**
 * Programs by name. A plain server searches its whole guide; AIOStreams has
 * no such search and answers with an empty list.
 */
public suspend fun JellyfinService.searchLivePrograms(term: String): List<LiveProgram> = withContext(Dispatchers.Default) {
  val query = mapOf<String, Any?>(
    "userId" to session.userID,
    "searchTerm" to term,
    "includeItemTypes" to "LiveTvProgram",
    "recursive" to true,
    "fields" to "Overview",
    "enableImages" to false,
    "enableUserData" to false,
    // it has what is over too, and says nothing about the order.
    "limit" to 200,
    "enableTotalRecordCount" to false,
  )
  liveRows("/Items", query).items.orEmpty().mapNotNull { it.program }
}

/**
 * The provider behind a channel. AIOStreams names it on the stream; a
 * plain server can only say what the stream is called.
 */
public suspend fun JellyfinService.liveOrigin(channelID: String): LiveOrigin? =
  withContext(Dispatchers.Default) {
    client.get<LiveSources>("/Items/$channelID/PlaybackInfo", queryParameters = mapOf("userId" to session.userID)).content.origin
  }

// MARK: Playback

/**
 * Asks the server how to open a channel. It may open a tuner, which
 * [closeLive] gives back.
 */
public suspend fun JellyfinService.livePlayback(channelID: String, client: PlaybackClient): LivePlayback {
  val body = JellyfinService.playbackInfoRequest(
    client = client,
    userID = session.userID,
    streamingQuality = StreamingQuality.original,
  ).copy(autoOpenLiveStream = true)
  val info = clientWithTimeout(JellyfinService.playbackInfoTimeout).mediaInfoApi
    .getPostedPlaybackInfo(itemId = channelID.jellyfinUUID(), data = body).content
  val sources = info.mediaSources
  val streams = JellyfinService.liveStreams(
    sources,
    server = session.server,
    channelID = channelID,
    authorization = authorizationHeader,
  )
  if (streams.isEmpty()) throw JellyfinService.ServiceError.NoPlayableSource
  return LivePlayback(streams = streams, liveStreamID = sources.firstNotNullOfOrNull { it.liveStreamId })
}

/** Gives the server's tuner back. */
public suspend fun JellyfinService.closeLive(playback: LivePlayback) {
  val id = playback.liveStreamID ?: return
  runCatchingCancellable { client.mediaInfoApi.closeLiveStream(liveStreamId = id) }
}

/**
 * The addresses to try for a channel, best first: each source's own
 * stream, then the server's copies of them.
 */
internal fun JellyfinService.Companion.liveStreams(
  sources: List<MediaSourceInfo>,
  server: String,
  channelID: String,
  authorization: String,
): List<LiveStream> {
  val direct = mutableListOf<LiveStream>()
  val fallback = mutableListOf<LiveStream>()
  for (source in sources) {
    val path = source.path
    // toHttpUrlOrNull only reads http and https. the text stays as the provider wrote it.
    if (source.supportsDirectPlay && path != null && path.toHttpUrlOrNull() != null) {
      val shared = path.indexOf("/LiveTv/LiveStreamFiles/", ignoreCase = true)
      if (shared >= 0) {
        // the server shares its tuner's stream at an address only it can reach, such as 127.0.0.1.
        val url = server + path.substring(shared)
        direct.add(LiveStream(url, mapOf("Authorization" to authorization)))
      } else if (source.isRemote) {
        val headers = source.requiredHttpHeaders.orEmpty().entries
          .mapNotNull { (name, value) -> value?.let { name to it } }
          .toMap()
        direct.add(LiveStream(path, headers))
      }
    }
    val transcode = source.transcodingUrl
    if (transcode != null && (server + transcode).toHttpUrlOrNull() != null) {
      fallback.add(LiveStream(server + transcode, isConverted = true))
    }
  }
  return (direct + fallback).distinctBy { it.url }
}
