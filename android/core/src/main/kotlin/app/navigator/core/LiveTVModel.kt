package app.navigator.core

import java.time.Instant
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Live TV for one signed-in user: whether the server has it, its channel
 * groups, the favorites, and the guide of the chosen group.
 *
 * Swift runs it on the main actor; callers keep it on one thread (the main
 * dispatcher) the same way, and `scope` must use that dispatcher.
 */
public class LiveTVModel(
  public val source: LiveTVSource,
  private val accountKey: String,
  private val defaults: SettingsStore,
  scope: CoroutineScope,
  /** The waits before the groups are asked for again after a failure. */
  private val groupRetries: List<Duration> = listOf(2.seconds, 6.seconds, 15.seconds),
  private val closingTime: Duration = 2.seconds,
  /** A guide that comes back after this long reads its list again. */
  private val guideLife: Duration = 10.minutes,
  index: LiveSearchIndex? = null,
) {
  // its own job, so signing out stops the guide's loads.
  private val job = SupervisorJob(scope.coroutineContext[Job])
  private val scope = CoroutineScope(scope.coroutineContext + job)

  // the last answer, so the tab does not pop into the bar on every launch.
  private val _isAvailable = MutableStateFlow(defaults.getBoolean("livetv.available.$accountKey") ?: false)

  /** The server has live TV, so the app shows its tab. */
  public val isAvailable: StateFlow<Boolean> = _isAvailable.asStateFlow()

  private val _groups = MutableStateFlow(defaults.getStringList("livetv.groups.$accountKey")?.map { savedGroup(it) })

  /** The server has not named its groups since the app started. */
  private var needsGroups = true

  /**
   * The provider's groups or the kinds of program: those of the last launch
   * until the server answers, and null while the first answer loads.
   */
  public val groups: StateFlow<List<LiveChannelGroup>?> = _groups.asStateFlow()

  private val _selected = MutableStateFlow(savedGroup(defaults.getString("livetv.group.$accountKey")))
  public val selected: StateFlow<LiveChannelGroup> = _selected.asStateFlow()

  private val _hiddenGroups = MutableStateFlow(defaults.getStringList("livetv.hidden.$accountKey").orEmpty().toSet())

  /**
   * The names of the provider's groups the viewer does not want to see.
   * Their channels leave the guide and Search. Favorites always stay.
   */
  public val hiddenGroups: StateFlow<Set<String>> = _hiddenGroups.asStateFlow()

  /** Channels and programs in Search. */
  public val finder: LiveSearchStore = LiveSearchStore(source, index ?: LiveSearchIndex(source))

  /** Its own answer, so that a search here leaves the one in Search as it was. */
  private val guideFinder = LiveSearchStore(source, finder.index)
  private var foundTerm = ""

  /** Search gets its own visible rows and clock, even when the guide also shows All. */
  private var browsing: LiveGuideStore? = null

  public fun channelsForSearch(): LiveGuideStore {
    browsing?.let {
      if (it.hidden == _hiddenGroups.value && !it.isOld(guideLife)) return it
      it.retire()
    }
    return makeGuide(LiveChannelGroup.All, after = _guide.value).also {
      it.browseIndex = finder.index
      browsing = it
    }
  }

  private val _found = MutableStateFlow<LiveGuideStore?>(null)

  /** The guide with only what the viewer looks for in this tab. Null without a search. */
  public val found: StateFlow<LiveGuideStore?> = _found.asStateFlow()

  private val origins = HashMap<String, LiveOrigin>()

  private val _pictures = MutableStateFlow(
    defaults.getBytes("livetv.pictures.$accountKey")
      ?.let { runCatching { NavigatorJson.decodeFromString<Map<String, PlayerVideoFacts>>(it.decodeToString()) }.getOrNull() }
      .orEmpty(),
  )

  /** The pictures this device has seen, by the server's id for each version. */
  public val pictures: StateFlow<Map<String, PlayerVideoFacts>> = _pictures.asStateFlow()

  /** The versions that gave no picture, so they are not asked again and again. */
  private val unmeasured = HashSet<String>()
  private var measuring: Job? = null
  private var measurements = 0
  private val _measuringIDs = MutableStateFlow<Set<String>>(emptySet())

  /** The versions whose pictures are being read now, one for each provider at most. */
  public val measuringIDs: StateFlow<Set<String>> = _measuringIDs.asStateFlow()

  private val _isChecking = MutableStateFlow(false)

  /** A check the viewer asked for is running. */
  public val isChecking: StateFlow<Boolean> = _isChecking.asStateFlow()

  private val _misses = MutableStateFlow<Map<String, Instant>>(emptyMap())

  /** When a version last gave no stream. */
  public val misses: StateFlow<Map<String, Instant>> = _misses.asStateFlow()

  /** What the guide on screen leaves out. */
  private var guideHides: Set<String> = _hiddenGroups.value

  private val _guide = MutableStateFlow(makeGuide(_selected.value))
  public val guide: StateFlow<LiveGuideStore> = _guide.asStateFlow()

  /** The guides of other groups, the last one first, so going back to one shows it at once. */
  private val kept = ArrayList<LiveGuideStore>()

  private val _favorites = MutableStateFlow<List<LiveChannel>>(emptyList())

  /** The favorite channels, each with what is on now. */
  public val favorites: StateFlow<List<LiveChannel>> = _favorites.asStateFlow()

  /** Every group the guide offers, in order. */
  public val choices: List<LiveChannelGroup>
    get() = listOf(LiveChannelGroup.All, LiveChannelGroup.Favorites) + _groups.value.orEmpty().filter { !isHidden(it) }

  /** The groups the viewer can hide. */
  public val providerGroups: List<LiveChannelGroup>
    get() = _groups.value.orEmpty().filterIsInstance<LiveChannelGroup.Named>()

  public fun isHidden(group: LiveChannelGroup): Boolean =
    group is LiveChannelGroup.Named && group.name in _hiddenGroups.value

  /**
   * Hides or shows groups. The guide follows with [applyHidden], so
   * that a viewer who hides ten groups loads the list once.
   */
  public fun setHidden(hidden: Boolean, groups: List<LiveChannelGroup>) {
    val names = groups.filterIsInstance<LiveChannelGroup.Named>().map { it.name }.toSet()
    _hiddenGroups.value = if (hidden) _hiddenGroups.value + names else _hiddenGroups.value - names
    defaults.setStringList("livetv.hidden.$accountKey", _hiddenGroups.value.sorted())
  }

  /** Loads the guide again without the groups hidden since the last time. */
  public fun applyHidden() {
    if (isHidden(_selected.value)) return select(LiveChannelGroup.All)
    if (_selected.value != LiveChannelGroup.All || guideHides == _hiddenGroups.value) return
    openGuide(LiveChannelGroup.All)
  }

  internal var prepareTennis: (() -> Unit)? = null

  // parity: search.tennis-flags
  /** Recheck the daily roster deadline when a running app comes back into view. */
  public fun prepareTennisArtwork() {
    if (isAvailable.value) prepareTennis?.invoke()
  }

  /** Asks whether the server has live TV. A failure keeps the last answer. */
  public suspend fun checkAvailability() {
    val available = runCatchingCancellable { source.hasLiveTV() }.getOrNull() ?: return
    _isAvailable.value = available
    defaults.setBoolean("livetv.available.$accountKey", available)
    if (available) {
      prepareTennis?.invoke()
      refreshFavorites()
    }
  }

  /** Loads the groups once, and the first channels. */
  public suspend fun start(): Unit = coroutineScope {
    val guide = _guide.value
    launch { guide.start() }
    loadGroups()
  }

  /**
   * An empty answer is asked for again the next time the tab opens: a
   * server that has just started can have its channels before its groups.
   */
  private suspend fun loadGroups() {
    if (!needsGroups) return
    // one failed request must not hide the groups until the app starts again.
    for (wait in listOf(Duration.ZERO) + groupRetries) {
      delay(wait)
      val found = runCatchingCancellable { source.liveGroups() }.getOrNull() ?: continue
      take(found)
      // a saved group the provider no longer has.
      if (_selected.value !in choices) select(LiveChannelGroup.All)
      return
    }
  }

  private fun take(found: List<LiveChannelGroup>) {
    needsGroups = found.isEmpty()
    if (found == _groups.value) return
    _groups.value = found
    defaults.setStringList("livetv.groups.$accountKey", found.map { it.id })
  }

  public fun select(group: LiveChannelGroup) {
    if (group == _selected.value) return
    _selected.value = group
    openGuide(group)
    defaults.setString("livetv.group.$accountKey", group.id)
  }

  private fun openGuide(group: LiveChannelGroup) {
    guideHides = _hiddenGroups.value
    val last = _guide.value
    val guide = kept.firstOrNull { it.group == group && it.hidden == hides(group) } ?: makeGuide(group, after = last)
    last.setAside()
    drop(except = guide) { it.group == group || it.group == last.group }
    if (last.group == group || last.phase.value == LiveGuideStore.Phase.failed) last.retire() else kept.add(0, last)
    // the list of every channel can take a minute to read, so it stays the longest.
    if (kept.size > keptLimit) kept.removeAt(kept.indexOfLast { it.group != LiveChannelGroup.All }).retire()
    _guide.value = guide
    val isOld = guide.isOld(after = guideLife)
    // the old rows stay until the new ones are here.
    scope.launch { if (isOld) guide.reload() else guide.start() }
  }

  /** Forgets the kept guides that match, and stops their loads. */
  private fun drop(except: LiveGuideStore? = null, matches: (LiveGuideStore) -> Boolean = { true }) {
    val gone = kept.filter(matches)
    kept.removeAll(gone.toSet())
    for (guide in gone) if (guide !== except) guide.retire()
  }

  // a group on its own has nothing to leave out, and favorites always show.
  private fun hides(group: LiveChannelGroup): Set<String> = if (group == LiveChannelGroup.All) _hiddenGroups.value else emptySet()

  private fun makeGuide(group: LiveChannelGroup, after: LiveGuideStore? = null): LiveGuideStore =
    LiveGuideStore(group = group, source = source, scope = scope, hidden = hides(group), after = after)

  /** Reads everything again. It goes on when the page that asked leaves. */
  // "Try again" and a pull on its page do: the guide's rows take the page's place at once.
  public suspend fun refresh() {
    scope.launch {
      drop()
      val favorites = async { refreshFavorites() }
      if (needsGroups) runCatchingCancellable { source.liveGroups() }.getOrNull()?.let { take(it) }
      _guide.value.reload()
      favorites.await()
    }.join()
  }

  /** Reads the favorites and what is on them now. */
  public suspend fun refreshFavorites(now: Instant = Instant.now()) {
    val page = runCatchingCancellable {
      source.liveChannels(LiveChannelGroup.Favorites, startIndex = 0, limit = favoriteLimit)
    }.getOrNull() ?: return
    // a server that ignores the filter returns every channel.
    val named = source.named(page.channels.filter { it.isFavorite })
    val found = withCurrentPrograms(LiveChannelMerger(named).rows, now = now)
    currentCoroutineContext().ensureActive()
    _favorites.value = found
  }

  /** The channels with what is on now. Without a schedule they come back as they are. */
  public suspend fun withCurrentPrograms(channels: List<LiveChannel>, now: Instant = Instant.now()): List<LiveChannel> {
    if (channels.isEmpty()) return channels
    val programs = runCatchingCancellable { source.liveProgramsFor(channels, from = now, to = now) }.getOrNull()
      ?: return channels
    // the first one wins when a schedule overlaps itself.
    val airing = programs.filter { it.isAiring(now) }.asReversed().associateBy { it.channelID }
    return channels.map { it.copy(current = airing[it.id]) }
  }

  // MARK: Search and versions

  /** Sports uses the same visible channels and favorites as ordinary live TV search. */
  public fun searchSports(): Flow<LiveSports> =
    finder.searchSports(hidden = _hiddenGroups.value, favorites = _favorites.value.map { it.identity }.toSet())

  /** Finds channels and programs until it is cancelled. `leagues` puts the games of a league apart. */
  public suspend fun search(term: String, leagues: Boolean = false) {
    finder.search(term, hidden = _hiddenGroups.value, favorites = _favorites.value.map { it.identity }.toSet(), leagues = leagues)
  }

  /**
   * Leaves in the guide only what fits, until it is cancelled. An empty
   * search gives the whole guide back.
   */
  public suspend fun filterGuide(term: String) {
    guideFinder.changed = ::showFound
    guideFinder.search(term, hidden = _hiddenGroups.value, favorites = _favorites.value.map { it.identity }.toSet())
  }

  private fun showFound() {
    val results = guideFinder.found
    val isWaiting = guideFinder.isWaiting.value
    val known = _found.value
    if (results.term.isEmpty()) {
      _found.value = null
      known?.retire()
      return
    }
    if (known != null && foundTerm == results.term) return known.add(results, isWaiting)
    foundTerm = results.term
    _found.value = LiveGuideStore(results, isWaiting, source, scope, after = known ?: _guide.value)
    known?.retire()
  }

  /**
   * Gets the search ready: all of it when the viewer is about to use it, and
   * only what is old when nobody waits.
   */
  public suspend fun prepareSearch(opened: Boolean) {
    if (opened) prepareTennis?.invoke()
    finder.index.prepare(forSearch = opened)
  }

  /** Ends the work for a user who signs out, and removes what it saved. */
  public suspend fun close() {
    finder.index.close()
  }

  /**
   * Every one of the server's channels that shows the same as this one,
   * the ones to try first at the start.
   */
  // a rail or a group can have one copy of a channel while the server has more.
  public suspend fun versions(of: LiveChannel): List<LiveChannel> {
    val merged = LiveChannelMerger(listOf(of))
    _guide.value.row(like = of.identity)?.let { merged.add(it) }
    runCatchingCancellable { LiveSearchStore.find(clues(merged.rows[0].versions), source) }.getOrNull()?.let { found ->
      for (copy in found) if (copy.identity == of.identity && !copy.isIn(_hiddenGroups.value)) merged.add(copy)
    }
    return merged.rows[0].bestFirst
  }

  /** The version the viewer chose for a channel the last time. */
  public fun chosenVersion(of: LiveChannel): String? = choices("livetv.versions")[of.identity]

  public fun choose(versionID: String, of: LiveChannel) {
    val all = choices("livetv.versions") + (of.identity to versionID)
    defaults.setString("livetv.versions.$accountKey", NavigatorJson.encodeToString(all))
  }

  /** The picture of a version, when this device has seen it. */
  // the server does not know it before something opens the stream.
  public fun picture(of: String): PlayerVideoFacts? = _pictures.value[of]

  public fun remember(picture: PlayerVideoFacts, of: String) {
    val facts = _pictures.value[of]?.updated(picture) ?: picture
    if (_pictures.value[of] == facts) return
    _pictures.value = _pictures.value + (of to facts)
    defaults.setBytes("livetv.pictures.$accountKey", NavigatorJson.encodeToString(_pictures.value).encodeToByteArray())
  }

  /** Whether no stream came the last time this device tried the version. */
  // a provider's bad moment passes, so the note does too.
  public fun didNotOpen(versionID: String): Boolean =
    _misses.value[versionID]?.let { it.plusSeconds(3600).isAfter(Instant.now()) } ?: false

  public fun note(opened: Boolean, versionID: String) {
    _misses.value = if (opened) _misses.value - versionID else _misses.value + (versionID to Instant.now())
  }

  /**
   * Learns the pictures of a channel's versions, one at a time for each
   * provider and several providers at once, while `besides` plays or after it closed. Null means that nothing plays, so
   * every provider is free. `again` names versions to look at even when
   * their picture is known. `measure` throws when no stream comes.
   */
  // most providers allow one stream at a time and cut off the older one. so
  // while a version plays only other providers get asked, and after it only its own.
  public fun measurePictures(
    of: List<LiveChannel>,
    besides: LiveChannel?,
    playing: Boolean,
    again: Set<String> = emptySet(),
    measure: suspend (LiveChannel) -> PlayerVideoFacts?,
  ) {
    val before = measuring
    before?.cancel()
    measurements += 1
    val mine = measurements
    _isChecking.value = again.isNotEmpty()
    measuring = scope.launch {
      try {
        before?.join()
        look(of, besides, playing, again, measure)
      } finally {
        if (measurements == mine) _isChecking.value = false
      }
    }
  }

  private suspend fun look(
    versions: List<LiveChannel>,
    besides: LiveChannel?,
    playing: Boolean,
    again: Set<String>,
    measure: suspend (LiveChannel) -> PlayerVideoFacts?,
  ) {
    var provider: String? = null
    if (besides != null) {
      // the provider needs a moment to see that its stream closed.
      if (!playing) delay(closingTime)
      provider = runCatchingCancellable { provider(besides) }.getOrNull() ?: return
    }
    val wanted = versions.filter {
      it.id in again || (_pictures.value[it.id]?.isMeasured != true && it.id !in unmeasured)
    }
    val answered = HashSet<String>()
    loadProviders(wanted) { id, _ -> answered.add(id) }
    val lanes = LinkedHashMap<String, MutableList<LiveChannel>>()
    for (version in wanted) {
      val known = if (version.id in answered) name(origins[version.id]) else null
      if (provider != null) {
        if (known == null) continue
        val isFree = if (playing) provider.isNotEmpty() && known.isNotEmpty() && known != provider else known == provider
        if (!isFree) continue
      }
      lanes.getOrPut(known ?: "") { mutableListOf() }.add(version)
    }
    // versions without a provider can be from any of them, so they wait until the others are done.
    val unnamed = lanes.remove("").orEmpty()
    coroutineScope {
      val gate = Semaphore(measuringLimit)
      for (lane in lanes.values) launch { gate.withPermit { look(lane, measure) } }
    }
    look(unnamed, measure)
  }

  /** Reads the versions of one provider, one after the other. */
  private suspend fun look(lane: List<LiveChannel>, measure: suspend (LiveChannel) -> PlayerVideoFacts?) {
    var justClosed = false
    for (version in lane) {
      currentCoroutineContext().ensureActive()
      _measuringIDs.update { it + version.id }
      try {
        val facts = try {
          measure(version)
        } catch (cancel: CancellationException) {
          throw cancel
        } catch (error: Throwable) {
          // a provider with one stream can still count the last one, which is no fault of this version.
          if (!justClosed) throw error
          delay(closingTime)
          measure(version)
        }
        justClosed = true
        note(opened = true, version.id)
        if (facts != null) remember(facts, of = version.id)
        if (facts?.isMeasured != true) unmeasured.add(version.id)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Throwable) {
        // a look that was called off says nothing about the version.
        currentCoroutineContext().ensureActive()
        justClosed = false
        note(opened = false, version.id)
        unmeasured.add(version.id)
      } finally {
        _measuringIDs.update { it - version.id }
      }
    }
  }

  /** Ends the look at other streams, so a provider is free for the one that opens now. */
  public suspend fun stopMeasuring() {
    measuring?.cancelAndJoin()
    // a look that ends before it begins never gets to say so.
    _isChecking.value = false
  }

  /** For the tests. */
  internal suspend fun waitForPictures() {
    measuring?.join()
  }

  /** Empty when the server does not name it. */
  private suspend fun provider(version: LiveChannel): String = name(origin(version))

  private fun name(origin: LiveOrigin?): String = origin?.takeIf { it.isProvider }?.name ?: ""

  private fun choices(key: String): Map<String, String> =
    defaults.getString("$key.$accountKey")?.let { runCatching { NavigatorJson.decodeFromString<Map<String, String>>(it) }.getOrNull() }.orEmpty()

  /** Reports names as they arrive. An unnamed provider is valid. Returns false if a lookup failed. */
  public suspend fun loadProviders(versions: List<LiveChannel>, receive: (String, String?) -> Unit): Boolean = coroutineScope {
    // Each request makes the server ask its provider.
    val gate = Semaphore(3)
    versions.map { version ->
      async {
        gate.withPermit {
          val answer = runCatchingCancellable { origin(version)?.name }
          ensureActive()
          answer.onSuccess { receive(version.id, it) }.isSuccess
        }
      }
    }.awaitAll().all { it }
  }

  /** Where a version comes from, asked for once. */
  public suspend fun origin(version: LiveChannel): LiveOrigin? {
    origins[version.id]?.let { return it }
    val found = source.liveOrigin(version.id)
    if (found != null) origins[version.id] = found
    return found
  }

  /** The names or the guide data of the channels changed. */
  public suspend fun relist(): Unit = coroutineScope {
    drop()
    finder.index.relist()
    val favorites = async { refreshFavorites() }
    _guide.value.relist()
    _found.value?.relist()
    browsing?.relist()
    favorites.await()
  }

  // MARK: Favorites

  public fun isFavorite(channel: LiveChannel): Boolean = _favorites.value.any { it.identity == channel.identity }

  /** Adds or removes a favorite at once, and undoes it if the server refuses. */
  public suspend fun setFavorite(favorite: Boolean, channel: LiveChannel) {
    val before = _favorites.value
    // a new favorite is one of the copies. to remove it, no copy may stay one.
    val copies = (before.firstOrNull { it.identity == channel.identity }?.versions.orEmpty()) + channel.versions
    val ids = if (favorite) listOf(channel.id) else (copies.filter { it.isFavorite }.map { it.id } + channel.id).toSet().sorted()
    apply(favorite, channel, ids)
    try {
      for (id in ids) source.setLiveFavorite(favorite, channelID = id)
    } catch (error: Throwable) {
      _favorites.value = before
      mark(!favorite, ids)
      throw error
    }
    // the favorites guide lists by the server's order, so it loads again.
    drop { it.group == LiveChannelGroup.Favorites }
    // the saved ones are from before the change.
    source.saveLiveChannels(emptyList(), LiveChannelGroup.Favorites)
    if (_selected.value == LiveChannelGroup.Favorites) _guide.value.reload()
    if (favorite) refreshFavorites()
  }

  private fun mark(favorite: Boolean, ids: List<String>) {
    for (guide in kept + listOfNotNull(_guide.value, _found.value, browsing)) for (id in ids) guide.setFavorite(favorite, channelID = id)
  }

  private fun apply(favorite: Boolean, channel: LiveChannel, ids: List<String>) {
    mark(favorite, ids)
    if (favorite) {
      if (!isFavorite(channel)) _favorites.value = _favorites.value + channel.copy(isFavorite = true)
    } else {
      _favorites.value = _favorites.value.filter { it.identity != channel.identity }
    }
  }

  /** Stops the model when its user signs out. */
  internal fun retire() {
    job.cancel()
  }

  public companion object {
    /** Streams read at once. More would take the bandwidth of the channel that plays. */
    private const val measuringLimit = 3

    private val signOnly = Regex("^us/=([a-z]+)")
    private val letterThenDigit = Regex("(\\p{L})(\\d)")
    private val letterSpaceDigit = Regex("(\\p{L})\\s+(\\d)")

    /** What to search for to find every copy of a channel. */
    // the server compares letters: "ZUM (EAST)" does not find "ZUM EAST", and "LA OLITA" does not find "LAOLITA".
    internal fun clues(versions: List<LiveChannel>): List<String> {
      val clues = mutableListOf<String>()
      for (version in versions) {
        // every copy of a local station has its call sign.
        signOnly.find(version.identity)?.let { return listOf(it.groupValues[1]) }
        val words = version.plainName.split(Regex("[^\\p{L}\\p{N}&+]")).filter { it.isNotEmpty() }
        val bare = words.joinToString(" ")
        clues += spellings(version.plainName) + listOf(bare, words.joinToString(""))
        if (version.identity.startsWith("us/")) {
          // "CBS" alone finds a thousand local stations, more than one answer holds.
          val coast = if (version.identity.endsWith("-west")) "West" else "East"
          clues += listOf("$bare $coast", "$bare ($coast)")
        }
        // the guide's name for it can be the one another provider uses.
        if (version.name != version.serverName) clues += spellings(version.name)
        words.maxWithOrNull(compareBy { it.length })?.let { if (it.length > 4) clues.add(it) }
      }
      val seen = HashSet<String>()
      return clues.filter { it.isNotEmpty() && seen.add(it.lowercase(Locale.ROOT)) }.take(8)
    }

    /** A name with and without a space before each number. */
    internal fun spellings(name: String): List<String> =
      listOf(name, name.replace(letterThenDigit, "$1 $2"), name.replace(letterSpaceDigit, "$1$2")).distinct()

    /** Enough for a Home rail and for channel up and down. */
    internal const val favoriteLimit = 100
    private const val keptLimit = 4

    internal fun savedGroup(id: String?): LiveChannelGroup {
      if (id == null) return LiveChannelGroup.All
      if (id == LiveChannelGroup.Favorites.id) return LiveChannelGroup.Favorites
      if (id.startsWith("group:")) return LiveChannelGroup.Named(id.removePrefix("group:"))
      if (id.startsWith("category:")) {
        LiveChannelGroup.Category.fromRawValue(id.removePrefix("category:"))?.let { return LiveChannelGroup.InCategory(it) }
      }
      return LiveChannelGroup.All
    }
  }
}
