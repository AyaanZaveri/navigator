package app.navigator.core

import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * App-wide state: the session and Home content. Screens read it; it owns
 * all network work.
 *
 * Swift runs it on the main actor; callers keep it on one thread (the main
 * dispatcher) the same way.
 *
 * @param defaults stands in for `UserDefaults.standard`.
 * @param metadataSettings Swift creates its own `MetadataSettings()`; it is
 *   passed in here so the app can give it its secure store.
 * @param http the client every `JellyfinService` this model opens uses.
 * @param scope where live TV loads run, on the thread that calls this model.
 *   The default is the main dispatcher, which stands in for Swift's main actor.
 */
public class AppModel(
  private val keychain: KeychainStore = KeychainStore(),
  private val clientInfo: JellyfinService.ClientInfo,
  private val defaults: SettingsStore,
  public val metadataSettings: MetadataSettings = MetadataSettings(),
  private val http: OkHttpClient = NavigatorHttp.default,
  private val scope: CoroutineScope = MainScope(),
  /** Where Search keeps the server's channels and guide. Null keeps them in memory only. */
  private val cacheDirectory: File? = null,
  /** The app build. Another one reads the channel names again. */
  private val appBuild: String = clientInfo.version,
  /** What the network is good for, for the channel index of Search. The app knows. */
  private val liveSearchNetwork: () -> LiveSearchIndex.Network = { LiveSearchIndex.Network.free },
  tennisDirectory: File? = null,
) {
  private val tennis = tennisDirectory?.let { TennisUpdates.live(it) }

  public enum class Phase {
    launching,
    signedOut,
    signedIn,
  }

  public sealed interface HomeState {
    public data object Idle : HomeState

    public data object Loading : HomeState

    public data class Loaded(val content: HomeContent) : HomeState

    public data class Failed(val message: String) : HomeState
  }

  private val _phase = MutableStateFlow(Phase.launching)
  public val phase: StateFlow<Phase> = _phase.asStateFlow()

  private val _homeState = MutableStateFlow<HomeState>(HomeState.Idle)
  public val homeState: StateFlow<HomeState> = _homeState.asStateFlow()

  private val _service = MutableStateFlow<JellyfinService?>(null)
  public val service: StateFlow<JellyfinService?> = _service.asStateFlow()

  private val _account = MutableStateFlow<AccountProfile?>(null)

  /**
   * The signed-in user's name and picture tag, read once per session.
   * Null while it loads, when signed out, or when the server did not answer.
   */
  public val account: StateFlow<AccountProfile?> = _account.asStateFlow()

  private val _watchProgressRevision = MutableStateFlow(0)

  /**
   * Goes up each time the player closes and its last progress report is
   * sent, so open title pages can reload what Play continues.
   */
  public val watchProgressRevision: StateFlow<Int> = _watchProgressRevision.asStateFlow()

  private val _watchProgress = MutableSharedFlow<WatchProgress>(extraBufferCapacity = 8)

  /** Where each title stopped, the moment its player closes and before the server knows. */
  public val watchProgress: SharedFlow<WatchProgress> = _watchProgress.asSharedFlow()

  /** Skip segment actions, online skip timings and the still watching check. */
  public val playbackPreferences: PlaybackPreferences = PlaybackPreferences(defaults)

  private val _homeLibraryOnly = MutableStateFlow(defaults.getBoolean(homeLibraryOnlyKey) ?: true)

  /**
   * Signed in, Home's discovery rows show only titles in the library
   * (the mobile store build's Home). Off, they show every title, and the
   * ones the library lacks open the provider's title page.
   */
  public val homeLibraryOnly: StateFlow<Boolean> = _homeLibraryOnly.asStateFlow()

  public fun setHomeLibraryOnly(value: Boolean) {
    val oldValue = _homeLibraryOnly.value
    _homeLibraryOnly.value = value
    if (value == oldValue) return
    defaults.setBoolean(homeLibraryOnlyKey, value)
    if (_service.value != null) reloadHome()
  }

  private val _homeStore = MutableStateFlow(HomeStore())
  public val homeStore: StateFlow<HomeStore> = _homeStore.asStateFlow()

  private var liveListings: LiveListings? = null
  private var listingsJob: Job? = null

  private val _liveTV = MutableStateFlow<LiveTVModel?>(null)

  /** Live TV on the signed-in server. Null when signed out. */
  public val liveTV: StateFlow<LiveTVModel?> = _liveTV.asStateFlow()

  /** Where the names and the guide data of the channels come from. */
  public var channelSource: ChannelLogoSource = ChannelLogoSource.automatic
    set(value) {
      field = value
      liveListings?.follow(value)
    }

  init {
    // A new provider or token changes the titles, so Home loads them again
    // under the new revision instead of showing the old provider's cache.
    metadataSettings.onTitleRevisionChange = { reloadHome() }
  }

  /** A stable per-install device ID. Jellyfin uses it to manage sessions. */
  internal val deviceID: String
    get() {
      defaults.getString(deviceIDKey)?.let { return it }
      // matches UUID().uuidString, which is upper case.
      val id = UUID.randomUUID().toString().uppercase()
      defaults.setString(deviceIDKey, id)
      return id
    }

  public fun restore() {
    if (_phase.value != Phase.launching) return
    metadataSettings.restore()
    val session = runCatching { keychain.load() }.getOrNull()
    if (session != null) {
      val service = JellyfinService(session = session, clientInfo = clientInfo, http = http)
      _service.value = service
      _homeStore.value = makeHomeStore(library = service)
      _phase.value = Phase.signedIn
      loadLiveTV()
    } else {
      _homeStore.value = makeHomeStore(library = null)
      _phase.value = Phase.signedOut
    }
  }

  /**
   * Home reads titles through the selected provider and caches them under
   * its title revision, as mobile keys its queries.
   */
  private fun makeHomeStore(library: JellyfinService?): HomeStore =
    HomeStore(
      library = library,
      metadata = metadataSettings.client,
      titleRevision = metadataSettings.titleRevision.value,
      tmdbRevision = metadataSettings.tmdbRevision.value,
      includeNextUp = false,
      libraryOnly = _homeLibraryOnly.value,
    )

  private fun reloadHome() {
    _homeStore.value.retire()
    _homeStore.value = makeHomeStore(library = _service.value)
  }

  public suspend fun signIn(address: String, username: String, password: String) {
    val session = JellyfinService.signIn(
      address = address,
      username = username,
      password = password,
      deviceID = deviceID,
      clientInfo = clientInfo,
      http = http,
    )
    adopt(session)
  }

  // MARK: Quick Connect

  /** The Jellyfin server behind what the user typed. */
  public suspend fun resolveServer(address: String): ResolvedServer =
    JellyfinService.resolveServer(address = address, deviceID = deviceID, clientInfo = clientInfo, http = http)

  /** True when the server offers Quick Connect sign-in. */
  public suspend fun isQuickConnectEnabled(server: ResolvedServer): Boolean =
    JellyfinService.isQuickConnectEnabled(server, deviceID = deviceID, clientInfo = clientInfo, http = http)

  /** Gets a new code to show the user. */
  public suspend fun initiateQuickConnect(server: ResolvedServer): QuickConnectCode =
    JellyfinService.initiateQuickConnect(server, deviceID = deviceID, clientInfo = clientInfo, http = http)

  /**
   * Waits until a signed-in device approves the code, then signs in and
   * saves the session to the secure store, as password sign-in does. Cancel
   * the calling coroutine to stop polling.
   */
  public suspend fun signIn(code: QuickConnectCode, server: ResolvedServer, polling: QuickConnectPolling = QuickConnectPolling.standard) {
    val deviceID = deviceID
    val clientInfo = clientInfo
    val http = http
    polling.waitForApproval {
      JellyfinService.quickConnectState(code, server, deviceID = deviceID, clientInfo = clientInfo, http = http)
    }
    currentCoroutineContext().ensureActive()
    val session = JellyfinService.authenticateWithQuickConnect(code, server, deviceID = deviceID, clientInfo = clientInfo, http = http)
    currentCoroutineContext().ensureActive()
    adopt(session)
  }

  /**
   * Reads the user's picture tag once for this session. A failure keeps
   * the letter avatar; the next launch tries again. Swift starts this in
   * a task; Android has no model scope, so the account button calls it.
   */
  public suspend fun loadAccount() {
    val service = _service.value ?: return
    if (_account.value?.userID == service.session.userID) return
    val profile = runCatchingCancellable { service.loadAccountProfile() }.getOrNull() ?: return
    if (_service.value === service) _account.value = profile
  }

  /** Saves a new session and opens it. */
  private fun adopt(session: StoredSession) {
    keychain.save(session)
    val service = JellyfinService(session = session, clientInfo = clientInfo, http = http)
    _service.value = service
    _account.value = null
    _homeStore.value = makeHomeStore(library = service)
    _homeState.value = HomeState.Idle
    _phase.value = Phase.signedIn
    loadLiveTV()
  }

  /** Finds out whether this server has live TV, which decides its tab. */
  private fun loadLiveTV() {
    val service = _service.value ?: return
    val session = service.session
    _liveTV.value?.retire()
    val listings = LiveListings(JellyfinLiveTVSource(service), channelSource)
    liveListings = listings
    val account = "${session.server}|${session.userID}"
    // it loads again, so the system may remove it.
    val file = cacheDirectory?.let { File(it, "Navigator/LiveSearch/${account.encodeToByteArray().sha256Hex().take(24)}") }
    val index = LiveSearchIndex(source = listings, file = file, build = appBuild, network = liveSearchNetwork)
    val model = LiveTVModel(source = listings, accountKey = account, defaults = defaults, scope = scope, index = index)
    tennis?.let { updates ->
      model.prepareTennis = {
        scope.launch {
          updates.prepare(online = liveSearchNetwork() == LiveSearchIndex.Network.free) { TennisArtwork.show(it) }
        }
      }
    }
    _liveTV.value = model
    listingsJob?.cancel()
    listingsJob = scope.launch { listings.changes().collect { model.relist() } }
    scope.launch {
      model.checkAvailability()
      // home and the first video come first.
      delay(20.seconds)
      if (_liveTV.value === model && model.isAvailable.value) model.prepareSearch(opened = false)
    }
  }

  public suspend fun signOut() {
    runCatchingCancellable { signOutReportingFailure() }
  }

  /**
   * Signs out, or throws without signing out when the stored session
   * cannot be removed, so Settings can say so.
   */
  public suspend fun signOutReportingFailure() {
    val current = _service.value
    keychain.delete()
    val previousHome = _homeStore.value
    val previousLive = _liveTV.value
    _service.value = null
    _account.value = null
    _liveTV.value?.retire()
    _liveTV.value = null
    listingsJob?.cancel()
    liveListings = null
    _homeStore.value = makeHomeStore(library = null)
    _homeState.value = HomeState.Idle
    _phase.value = Phase.signedOut
    previousHome.clear()
    previousLive?.close()
    current?.signOut()
  }

  /** Call as the player closes, so Continue Watching and open title pages show where it stopped at once. */
  public fun playbackStopped(progress: WatchProgress) {
    _homeStore.value.apply(progress)
    _watchProgress.tryEmit(progress)
  }

  /** Call after the player's final progress report reaches the server. */
  public fun watchProgressChanged() {
    _watchProgressRevision.value += 1
  }

  public suspend fun loadHome(force: Boolean = false) {
    val service = _service.value ?: return
    if (_homeState.value is HomeState.Loaded && !force) return
    if (_homeState.value is HomeState.Idle) _homeState.value = HomeState.Loading
    try {
      val content = service.loadHome()
      if (_service.value !== service) return
      _homeState.value = HomeState.Loaded(content)
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Throwable) {
      if (_service.value !== service) return
      if (_homeState.value is HomeState.Loaded) return
      _homeState.value = HomeState.Failed(error.message ?: error.toString())
    }
  }

  public companion object {
    public const val homeLibraryOnlyKey: String = "navigator.home.libraryOnly"
    private const val deviceIDKey = "navigator.deviceID"
  }
}
