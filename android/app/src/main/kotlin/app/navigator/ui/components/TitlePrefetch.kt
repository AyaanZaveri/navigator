package app.navigator.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.DpSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.core.ArtworkSize
import app.navigator.core.ArtworkURL
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.JellyfinService
import app.navigator.core.LibraryAvailability
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.MetadataClient
import app.navigator.core.TitleDetails
import app.navigator.core.libraryAvailability
import app.navigator.core.SeerrTitle
import app.navigator.core.SeerrSession
import app.navigator.core.SeerrAccount
import app.navigator.core.runCatchingCancellable
import app.navigator.ui.navigation.TitleArtwork
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.rememberLayoutMetrics
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * What a title page draws, so the page [TitlePrefetch] warms and the page
 * itself agree. The default reads the art the card hands over, then the
 * provider title, then the library item. The title screen port replaces
 * [TitlePrefetch.page] with its own rules (`TitleScreen.backdropURL`,
 * `TitleScreen.logoURL`, `TitleModel.warm` and `TitleLayout` in Swift).
 */
interface TitlePageWarmer {
  /** The library page's first load (details, seasons, episodes), kept in memory as its first frame. */
  suspend fun warm(item: MediaItem, service: JellyfinService, metadata: MetadataClient, revision: Int): TitleDetails? = null

  /**
   * Loads the library page for [title], found in the library as [id], and
   * keeps it in memory, so the page is whole on its first frame. Returns the
   * library item, or null when it could not load.
   */
  suspend fun prepare(id: String, title: CatalogTitle, service: JellyfinService, metadata: MetadataClient): MediaItem? = service.loadItem(id)

  /** The backdrop the page draws, at least [pixels] wide. */
  fun backdropURL(
    artwork: TitleArtwork?,
    details: TitleDetails?,
    catalog: CatalogTitle?,
    item: MediaItem,
    service: JellyfinService?,
    pixels: Double,
  ): String? =
    artwork?.backdrop
      ?: (catalog ?: details?.metadata)?.let { ArtworkURL.hero(it).firstOrNull() }
      ?: item.backdrop?.let { service?.imageURL(it, maxWidth = ArtworkSize.tier(pixels)) }

  /** The logo the page draws. */
  fun logoURL(artwork: TitleArtwork?, details: TitleDetails?, catalog: CatalogTitle?, item: MediaItem, service: JellyfinService?): String? =
    artwork?.logo
      ?: (catalog ?: details?.metadata)?.logo
      ?: item.logo?.let { service?.imageURL(it, maxWidth = 960) }

  /** The title page header size before any title page has been drawn, for a window of [window]. */
  fun estimatedBackdropSize(window: DpSize): DpSize = DpSize(window.width, window.height * 0.62f)

  companion object Default : TitlePageWarmer
}

/** What the library said about a catalog title. */
sealed interface LibraryLookup {
  /** The library has it, and its page is loaded and in memory. */
  data class Found(val item: MediaItem) : LibraryLookup

  data object Missing : LibraryLookup

  /** The library or the page could not be read. */
  data object Failed : LibraryLookup
}

/**
 * Gets a title page ready while its card is on screen, so a tap opens it
 * whole, ported from `TitlePrefetch.swift`: the logo, the backdrop, the
 * details and, for a Search title, whether the library has it.
 *
 * For each title, once per metadata source and appearance:
 * - A catalog title (TMDB, Cinemeta): its details, unless already saved on
 *   the device, and whether the signed-in library has it. A title the
 *   library has opens straight as the library page ([libraryItem]).
 *   A title it lacks opens with its Request pill in place, because a
 *   connected Seerr server was asked about it too.
 * - A library title: the page's first load through [page]
 *   (`TitlePageWarmer.warm`).
 * - The logo the page will draw, decoded and measured, and its backdrop on
 *   disk. Pressing the card ([pressBegan]) makes the backdrop's blur planes.
 * - In light mode, the plain logo ([PlainLogos]).
 *
 * Lazy rails and grids compose only the cards near the screen, so a card
 * that appears is about to be seen. Titles load [width] at a time, in the
 * order their cards appear. A card that leaves before its turn is dropped,
 * so cards scrolled past never hold up the ones in view, and so are the
 * oldest requests past [queueLimit]. Each title costs a few requests one time, which keeps TMDB
 * far under its limits.
 *
 * Cards use it through [rememberTitlePrefetch]. All state stays on the
 * main thread, as the Swift class is `@MainActor`.
 */
class TitlePrefetch {
  data class Request(
    /** The provider title, for a catalog card. */
    val catalog: CatalogTitle? = null,
    /** The library item, when the card knows it. */
    val item: MediaItem? = null,
    /** What the card hands to the title page. */
    val artwork: TitleArtwork? = null,
    val metadata: MetadataClient,
    val revision: Int,
    val service: JellyfinService?,
    val tmdbToken: String?,
    val light: Boolean,
    val density: Float,
    /** The window, for the page size before any title page has drawn. */
    val window: DpSize,
    val seerr: SeerrAccount? = null,
    /** The Seerr connection, or null without one. A new one has something to say about titles already seen. */
    val seerrSession: SeerrSession? = null,
  ) {
    val key: String
      get() {
        val id = item?.let { "item:${it.id}" } ?: catalog?.let { "${it.kind.rawValue}:${it.id}" } ?: ""
        return "$revision:${seerrSession?.let { System.identityHashCode(it) } ?: "-"}:$light:${service?.let { System.identityHashCode(it).toString() } ?: "-"}:$id"
      }
  }

  /** The title page rules. The title screen port sets its own. */
  var page: TitlePageWarmer = TitlePageWarmer.Default

  private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
  private val queue = ArrayDeque<Request>()
  private var running = 0
  private val finished = HashSet<String>()

  /** Lookups under way, so a page opened while its card still looks joins that lookup instead of starting over. */
  private val lookups = HashMap<String, Deferred<LibraryLookup>>()

  /** Library items found for catalog titles, per server. */
  private val libraryItems = HashMap<String, MediaItem>()

  /** Catalog titles the library did not have when their card was on screen. */
  private val missing = HashSet<String>()

  /** The backdrop each warmed page draws, blurred only when its card is pressed. */
  private val backdrops = HashMap<String, Pair<String, DpSize>>()

  fun request(request: Request) {
    if (request.item == null && request.catalog?.id?.startsWith("tt") != true) return
    if (request.key in finished) return
    queue.removeAll { it.key == request.key }
    queue.addLast(request)
    while (queue.size > queueLimit) queue.removeFirst()
    pump()
  }

  /** Drops a request that has not started. */
  fun cancel(request: Request) {
    queue.removeAll { it.key == request.key }
  }

  /** A card was pressed: make the page backdrop's blur planes while the press and the push run. */
  fun pressBegan(request: Request) {
    val (url, size) = backdrops[request.key] ?: return
    scope.launch { ProgressiveArtwork.prewarm(url, ArtworkQuality.full, size, request.density) }
  }

  /** The library item found for a catalog title on this server, so its page opens as the library page. */
  fun libraryItem(title: CatalogTitle, service: JellyfinService?): MediaItem? {
    service ?: return null
    return libraryItems[libraryKey(title, service)]
  }

  /**
   * The library lacked this title a moment ago, so its page can open that way
   * instead of drawing Play first. The page still checks again.
   */
  fun isMissing(title: CatalogTitle, service: JellyfinService?): Boolean = service != null && libraryKey(title, service) in missing

  private fun pump() {
    while (running < width && queue.isNotEmpty()) {
      val next = queue.removeFirst()
      if (!finished.add(next.key)) continue
      running += 1
      scope.launch {
        try {
          run(next)
        } finally {
          running -= 1
          pump()
        }
      }
    }
  }

  private suspend fun run(request: Request): Unit = coroutineScope {
    // the plain logo needs only the imdb id, so it runs alongside.
    val knownTitle = request.catalog?.let { PlainLogoTitle(kind = it.kind, imdbID = it.id, tmdbID = it.tmdbID) }
    val plain = async { warmPlainLogo(knownTitle, request) }

    // a catalog title's provider details and its library item, at once.
    val catalog = request.catalog?.takeIf { it.id.startsWith("tt") }
    val provider = async {
      catalog ?: return@async null
      request.metadata.cachedTitle(kind = catalog.kind, imdbID = catalog.id)?.takeIf { it.logo != null }
        ?: runCatchingCancellable { request.metadata.title(kind = catalog.kind, imdbID = catalog.id) }.getOrNull()
    }
    val found = async {
      request.item ?: run {
        val service = request.service ?: return@async null
        catalog?.let { lookUp(it, service, request.metadata) as? LibraryLookup.Found }?.item
      }
    }

    // a title the library lacks opens as the catalog page: its art.
    val catalogArt = async {
      val title = provider.await() ?: return@async
      if (found.await() != null) return@async
      warmArt(request.artwork, details = null, catalog = title, item = title.mediaSummary, request = request)
    }

    // what seerr can do about a missing title. only for a signed-in library: without one the page
    // offers sign in, not a request.
    val requests = async {
      val seerr = request.seerr ?: return@async
      if (catalog == null || request.service == null || request.seerrSession == null || found.await() != null) return@async
      seerr.warm(SeerrTitle(catalog), request.metadata)
    }

    // a library title: its page's first load, then the art that page draws.
    val item = found.await()
    val service = request.service
    if (item != null && service != null && (item.kind == MediaKind.movie || item.kind == MediaKind.series)) {
      val details = runCatchingCancellable { page.warm(item, service, request.metadata, request.revision) }.getOrNull()
      warmArt(request.artwork, details = details, catalog = null, item = item, request = request)
      // a library title learns its imdb id from its details.
      if (knownTitle == null && details != null) {
        val kind = if (item.kind == MediaKind.series) CatalogKind.series else CatalogKind.movie
        warmPlainLogo(PlainLogoTitle(kind = kind, imdbID = details.imdbID, tmdbID = details.tmdbID), request)
      }
    }
    catalogArt.await()
    requests.await()
    plain.await()
  }

  /**
   * Looks a catalog title up in the library and loads its library page.
   * [itemID] is the library item, when the card already knows it.
   */
  suspend fun lookUp(title: CatalogTitle, service: JellyfinService, metadata: MetadataClient, itemID: String? = null): LibraryLookup {
    val key = libraryKey(title, service)
    libraryItems[key]?.let { return LibraryLookup.Found(it) }
    // its own scope: a page that closes does not end the lookup for the next one.
    val lookup = lookups.getOrPut(key) {
      scope.async { runCatchingCancellable { search(title, itemID, key, service, metadata) }.getOrDefault(LibraryLookup.Failed) }
        .also { started -> started.invokeOnCompletion { scope.launch { if (lookups[key] === started) lookups.remove(key) } } }
    }
    return lookup.await()
  }

  private suspend fun search(
    title: CatalogTitle,
    itemID: String?,
    key: String,
    service: JellyfinService,
    metadata: MetadataClient,
  ): LibraryLookup {
    val id = itemID ?: run {
      val availability = service.libraryAvailability(title)
      if (missing.size > 500) missing.clear()
      if (availability == LibraryAvailability.Missing) missing.add(key) else missing.remove(key)
      when (availability) {
        is LibraryAvailability.Available -> availability.itemID
        LibraryAvailability.Missing -> return LibraryLookup.Missing
        LibraryAvailability.Unknown -> return LibraryLookup.Failed
      }
    }
    val item = page.prepare(id, title, service, metadata) ?: return LibraryLookup.Failed
    if (libraryItems.size > 200) libraryItems.clear()
    libraryItems[key] = item
    return LibraryLookup.Found(item)
  }

  /**
   * Decodes the page's logo, and downloads its backdrop without keeping it
   * decoded: a screen of full-size backdrops would fill memory.
   */
  private suspend fun warmArt(
    artwork: TitleArtwork?,
    details: TitleDetails?,
    catalog: CatalogTitle?,
    item: MediaItem,
    request: Request,
  ): Unit = coroutineScope {
    val pipeline = ImagePipeline.shared ?: return@coroutineScope
    val size = ProgressiveArtwork.lastFullSize ?: page.estimatedBackdropSize(request.window)
    val pixels = max(size.width.value, size.height.value * 16 / 9).toDouble() * request.density
    val backdrop = page.backdropURL(artwork, details, catalog, item, request.service, pixels)
    val logo = page.logoURL(artwork, details, catalog, item, request.service)
    if (backdrop != null) {
      if (backdrops.size > 200) backdrops.clear()
      backdrops[request.key] = backdrop to size
    }
    val logoTask = async { if (logo != null) pipeline.wordmark(logo) }
    if (backdrop != null) pipeline.download(backdrop)
    logoTask.await()
  }

  private suspend fun warmPlainLogo(title: PlainLogoTitle?, request: Request) {
    if (!request.light || title == null) return
    val url = PlainLogos.shared?.url(title, request.tmdbToken) ?: return
    ImagePipeline.shared?.wordmark(url)
  }

  companion object {
    val shared: TitlePrefetch = TitlePrefetch()

    const val width: Int = 4
    const val queueLimit: Int = 24

    private fun libraryKey(title: CatalogTitle, service: JellyfinService): String =
      "${System.identityHashCode(service)}:${title.kind.rawValue}:${title.id}"
  }
}

/**
 * Gets a title page ready while this card is on screen (see
 * [TitlePrefetch]), as Swift's `prefetchesTitle` modifier. Pass the catalog
 * title, the library item, or both. Returns the press callback for
 * `Modifier.cardButton(onPressBegan = ...)`, or null when there is nothing
 * to warm (and in previews).
 *
 *     val pressBegan = rememberTitlePrefetch(catalog = entry.title, artwork = artwork)
 *     Column(Modifier.cardButton(onClick = open, onPressBegan = pressBegan)) { ... }
 */
@Composable
fun rememberTitlePrefetch(catalog: CatalogTitle?, item: MediaItem? = null, artwork: TitleArtwork? = null): (() -> Unit)? {
  if (LocalInspectionMode.current || (catalog == null && item == null)) return null
  val container = LocalAppContainer.current
  val settings = container.metadataSettings
  val service by container.appModel.service.collectAsStateWithLifecycle()
  val preferences by settings.preferences.collectAsStateWithLifecycle()
  val revision by settings.titleRevision.collectAsStateWithLifecycle()
  val light = !NavigatorTheme.palette.isDark
  val density = LocalDensity.current.density
  val window = rememberLayoutMetrics().size
  val seerrSession by container.seerr.session.collectAsStateWithLifecycle()
  val request = remember(catalog, item, artwork, service, preferences, revision, light, density, window, seerrSession) {
    TitlePrefetch.Request(
      catalog = catalog,
      item = item,
      artwork = artwork,
      metadata = settings.client,
      revision = revision,
      service = service,
      tmdbToken = preferences.tmdbToken,
      light = light,
      density = density,
      window = window,
      seerr = container.seerr,
      seerrSession = seerrSession,
    )
  }
  val prefetch = TitlePrefetch.shared
  // composing is appearing for a lazy cell; leaving composition drops a request that has not started.
  DisposableEffect(request) {
    prefetch.request(request)
    onDispose { prefetch.cancel(request) }
  }
  return remember(request) { { prefetch.pressBegan(request) } }
}

/**
 * The backdrop and logo a catalog card hands its title page, as Swift's
 * `TitleArtwork.catalog`: the hero backdrop already in memory if any, else
 * the first one, with the title's IDs for the light-mode plain logo.
 */
fun catalogTitleArtwork(title: CatalogTitle): TitleArtwork {
  val sources = ArtworkURL.hero(title)
  val pipeline = ImagePipeline.shared
  return TitleArtwork(
    backdrop = sources.firstOrNull { pipeline?.isCached(it) == true } ?: sources.firstOrNull(),
    logo = title.logo,
    imdbID = title.id,
    tmdbID = title.tmdbID,
  )
}
