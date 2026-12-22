package app.navigator.core

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
) {
  // its own job, so signing out stops the guide's loads.
  private val job = SupervisorJob(scope.coroutineContext[Job])
  private val scope = CoroutineScope(scope.coroutineContext + job)

  // the last answer, so the tab does not pop into the bar on every launch.
  private val _isAvailable = MutableStateFlow(defaults.getBoolean("livetv.available.$accountKey") ?: false)

  /** The server has live TV, so the app shows its tab. */
  public val isAvailable: StateFlow<Boolean> = _isAvailable.asStateFlow()

  private val _groups = MutableStateFlow<List<LiveChannelGroup>?>(null)

  /** The provider's groups or the kinds of program. Null while they load. */
  public val groups: StateFlow<List<LiveChannelGroup>?> = _groups.asStateFlow()

  private val _selected = MutableStateFlow(savedGroup(defaults.getString("livetv.group.$accountKey")))
  public val selected: StateFlow<LiveChannelGroup> = _selected.asStateFlow()

  private val _hiddenGroups = MutableStateFlow(defaults.getStringList("livetv.hidden.$accountKey").orEmpty().toSet())

  /**
   * The names of the provider's groups the viewer does not want to see.
   * Their channels leave the guide and Search. Favorites always stay.
   */
  public val hiddenGroups: StateFlow<Set<String>> = _hiddenGroups.asStateFlow()

  /** What the guide on screen leaves out. */
  private var guideHides: Set<String> = _hiddenGroups.value

  private val _guide = MutableStateFlow(makeGuide(_selected.value))
  public val guide: StateFlow<LiveGuideStore> = _guide.asStateFlow()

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

  /** Asks whether the server has live TV. A failure keeps the last answer. */
  public suspend fun checkAvailability() {
    val available = runCatchingCancellable { source.hasLiveTV() }.getOrNull() ?: return
    _isAvailable.value = available
    defaults.setBoolean("livetv.available.$accountKey", available)
    if (available) refreshFavorites()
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
    if (!_groups.value.isNullOrEmpty()) return
    // one failed request must not hide the groups until the app starts again.
    for (wait in listOf(Duration.ZERO) + groupRetries) {
      delay(wait)
      val found = runCatchingCancellable { source.liveGroups() }.getOrNull() ?: continue
      _groups.value = found
      // a saved group the provider no longer has.
      if (_selected.value !in choices) select(LiveChannelGroup.All)
      return
    }
  }

  public fun select(group: LiveChannelGroup) {
    if (group == _selected.value) return
    _selected.value = group
    openGuide(group)
    defaults.setString("livetv.group.$accountKey", group.id)
  }

  private fun openGuide(group: LiveChannelGroup) {
    guideHides = _hiddenGroups.value
    _guide.value.retire()
    val guide = makeGuide(group)
    _guide.value = guide
    scope.launch { guide.start() }
  }

  // a group on its own has nothing to leave out, and favorites always show.
  private fun makeGuide(group: LiveChannelGroup): LiveGuideStore =
    LiveGuideStore(
      group = group,
      source = source,
      scope = scope,
      hidden = if (group == LiveChannelGroup.All) _hiddenGroups.value else emptySet(),
    )

  public suspend fun refresh(): Unit = coroutineScope {
    val favorites = async { refreshFavorites() }
    if (_groups.value.isNullOrEmpty()) runCatchingCancellable { source.liveGroups() }.getOrNull()?.let { _groups.value = it }
    _guide.value.reload()
    favorites.await()
  }

  /** Reads the favorites and what is on them now. */
  public suspend fun refreshFavorites(now: Instant = Instant.now()) {
    val page = runCatchingCancellable {
      source.liveChannels(LiveChannelGroup.Favorites, startIndex = 0, limit = favoriteLimit)
    }.getOrNull() ?: return
    // a server that ignores the filter returns every channel.
    val found = withCurrentPrograms(page.channels.filter { it.isFavorite }, now = now)
    currentCoroutineContext().ensureActive()
    _favorites.value = found
  }

  /** The channels with what is on now. Without a schedule they come back as they are. */
  public suspend fun withCurrentPrograms(channels: List<LiveChannel>, now: Instant = Instant.now()): List<LiveChannel> {
    if (channels.isEmpty()) return channels
    val programs = runCatchingCancellable { source.livePrograms(channels.map { it.id }, from = now, to = now) }.getOrNull()
      ?: return channels
    // the first one wins when a schedule overlaps itself.
    val airing = programs.filter { it.isAiring(now) }.asReversed().associateBy { it.channelID }
    return channels.map { it.copy(current = airing[it.id]) }
  }

  public fun isFavorite(channel: LiveChannel): Boolean = _favorites.value.any { it.id == channel.id }

  /** Adds or removes a favorite at once, and undoes it if the server refuses. */
  public suspend fun setFavorite(favorite: Boolean, channel: LiveChannel) {
    val before = _favorites.value
    apply(favorite, channel)
    try {
      source.setLiveFavorite(favorite, channelID = channel.id)
    } catch (error: Throwable) {
      _favorites.value = before
      _guide.value.setFavorite(!favorite, channelID = channel.id)
      throw error
    }
    // the favorites guide lists by the server's order, so it loads again.
    if (_selected.value == LiveChannelGroup.Favorites) _guide.value.reload()
    if (favorite) refreshFavorites()
  }

  private fun apply(favorite: Boolean, channel: LiveChannel) {
    _guide.value.setFavorite(favorite, channelID = channel.id)
    if (favorite) {
      if (!isFavorite(channel)) _favorites.value = _favorites.value + channel.copy(isFavorite = true)
    } else {
      _favorites.value = _favorites.value.filter { it.id != channel.id }
    }
  }

  /** Stops the model when its user signs out. */
  internal fun retire() {
    job.cancel()
  }

  public companion object {
    /** Enough for a Home rail and for channel up and down. */
    internal const val favoriteLimit = 100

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
