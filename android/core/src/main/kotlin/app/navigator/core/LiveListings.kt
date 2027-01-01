package app.navigator.core

import java.time.Instant
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.merge

// parity: settings.channel-logos
/**
 * The server's live TV with the names and the guide data of the source the
 * viewer chose. The channels and the streams are always the server's.
 */
public class LiveListings internal constructor(
  private val server: LiveTVSource,
  choice: ChannelLogoSource,
  private val directory: EPGDirectory,
  private val schedules: EPGSchedules,
) : LiveTVSource {
  public constructor(server: LiveTVSource, choice: ChannelLogoSource) : this(server, choice, EPGDirectory.shared, EPGSchedules.shared)

  @Volatile private var choice: ChannelLogoSource = choice
  private val picks = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  public fun follow(source: ChannelLogoSource) {
    val changed = choice != source
    choice = source
    if (changed) picks.tryEmit(Unit)
  }

  /**
   * Says when names or schedules can be other ones: the viewer chose
   * another source, or its data arrived.
   */
  public fun changes(): Flow<Unit> = merge(picks, directory.changes(), schedules.changes()).conflate()

  override suspend fun named(channels: List<LiveChannel>): List<LiveChannel> {
    val source = choice
    val listings = if (source == ChannelLogoSource.server) emptyMap() else directory.listings(channels.map { it.identity })
    return channels.map { channel ->
      val listing = listings[channel.identity]
      // the provider's name is as good as one that a machine wrote.
      val listed = listing?.takeIf { it.isCurated }?.name
      val name = listed ?: if (source == ChannelLogoSource.server) channel.serverName else channel.plainName
      // the program of the guide that the row gets, so it does not change a moment later.
      val current = if (listing != null && schedules.has(listing)) schedules.airing(listing, Instant.now())?.on(channel.id) else channel.current
      channel.copy(listing = listing, name = name, current = current)
    }
  }

  override suspend fun liveProgramsFor(channels: List<LiveChannel>, from: Instant, to: Instant): List<LiveProgram> {
    val found = mutableListOf<LiveProgram>()
    val others = mutableListOf<LiveChannel>()
    val listed = choice != ChannelLogoSource.server
    for (channel in channels) {
      val listing = channel.listing
      val programs = if (listed && listing != null) schedules.programs(listing, from, to) else emptyList()
      if (programs.isEmpty()) others += channel
      found += programs.map { it.on(channel.id) }
    }
    return if (others.isEmpty()) found else found + server.liveProgramsFor(others, from, to)
  }

  override suspend fun hasLiveTV(): Boolean = server.hasLiveTV()

  override suspend fun liveGroups(): List<LiveChannelGroup> = server.liveGroups()

  override suspend fun liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int): LiveChannelPage =
    server.liveChannels(group, startIndex, limit)

  override suspend fun livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram> =
    server.livePrograms(channelIDs, from, to)

  override suspend fun setLiveFavorite(favorite: Boolean, channelID: String) {
    server.setLiveFavorite(favorite, channelID)
  }

  override suspend fun searchLiveChannels(term: String): List<LiveChannel> = server.searchLiveChannels(term)

  override suspend fun searchLivePrograms(term: String): List<LiveProgram> = server.searchLivePrograms(term)

  override suspend fun liveOrigin(channelID: String): LiveOrigin? = server.liveOrigin(channelID)

  override suspend fun savedLiveChannels(group: LiveChannelGroup): List<LiveChannel> = server.savedLiveChannels(group)

  override suspend fun saveLiveChannels(channels: List<LiveChannel>, group: LiveChannelGroup) {
    server.saveLiveChannels(channels, group)
  }

  // apart from the class, since what it takes is internal.
  internal val guideText: LiveGuideText = object : LiveGuideText {
    override suspend fun held(identities: List<String>): Map<String, EPGListing> {
      if (this@LiveListings.choice == ChannelLogoSource.server) return emptyMap()
      // the lists of thirty countries are about 30 MB. on cellular only the ones of the rows on screen load.
      val listings = directory.listings(identities, isWhole = true)
      // a provider can have channels of thirty countries, and a country's file can be 40 MB.
      // so only the one that most of them are from loads for a search. the guide loads the others.
      val countries = listings.values.groupingBy { it.country }.eachCount()
      countries.entries.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key })?.let { schedules.keep(it.key) }
      return schedules.held(listings)
    }

    override suspend fun matches(query: LiveQuery, listings: List<EPGListing>, now: Instant, until: Instant): List<LiveProgramBook.Match> =
      schedules.matches(query, listings, now, until)

    override suspend fun games(league: SportsLeague?, listings: List<EPGListing>, now: Instant, until: Instant, year: Int): List<LiveProgramBook.Game> =
      schedules.games(league, listings, now, until, year)
  }
}

/** A guide on this device that a search can read, besides the server's. */
internal interface LiveGuideText {
  /** The channels with programs in it, by identity. */
  suspend fun held(identities: List<String>): Map<String, EPGListing>

  /** The programs that fit, with their listing's ID as the key. */
  suspend fun matches(query: LiveQuery, listings: List<EPGListing>, now: Instant, until: Instant): List<LiveProgramBook.Match>

  /** The games of a league, with their listing's ID as the key. */
  suspend fun games(league: SportsLeague?, listings: List<EPGListing>, now: Instant, until: Instant, year: Int): List<LiveProgramBook.Game>
}
