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
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.JellyfinService
import app.navigator.core.LibraryAvailability
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.MetadataClient
import app.navigator.core.TitleDetails
import app.navigator.core.indexedAvailability
import app.navigator.core.libraryAvailability
import app.navigator.core.prepareTitles
import app.navigator.core.SeerrTitle
import app.navigator.core.SeerrSession
import app.navigator.core.SeerrAccount
import app.navigator.core.runCatchingCancellable
import app.navigator.player.PlaybackPrefetch
import app.navigator.ui.navigation.TitleArtwork
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.rememberLayoutMetrics
import kotlin.math.max
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * What a title page draws, so the page [TitlePrefetch] warms and the page
 * itself agree. The default reads the art the card hands over, then the
 * provider title, then the library item. `AppContainer.create` replaces
 * [TitlePrefetch.page] with the title screen's own rules
 * (`TitleScreen.backdropSources`, `TitleScreen.logoSources`,
 * `TitleModel.warm` and `TitleLayout` in Swift).
 */
interface TitlePageWarmer {
  /**
   * The library page's first load (details, seasons, episodes), kept in
   * memory as its first frame. Null when the details did not load. [imdbID]
   * is the one the card knew, and [extras] adds a provider's Rotten Tomatoes
   * score and a show's full cast.
   */
  suspend fun warm(
    item: MediaItem,
    service: JellyfinService,
    metadata: MetadataClient,
    revision: Int,
    imdbID: String?,
    extras: Boolean,
  ): TitleDetails? = null

  /** True when this library title's page is already in memory for the metadata source. */
  fun isSaved(id: String, revision: Int): Boolean = false

  /**
   * Loads the library page for [title], found in the library as [id], and
   * keeps it in memory, so the page is whole on its first frame. Returns the
   * library item, or null when it could not load.
   */
  suspend fun prepare(id: String, title: CatalogTitle, service: JellyfinService, metadata: MetadataClient): MediaItem? = service.loadItem(id)

  /** The backdrops the page may draw, at least [pixels] wide, best first. */
  fun backdropSources(
    artwork: TitleArtwork?,
    details: TitleDetails?,
    item: MediaItem,
    service: JellyfinService?,
    pixels: Double,
  ): List<String> =
    listOfNotNull(
      artwork?.backdrop,
      details?.metadata?.let { ArtworkURL.hero(it).firstOrNull() },
      item.backdrop?.let { service?.imageURL(it, maxWidth = ArtworkSize.tier(pixels)) },
    ).distinct()

  /** The logos the page may draw, best first. */
  fun logoSources(artwork: TitleArtwork?, details: TitleDetails?, item: MediaItem, service: JellyfinService?): List<String> =
    listOfNotNull(
      artwork?.logo,
      details?.metadata?.logo,
      item.logo?.let { service?.imageURL(it, maxWidth = 1280) },
    ).distinct()

  /**
   * Gets the episode cards a show's page opens with ready: their stills on
   * the disk, and with [renders] their glass in memory too. It needs the
   * page's saved first load ([warm]), and does nothing without one.
   */
  suspend fun warmEpisodes(
    item: MediaItem,
    service: JellyfinService,
    revision: Int,
    window: DpSize,
    density: Float,
    fontScale: Float,
    renders: Boolean,
  ) = Unit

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
 * - The logo the page will draw, measured, and a lighter copy of its
 *   backdrop, both on disk. Pressing the card ([pressBegan]) decodes them and
 *   makes the backdrop's blur planes.
 * - In light mode, the plain logo ([PlainLogos]).
 * - For a show in the library, the stills of the episode cards its page
 *   opens with. A press makes their glass; the few titles of the Home hero
 *   have theirs made at once.
 *
 * Lazy rails and grids compose only the cards near the screen, so a card
 * that appears is about to be seen. Cards that appear together ask the
 * server for their details in one request (`prepareTitles`). The rest of
 * each page loads [width] titles at a time, in the order their cards
 * appeared, and the art follows apart from it. A card that leaves before its
 * turn is dropped, so cards scrolled past never hold up the ones in view,
 * and so are the oldest requests past [queueLimit].
 *
 * An open title page goes first: no new title and no new art starts while a
 * page loads ([hold]).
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
    /** The text size, which sets how tall an episode card is. */
    val fontScale: Float = 1f,
    val seerr: SeerrAccount? = null,
    /** The Seerr connection, or null without one. A new one has something to say about titles already seen. */
    val seerrSession: SeerrSession? = null,
    /**
     * Also loads a provider's Rotten Tomatoes score and full cast. Off for a
     * grid, where a long scroll would spend MDBList's daily limit.
     */
    val extras: Boolean = true,
    /**
     * Also makes the first episode cards' glass. About 2 MB for each show,
     * so only for the few titles of the Home hero.
     */
    val glass: Boolean = false,
  ) {
    val key: String
      get() {
        val id = item?.let { "item:${it.id}" } ?: catalog?.let { "${it.kind.rawValue}:${it.id}" } ?: ""
        return "$revision:${seerrSession?.let { System.identityHashCode(it) } ?: "-"}:$light:${service?.let { System.identityHashCode(it).toString() } ?: "-"}:$id"
      }
  }

  /** The title page rules. The title screen sets its own. */
  var page: TitlePageWarmer = TitlePageWarmer.Default

  private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
  private val queue = ArrayDeque<Request>()
  private val running = HashSet<String>()

  /** How many of the [running] titles still load their details. */
  private var loadingDetails = 0
  private var artSlots = artWidth
  private val artWaiters = ArrayDeque<CompletableDeferred<Unit>>()
  private val finished = HashSet<String>()
  private var gathering = false
  private val holds = HashSet<Any>()

  /** The grid cells asked for last, dropped when the grid moves on. */
  private var gridKeys = emptySet<String>()

  /** Library items found for catalog titles, per server. */
  private val libraryItems = HashMap<String, MediaItem>()

  /** The questions to the server about one title that are still open. */
  private val checks = HashMap<String, Deferred<LibraryAvailability>>()
  private val checkSlots = Semaphore(CHECK_WIDTH)

  /** Catalog titles the library did not have when their card was on screen. */
  private val missing = HashSet<String>()

  /** The backdrop each warmed page draws, decoded and blurred only when its card is pressed. */
  private val backdrops = HashMap<String, Pair<String, DpSize>>()

  /** The logo each warmed page draws, or the one still loading for it. Decoded when its card is pressed. */
  private val logos = HashMap<String, String>()

  /** The titles whose card asked for the episode cards' glass. */
  private val glass = HashSet<String>()

  fun request(request: Request) {
    if (request.glass) {
      glass.add(request.key)
      // a rail card of the same show may have loaded its page already, without the glass.
      // one that is not loaded yet makes its glass at the end of `run`'s details.
      val item = request.item ?: request.catalog?.let { libraryItem(it, request.service) }
      if (item != null) scope.launch { warmGlass(item, request) }
    }
    if (add(request)) gatherAndPump()
  }

  /**
   * The titles a grid shows now that it has come to rest. Cells from its
   * last position that have not started are dropped.
   */
  fun showGrid(requests: List<Request>) {
    val keys = requests.mapTo(HashSet()) { it.key }
    queue.removeAll { it.key in gridKeys && it.key !in keys }
    gridKeys = keys
    if (requests.count(::add) > 0) gatherAndPump()
  }

  private fun add(request: Request): Boolean {
    if (request.item == null && request.catalog?.id?.startsWith("tt") != true) return false
    val key = request.key
    if (key in finished || key in running) return false
    queue.removeAll { it.key == key }
    queue.addLast(request)
    while (queue.size > queueLimit) queue.removeFirst()
    return true
  }

  private fun gatherAndPump() {
    if (gathering) return
    gathering = true
    scope.launch {
      delay(GATHER_MILLIS)
      gathering = false
      prepareItems()
      pump()
    }
  }

  /** One details request for every waiting library title. */
  private suspend fun prepareItems() {
    val service = queue.lastOrNull()?.service ?: return
    val ids = queue.filter { it.service === service && it.item != null && !page.isSaved(it.item.id, it.revision) }.mapNotNull { it.item?.id }
    service.prepareTitles(ids)
  }

  /**
   * Keeps new titles waiting while a page loads, so its requests and art
   * have the connection to themselves. Balance it with [release].
   */
  fun hold(): Any = Any().also(holds::add)

  fun release(hold: Any) {
    holds.remove(hold)
    pump()
    startArt()
  }

  /** Drops a request that has not started. */
  fun cancel(request: Request) {
    queue.removeAll { it.key == request.key }
  }

  /**
   * A card was pressed: decode its page's logo and backdrop, and make the
   * blur planes, while the press and the push run. A picture still on its
   * way moves ahead of the other cards' art.
   */
  fun pressBegan(request: Request) {
    logos[request.key]?.let { logo ->
      scope.launch { if (ImagePipeline.shared?.image(logo, urgent = true) != null) ImagePipeline.shared?.wordmark(logo, urgent = true) }
    }
    val service = request.service
    val item = request.item ?: request.catalog?.let { libraryItem(it, service) }
    if (service != null && item != null) {
      scope.launch { page.warmEpisodes(item, service, request.revision, request.window, request.density, request.fontScale, renders = true) }
    }
    val (url, size) = backdrops[request.key] ?: return
    scope.launch { ProgressiveArtwork.prewarm(url, ArtworkQuality.full, size, request.density, urgent = true) }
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
    // cards still gathering start after their shared request does.
    while (holds.isEmpty() && !gathering && loadingDetails < width && queue.isNotEmpty()) {
      val next = queue.removeFirst()
      val key = next.key
      if (!running.add(key)) continue
      loadingDetails += 1
      var counted = true
      fun detailsEnded() {
        if (!counted) return
        counted = false
        loadingDetails -= 1
        pump()
      }
      scope.launch {
        try {
          // a title that failed gets another chance when its card appears again.
          if (run(next, ::detailsEnded)) finished.add(key)
        } finally {
          running.remove(key)
          detailsEnded()
        }
      }
    }
  }

  /** False when the title's details did not load. Calls [detailsEnded] when only the art is left. */
  private suspend fun run(request: Request, detailsEnded: () -> Unit): Boolean = coroutineScope {
    // the plain logo needs only the imdb id, so it runs alongside.
    val knownTitle = request.catalog?.let { PlainLogoTitle(kind = it.kind, imdbID = it.id, tmdbID = it.tmdbID) }
    val plain = async { warmPlainLogo(knownTitle, request) }

    // a catalog title's provider details and its library item, at once.
    val catalog = request.catalog?.takeIf { it.id.startsWith("tt") }
    val provider = async {
      // a known library title's page asks the provider itself.
      if (catalog == null || request.item != null) return@async null
      runCatchingCancellable { request.metadata.pageTitle(kind = catalog.kind, imdbID = catalog.id) }.getOrNull()?.title
    }
    val found = async {
      request.item ?: run {
        val service = request.service ?: return@async null
        catalog?.let {
          findLibraryItem(it, service) {
            // a slow answer about one title must not keep the next one waiting.
            provider.await()
            detailsEnded()
          }
        }
      }
    }

    // a title the library lacks opens as the catalog page: its art.
    val catalogArt = async {
      val title = provider.await() ?: return@async
      if (found.await() != null) return@async
      val item = title.mediaSummary
      warmArt(request.artwork, details = TitleDetails(catalog = title, item = item), item = item, request = request)
    }

    // what seerr can do about a missing title. only for a signed-in library: without one the page
    // offers sign in, not a request.
    val requests = async {
      val seerr = request.seerr ?: return@async
      if (catalog == null || request.service == null || request.seerrSession == null || found.await() != null) return@async
      seerr.warm(SeerrTitle(catalog), request.metadata)
    }

    // a library title: its page's first load, then the art that page draws.
    var loaded = true
    val item = found.await()
    val service = request.service
    if (item != null && service != null && (item.kind == MediaKind.movie || item.kind == MediaKind.series)) {
      // in memory now, so the page's load does not ask for it again.
      provider.await()
      val details = runCatchingCancellable {
        page.warm(item, service, request.metadata, request.revision, imdbID = catalog?.id, extras = request.extras)
      }.getOrNull()
      loaded = details != null
      detailsEnded()
      // beside the art: behind the backdrop's download it came too late for a quick tap.
      val episodes = launch { if (request.key in glass) warmGlass(item, request) }
      // a grid's item names no logo or backdrop. the page draws the details' ones.
      warmArt(request.artwork, details = details, item = details?.item ?: item, request = request)
      episodes.join()
      // a library title learns its imdb id from its details.
      if (knownTitle == null && details != null) {
        val kind = if (item.kind == MediaKind.series) CatalogKind.series else CatalogKind.movie
        warmPlainLogo(PlainLogoTitle(kind = kind, imdbID = details.imdbID, tmdbID = details.tmdbID), request)
      }
    } else {
      provider.await()
      detailsEnded()
    }
    catalogArt.await()
    requests.await()
    plain.await()
    loaded
  }

  private suspend fun findLibraryItem(catalog: CatalogTitle, service: JellyfinService, asksServer: suspend () -> Unit): MediaItem? {
    libraryItem(catalog, service)?.let { return it }
    // the index answers for every card at once. asking about one title at a time took a second each.
    var availability = service.indexedAvailability(catalog)
    if (availability == LibraryAvailability.Missing) {
      // servers that stream from add-ons list only a part of what they have. a page that trusted the list said
      // "not in your library" until its own check found the title.
      asksServer()
      if (PlaybackPrefetch.shared?.isConstrained == true) return null
      availability = checkSlots.withPermit { check(catalog, service) }
    }
    remember(availability, catalog, service)
    val id = (availability as? LibraryAvailability.Available)?.itemID ?: return null
    val item = runCatchingCancellable { service.loadItem(id) }.getOrNull() ?: return null
    remember(item, catalog, service)
    return item
  }

  /**
   * Looks a catalog title up for the page that is open, and loads its
   * library page. It asks the server about this one title, so it also finds
   * what the index does not list yet.
   */
  suspend fun lookUp(title: CatalogTitle, service: JellyfinService, metadata: MetadataClient): LibraryLookup {
    libraryItem(title, service)?.let { return LibraryLookup.Found(it) }
    return runCatchingCancellable {
      val availability = check(title, service)
      remember(availability, title, service)
      when (availability) {
        LibraryAvailability.Missing -> LibraryLookup.Missing
        LibraryAvailability.Unknown -> LibraryLookup.Failed
        is LibraryAvailability.Available -> {
          val item = page.prepare(availability.itemID, title, service, metadata) ?: return@runCatchingCancellable LibraryLookup.Failed
          remember(item, title, service)
          LibraryLookup.Found(item)
        }
      }
    }.getOrDefault(LibraryLookup.Failed)
  }

  /** Asks the server about one title. A page that opens while its card asks shares the answer. */
  private suspend fun check(title: CatalogTitle, service: JellyfinService): LibraryAvailability {
    val key = libraryKey(title, service)
    checks[key]?.let { return it.await() }
    val asked = scope.async { service.libraryAvailability(title) }
    checks[key] = asked
    asked.invokeOnCompletion { scope.launch { if (checks[key] === asked) checks.remove(key) } }
    return asked.await()
  }

  private fun remember(availability: LibraryAvailability, title: CatalogTitle, service: JellyfinService) {
    val key = libraryKey(title, service)
    if (missing.size > 500) missing.clear()
    if (availability == LibraryAvailability.Missing) missing.add(key) else missing.remove(key)
  }

  private fun remember(item: MediaItem, title: CatalogTitle, service: JellyfinService) {
    if (libraryItems.size > 200) libraryItems.clear()
    libraryItems[libraryKey(title, service)] = item
  }

  /**
   * Downloads the page's logo and the backdrop's lighter copy, and keeps
   * neither decoded: a screen of full-size backdrops would fill memory, and
   * at 2 MB each they took the connection from the page that was opening.
   */
  private suspend fun warmArt(artwork: TitleArtwork?, details: TitleDetails?, item: MediaItem, request: Request) {
    val pipeline = ImagePipeline.shared ?: return
    val turn = CompletableDeferred<Unit>()
    artWaiters.addLast(turn)
    startArt()
    turn.await()
    try {
      coroutineScope {
        val size = ProgressiveArtwork.lastFullSize ?: page.estimatedBackdropSize(request.window)
        val pixels = max(size.width.value, size.height.value * 16 / 9).toDouble() * request.density
        val key = request.key
        launch {
          if (logos.size > 200) logos.clear()
          // a source without this logo answers now, not while the page opens.
          for (logo in page.logoSources(artwork, details, item, request.service)) {
            logos[key] = logo
            if (pipeline.wordmark(logo) != null) break
            logos.remove(key)
          }
        }
        for (full in page.backdropSources(artwork, details, item, request.service, pixels)) {
          val backdrop = ArtworkURL.preview(full) ?: full
          if (backdrops.size > 200) backdrops.clear()
          backdrops[key] = backdrop to size
          pipeline.download(backdrop)
          if (!pipeline.isMissing(backdrop)) break
        }
      }
      // not for a grid, where a long scroll would ask the server to resize two pictures for every show in it.
      val service = request.service
      if (request.extras && request.key !in glass && service != null && PlaybackPrefetch.shared?.isConstrained != true) {
        page.warmEpisodes(item, service, request.revision, request.window, request.density, request.fontScale, renders = false)
      }
    } finally {
      artSlots += 1
      startArt()
    }
  }

  /**
   * Makes the glass of the episode cards a show's page opens with. Does
   * nothing before the page's first load is in memory.
   */
  private suspend fun warmGlass(item: MediaItem, request: Request) {
    val service = request.service ?: return
    if (PlaybackPrefetch.shared?.isConstrained == true) return
    page.warmEpisodes(item, service, request.revision, request.window, request.density, request.fontScale, renders = true)
  }

  private fun startArt() {
    while (holds.isEmpty() && artSlots > 0 && artWaiters.isNotEmpty()) {
      artSlots -= 1
      artWaiters.removeFirst().complete(Unit)
    }
  }

  private suspend fun warmPlainLogo(title: PlainLogoTitle?, request: Request) {
    if (!request.light || title == null) return
    val url = PlainLogos.shared?.url(title, request.tmdbToken) ?: return
    ImagePipeline.shared?.wordmark(url)
  }

  companion object {
    val shared: TitlePrefetch = TitlePrefetch()

    /**
     * Titles loading their details at once. Measured on a cold iPad Home of
     * 47 cards with TMDB: every page was ready after about 5.7 s with 4, 4 s
     * with 6 or 8, and 3.3 s with 12, which doubled the peak to 80 TMDB
     * requests a second. TMDB asks for about 40.
     */
    const val width: Int = 8

    /**
     * More than a wide tablet Home shows. At 24 the first rows, the ones
     * most likely to be tapped, fell out of the queue during launch.
     */
    const val queueLimit: Int = 120

    /**
     * Titles loading their art at once. Counted apart from the details, so
     * slow pictures never keep the next title's details waiting.
     */
    private const val artWidth = 12

    /** Cards asking the server about their own title at once. An open page never waits for one of these. */
    private const val CHECK_WIDTH = 4

    /** Cards that appear within this time share one details request. */
    private const val GATHER_MILLIS = 40L

    private fun libraryKey(title: CatalogTitle, service: JellyfinService): String =
      "${System.identityHashCode(service)}:${title.kind.rawValue}:${title.id}"
  }
}

/** What every title on a screen shares, for making its [TitlePrefetch.Request]. */
data class TitleRequests(
  val metadata: MetadataClient,
  val revision: Int,
  val service: JellyfinService?,
  val tmdbToken: String?,
  val light: Boolean,
  val density: Float,
  val window: DpSize,
  val fontScale: Float,
  val seerr: SeerrAccount,
  val seerrSession: SeerrSession?,
) {
  fun of(catalog: CatalogTitle?, item: MediaItem?, artwork: TitleArtwork?, extras: Boolean = true): TitlePrefetch.Request =
    TitlePrefetch.Request(
      catalog = catalog,
      item = item,
      artwork = artwork,
      metadata = metadata,
      revision = revision,
      service = service,
      tmdbToken = tmdbToken,
      light = light,
      density = density,
      window = window,
      fontScale = fontScale,
      seerr = seerr,
      seerrSession = seerrSession,
      extras = extras,
    )

  /** A catalog card's request: straight to its library page when the card knows the library has it. */
  fun of(entry: CatalogEntry, extras: Boolean = true): TitlePrefetch.Request =
    of(entry.title, item = entry.libraryPageItem, artwork = catalogTitleArtwork(entry.title), extras = extras)
}

/** The library item behind a card that knows the library has its title, else null. */
internal val CatalogEntry.libraryPageItem: MediaItem? get() = if (libraryItemID == null) null else homeItem

@Composable
fun rememberTitleRequests(): TitleRequests {
  val container = LocalAppContainer.current
  val settings = container.metadataSettings
  val service by container.appModel.service.collectAsStateWithLifecycle()
  val preferences by settings.preferences.collectAsStateWithLifecycle()
  val revision by settings.titleRevision.collectAsStateWithLifecycle()
  val light = !NavigatorTheme.palette.isDark
  val density = LocalDensity.current.density
  val fontScale = LocalDensity.current.fontScale
  val window = rememberLayoutMetrics().size
  val seerrSession by container.seerr.session.collectAsStateWithLifecycle()
  return remember(service, preferences, revision, light, density, fontScale, window, seerrSession) {
    TitleRequests(
      metadata = settings.client,
      revision = revision,
      service = service,
      tmdbToken = preferences.tmdbToken,
      light = light,
      density = density,
      window = window,
      fontScale = fontScale,
      seerr = container.seerr,
      seerrSession = seerrSession,
    )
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
fun rememberTitlePrefetch(
  catalog: CatalogTitle?,
  item: MediaItem? = null,
  artwork: TitleArtwork? = null,
  glass: Boolean = false,
): (() -> Unit)? {
  if (LocalInspectionMode.current || (catalog == null && item == null)) return null
  val requests = rememberTitleRequests()
  val request = remember(requests, catalog, item, artwork, glass) { requests.of(catalog, item, artwork).copy(glass = glass) }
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
