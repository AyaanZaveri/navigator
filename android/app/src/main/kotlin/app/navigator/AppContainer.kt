package app.navigator

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import app.navigator.ask.AskEngines
import app.navigator.core.AppModel
import app.navigator.core.AppSettings
import app.navigator.core.EPGDirectory
import app.navigator.core.EPGSchedules
import app.navigator.core.JellyfinService
import app.navigator.core.KeychainStore
import app.navigator.core.LiveSearchIndex
import app.navigator.core.MetadataSettings
import app.navigator.core.NavigatorHttp
import app.navigator.core.PlaybackPreferences
import app.navigator.core.SecureStore
import app.navigator.core.SeerrAccount
import app.navigator.core.SeerrClient
import app.navigator.core.SeerrSessionStore
import app.navigator.core.SettingsStore
import app.navigator.core.SkipTimingCache
import app.navigator.core.SkipTimingProviders
import app.navigator.core.StartupCache
import app.navigator.platform.KeystoreSecureStore
import app.navigator.platform.SharedPreferencesSettingsStore
import app.navigator.platform.downloads.DownloadDriver
import app.navigator.player.AndroidPrefetchNetwork
import app.navigator.player.CacheByteWarmer
import app.navigator.player.PlaybackPrefetch
import app.navigator.ui.components.DeletedImages
import app.navigator.ui.components.ImagePipeline
import app.navigator.ui.components.PlainLogos
import app.navigator.ui.components.PosterCrop
import app.navigator.ui.components.TitlePrefetch
import app.navigator.ui.live.LiveLogoTiles
import app.navigator.ui.title.TitlePageRules
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.DeDupeConcurrentRequestStrategy
import coil3.network.NetworkFetcher
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath

/**
 * The app's long-lived objects, made once by [NavigatorApplication]. This is
 * manual dependency injection: screens and ViewModels read what they need
 * from here instead of building their own.
 *
 * In a composable: `val container = LocalAppContainer.current`.
 * In a ViewModel factory: `extras.appContainer` (see [appContainer]).
 * Anywhere with a context: `context.appContainer`.
 *
 * It mirrors `NavigatorApp.init` in the Swift app: one `AppModel`, one
 * `AppSettings`, and the shared image cache sized like its `URLCache`.
 */
class AppContainer(
  /** `UserDefaults.standard`: settings, playback preferences, track choices. */
  val settingsStore: SettingsStore,
  /** The Keychain stand-in. Also installed as `SecureStore.default`. */
  val secureStore: SecureStore,
  /** The one OkHttp client. Jellyfin, metadata providers and Coil share its pool and cache. */
  val http: OkHttpClient,
  val clientInfo: JellyfinService.ClientInfo,
  val imageLoader: ImageLoader,
  /** Ask Navigator's models: Gemini Nano through ML Kit, or the downloaded open model. */
  val askEngines: AskEngines,
  /** Where Live TV search keeps its file, and when it may fill it. */
  private val cacheDirectory: File? = null,
  tennisDirectory: File? = null,
  private val liveSearchNetwork: () -> LiveSearchIndex.Network = { LiveSearchIndex.Network.free },
) {
  /** Person-facing preferences: appearance, haptics, subtitles. */
  val appSettings: AppSettings = AppSettings(settingsStore)

  /** The metadata provider and its keys. Its secrets go in [secureStore]. */
  val metadataSettings: MetadataSettings = MetadataSettings(session = http, store = secureStore)

  /** The connected Seerr server for requests. Its cookie or key lives in [secureStore]. */
  val seerr: SeerrAccount = SeerrAccount(store = SeerrSessionStore(secureStore), client = SeerrClient(http))

  /** The session and Home content. Call `restore()` once at launch (the root view does). */
  val appModel: AppModel = AppModel(
    keychain = KeychainStore(store = secureStore),
    clientInfo = clientInfo,
    defaults = settingsStore,
    metadataSettings = metadataSettings,
    http = http,
    cacheDirectory = cacheDirectory,
    tennisDirectory = tennisDirectory,
    // names are read again with each new build.
    appBuild = BuildConfig.VERSION_CODE.toString(),
    liveSearchNetwork = liveSearchNetwork,
  ).also { it.channelSource = appSettings.channelLogoSource.value }

  /** Skip segment actions, online skip timings and the still watching check. */
  val playbackPreferences: PlaybackPreferences
    get() = appModel.playbackPreferences

  companion object {
    /** The smallest memory cache for decoded artwork, as the Swift `URLCache` memory capacity. */
    const val IMAGE_MEMORY_BYTES: Long = 64L shl 20

    /** The largest memory cache for decoded artwork. */
    const val IMAGE_MEMORY_MAX_BYTES: Long = 160L shl 20

    /**
     * Half the app's heap class, from [IMAGE_MEMORY_BYTES] to
     * [IMAGE_MEMORY_MAX_BYTES]. Home decodes each rail's first cards ahead
     * of the scroll (`CardArtWarmer`), and most of them are hardware
     * bitmaps that live outside the heap.
     */
    fun imageMemoryBytes(context: Context): Long {
      val heapClass = (context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.memoryClass ?: 0
      return (heapClass.toLong() shl 20 shr 1).coerceIn(IMAGE_MEMORY_BYTES, IMAGE_MEMORY_MAX_BYTES)
    }

    /** The disk cache for artwork, as the Swift `URLCache` disk capacity. */
    const val IMAGE_DISK_BYTES: Long = 512L shl 20

    /**
     * Builds the container and fills the platform seams `:core` leaves open
     * (see android/.migration/migration_walkthrough.md, "Platform seams").
     * Runs once, in `Application.onCreate`, before any screen exists.
     */
    fun create(context: Context): AppContainer {
      val app = context.applicationContext
      val secureStore = KeystoreSecureStore.create(app)
      // core types that default to `SecureStore.default` (a `KeychainStore()`, say) now use the keystore.
      SecureStore.default = secureStore
      StartupCache.configureShared(File(app.noBackupFilesDir, "Navigator/Startup"), previous = File(app.cacheDir, "Navigator/Startup"))
      SkipTimingCache.configureShared(File(app.cacheDir, "Navigator/SkipTimings"))
      SkipTimingProviders.appVersion = BuildConfig.VERSION_NAME
      // the android build of the jellyfin sdk throws without a context, so every server call failed.
      JellyfinService.platformOptions = { this.context = app }

      val http = NavigatorHttp.default
      val settingsStore = SharedPreferencesSettingsStore.create(app)
      val imageLoader = imageLoader(app, http)
      // cards and wordmarks reach these like the swift `.shared` singletons; previews leave them null.
      // an open page's art has a connection of its own, so it never waits behind the posters of the screen it came from.
      val pageImages = imageClient(http).newBuilder().connectionPool(ConnectionPool()).build()
      ImagePipeline.install(ImagePipeline(app, imageLoader, artworkFetcher(pageImages)))
      PlainLogos.install(PlainLogos(store = settingsStore, session = http))
      val prefetchNetwork = AndroidPrefetchNetwork(app)
      EPGDirectory.configureShared(File(app.cacheDir, "Navigator/EPGChannels"), isConstrained = { prefetchNetwork.isConstrained }, isMetered = { prefetchNetwork.isExpensive })
      // the big guide files come only on an unmetered network with the data saver off.
      EPGSchedules.configureShared(File(app.cacheDir, "Navigator/EPGSchedules")) { !prefetchNetwork.isExpensive && !prefetchNetwork.isConstrained }
      LiveLogoTiles.install(app)
      // title prefetch warms pages with the title page's own loading and artwork rules.
      TitlePrefetch.shared.page = TitlePageRules(settingsStore)
      // downloads: installs DownloadManager.shared with its wi-fi gated transport (platform/downloads).
      DownloadDriver.install(app, http)
      // playback prefetch: lookups and opening bytes before play. main confined, like the swift @MainActor class.
      PlaybackPrefetch.install(
        PlaybackPrefetch(
          scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
          warmer = CacheByteWarmer(app, http),
          network = AndroidPrefetchNetwork(app),
        ),
      )
      return AppContainer(
        settingsStore = settingsStore,
        secureStore = secureStore,
        http = http,
        clientInfo = JellyfinService.ClientInfo(
          name = "Navigator",
          version = BuildConfig.VERSION_NAME,
          deviceName = deviceName(app),
        ),
        imageLoader = imageLoader,
        // app lifetime: availability checks and the model download outlive any screen.
        askEngines = AskEngines(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)),
        cacheDirectory = app.cacheDir,
        tennisDirectory = File(app.noBackupFilesDir, "Tennis"),
        // the data saver is the person asking for less, so it stops the fill even when search opens.
        liveSearchNetwork = {
          when {
            !prefetchNetwork.isOnline || prefetchNetwork.isConstrained -> LiveSearchIndex.Network.nothing
            prefetchNetwork.isExpensive -> LiveSearchIndex.Network.metered
            else -> LiveSearchIndex.Network.free
          }
        },
      ).also {
        // downloads: account activation, progress sync, resume after a restart and the foreground service.
        DownloadDriver.start(app, it.appModel)
        // the launcher and the setting need to know early whether a model can run here.
        it.askEngines.refresh()
        // titles outside the library come from a connected seerr
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch { it.seerr.session.collect(it.metadataSettings::useSeerr) }
      }
    }

    /** Coil with the shared client and caches sized like the Swift app's `URLCache`. */
    fun imageLoader(context: Context, http: OkHttpClient): ImageLoader =
      ImageLoader.Builder(context)
        .components {
          add(artworkFetcher(imageClient(http)))
          // poster crops have their own urls, so they cache and draw like any image.
          add(PosterCrop.FetcherFactory())
        }
        .memoryCache { MemoryCache.Builder().maxSizeBytes(imageMemoryBytes(context)).build() }
        .diskCache {
          DiskCache.Builder()
            .directory(File(context.cacheDir, "Navigator/Images").toOkioPath())
            .maxSizeBytes(IMAGE_DISK_BYTES)
            .build()
        }
        // ArtworkImage owns the reveal, so a cache hit never replays a fade.
        .build()

    /** Requests for one address share its download. */
    // what warms a picture and the card that draws it ask at the same moment, and each downloaded it whole.
    private fun artworkFetcher(client: OkHttpClient): NetworkFetcher.Factory =
      OkHttpNetworkFetcherFactory(callFactory = { client }, concurrentRequestStrategy = { DeDupeConcurrentRequestStrategy() })

    /** The shared client with a queue of its own for artwork. */
    private fun imageClient(http: OkHttpClient): OkHttpClient =
      http.newBuilder()
        .addInterceptor(DeletedImages)
        // its own queue. every artwork address is on the jellyfin host, which sends many on to a slow
        // provider, and okhttp's five at a time let a few of those hold up a whole screen of artwork.
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 24 })
        .build()

    /** The name Jellyfin lists for this device: the one the person set, else the model. */
    private fun deviceName(context: Context): String =
      Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
        ?: Build.MODEL
  }
}

/** The container, for composables. [MainActivity] provides it at the root. */
val LocalAppContainer = staticCompositionLocalOf<AppContainer> {
  error("LocalAppContainer is not provided. MainActivity sets it at the root of the composition.")
}

/** The container from any context in this app. */
val Context.appContainer: AppContainer
  get() = (applicationContext as NavigatorApplication).container

/**
 * The container inside a ViewModel factory:
 *
 *     val viewModel: HomeViewModel = viewModel { HomeViewModel(appContainer.appModel) }
 */
val CreationExtras.appContainer: AppContainer
  get() = (checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]) as NavigatorApplication).container
