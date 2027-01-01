package app.navigator.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
import app.navigator.R
import app.navigator.core.LiveChannel
import app.navigator.core.Lucide
import app.navigator.core.MediaItem
import app.navigator.core.PlayerArtwork
import app.navigator.core.Route
import app.navigator.player.LiveRequest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The top-level tabs, as in `Navigation.swift` and `mobile/app/(tabs)/_layout.tsx`. */
enum class AppTab(@StringRes val title: Int, val icon: Lucide) {
  home(R.string.tab_home, Lucide.house),
  library(R.string.tab_library, Lucide.library),

  // parity: browse.live-tv
  /** Shows only when the server has live TV. */
  liveTV(R.string.tab_live_tv, Lucide.tv),
  downloads(R.string.tab_downloads, Lucide.download),
  search(R.string.tab_search, Lucide.search),
  ;

  /** Stable test tags, such as `tab-downloads`, shared with the Swift app's accessibility IDs. */
  val testTag: String get() = if (this == liveTV) "tab-live-tv" else "tab-$name"
}

/**
 * The backdrop and logo a hero or card already shows for a title. The
 * title page draws them from its first frame, from the image cache, and
 * keeps them.
 */
typealias TitleArtwork = PlayerArtwork

/**
 * One pushed route plus the card it opened from, if any, and the artwork the
 * tapped hero or card already shows. [id] is unique per push, so the same
 * title opened twice gets two pages with their own state.
 */
data class RoutePush(
  val route: Route,
  val zoomSourceID: String? = null,
  val artwork: TitleArtwork? = null,
  val id: String = nextPushID(),
) {
  private companion object {
    val counter = AtomicLong()

    fun nextPushID(): String = "push-${counter.incrementAndGet()}"
  }
}

/**
 * What the player opens: an item and, optionally, one of its versions and
 * the catalog artwork to show while it loads.
 */
data class PlaybackRequest(
  val item: MediaItem,
  val mediaSourceID: String?,
  val artwork: PlayerArtwork? = null,
  val downloadID: String? = null,
) {
  val id: String get() = downloadID?.let { "download/$it" } ?: "${item.id}/${mediaSourceID.orEmpty()}"
}

/**
 * Owns the full-screen player so any screen can start playback. The
 * router's `Route.Player` calls [play]. The player screen observes
 * [request] and clears it with [dismiss].
 */
class PlaybackController {
  private val _request = MutableStateFlow<PlaybackRequest?>(null)
  val request: StateFlow<PlaybackRequest?> = _request.asStateFlow()

  /**
   * Plays an item. [mediaSourceID] picks one of its versions from
   * `JellyfinService.mediaVersions(for:)`; null plays the server's default.
   * [downloadID] plays that downloaded file offline. Without it the player
   * still finds a finished download of the same item and version.
   */
  fun play(item: MediaItem, mediaSourceID: String? = null, artwork: PlayerArtwork? = null, downloadID: String? = null) {
    _request.value = PlaybackRequest(item, mediaSourceID, artwork, downloadID)
  }

  fun dismiss() {
    _request.value = null
  }

  private val _live = MutableStateFlow<LiveRequest?>(null)

  /** The channel the live player opened with. It shows over the tabs, as [request] does. */
  val live: StateFlow<LiveRequest?> = _live.asStateFlow()

  /** Watches a channel. [lineup] is the list it was chosen from, for channel up and down. */
  fun watch(channel: LiveChannel, lineup: List<LiveChannel>) {
    _live.value = LiveRequest(channel, lineup)
  }

  fun dismissLive() {
    _live.value = null
  }
}

/**
 * Owns navigation, ported from `AppRouter` in `Navigation.swift`: the
 * selected tab, one back stack per tab, and full-screen playback. Screens
 * never navigate to concrete composables; they ask the router to open a
 * [Route]:
 *
 *     val router = LocalAppRouter.current
 *     router.open(Route.title(item), artwork = artwork)
 *
 * Pushed pages open above the tabs: they cover the tab bar, as title pages
 * open on the root stack in the Android mobile app. `Route.Player` presents
 * the player instead of pushing.
 *
 * Back follows mobile DESIGN.md: a pushed page pops; the root of Library,
 * Downloads or Search returns to Home; the root of Home leaves the app.
 *
 * It is a ViewModel so the stacks survive rotation on tablets. The routes
 * hold library models, so they are not saved across process death, as in
 * the Swift app.
 */
class AppRouter(val playback: PlaybackController = PlaybackController()) : ViewModel() {
  private val _tab = MutableStateFlow(AppTab.home)

  /** The selected tab. */
  val tab: StateFlow<AppTab> = _tab.asStateFlow()

  private val _stacks = MutableStateFlow<Map<AppTab, List<RoutePush>>>(emptyMap())

  /** The pages pushed above each tab's root, bottom first. A tab at its root has none. */
  val stacks: StateFlow<Map<AppTab, List<RoutePush>>> = _stacks.asStateFlow()

  private val _reselections = MutableSharedFlow<AppTab>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /**
   * Emits a tab when the person taps it while it is already selected and at
   * its root. Tab screens scroll back to the top.
   */
  val reselections: SharedFlow<AppTab> = _reselections.asSharedFlow()

  /** The pages pushed on [tab]. */
  fun stack(tab: AppTab): List<RoutePush> = _stacks.value[tab].orEmpty()

  /** True when the selected tab has a pushed page to pop. */
  val canPop: Boolean get() = stack(_tab.value).isNotEmpty()

  /** Selects [tab], keeping every tab's stack. Selecting the current tab at its root emits a reselection. */
  fun select(tab: AppTab) {
    if (tab == _tab.value) {
      if (stack(tab).isEmpty()) _reselections.tryEmit(tab) else popToRoot(tab)
      return
    }
    _tab.value = tab
  }

  /**
   * Pushes [route] on the selected tab, or presents the player.
   * [artwork] hands a title page the art its hero or card already shows.
   */
  fun open(route: Route, zoomSourceID: String? = null, artwork: TitleArtwork? = null) {
    if (route is Route.Player) {
      playback.play(route.item, route.mediaSourceID, route.artwork)
      return
    }
    val tab = _tab.value
    _stacks.update { it + (tab to it[tab].orEmpty() + RoutePush(route, zoomSourceID, artwork)) }
  }

  private val _liveSearch = MutableStateFlow<String?>(null)

  /** A search for live TV that another page hands to Search. */
  val liveSearch: StateFlow<String?> = _liveSearch.asStateFlow()

  /** Opens Search with [term] in its Live TV filter. */
  fun searchLive(term: String) {
    _liveSearch.value = term
    popToRoot(AppTab.search)
    select(AppTab.search)
  }

  fun tookLiveSearch() {
    _liveSearch.value = null
  }

  /** Pops the top page of the selected tab. Returns false at the root. */
  fun pop(): Boolean {
    val tab = _tab.value
    val stack = stack(tab)
    if (stack.isEmpty()) return false
    _stacks.update { it + (tab to stack.dropLast(1)) }
    return true
  }

  /**
   * One step of system Back: pop a page, else return to Home from another
   * tab's root. Returns false on Home's root, where Back leaves the app.
   */
  fun goBack(): Boolean {
    if (pop()) return true
    if (_tab.value != AppTab.home) {
      _tab.value = AppTab.home
      return true
    }
    return false
  }

  /** Pops [tab] (the selected tab by default) back to its root screen. */
  fun popToRoot(tab: AppTab? = null) {
    val target = tab ?: _tab.value
    if (stack(target).isEmpty()) return
    _stacks.update { it - target }
  }

  /** Clears every stack and selects Home. */
  fun reset() {
    _stacks.value = emptyMap()
    _tab.value = AppTab.home
  }
}

/** The router, for composables. `MainActivity` provides it at the root. */
val LocalAppRouter = staticCompositionLocalOf<AppRouter> {
  error("LocalAppRouter is not provided. MainActivity sets it at the root of the composition.")
}
