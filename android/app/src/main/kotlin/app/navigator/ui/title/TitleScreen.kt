package app.navigator.ui.title

import app.navigator.ui.components.CardArtWarmer
import app.navigator.ui.components.backdrop.backdrops.layerBackdrop
import app.navigator.ui.components.rememberUsesLiquidGlass
import app.navigator.ui.components.rememberGlassBackdrop
import app.navigator.ui.components.LocalControlGlass
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.appContainer
import app.navigator.ask.AskContext
import app.navigator.core.ArtworkToolbar
import app.navigator.core.ArtworkURL
import app.navigator.core.CardArtworkCache
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogTitle
import app.navigator.core.EpisodeCoordinates
import app.navigator.core.HapticFeedback
import app.navigator.core.JellyfinMediaSource
import app.navigator.core.LibraryUserData
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.MetadataProvider
import app.navigator.core.runCatchingCancellable
import app.navigator.core.Route
import app.navigator.core.SeriesEpisode
import app.navigator.core.SeriesSeason
import app.navigator.core.TitleDetails
import app.navigator.core.TitleLayout
import app.navigator.core.TitlePerson
import app.navigator.core.Wordmark
import app.navigator.core.WordmarkAnalysis
import app.navigator.core.downloadAccount
import app.navigator.core.PlaybackPrefetchPolicy
import app.navigator.platform.LocalHaptics
import app.navigator.ui.ask.ReportAskContext
import app.navigator.ui.ask.page
import app.navigator.ui.components.ArtworkParallax
import app.navigator.ui.components.AccountPill
import app.navigator.ui.components.accountPillWidth
import app.navigator.ui.components.ArtworkQuality
import app.navigator.ui.components.BackControl
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.ElasticOverscrollEffect
import app.navigator.ui.components.HeaderEdge
import app.navigator.ui.components.HeaderSurface
import app.navigator.ui.components.HorizontalRail
import app.navigator.ui.components.ImagePipeline
import app.navigator.ui.components.LocalBlurTarget
import app.navigator.ui.components.MediaCard
import app.navigator.ui.components.MetadataFact
import app.navigator.ui.components.MetadataLine
import app.navigator.ui.components.PlainLogoTitle
import app.navigator.ui.components.PrefetchCardArtwork
import app.navigator.ui.components.ProgressiveArtwork
import app.navigator.ui.components.TitlePrefetch
import app.navigator.ui.components.TitleWordmark
import app.navigator.ui.components.artworkURL
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.elasticBackdrop
import app.navigator.ui.components.elasticContent
import app.navigator.ui.components.mediaSummary
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.components.rememberElasticOverscroll
import app.navigator.ui.components.rememberTitleRequests
import app.navigator.ui.components.wideCardArt
import app.navigator.ui.downloads.records
import app.navigator.ui.downloads.rememberDownloadManager
import app.navigator.ui.downloads.rememberTitleDownloadState
import app.navigator.ui.downloads.titleDownloadAction
import app.navigator.player.PlaybackPrefetch
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.navigation.LocalPageTransitioning
import app.navigator.ui.navigation.TitleArtwork
import app.navigator.ui.signin.SignInSheet
import app.navigator.ui.streams.StreamPageHost
import app.navigator.ui.streams.StreamRequest
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// parity: title.page
/**
 * A movie or show page (`mobile/components/details/media-detail-screen.tsx`),
 * ported from `TitleScreen.swift`, for `Route.Movie`, `Route.Series`,
 * `Route.Episode` (the show with that episode's season shown and the
 * episode set for Play) and `Route.CatalogTitle`.
 *
 * The header prefers textless art and checks untagged images on device.
 * The backdrop runs under the status bar with progressive blur and the
 * theme scrim; the wordmark sits at its foot. Below come the facts, Play
 * with Shuffle, Watched and Like, the synopsis and credits, then for shows
 * the season menu and episode rail, the cast and related titles. A floating
 * header keeps Back in reach and fades in a compact title once the wordmark
 * scrolls under it. The header uses a static fill, never a live blur of the
 * scroll surface (mobile DESIGN.md).
 *
 * System Back and the predictive gesture come from the nav shell; the Back
 * control pops with the router. Play opens `Route.Player` through the
 * router's playback request.
 */
@Composable
fun TitleScreen(route: Route, artwork: TitleArtwork? = null) {
  when (route) {
    is Route.Movie -> LibraryTitleView(route.item, episode = null, artwork = artwork)
    is Route.Series -> LibraryTitleView(route.item, episode = null, artwork = artwork)
    is Route.Episode -> LibraryTitleView(route.series, EpisodeCoordinates(season = route.season, episode = route.episode), artwork)
    is Route.CatalogTitle -> CatalogTitleView(route.entry, artwork)
    else -> Unit
  }
}

/** A library title's page. */
@Composable
internal fun LibraryTitleView(item: MediaItem, episode: EpisodeCoordinates?, artwork: TitleArtwork?) {
  val model: TitleModel = viewModel(key = "title-${item.id}") {
    TitleModel(summary = item, episode = episode, imdbID = artwork?.imdbID, settings = appContainer.settingsStore)
  }
  TitlePage(model = model, access = null, artwork = artwork)
}

/**
 * Connects a [TitleModel] to the page: the server, the metadata source,
 * playback and sign in. [access] is null for a library title. [retry]
 * checks the library again after a failed check. [onArtwork] reports the
 * logo and backdrop the page shows, so a page that replaces it can keep them.
 */
@Composable
internal fun TitlePage(
  model: TitleModel,
  access: CatalogAccess?,
  artwork: TitleArtwork?,
  onArtwork: ((logo: String?, backdrop: String?) -> Unit)? = null,
  retry: () -> Unit = {},
) {
  val container = LocalAppContainer.current
  val router = LocalAppRouter.current
  val appModel = container.appModel
  val state by model.state.collectAsStateWithLifecycle()
  val notice by model.notice.collectAsStateWithLifecycle()
  val noticeHaptics = LocalHaptics.current
  // every notice is a failed watched update; the toggle already played, so this says it did not stick.
  LaunchedEffect(notice) { if (notice != null) noticeHaptics.play(HapticFeedback.failure) }
  val service by appModel.service.collectAsStateWithLifecycle()
  val revision by container.metadataSettings.titleRevision.collectAsStateWithLifecycle()
  val preferences by container.metadataSettings.preferences.collectAsStateWithLifecycle()
  val watchRevision by appModel.watchProgressRevision.collectAsStateWithLifecycle()
  val metadata = remember(revision, preferences) { container.metadataSettings.client }
  var showsSignIn by remember { mutableStateOf(false) }
  // ask navigator talks about this title while the page is on screen ("play this", "who is in it?").
  ReportAskContext(remember(state.details, state.catalog, state.summary) { AskContext.page(state) })

  // reloads when settings change the metadata source, so the artwork follows it.
  LaunchedEffect(service, metadata) { model.start(service, metadata) }
  val density = LocalDensity.current.density
  val castImageURL = { person: TitlePerson, points: Float ->
    appModel.artworkURL(person.image, points = points, scale = density) ?: person.publicImage
  }
  PrefetchTitleRails(state, castImageURL)
  // play shows where you stopped as the player closes. the server's copy follows its last report.
  LaunchedEffect(model) { appModel.watchProgress.collect { model.playbackStopped(it) } }
  val seenWatchRevision = remember { mutableIntStateOf(watchRevision) }
  LaunchedEffect(watchRevision) {
    if (watchRevision == seenWatchRevision.intValue) return@LaunchedEffect
    seenWatchRevision.intValue = watchRevision
    model.reloadAfterPlayback(service, metadata)
  }

  // the hero's or card's art came from the source the page opened with; a later settings change drops it.
  val openedRevision = remember { revision }
  val handed = if (openedRevision == revision) artwork else null
  val hold = TitleHold.of(state, access, signedIn = service != null, usesLibraryMetadata = metadata.usesLibraryMetadata)
  // the server's logo would give way to the metadata source's, so it waits with the text.
  val logoItem = if (hold.text) state.item.copy(logo = null) else state.item
  val pipeline = ImagePipeline.shared
  var missingLogos by remember { mutableStateOf(emptySet<String>()) }
  // without the ones that did not load, so the page moves on to the next source's logo.
  val logoSources = TitleArtworkRules.logoSources(handed, state.details, logoItem, service).filter { it !in missingLogos }
  val logoURL = logoSources.firstOrNull()
  LaunchedEffect(logoSources) {
    // the last one stays, so it can be tried again.
    if (logoURL == null || logoSources.size < 2 || pipeline == null) return@LaunchedEffect
    if (pipeline.wordmark(logoURL, urgent = true) == null) missingLogos = missingLogos + logoURL
  }
  // Cinemeta and Seerr do not tag image languages. Share the card's
  // TMDB lookup without delaying the synopsis, Play or the logo.
  val provider = state.details?.metadata
  val tmdbRevision by container.metadataSettings.tmdbRevision.collectAsStateWithLifecycle()
  val lookup = provider?.takeIf { preferences.provider != MetadataProvider.tmdb && metadata.findsCardArtwork && it.textlessBackdrop == null }
  val key = lookup?.let { CardArtworkCache.key(it.kind, it.id, tmdbRevision) }
  var card by remember(key) { mutableStateOf(key?.let(CardArtworkCache.shared::cached)) }
  LaunchedEffect(key) {
    if (key != null) {
      card = CardArtworkCache.shared.artwork(key) { runCatchingCancellable { metadata.cardArtwork(lookup) }.getOrNull() }
    }
  }
  val clean = remember(provider, card) { ArtworkURL.textlessHeader(provider, card) }
  if (onArtwork != null) SideEffect { onArtwork(logoURL, clean.firstOrNull() ?: handed?.backdrop ?: provider?.backdrop) }

  // the stream page this title shows over itself, and whether a version lookup is under way.
  var streams by remember { mutableStateOf<StreamRequest?>(null) }
  var resolving by remember { mutableStateOf(false) }
  // the chevron spins only for its own lookup, not an episode card's.
  var resolvingPlay by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val metrics = rememberLayoutMetrics()

  fun request(target: MediaItem?, intent: StreamIntent, fromPlay: Boolean = false) {
    when (access) {
      CatalogAccess.signedOut -> {
        showsSignIn = true
        return
      }
      CatalogAccess.unknown -> {
        retry()
        return
      }
      CatalogAccess.checking, CatalogAccess.missing -> return
      null -> Unit
    }
    target ?: return
    val current = service ?: return
    if (resolving) return
    model.clearNotice()
    if (intent == StreamIntent.playDefault) {
      // the player resolves the server's default version itself.
      router.open(Route.Player(target, mediaSourceID = null))
      return
    }
    resolving = true
    resolvingPlay = fromPlay
    scope.launch {
      val selection = try {
        // ready already when the page prefetched it; a fresh request reads its body off the main thread.
        PlaybackPrefetch.versions(target, current)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Exception) {
        null
      } finally {
        resolving = false
        resolvingPlay = false
      }
      val now = model.state.value
      when {
        // a failed lookup plays the default version; the player reports its own errors.
        selection == null -> router.open(Route.Player(target, mediaSourceID = null))
        selection.sources.size > 1 || (intent == StreamIntent.choose && selection.sources.isNotEmpty()) ->
          streams = StreamRequest.of(
            target = target,
            state = now,
            selection = selection,
            logoURL = logoURL,
            plainTitle = TitleArtworkRules.plainLogoTitle(artwork, now),
            fallbackArtworkURL = TitleArtworkRules.backdropSources(
              handed,
              now.details,
              now.item,
              current,
              metrics.width.value.toDouble() * density,
            ).firstOrNull(),
          )
        else -> router.open(Route.Player(target, mediaSourceID = selection.sources.firstOrNull()?.id))
      }
    }
  }
  val intent = if (access == null) StreamIntent.playDefault else StreamIntent.automatic

  // play's lookup and first bytes start once the page has been open a
  // moment. it waits while the player is up: an advance moves play onto
  // the episode already playing, and warming it again would compete with
  // its stream. closing the player runs it again for the new resume point.
  val playing by router.playback.request.collectAsStateWithLifecycle()
  val playTarget = state.playTarget
  LaunchedEffect(playTarget?.id, playing == null, service) {
    val target = playTarget ?: return@LaunchedEffect
    val current = service ?: return@LaunchedEffect
    val prefetch = PlaybackPrefetch.shared ?: return@LaunchedEffect
    if (access != null || playing != null || !prefetch.allowed(container.playbackPreferences.prefetchPlayback.value)) return@LaunchedEffect
    // a quick pass through the page costs nothing; leaving sooner cancels the wait.
    delay(PlaybackPrefetchPolicy.titleDwell)
    PlaybackPrefetch.prepare(target, sourceID = null, service = current)
  }

  // the season after the one on screen loads once the page has been open a moment.
  // one season only; picking it moves this on to the one after.
  val nextSeason = state.nextSeason
  LaunchedEffect(nextSeason, service, metadata) {
    if (nextSeason == null || PlaybackPrefetch.shared?.isConstrained == true) return@LaunchedEffect
    delay(PlaybackPrefetchPolicy.titleDwell)
    model.loadNextSeason(service, metadata)
  }

  // several versions to download open the Streams page in download mode, so you choose a file on the
  // same cards, with the file names, as for Play (swift TitleScreen). a batch keeps the show's artwork.
  val titleDownloads = rememberTitleDownloadState(state.summary.id)
  val downloadManager = rememberDownloadManager()
  val haptics = LocalHaptics.current
  val versionChoice = titleDownloads?.versionChoice?.collectAsStateWithLifecycle()?.value
  LaunchedEffect(versionChoice) {
    if (versionChoice == null) return@LaunchedEffect
    val choice = titleDownloads.takeVersionChoice() ?: return@LaunchedEffect
    val now = model.state.value
    val base = StreamRequest.of(
      target = choice.item,
      state = now,
      selection = choice.selection,
      logoURL = logoURL,
      plainTitle = TitleArtworkRules.plainLogoTitle(artwork, now),
      fallbackArtworkURL = TitleArtworkRules.backdropSources(handed, now.details, now.item, service, metrics.width.value.toDouble() * density)
        .firstOrNull(),
    )
    streams = base.copy(
      purpose = StreamRequest.Purpose.download,
      heading = choice.heading,
      note = choice.note,
      artwork = if (choice.forBatch && base.fallbackArtworkURL == null) now.item.backdrop ?: now.item.poster else base.artwork,
    )
  }

  /** Saves the file chosen on a download-mode Streams page. A file already on the device is not saved twice. */
  fun chooseDownload(chosen: StreamRequest, source: JellyfinMediaSource) {
    val downloads = titleDownloads ?: return
    if (downloads.episodes.awaiting == chosen.item.id) {
      downloads.episodes.choose(source, chosen.item)
      return
    }
    val current = service ?: return
    val manager = downloadManager ?: return
    val saved = manager.records(current.downloadAccount).any { it.item.id == chosen.item.id && it.mediaSourceID == source.id }
    if (!saved) downloads.download(chosen.item, source, current, manager, haptics, metadata = container.metadataSettings.client)
  }

  // the stream page shows over the title page, so the two share one box. it is also what
  // the sign-in sheet blurs; record into its blur source only while the sheet is presented.
  val sheetBlur = rememberBlurTarget()
  Box(Modifier.fillMaxSize().then(if (showsSignIn) Modifier.blurTarget(sheetBlur) else Modifier)) {
    TitlePageContent(
      state = state,
      access = access,
      hold = hold,
      notice = notice,
      logoURL = logoURL,
      // no text title while a logo may still come.
      waitsForLogo = hold.text || state.mayFindLogo || logoSources.size > 1,
      backdropSources = { pixels -> clean.ifEmpty { TitleArtworkRules.backdropSources(handed, state.details, state.item, service, pixels) } },
      checkForText = clean.isEmpty(),
      plainTitle = TitleArtworkRules.plainLogoTitle(artwork, state),
      fallbackStill = appModel.artworkURL(state.item.backdrop, points = 272f, scale = density),
      stillURL = { episode, points -> appModel.artworkURL(episode.image, points = points, scale = density) },
      castImageURL = castImageURL,
      onBack = { router.pop() },
      onPlay = { request(state.playTarget, intent) },
      onShuffle = { model.shuffle()?.let { request(it, intent) } },
      onLike = model::toggleLike,
      onToggleWatched = { model.toggleWatched(service, metadata) },
      onEpisode = { episode ->
        // a tap plays the episode and leaves Play alone: Play continues where you are.
        model.clearRailFocus()
        request(episode.item, intent)
      },
      onSelectSeason = { model.selectSeason(it, service, metadata) },
      // only a library title chooses versions; a catalog page offers sign in or checks again.
      onChooseStream = if (access == null || access == CatalogAccess.checking) ({ request(state.playTarget, StreamIntent.choose, fromPlay = true) }) else null,
      onChooseVersion = if (access == null) ({ episode ->
        model.clearRailFocus()
        request(episode.item, StreamIntent.choose)
      }) else null,
      isChoosing = resolvingPlay,
      elasticEnabled = streams == null && !showsSignIn,
    )

    StreamPageHost(
      request = streams,
      onClose = {
        val closing = streams
        streams = null
        // closing the page without a choice stops the batch, keeping what is already queued.
        if (closing?.purpose == StreamRequest.Purpose.download && titleDownloads?.episodes?.awaiting == closing.item.id) {
          titleDownloads.episodes.cancelChoice()
        }
      },
      onChoose = { chosen, source ->
        if (chosen.purpose == StreamRequest.Purpose.download) {
          // the Download pill under the page shows the progress.
          chooseDownload(chosen, source)
          streams = null
          return@StreamPageHost
        }
        router.open(Route.Player(chosen.item, mediaSourceID = source.id))
        // the player covers the page; the streams close under it.
        scope.launch {
          delay(600)
          streams = null
        }
      },
      modifier = Modifier.fillMaxSize(),
      // touch and hold on a play page's card offers Download beside Play, on a library title (swift streamDownload).
      onDownload = if (access == null && service != null) ({ chosen, source -> chooseDownload(chosen, source) }) else null,
    )
  }

  // the shared floating sheet blurs this page; it slides away by itself once a session appears.
  CompositionLocalProvider(LocalBlurTarget provides sheetBlur) {
    SignInSheet(visible = showsSignIn, onDismiss = { showsSignIn = false })
  }
}

/** The page itself, from plain values, so previews draw it without a server. */
@Composable
internal fun TitlePageContent(
  state: TitleState,
  access: CatalogAccess?,
  notice: TitleNotice?,
  logoURL: String?,
  waitsForLogo: Boolean,
  backdropSources: (Double) -> List<String>,
  checkForText: Boolean = true,
  plainTitle: PlainLogoTitle?,
  fallbackStill: String?,
  stillURL: (SeriesEpisode, Float) -> String?,
  castImageURL: (TitlePerson, Float) -> String?,
  onBack: () -> Unit,
  onPlay: () -> Unit,
  onShuffle: () -> Unit,
  onLike: () -> Unit,
  onToggleWatched: () -> Unit,
  onEpisode: (SeriesEpisode) -> Unit,
  onSelectSeason: (Int) -> Unit,
  onChooseStream: (() -> Unit)? = null,
  onChooseVersion: ((SeriesEpisode) -> Unit)? = null,
  isChoosing: Boolean = false,
  elasticEnabled: Boolean = true,
  hold: TitleHold = TitleHold(),
) {
  val metrics = rememberLayoutMetrics()
  val density = LocalDensity.current
  val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

  // the logo's measured ink sizes the wordmark slot and the compact title.
  val pipeline = ImagePipeline.shared
  var logo by remember(logoURL) { mutableStateOf(logoURL?.let { pipeline?.cachedWordmark(it) }) }
  LaunchedEffect(logoURL) {
    if (logo == null && logoURL != null) logo = pipeline?.wordmark(logoURL, urgent = true)
  }
  val accountWidth = accountPillWidth()
  val page = remember(metrics, topInset, logo, accountWidth) { TitlePageGeometry(metrics, topInset, logo, trailingControl = accountWidth) }
  val scroll = rememberScrollState()
  val header = remember(scroll) { TitleHeaderState(scroll) }
  val overscroll = rememberElasticOverscroll(artworkHeight = page.artworkHeight, enabled = elasticEnabled)
  val waitsForPlainTitle = plainTitle == null && state.isLoadingDetails
  // the header blurs only the page under it, never itself. Wait until the enter slide settles so
  // Haze does not re-record the whole scrollable column and re-blur controls on every slide frame.
  val headerBlur = rememberBlurTarget()
  val transitioning = LocalPageTransitioning.current
  val activeHeaderBlur = if (transitioning) null else headerBlur
  // the page under back and the account pill, for their liquid glass. like the header blur it waits for the
  // slide to settle, so the slide never records the page.
  val controlGlass = if (rememberUsesLiquidGlass()) rememberGlassBackdrop(NavigatorTheme.palette.background) else null
  val activeControlGlass = if (transitioning) null else controlGlass

  Box(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background)
      .testTag("title-${state.summary.id}"),
  ) {
    Column(
      Modifier
        .fillMaxSize()
        .then(if (activeHeaderBlur != null) Modifier.blurTarget(activeHeaderBlur) else Modifier)
        .then(if (activeControlGlass != null) Modifier.layerBackdrop(activeControlGlass) else Modifier)
        .verticalScroll(scroll, overscrollEffect = overscroll)
        // the scrolled content's own coordinates, so the wordmark's frame never depends on the scroll offset.
        .onPlaced { header.placeContent(it, density.density) }
        .testTag("title-scroll"),
    ) {
      TitleHero(
        state = state,
        page = page,
        header = header,
        logoURL = logoURL,
        checkForText = checkForText,
        backdropSources = backdropSources(maxOf(page.metrics.width.value, page.artworkHeight.value * 16 / 9).toDouble() * density.density),
        plainTitle = plainTitle,
        waitsForPlainTitle = waitsForPlainTitle,
        waitsForLogo = waitsForLogo,
        overscroll = overscroll,
      )
      TitleDetailsSection(
        state = state,
        access = access,
        hold = hold,
        notice = notice,
        page = page,
        fallbackStill = fallbackStill,
        stillURL = stillURL,
        castImageURL = castImageURL,
        onPlay = onPlay,
        onShuffle = onShuffle,
        onLike = onLike,
        onToggleWatched = onToggleWatched,
        onEpisode = onEpisode,
        onSelectSeason = onSelectSeason,
        onChooseStream = onChooseStream,
        onChooseVersion = onChooseVersion,
        isChoosing = isChoosing,
        // pushed pages cover the tab bar, so only the navigation bar is cleared.
        modifier = Modifier
          .elasticContent(overscroll)
          .padding(bottom = metrics.endClearance(bottomInset)),
      )
    }
    CompositionLocalProvider(LocalControlGlass provides activeControlGlass) {
      TitleToolbar(
        header = header,
        page = page,
        title = state.item.name,
        logoURL = logoURL,
        plainTitle = plainTitle,
        waitsForPlainTitle = waitsForPlainTitle,
        onBack = onBack,
        blur = activeHeaderBlur,
      )
    }
  }
}

// MARK: geometry

/** Sizes for one layout of the title page (`TitlePageGeometry` in Swift). */
internal class TitlePageGeometry(
  val metrics: LayoutMetrics,
  val topInset: Dp,
  logo: WordmarkAnalysis?,
  /** The width of the control across from Back. The Downloads page has none, so Back alone sets the room. */
  trailingControl: Dp = 0.dp,
) {
  private val width = metrics.width.value.toDouble()
  private val height = metrics.height.value.toDouble()
  val roomy: Boolean = TitleLayout.isRoomy(width)
  val tablet: Boolean = TitleLayout.isTablet(width = width, height = height)
  val artworkHeight: Dp = TitleLayout.artworkHeight(width = width, height = height, roomy = roomy).dp
  val overlap: Dp = TitleLayout.artworkOverlap(roomy = roomy, height = height).dp
  val identityGap: Dp = TitleLayout.identityGap(roomy = roomy).dp
  private val layoutGutter = TitleLayout.gutter(width = width)
  val bodyWidth: Dp = maxOf(1.0, width - 2 * layoutGutter).dp

  /** The page gutter. Back and the account pill sit on it, so Back lines up with the content's leading edge. */
  val gutter: Dp = layoutGutter.dp

  // android has no ipad floating tab bar at the top, so back never shares its row.
  val toolbar: ArtworkToolbar = ArtworkToolbar(topInset = topInset.value.toDouble(), fontScale = 1.0, gutter = layoutGutter, tablet = tablet)
  val wordmarkSlot: DpSize = Wordmark.detailSize(availableWidth = bodyWidth.value.toDouble(), roomy = roomy, aspect = logo?.aspect, bounds = logo?.bounds)
    .let { DpSize(it.width.dp, it.height.dp) }
  val compact: TitleLayout.CompactWordmark = TitleLayout.compactWordmark(
    safeWidth = width,
    gutter = layoutGutter,
    roomy = roomy,
    aspect = logo?.aspect,
    bounds = logo?.bounds,
    leadingTablet = tablet,
    trailingControl = trailingControl.value.toDouble(),
  )
}

/**
 * The scroll position and the large title's frame, kept apart from the page
 * so only the backdrop, the wordmark and the header follow the scroll. Every
 * scroll read happens in a draw or layout lambda or behind `derivedStateOf`,
 * so scrolling never recomposes the page.
 */
@Stable
internal class TitleHeaderState(val scroll: ScrollState) {
  private var content: LayoutCoordinates? = null
  private var wordmark: LayoutCoordinates? = null

  /** The large wordmark's top and height in the scroll content, in dp. */
  var titleTop by mutableFloatStateOf(0f)
    private set
  var titleHeight by mutableFloatStateOf(0f)
    private set

  // the two placements can arrive in either order, so each one measures once both are known.
  fun placeContent(coordinates: LayoutCoordinates, density: Float) {
    content = coordinates
    measure(density)
  }

  fun placeWordmark(coordinates: LayoutCoordinates, density: Float) {
    wordmark = coordinates
    measure(density)
  }

  private fun measure(density: Float) {
    val content = content?.takeIf { it.isAttached } ?: return
    val wordmark = wordmark?.takeIf { it.isAttached } ?: return
    titleTop = content.localPositionOf(wordmark, Offset.Zero).y / density
    titleHeight = wordmark.size.height / density
  }

  fun progress(toolbarHeight: Double, density: Float): ArtworkToolbar.Progress =
    ArtworkToolbar.progress(
      scrollY = scroll.value / density.toDouble(),
      titleTop = titleTop.toDouble(),
      titleHeight = titleHeight.toDouble(),
      toolbarHeight = toolbarHeight,
    )
}

// MARK: hero

@Composable
private fun TitleHero(
  state: TitleState,
  page: TitlePageGeometry,
  header: TitleHeaderState,
  logoURL: String?,
  backdropSources: List<String>,
  checkForText: Boolean,
  plainTitle: PlainLogoTitle?,
  waitsForPlainTitle: Boolean,
  waitsForLogo: Boolean,
  overscroll: ElasticOverscrollEffect? = null,
) {
  val density = LocalDensity.current.density
  val palette = NavigatorTheme.palette
  Box(
    Modifier
      .fillMaxWidth()
      .heightIn(min = page.artworkHeight),
  ) {
    TitleBackdrop(
      header = header,
      sources = backdropSources,
      checkForText = checkForText,
      identity = state.item.id,
      // on tall roomy windows the fade runs past the wordmark without moving it.
      modifier = Modifier
        .overhang(page.artworkHeight + page.overlap - 4.dp)
        .elasticBackdrop(overscroll),
    )
    val progress = remember(header, page) { derivedStateOf { header.progress(page.toolbar.height, density).title } }
    val hidden by remember(progress) { derivedStateOf { progress.value >= 0.5 } }
    Box(
      Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .padding(top = page.topInset + 48.dp, bottom = page.identityGap)
        .padding(horizontal = page.metrics.gutter),
      contentAlignment = if (page.roomy) Alignment.BottomStart else Alignment.BottomCenter,
    ) {
      TitleWordmark(
        url = logoURL,
        title = state.item.name,
        slot = page.wordmarkSlot,
        plainTitle = plainTitle,
        waitsForPlainTitle = waitsForPlainTitle,
        waitsForLogo = waitsForLogo,
        urgent = true,
        alignment = if (page.roomy) Alignment.BottomStart else Alignment.BottomCenter,
        canvasWidth = min(page.metrics.width * 0.96f, if (page.roomy) 520.dp else page.metrics.width),
        fallbackRole = TypeRole.detailWordmarkFallback,
        modifier = Modifier
          .onPlaced { header.placeWordmark(it, density) }
          // the wordmark fades out as the compact title fades in, and travels with the elastic pull.
          .graphicsLayer {
            alpha = 1f - progress.value.toFloat()
            translationY = overscroll?.offsetYPx ?: 0f
          }
          .then(if (hidden) Modifier.clearAndSetSemantics { } else Modifier)
          .testTag("title-name"),
      )
    }
    // hides the seam where the artwork's fade meets the page.
    Box(
      Modifier
        .align(Alignment.BottomStart)
        .offset(y = page.overlap)
        .elasticContent(overscroll)
        .fillMaxWidth()
        .height(5.dp)
        .background(palette.background),
    )
  }
}

/**
 * Lays the child out [height] tall at the top and reports no height, so the
 * backdrop can run behind the content below without pushing it.
 */
private fun Modifier.overhang(height: Dp): Modifier = layout { measurable, constraints ->
  val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, height.roundToPx()))
  layout(constraints.maxWidth, 0) { placeable.place(0, 0) }
}

/**
 * The title backdrop. Scrolling up moves the image slower than the page,
 * under the fixed fade (none under reduce motion). A pull past the top
 * scales the artwork from its top edge through [ElasticOverscrollEffect].
 */
@Composable
private fun TitleBackdrop(header: TitleHeaderState, sources: List<String>, checkForText: Boolean, identity: String, modifier: Modifier = Modifier) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val palette = NavigatorTheme.palette
  // the offset is read while drawing, so scrolling never recomposes the artwork.
  val parallax = remember(header, reduceMotion) {
    if (reduceMotion) null else ArtworkParallax { Motion.backdropParallaxOffset(header.scroll.value.toFloat()) }
  }
  val dark = palette.isDark
  val background = palette.background
  ProgressiveArtwork(
    sources = sources,
    checkForText = checkForText,
    quality = ArtworkQuality.full,
    identity = identity,
    parallax = parallax,
    modifier = modifier.then(
      if (!dark) {
        Modifier
      } else {
        // dark mode darkens the top for the status bar and fades the foot into the page.
        Modifier.drawWithCache {
          val brush = Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.44f),
            0.32f to Color.Transparent,
            0.62f to Color.Transparent,
            0.96f to background,
            1f to background,
          )
          onDrawWithContent {
            drawContent()
            drawRect(brush)
          }
        }
      },
    ),
  )
}

// MARK: toolbar

/** Back, the header surface and the compact title. */
@Composable
private fun TitleToolbar(
  header: TitleHeaderState,
  page: TitlePageGeometry,
  title: String,
  logoURL: String?,
  plainTitle: PlainLogoTitle?,
  waitsForPlainTitle: Boolean,
  onBack: () -> Unit,
  blur: BlurTarget? = null,
) {
  val density = LocalDensity.current.density
  val reduceMotion = NavigatorTheme.reduceMotion
  val toolbar = page.toolbar
  val progress = remember(header, page) { derivedStateOf { header.progress(toolbar.height, density) } }
  val collapsed by remember(progress) { derivedStateOf { progress.value.surface > 0.5 } }
  val titleShown by remember(progress) { derivedStateOf { progress.value.title >= 0.5 } }
  val lift = with(LocalDensity.current) { 4.dp.toPx() }
  Box(
    Modifier
      .fillMaxWidth()
      .height(toolbar.height.dp),
  ) {
    // the scroll edge blur fades in as the page scrolls under the header.
    HeaderSurface(
      modifier = Modifier.fillMaxSize(),
      progress = { progress.value.surface.toFloat() },
      fade = toolbar.paddingBottom.dp,
      target = blur,
      edge = HeaderEdge.hard,
      overArtwork = true,
    )
    Box(
      Modifier
        .fillMaxSize()
        .padding(top = toolbar.paddingTop.dp, bottom = toolbar.paddingBottom.dp)
        .padding(horizontal = page.compact.inset.dp)
        .graphicsLayer {
          val shown = progress.value.title.toFloat()
          alpha = shown
          translationY = if (reduceMotion) 0f else lift * (1f - shown)
        }
        .then(if (titleShown) Modifier else Modifier.clearAndSetSemantics { }),
      contentAlignment = if (page.tablet) Alignment.CenterStart else Alignment.Center,
    ) {
      val role = TypeRole.bodyMedium.face(NavigatorFace.semibold)
      if (logoURL != null) {
        TitleWordmark(
          url = logoURL,
          title = title,
          slot = DpSize(page.compact.width.dp, page.compact.height.dp),
          plainTitle = plainTitle,
          waitsForPlainTitle = waitsForPlainTitle,
          urgent = true,
          alignment = if (page.tablet) Alignment.CenterStart else Alignment.Center,
          fallbackRole = role,
          fallbackColor = NavigatorTheme.palette.foreground,
          modifier = Modifier.testTag("title-compact-name"),
        )
      } else {
        Text(
          title,
          modifier = Modifier
            .semantics { heading() }
            .testTag("title-compact-name"),
          style = role.style,
          color = NavigatorTheme.palette.foreground,
          maxLines = 2,
          textAlign = if (page.tablet) TextAlign.Start else TextAlign.Center,
        )
      }
    }
    BackControl(
      onBack = onBack,
      collapsed = collapsed,
      testTag = "title-back",
      blur = blur,
      // the 48dp target overhangs the 40dp circle, so the circle lines up with the gutter.
      modifier = Modifier.padding(
        start = (page.gutter - (ControlMetrics.minHeight - ControlMetrics.compactHeight) / 2).coerceAtLeast(0.dp),
        top = toolbar.paddingTop.dp,
      ),
    )
    // the account pill (ask and the profile picture, or the picture alone) sits across from back, as on the
    // tab roots, so the account is one tap away on title pages too. over the artwork it takes back's dark glass.
    AccountPill(
      overArtwork = !collapsed,
      blur = blur,
      modifier = Modifier
        .align(Alignment.TopEnd)
        .padding(
          end = (page.gutter - (ControlMetrics.minHeight - ControlMetrics.compactHeight) / 2).coerceAtLeast(0.dp),
          top = toolbar.paddingTop.dp,
        ),
    )
  }
}

// MARK: details

@Composable
private fun TitleDetailsSection(
  state: TitleState,
  access: CatalogAccess?,
  hold: TitleHold,
  notice: TitleNotice?,
  page: TitlePageGeometry,
  fallbackStill: String?,
  stillURL: (SeriesEpisode, Float) -> String?,
  castImageURL: (TitlePerson, Float) -> String?,
  onPlay: () -> Unit,
  onShuffle: () -> Unit,
  onLike: () -> Unit,
  onToggleWatched: () -> Unit,
  onEpisode: (SeriesEpisode) -> Unit,
  onSelectSeason: (Int) -> Unit,
  modifier: Modifier = Modifier,
  onChooseStream: (() -> Unit)? = null,
  onChooseVersion: ((SeriesEpisode) -> Unit)? = null,
  isChoosing: Boolean = false,
  elasticEnabled: Boolean = true,
) {
  val metrics = page.metrics
  val roomy = page.roomy
  val palette = NavigatorTheme.palette
  val horizontal = if (roomy) Alignment.Start else Alignment.CenterHorizontally
  val action = PlayAction.of(state, access, hold)
  // seerr (title/SeerrRequest.kt): the Request pill in place of "Not in your Jellyfin library", or for a
  // library show missing seasons, "Request seasons" in the season header. one call, so both share its state.
  val seerrRequest = titleSeerrRequest(state, missing = action.missing)
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (roomy) 32.dp else 20.dp)) {
    Column(
      Modifier
        .align(horizontal)
        .padding(horizontal = metrics.gutter)
        .then(TitleLayout.contentMaxWidth(roomy)?.let { Modifier.widthIn(max = it.dp) } ?: Modifier)
        .fillMaxWidth()
        .semantics { isTraversalGroup = true }
        .testTag("title-content"),
      horizontalAlignment = horizontal,
      verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
      // the home hero's line under the logo, so the title keeps one identity from the hero to its page.
      // it sits the hero's gap under the logo, closer than the facts, so it reads with the logo.
      Column(Modifier.fillMaxWidth(), horizontalAlignment = horizontal, verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
        MetadataLine(
          facts = (if (hold.text) state.typeLine else state.identityLine).map { MetadataFact(it) },
          role = if (roomy) TypeRole.metadataWide else TypeRole.metadata,
          textAlign = if (roomy) TextAlign.Start else TextAlign.Center,
          modifier = Modifier.raise(page.identityGap - metrics.heroIdentityGap),
        )
        val badges = TitleBadges.of(state)
        if (hold.text) {
          // unseen, but it keeps its row, so the buttons do not move.
          TitleFacts(
            badges = badges.ifEmpty { listOf(TitleBadge.Release(" ")) },
            centered = !roomy,
            modifier = Modifier.alpha(0f).clearAndSetSemantics { },
          )
        } else {
          TitleFacts(badges = badges, centered = !roomy)
        }
      }
      TitleActions(
        action = action,
        liked = state.liked,
        onPlay = onPlay,
        onShuffle = onShuffle,
        onLike = onLike,
        onToggleWatched = onToggleWatched,
        onChooseStream = onChooseStream,
        isChoosing = isChoosing,
        // downloads: the Download pill leads the row under Play on a library title (ui/downloads/TitleDownloads.kt).
        secondary = titleDownloadAction(state, access, settling = hold.buttons),
        request = if (action.missing) seerrRequest else null,
        modifier = Modifier
          .then(TitleLayout.actionsMaxWidth(roomy)?.let { Modifier.widthIn(max = it.dp) } ?: Modifier)
          .fillMaxWidth(),
      )
      notice?.let {
        Text(
          stringResource(if (it == TitleNotice.markWatchedFailed) R.string.title_mark_watched_failed else R.string.title_mark_unwatched_failed),
          // talkback announces the failure without moving focus off the button that caused it.
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
          style = TypeRole.notice.style,
          color = palette.destructive,
        )
      }
      val overview = state.overview.takeUnless { hold.text }
      when {
        overview != null -> Synopsis(overview)
        hold.text || state.isLoadingDetails -> SynopsisPlaceholder()
        else -> Synopsis(stringResource(R.string.title_no_description))
      }
      val credits = if (hold.text) emptyList() else TitleCredits.rows(state.details?.crew.orEmpty())
      if (credits.isNotEmpty()) {
        // a short credits block reads with the synopsis above it, so it sits 12dp under it, not 20.
        TitleCreditsBlock(credits, width = page.bodyWidth, modifier = Modifier.raise(Spacing.s))
      }
    }

    if (!hold.sections && state.isSeries && state.seasons.isNotEmpty()) {
      EpisodeRail(
        state = state,
        metrics = metrics,
        fallback = fallbackStill,
        stillURL = stillURL,
        onPlay = onEpisode,
        onSelectSeason = onSelectSeason,
        onChooseVersion = onChooseVersion,
        access = access,
        seasonAction = if (action.missing) null else seerrRequest?.let { request -> { request(Modifier) } },
      )
    }
    if (!hold.lowerSections) {
      val cast = state.details?.cast.orEmpty()
      if (cast.isNotEmpty()) CastRail(people = cast, metrics = metrics, imageURL = castImageURL)
      // RelatedRail sits below the fold; wait for the push slide to finish so its poster cards
      // do not compose and stall the middle of the opening animation.
      if (!LocalPageTransitioning.current) {
        CollectionRail(state, metrics)
        // a title the library turns out to have gets the library's own list.
        if (access != CatalogAccess.checking) RelatedRail(state, metrics)
      }
    }
    // TODO(networks): Swift ends a show's page with its credited networks (NetworkCredits),
    // drawn from bundled SVG marks. Port it with the MeasuredNetworkMark drawing.
  }
}

/**
 * Moves the content up by [amount] and gives the space back, as a negative
 * top padding (Swift pads by a negative value).
 */
private fun Modifier.raise(amount: Dp): Modifier = layout { measurable, constraints ->
  val shift = amount.roundToPx()
  val placeable = measurable.measure(constraints)
  layout(placeable.width, maxOf(0, placeable.height - shift)) { placeable.place(0, -shift) }
}

/** Cast photos decoded ahead. They are small, about 0.3 MB each. */
private const val DECODED_PHOTOS = 24

/** Pages of the collection's movies to get ready. A few collections have dozens. */
private const val COLLECTION_PAGES = 10

/**
 * Loads the pictures of the rails under the fold as soon as the page knows
 * them: the cast photos, the collection and "More like this". The rails are
 * lazy, so without this each picture starts only when its cell scrolls in.
 * It runs for the page, not in the rails, so it also works while the page
 * still holds the rails back. The page's own backdrop and logo load as
 * urgent, ahead of these. Leaving the page stops what has not started.
 * Ported from `TitleRailArt.swift`.
 */
// parity: title.cast
@Composable
private fun PrefetchTitleRails(state: TitleState, castImageURL: (TitlePerson, Float) -> String?) {
  val metrics = rememberLayoutMetrics()
  val density = LocalDensity.current.density
  val appModel = LocalAppContainer.current.appModel
  val avatar = rememberCastRailLayout(metrics).avatarSize.toFloat()
  val service by appModel.service.collectAsStateWithLifecycle()

  val cast = state.details?.cast.orEmpty()
  LaunchedEffect(cast, avatar, density, service) {
    CardArtWarmer.warmImages(cast.mapNotNull { castImageURL(it, avatar) }, memory = DECODED_PHOTOS)
  }
  val wideWidth = metrics.continueWidth
  LaunchedEffect(state.collection, wideWidth, density) {
    val parts = state.collection?.parts ?: return@LaunchedEffect
    CardArtWarmer.warmWide(parts.map { wideCardArt(it.title, it.backdrop, (wideWidth.value * density).toDouble()) }, wideWidth, density)
  }
  // every page of the collection, not only the cards on screen: people go through the movies in order.
  val requests = rememberTitleRequests()
  LaunchedEffect(state.collection, requests) {
    for (part in state.collection?.parts.orEmpty().take(COLLECTION_PAGES)) {
      TitlePrefetch.shared.request(requests.of(CatalogEntry(title = part.title)))
    }
  }
  val posterWidth = metrics.posterWidth
  LaunchedEffect(state.related, posterWidth, density, service) {
    CardArtWarmer.warmImages(state.related.mapNotNull { appModel.artworkURL(it.poster, posterWidth.value, density) })
  }
  // the library's own list replaces the catalog's. these look up their composed posters first.
  val catalog = remember(state.related, state.relatedCatalog) {
    if (state.related.isEmpty()) state.relatedCatalog.map { it.title } else emptyList()
  }
  PrefetchCardArtwork(catalog, cardWidth = posterWidth)
}

/**
 * The movie's collection, headed by its name: the other movies as 16:9
 * cards, oldest first. It sits above "More like this".
 */
// parity: title.collection
@Composable
private fun CollectionRail(state: TitleState, metrics: LayoutMetrics) {
  val collection = state.collection ?: return
  if (state.isSeries || collection.parts.isEmpty()) return
  val density = LocalDensity.current.density
  val width = metrics.continueWidth
  Column(
    Modifier
      .testTag("title-collection")
      .semantics { isTraversalGroup = true },
    verticalArrangement = Arrangement.spacedBy(Spacing.m),
  ) {
    RailTitle(collection.name, metrics)
    HorizontalRail(items = collection.parts, key = { it.id }, metrics = metrics, contentType = { "collection-part" }) { part ->
      val title = part.title
      val art = remember(part, width, density) { wideCardArt(title, part.backdrop, (width.value * density).toDouble()) }
      MediaCard(
        item = title.mediaSummary,
        width = width,
        titleLines = 2,
        catalog = CatalogEntry(title = title),
        artworkTitle = null,
        wideArt = art,
        zoomSource = "collection-${title.id}",
      )
    }
  }
}

/**
 * "More like this": titles similar to this one, as poster cards. A catalog
 * page lists catalog titles, which open their own catalog page.
 */
@Composable
private fun RelatedRail(state: TitleState, metrics: LayoutMetrics) {
  if (state.related.isEmpty() && state.relatedCatalog.isEmpty()) return
  Column(
    Modifier
      .testTag("title-recommendations")
      .semantics { isTraversalGroup = true },
    verticalArrangement = Arrangement.spacedBy(Spacing.m),
  ) {
    RailTitle(stringResource(R.string.title_more_like_this), metrics)
    if (state.related.isNotEmpty()) {
      HorizontalRail(items = state.related, key = { it.id }, metrics = metrics, contentType = { "poster" }) { item ->
        MediaCard(item = item, width = metrics.posterWidth)
      }
    } else {
      HorizontalRail(items = state.relatedCatalog, key = { it.id }, metrics = metrics, contentType = { "catalog-poster" }) { entry ->
        MediaCard(item = entry.title.mediaSummary, width = metrics.posterWidth, catalog = entry, artworkTitle = entry.title)
      }
    }
  }
}

// MARK: previews

private fun previewDetails(item: MediaItem, crew: List<TitlePerson> = emptyList()): TitleDetails =
  TitleDetails(
    item = item,
    imdbID = "tt0000001",
    tmdbID = 1,
    releaseDate = java.time.Instant.parse("2024-03-01T00:00:00Z"),
    endDate = null,
    status = null,
    durationSeconds = 7920.0,
    criticRating = null,
    taglines = emptyList(),
    studios = emptyList(),
    people = crew + listOf(
      TitlePerson(id = "a1", name = "Ava Lindqvist", role = "Captain Mara Vale", credit = "Actor"),
      TitlePerson(id = "a2", name = "Samuel Okoro", role = "Dr. Ilan Reyes", credit = "Actor"),
      TitlePerson(id = "a3", name = "Jun Park", role = "Tamsin", credit = "Actor"),
    ),
    chapters = emptyList(),
    userData = LibraryUserData(
      isPlayed = false,
      isFavorite = false,
      likes = null,
      playCount = null,
      unplayedCount = null,
      positionSeconds = 1800.0,
      progress = 0.23,
      lastPlayed = null,
    ),
    isPlayable = true,
    rottenTomatoesRating = 91,
  )

private val previewMovie = MediaItem(
  id = "movie",
  kind = MediaKind.movie,
  name = "The Long Night",
  overview = "A salvage crew on the edge of charted space finds a derelict ship that should not exist, and a message " +
    "addressed to one of them. As the signal grows louder, the crew must decide what they will leave behind.",
  year = 2024,
  runtimeMinutes = 132,
  officialRating = "PG-13",
  communityRating = 8.1,
  genres = listOf("Science Fiction", "Drama", "Mystery"),
)

@Composable
private fun PreviewPage(state: TitleState, access: CatalogAccess? = null) {
  TitlePageContent(
    state = state,
    access = access,
    notice = null,
    logoURL = null,
    waitsForLogo = false,
    backdropSources = { emptyList() },
    plainTitle = null,
    fallbackStill = null,
    stillURL = { _, _ -> null },
    castImageURL = { _, _ -> null },
    onBack = {},
    onPlay = {},
    onShuffle = {},
    onLike = {},
    onToggleWatched = {},
    onEpisode = {},
    onSelectSeason = {},
  )
}

@Preview(widthDp = 390, heightDp = 1400)
@Composable
private fun TitleScreenMoviePreview() {
  NavigatorTheme(darkTheme = true) {
    PreviewPage(
      TitleState(
        summary = previewMovie,
        details = previewDetails(previewMovie, crew = listOf(TitlePerson(id = "d", name = "Ava Lin", credit = "Director"))),
        liked = true,
      ),
    )
  }
}

@Preview(widthDp = 390, heightDp = 1600)
@Composable
private fun TitleScreenSeriesPreview() {
  val show = previewMovie.copy(id = "show", kind = MediaKind.series, name = "Northern Reach", runtimeMinutes = null)
  val episodes = listOf(previewEpisode(1, "Pilot", watched = 0.4), previewEpisode(2, "The long dark"), previewEpisode(3, "Signal"))
  NavigatorTheme(darkTheme = false) {
    PreviewPage(
      TitleState(
        summary = show,
        details = previewDetails(show, crew = listOf(TitlePerson(id = "c", name = "Sam Roe", credit = "Creator"))),
        seasons = listOf(SeriesSeason(id = "s1", number = 1, name = null, episodeCount = 3), SeriesSeason(id = "s2", number = 2, name = null, episodeCount = 8)),
        episodesBySeason = mapOf(1 to episodes),
        resume = episodes.first(),
      ),
    )
  }
}

@Preview(widthDp = 390, heightDp = 1000)
@Composable
private fun TitleScreenCatalogPreview() {
  val title = CatalogTitle(id = "tt0000002", kind = app.navigator.core.CatalogKind.movie, name = "Harbor Lights", year = 2021, overview = "A lighthouse keeper finds a letter.")
  NavigatorTheme(darkTheme = true) {
    PreviewPage(TitleState.initial(title.mediaSummary, episode = null, catalog = CatalogEntry(title), liked = false), access = CatalogAccess.missing)
  }
}
