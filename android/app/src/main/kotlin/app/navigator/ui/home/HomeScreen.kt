package app.navigator.ui.home

import app.navigator.ui.theme.ControlMetrics
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import app.navigator.ui.components.backdrop.backdrops.layerBackdrop
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.components.rememberGlassBackdrop
import app.navigator.ui.components.rememberUsesLiquidGlass
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.AppModel
import app.navigator.core.ArtworkURL
import app.navigator.core.CardArtworkCache
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogSection
import app.navigator.core.CatalogTitle
import app.navigator.core.ContinueWatchingEntry
import app.navigator.core.HapticFeedback
import app.navigator.core.HomeDetailCache
import app.navigator.core.HomePart
import app.navigator.core.HomeStore
import app.navigator.core.LibraryHomeContent
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.CardArtWarmer
import app.navigator.ui.components.AccountPill
import app.navigator.ui.components.ArtworkQuality
import app.navigator.ui.components.ContinueCard
import app.navigator.ui.components.ImagePipeline
import app.navigator.ui.components.continueLogo
import app.navigator.ui.components.MediaCard
import app.navigator.ui.components.MediaSection
import app.navigator.ui.components.NavigatorButton
import app.navigator.ui.components.PosterCardSkeleton
import app.navigator.ui.components.PosterGridMath
import app.navigator.ui.components.TabRootHeader
import app.navigator.ui.components.TitlePrefetch
import app.navigator.ui.components.ProgressiveArtwork
import app.navigator.ui.components.elasticContent
import app.navigator.ui.components.homeItem
import app.navigator.ui.components.rememberElasticOverscroll
import app.navigator.ui.navigation.AppTab
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.navigation.LocalTabBarClearance
import app.navigator.ui.signin.SignInSheet
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics
import java.util.Collections
import java.util.WeakHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long the top of Home may keep everything out of sight waiting for its pictures. */
private const val TOP_WAIT = 3_000L

/** Stores whose top pictures have loaded. Kept past the page, which is made again when a pushed page pops. */
private val toppedStores: MutableSet<HomeStore> = Collections.newSetFromMap(WeakHashMap())

/** Set once Home has offered sign in, as Swift's `@AppStorage`; swiping the sheet away is final. */
private const val signInOfferedKey = "navigator.jellyfin-sign-in-offered"

// parity: home.rails
/**
 * The Home tab root, ported from `HomeView.swift`: the full-bleed hero
 * carousel under the status bar, Continue Watching and the catalog rails
 * from `AppModel.homeStore`.
 *
 * - With no saved rows, each part shows as it arrives, over loading shapes
 *   for the parts still on their way.
 * - Signing in or out, or a setting that changes the rows, swaps in a new
 *   store. Home keeps the old rows until the new store has every part and its
 *   first hero backdrop is warm (at most 1.5 seconds), then crossfades.
 * - Signed out, Home offers sign in once, on the first launch; Play on any
 *   title offers it again. Phones get a bottom sheet, roomy windows a dialog.
 * - Closing the player refreshes the rows, so Continue Watching is current.
 * - Home does not pull to refresh (mobile DESIGN.md, Home).
 */
@Composable
fun HomeScreen() {
  val container = LocalAppContainer.current
  val model = container.appModel
  val router = LocalAppRouter.current
  val metrics = rememberLayoutMetrics()
  val density = LocalDensity.current.density
  val next by model.homeStore.collectAsStateWithLifecycle()
  val phase by model.phase.collectAsStateWithLifecycle()
  val service by model.service.collectAsStateWithLifecycle()
  val nextContent by next.content.collectAsStateWithLifecycle()
  val nextError by next.error.collectAsStateWithLifecycle()

  var shown by remember { mutableStateOf<HomeStore?>(null) }
  // the new store whose first hero backdrop is warm, or that gave up waiting for it.
  var readyStore by remember { mutableStateOf<HomeStore?>(null) }
  // false until the first store's artwork is warm: a cold launch keeps the
  // skeleton that moment, then shows the rows with their images and logos
  // in one step, not in stages as each one decodes.
  // saved with the page: navigation 3 rebuilds home when a pushed page
  // pops, and a fresh false would flash the skeleton over loaded rows.
  var launched by rememberSaveable { mutableStateOf(false) }
  // at launch the first part that lands is enough. a store swap has the old rows to show, so it waits for all of them.
  val hasRows = nextContent?.let { !launched || it.pending.isEmpty() } == true
  val displayed = HomeSections.displayedStore(
    shown = shown,
    next = next,
    shownHasContent = shown?.content?.value != null,
    nextHasContent = hasRows,
    nextHasError = nextError != null,
    ready = readyStore,
  )
  SideEffect { if (shown !== displayed) shown = displayed }

  LaunchedEffect(next) { next.load() }
  LaunchedEffect(next, hasRows) {
    // makes the new store's first backdrop ready to draw whole, so the
    // crossfade lands on artwork and not on a blank hero.
    val content = next.content.value?.takeIf { hasRows } ?: return@LaunchedEffect
    if (readyStore === next) return@LaunchedEffect
    // the provider's backdrop when its copy is cached, as the hero draws it.
    val revision = container.metadataSettings.titleRevision.value
    fun merged(entry: CatalogEntry): CatalogTitle =
      CatalogTitle.merge(entry.title, HomeDetailCache.shared.cached(entry.title.kind, entry.title.id, revision)) ?: entry.title
    val hero = content.featured.firstOrNull()?.let(::merged)
    val url = hero?.let { ArtworkURL.hero(it).firstOrNull() }
    // the logos over the first hero slide and the first continue watching
    // cards decode with the backdrop, so they draw on the first frame and
    // do not appear a moment after it. same fallback as ContinueCard.
    val resumes = content.continueWatching.take(3).map { merged(it.entry) }
    val logos = (listOfNotNull(hero?.logo) + resumes.map(::continueLogo)).distinct()
    val resumeBackdrops = resumes.mapNotNull(::resumeBackdrop)
    val resumeSize = DpSize(metrics.continueWidth, (metrics.continueWidth.value * 9 / 16).roundToInt().dp)
    // parts still on their way: nothing was saved, so the artwork is not on the phone either. waiting for it
    // here would only hold back the rows.
    if ((shown !== next || !launched) && url != null && metrics.width > 0.dp && content.pending.isEmpty()) {
      // a store swap can wait longer: the old rows stay on screen meanwhile.
      // only the wait ends at the limit. stopping the downloads threw away what had arrived, and the rows began them again.
      val warm = launch {
        launch {
          ProgressiveArtwork.prewarm(url, ArtworkQuality.carousel, DpSize(metrics.width, metrics.heroHeight), density, urgent = true)
        }
        resumeBackdrops.forEach { launch { ProgressiveArtwork.prewarm(it, ArtworkQuality.resume, resumeSize, density) } }
        logos.forEach { logo ->
          val urgent = logo == hero.logo
          launch { ImagePipeline.shared?.let { if (it.image(logo, urgent) != null) it.wordmark(logo, urgent) } }
        }
      }
      withTimeoutOrNull(if (launched) 1_500 else 800) { warm.join() }
    }
    // at launch the rows compose under the opaque skeleton while the
    // artwork warms; the first of them take hundreds of milliseconds on a
    // cold process. the skeleton only starts to dissolve once frames are
    // quick again, so its fade plays smoothly instead of in a few jumps.
    if (!launched) withTimeoutOrNull(500) { awaitSmoothFrames() }
    if (model.homeStore.value === next) {
      readyStore = next
      launched = true
    }
  }

  // the server has the player's last progress; reload so Continue Watching matches. at the close itself the
  // server still answers with the old position. a downloaded title has no report to wait for.
  LaunchedEffect(router, model) {
    launch {
      model.watchProgressRevision.drop(1).collect {
        if (router.playback.request.value == null && model.phase.value == AppModel.Phase.signedIn) launch { model.homeStore.value.refresh() }
      }
    }
    var previous = router.playback.request.value
    router.playback.request.collect { current ->
      if (previous?.downloadID != null && current == null && model.phase.value == AppModel.Phase.signedIn) {
        launch { model.homeStore.value.refresh() }
      }
      previous = current
    }
  }

  val settings = container.settingsStore
  var offeredSignIn by remember { mutableStateOf(settings.getBoolean(signInOfferedKey) ?: false) }
  var showsSignIn by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(phase) {
    if (phase == AppModel.Phase.signedOut && !offeredSignIn) {
      showsSignIn = true
    } else if (phase == AppModel.Phase.signedIn) {
      showsSignIn = false
    }
  }

  Box(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background),
  ) {
    Crossfade(targetState = displayed, animationSpec = Motion.easeOut(300), label = "home store") { store ->
      HomeStoreFeed(
        store = store,
        signedIn = service != null && store === next,
        metrics = metrics,
        elasticEnabled = !showsSignIn,
        signIn = { showsSignIn = true },
        holdContent = !launched,
      )
    }
  }

  SignInSheet(visible = showsSignIn) {
    showsSignIn = false
    offeredSignIn = true
    settings.setBoolean(signInOfferedKey, true)
  }
}

/** One store's feed: its rows, retry and Continue Watching removal. */
@Composable
private fun HomeStoreFeed(
  store: HomeStore,
  signedIn: Boolean,
  metrics: LayoutMetrics,
  elasticEnabled: Boolean,
  signIn: () -> Unit,
  holdContent: Boolean = false,
) {
  val container = LocalAppContainer.current
  val storeContent by store.content.collectAsStateWithLifecycle()
  // held at launch while the first artwork decodes: the rows compose
  // under the skeleton, which stays until the hold ends.
  val content = storeContent
  val error by store.error.collectAsStateWithLifecycle()
  val preferences by container.metadataSettings.preferences.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  // continue watching cards hidden while their removal is sent.
  var leaving by remember { mutableStateOf(emptySet<String>()) }
  var removalError by remember { mutableStateOf<String?>(null) }
  val haptics = LocalHaptics.current
  val density = LocalDensity.current.density

  // saves the provider copies and card artwork the cards load with the rows,
  // a moment after the last one lands, so the next cold launch draws the
  // selected provider's artwork on its first frame instead of swapping to it.
  LaunchedEffect(store) {
    combine(HomeDetailCache.shared.changes, CardArtworkCache.shared.changes) { details, artwork -> details to artwork }
      .collectLatest {
        delay(1_500)
        store.saveDetails()
      }
  }

  // the hero's picture, then the first row's, load before anything out of sight: the title pages of every card,
  // the posters further down, the other slides and the start of the hero's video. together those are many times the
  // size of what is on screen, and on a phone's connection the hero's picture came last.
  var topReady by remember(store) { mutableStateOf(store in toppedStores) }
  var heroDrawn by remember(store) { mutableStateOf(false) }
  val hasHero = content?.featured?.isNotEmpty() == true
  // nothing waits before there are rows, so a home that fails to load never holds up another tab.
  val hasTop = hasHero || (content != null && HomePart.recent !in content.pending)
  // taken as the rows compose, before their cards ask for anything.
  DisposableEffect(hasTop && !topReady) {
    val hold = if (hasTop && !topReady) TitlePrefetch.shared.hold() else null
    onDispose { hold?.let(TitlePrefetch.shared::release) }
  }
  LaunchedEffect(store, hasTop) {
    if (topReady || !hasTop) return@LaunchedEffect
    withTimeoutOrNull(TOP_WAIT) {
      if (hasHero) snapshotFlow { heroDrawn }.first { it }
      val rows = store.content.filterNotNull().first { HomePart.continueWatching !in it.pending }
      warmFirstRow(rows, container.metadataSettings.titleRevision.value, metrics, density)
    }
    toppedStores += store
    topReady = true
  }

  // decodes each rail's first posters and logos and downloads the rest, so
  // a card that scrolls in draws its logo with its poster. a second pass
  // picks up card art that landed after the rows published.
  val tmdbRevision by container.metadataSettings.tmdbRevision.collectAsStateWithLifecycle()
  val warmRows = remember(content, preferences.usesLibraryMetadata) {
    content?.sections.orEmpty()
      .filterNot { HomeSections.showsServerArtwork(it, preferences.usesLibraryMetadata) }
      .map { section -> section.items.map { it.title } }
  }
  LaunchedEffect(warmRows, tmdbRevision, metrics.posterWidth, topReady) {
    if (warmRows.isEmpty() || !topReady) return@LaunchedEffect
    val findsCardArtwork = container.metadataSettings.client.findsCardArtwork
    CardArtWarmer.warm(warmRows, tmdbRevision, metrics.posterWidth, density, findsCardArtwork)
    delay(4_000)
    CardArtWarmer.warm(warmRows, tmdbRevision, metrics.posterWidth, density, findsCardArtwork)
  }

  // parity: browse.live-tv
  val live by container.appModel.liveTV.collectAsStateWithLifecycle()
  val hasLiveTV = live?.let { it.isAvailable.collectAsStateWithLifecycle().value } == true && signedIn
  val router = LocalAppRouter.current

  HomeFeed(
    content = content,
    error = error,
    signedIn = signedIn,
    openLiveTV = if (hasLiveTV) ({ router.select(AppTab.liveTV) }) else null,
    metrics = metrics,
    leaving = leaving,
    usesLibraryMetadata = preferences.usesLibraryMetadata,
    onRetry = { scope.launch { store.refresh() } },
    onRemove = { entry ->
      // the card leaves as soon as the menu closes, not after the server
      // replies; a failed request brings it back.
      if (entry.id !in leaving) {
        leaving = leaving + entry.id
        // with the card leaving, not the server reply; a failure brings it back with its own haptic.
        haptics.play(HapticFeedback.remove)
        scope.launch {
          try {
            store.removeFromContinueWatching(entry)
          } catch (cancel: CancellationException) {
            throw cancel
          } catch (failure: Exception) {
            leaving = leaving - entry.id
            removalError = failure.message ?: failure.toString()
            haptics.play(HapticFeedback.failure)
            return@launch
          }
          // the store dropped it already; clear the id so the title can come back the next time it is watched.
          leaving = leaving - entry.id
        }
      }
    },
    signIn = signIn,
    elasticEnabled = elasticEnabled,
    // the skeleton draws a continue watching row only where one will land:
    // the held snapshot says so, and with no snapshot a signed-in home expects one.
    loadingResume = signedIn && storeContent?.let { it.continueWatching.isNotEmpty() || HomePart.continueWatching in it.pending } != false,
    holdSkeleton = holdContent,
    loadsAhead = topReady,
    onHeroArtwork = { heroDrawn = true },
  )

  removalError?.let { message ->
    AlertDialog(
      onDismissRequest = { removalError = null },
      confirmButton = { TextButton(onClick = { removalError = null }) { Text(stringResource(R.string.home_ok)) } },
      title = { Text(stringResource(R.string.home_remove_failed)) },
      text = { Text(message) },
    )
  }
}

/** The first source a Continue Watching card tries, as ContinueCard orders them. */
private fun resumeBackdrop(title: CatalogTitle): String? =
  (
    ArtworkURL.candidates(listOf(title.textlessBackdrop), ArtworkURL.Usage.episode) +
      ArtworkURL.candidates(listOf(title.backdrop, title.poster), ArtworkURL.Usage.episode)
    ).firstOrNull()

/**
 * Waits for the pictures of the row under the hero: Continue Watching, or the first rail where nothing is being
 * watched. The cards load the same addresses, so this joins their downloads.
 */
private suspend fun warmFirstRow(content: LibraryHomeContent, titleRevision: Int, metrics: LayoutMetrics, density: Float) = coroutineScope {
  val resumes = content.continueWatching.take(3)
  val size = DpSize(metrics.continueWidth, (metrics.continueWidth.value * 9 / 16).roundToInt().dp)
  for (entry in resumes) {
    val title = entry.entry.title
    val merged = CatalogTitle.merge(title, HomeDetailCache.shared.cached(title.kind, title.id, titleRevision)) ?: title
    resumeBackdrop(merged)?.let { launch { ProgressiveArtwork.prewarm(it, ArtworkQuality.resume, size, density) } }
  }
  if (resumes.isEmpty()) {
    val posters = HomeSections.catalogs(content.sections).firstOrNull()?.items.orEmpty().take(4).mapNotNull { it.title.poster }
    for (poster in posters) launch { ImagePipeline.shared?.download(poster) }
  }
}

/**
 * The scrolling feed, from `HomeFeed` in `HomeView.swift`. Stateless apart
 * from its scroll position, so previews can draw it with fake rows.
 */
@Composable
internal fun HomeFeed(
  content: LibraryHomeContent?,
  error: String?,
  signedIn: Boolean,
  metrics: LayoutMetrics,
  leaving: Set<String>,
  usesLibraryMetadata: Boolean,
  onRetry: () -> Unit,
  onRemove: (ContinueWatchingEntry) -> Unit,
  signIn: () -> Unit,
  modifier: Modifier = Modifier,
  listState: LazyListState = rememberLazyListState(),
  elasticEnabled: Boolean = true,
  loadingResume: Boolean = signedIn,
  holdSkeleton: Boolean = false,
  /** Null where the server has no live TV. */
  openLiveTV: (() -> Unit)? = null,
  /** False while the pictures at the top load. */
  loadsAhead: Boolean = true,
  onHeroArtwork: () -> Unit = {},
) {
  val router = if (LocalInspectionMode.current) null else LocalAppRouter.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val clearance = LocalTabBarClearance.current
  val heroState = HomeHeroState.of(content, error)
  val resume = remember(content, leaving, signedIn) {
    if (signedIn) HomeSections.resumeEntries(content, leaving) else emptyList()
  }
  val sections = remember(content) { content?.let { HomeSections.catalogs(it.sections) }.orEmpty() }
  val firstRailGap = HomeSections.firstRailGap(metrics)
  val railGap = HomeSections.railGap(metrics)
  // a row that lands draws at once, and its loading shape dissolves off it.
  val loadingFade = Motion.reveal<Float>()
  // read only while drawing the hero backdrop, so scrolling never recomposes the feed.
  val scrolled = remember(listState) {
    { if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset.toFloat() else 0f }
  }
  val heroArtworkHeight = if (heroState == HomeHeroState.carousel) (metrics.heroHeight - 4.dp).coerceAtLeast(1.dp) else 0.dp
  val overscroll = rememberElasticOverscroll(artworkHeight = heroArtworkHeight, enabled = elasticEnabled)

  LaunchedEffect(router, listState) {
    router?.reselections?.collect { tab -> if (tab == AppTab.home) listState.animateScrollToItem(0) }
  }

  // Share the hero controls' artwork source for frosted glass. The pill stays outside
  // both recordings so the Navigator mark and avatar never blur themselves.
  val heroBlur = rememberBlurTarget()
  val pillGlass = if (rememberUsesLiquidGlass()) rememberGlassBackdrop(NavigatorTheme.palette.background) else null
  Box(modifier.fillMaxSize()) {
  LazyColumn(
    state = listState,
    overscrollEffect = overscroll,
    // a rail costs 5 to 9 ms to compose, and a fast scroll brings in several
    // at once. a viewport ahead composes them in idle frames before they
    // show; a viewport behind keeps them, so scrolling back costs nothing.
    cacheWindow = HomeCacheWindow,
    modifier = Modifier
      .fillMaxSize()
      .then(if (pillGlass != null) Modifier.layerBackdrop(pillGlass) else Modifier)
      .testTag("home"),
    // the last rail clears the floating tab bar.
    contentPadding = PaddingValues(bottom = clearance + Spacing.s),
  ) {
    item(key = "hero", contentType = "hero") {
      Box {
        when (heroState) {
          HomeHeroState.carousel -> HeroCarousel(
            heroBlur = heroBlur,
            items = content?.featured.orEmpty(),
            metrics = metrics,
            signIn = signIn,
            scrolled = scrolled,
            overscroll = overscroll,
            loadsAhead = loadsAhead,
            onArtwork = onHeroArtwork,
          )
          HomeHeroState.error -> HomeMessage(
            title = stringResource(if (signedIn) R.string.home_error_library else R.string.home_error_featured),
            message = stringResource(R.string.home_error_message),
            modifier = Modifier.elasticContent(overscroll),
          ) {
            NavigatorButton(onClick = onRetry, modifier = Modifier.testTag("home-retry")) {
              Text(stringResource(R.string.home_retry))
            }
          }
          // the loading shapes draw above it: here once a row has landed, or with the whole skeleton (below).
          HomeHeroState.loading -> Spacer(Modifier.fillMaxWidth().height(metrics.heroHeight))
          HomeHeroState.empty -> HomeMessage(
            title = stringResource(if (signedIn) R.string.home_empty_library else R.string.home_empty_public),
            message = if (signedIn) stringResource(R.string.home_empty_library_message) else null,
            modifier = Modifier.elasticContent(overscroll),
            // a server with only channels is not empty.
            action = openLiveTV?.let { open ->
              {
                NavigatorButton(onClick = open, modifier = Modifier.testTag("home-open-live-tv")) {
                  Text(stringResource(R.string.live_open))
                }
              }
            },
          )
        }
        androidx.compose.animation.AnimatedVisibility(
          visible = heroState == HomeHeroState.loading && content != null,
          enter = EnterTransition.None,
          exit = fadeOut(Motion.reveal()),
          label = "hero skeleton",
        ) { HomeLoadingHero(metrics, Modifier.elasticContent(overscroll)) }
      }
    }

    if (content != null) {
      if (resume.isNotEmpty()) {
        item(key = "continue", contentType = "continue") {
          MediaSection(
            title = stringResource(R.string.home_continue_watching),
            id = "continue",
            metrics = metrics,
            items = resume,
            key = { it.id },
            contentType = { "continue" },
            gutter = metrics.homeRailGutter,
            modifier = Modifier
              .elasticContent(overscroll)
              .padding(top = firstRailGap, bottom = 16.dp),
          ) { entry ->
            ContinueCard(
              entry = entry,
              width = metrics.continueWidth,
              // the leaving card fades on the spring its neighbors close the gap with, as on ios.
              // a quicker fade blinked the card out and left a hole. reduce motion uses a short ease.
              modifier = Modifier.animateItem(
                fadeInSpec = null,
                placementSpec = if (reduceMotion) tween(200, easing = Motion.easeOutCurve) else Motion.removal(),
                fadeOutSpec = if (reduceMotion) tween(200, easing = Motion.easeOutCurve) else Motion.removal(),
              ),
              remove = { onRemove(entry) },
            )
          }
        }
      } else if (signedIn && HomeSections.loads(HomePart.continueWatching, content, error)) {
        item(key = "continue-loading", contentType = "loading") {
          HomeLoadingResume(
            metrics,
            Modifier.animateItem(null, null, loadingFade).elasticContent(overscroll).padding(top = firstRailGap, bottom = 16.dp),
          )
        }
      }
      itemsIndexed(sections, key = { _, section -> "section-${section.id}" }, contentType = { _, _ -> "rail" }) { index, section ->
        val serverArtwork = HomeSections.showsServerArtwork(section, usesLibraryMetadata)
        MediaSection(
          title = section.name,
          id = HomeSections.railID(section),
          metrics = metrics,
          items = section.items,
          key = { it.id },
          contentType = { "poster" },
          gutter = metrics.homeRailGutter,
          // rails keep 4dp under the cards for the press.
          modifier = Modifier
            .elasticContent(overscroll)
            .padding(top = if (index == 0) firstRailGap else railGap, bottom = 4.dp),
        ) { entry ->
          // a title the library lacks opens the provider's title page.
          MediaCard(
            item = entry.homeItem,
            width = metrics.posterWidth,
            catalog = if (entry.libraryItemID == null) entry else null,
            catalogPoster = entry.title.poster,
            preferPressScale = true,
            zoomSource = "${section.id}-${entry.id}",
            artworkTitle = if (serverArtwork) null else entry.title,
          )
        }
      }
      if (HomeSections.loads(HomePart.recent, content, error) || HomeSections.loads(HomePart.catalogs, content, error)) {
        item(key = "rail-loading", contentType = "loading") {
          HomeLoadingRail(
            metrics,
            Modifier
              .animateItem(null, null, loadingFade)
              .elasticContent(overscroll)
              .padding(top = if (sections.isEmpty()) firstRailGap else railGap, bottom = 4.dp),
          )
        }
      }
    }
  }

  // the rows land under the skeleton, complete, and the skeleton dissolves
  // off them: one crossfade, not a hard cut. it adds no wait, since the
  // rows are already drawn underneath.
  AnimatedVisibility(
    visible = (content == null && error == null) || holdSkeleton,
    enter = EnterTransition.None,
    exit = fadeOut(Motion.reveal()),
    label = "home skeleton",
  ) {
    HomeSkeleton(
      metrics = metrics,
      resume = loadingResume,
      firstRailGap = firstRailGap,
      modifier = Modifier.elasticContent(overscroll),
    )
  }
  // the account button rides on the hero's top corner and scrolls away with it, so it never sits over the rails.
  // it is a sibling of the list, outside every elasticContent layer, so a pull past the top moves the hero and rails but never this button.
  // composed until it has scrolled fully off screen. it was dropped 160px into the scroll, while still in view,
  // so it blinked away.
  val density = LocalDensity.current
  val pillBottom = with(density) { (WindowInsets.statusBars.getTop(this).toDp() + TabRootHeader.top + ControlMetrics.minHeight).toPx() }
  val onScreen by remember(listState, pillBottom) {
    derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < pillBottom }
  }
  if (onScreen) {
    // parity: account.avatar-button
    AccountPill(
      overArtwork = true,
      blur = heroBlur.takeIf { heroState == HomeHeroState.carousel },
      glass = pillGlass,
      modifier = Modifier
        .align(Alignment.TopEnd)
        .statusBarsPadding()
        // the header row library and downloads use, with their gutter, so the pill stays still between tabs.
        .padding(top = TabRootHeader.top, end = PosterGridMath(metrics.width).gutter - Spacing.xs)
        .graphicsLayer { translationY = -scrolled() },
    )
  }
  }
}

private val HomeCacheWindow = LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 1f)

/**
 * Home's loading layout, shaped like the rows that replace it: the hero
 * copy, a continue watching row of 16:9 cards when one will show, and a
 * poster row. Drawn on the page background so it can fade over the rows.
 */
@Composable
private fun HomeSkeleton(metrics: LayoutMetrics, resume: Boolean, firstRailGap: Dp, modifier: Modifier = Modifier) {
  Column(
    modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background),
  ) {
    HomeLoadingHero(metrics)
    if (resume) HomeLoadingResume(metrics, Modifier.padding(top = firstRailGap, bottom = 16.dp))
    HomeLoadingRail(metrics, Modifier.padding(top = firstRailGap))
  }
}

/** A loading continue watching row: a heading bar and 16:9 cards at the real card size. */
@Composable
private fun HomeLoadingResume(metrics: LayoutMetrics, modifier: Modifier = Modifier) {
  val cards = ceil(metrics.width.value / (metrics.continueWidth + metrics.railSpacing).value).toInt().coerceAtLeast(1)
  val height = (metrics.continueWidth.value * 9 / 16).roundToInt().dp
  Column(
    modifier
      .fillMaxWidth()
      .clipToBounds()
      .padding(start = metrics.homeRailGutter)
      .clearAndSetSemantics {},
    verticalArrangement = Arrangement.spacedBy(Spacing.m),
  ) {
    Placeholder(144.dp, 18.dp, 5.dp)
    Row(
      Modifier.wrapContentWidth(Alignment.Start, unbounded = true),
      horizontalArrangement = Arrangement.spacedBy(metrics.railSpacing),
    ) {
      repeat(cards) { Placeholder(metrics.continueWidth, height, Radius.card) }
    }
  }
}

/** A centered heading, note and action in place of the hero. */
@Composable
private fun HomeMessage(
  title: String,
  message: String?,
  modifier: Modifier = Modifier,
  action: (@Composable () -> Unit)? = null,
) {
  Column(
    modifier
      .fillMaxWidth()
      .heightIn(min = 380.dp)
      .padding(top = 64.dp)
      .padding(horizontal = Spacing.xxxl),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(Spacing.l, Alignment.CenterVertically),
  ) {
    Text(
      title,
      modifier = Modifier.semantics { heading() },
      // balanced lines, so a centered two-line heading does not leave one word alone.
      style = TypeRole.sectionTitle.style.copy(lineBreak = LineBreak.Heading),
      color = NavigatorTheme.palette.foreground,
      textAlign = TextAlign.Center,
    )
    if (message != null) {
      Text(
        message,
        style = TypeRole.caption.style.copy(lineBreak = LineBreak.Paragraph),
        color = NavigatorTheme.palette.mutedForeground,
        textAlign = TextAlign.Center,
      )
    }
    action?.invoke()
  }
}

/** The hero's loading stand-in: wordmark, facts, Play and dot rail silhouettes where the copy will sit. */
@Composable
private fun HomeLoadingHero(metrics: LayoutMetrics, modifier: Modifier = Modifier) {
  val label = stringResource(R.string.home_loading_featured)
  Column(
    modifier
      .fillMaxWidth()
      .height(metrics.heroHeight)
      .padding(horizontal = metrics.heroPadding)
      .padding(bottom = 28.dp)
      .testTag("home-loading-hero")
      .clearAndSetSemantics { contentDescription = label },
    horizontalAlignment = if (metrics.isWide) Alignment.Start else Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.Bottom),
  ) {
    // no logo block: a placeholder where the logo lands reads as one more blink when it swaps.
    Placeholder(min(metrics.logoSize.width, 190.dp), 12.dp, 6.dp)
    Placeholder(128.dp, 48.dp, 24.dp)
    Placeholder(142.dp, 28.dp, 14.dp)
  }
}

@Composable
private fun Placeholder(width: Dp, height: Dp, radius: Dp) {
  Box(
    Modifier
      .size(width, height)
      .background(NavigatorTheme.palette.skeleton, RoundedCornerShape(radius)),
  )
}

/** A loading rail: a heading bar and enough poster skeletons to fill the width. */
@Composable
private fun HomeLoadingRail(metrics: LayoutMetrics, modifier: Modifier = Modifier) {
  val label = stringResource(R.string.home_loading_catalogs)
  val cards = ceil(metrics.width.value / (metrics.posterWidth + metrics.railSpacing).value).toInt().coerceAtLeast(1)
  Column(
    modifier
      .fillMaxWidth()
      .clipToBounds()
      .padding(start = metrics.homeRailGutter)
      .testTag("home-loading-catalogs")
      .clearAndSetSemantics { contentDescription = label },
    verticalArrangement = Arrangement.spacedBy(Spacing.m),
  ) {
    Placeholder(144.dp, 18.dp, 5.dp)
    // the row runs past the edge, as the real rail does.
    Row(
      Modifier.wrapContentWidth(Alignment.Start, unbounded = true),
      horizontalArrangement = Arrangement.spacedBy(metrics.railSpacing),
    ) {
      repeat(cards) { PosterCardSkeleton(width = metrics.posterWidth, subtitle = false) }
    }
  }
}

// MARK: Previews

private val previewContent = LibraryHomeContent(
  featured = previewHeroItems,
  sections = listOf(
    CatalogSection(id = "jellyfin:recent-movies", name = "Recently added movies", items = previewHeroItems),
    CatalogSection(id = "tmdb:trending", name = "Trending", items = previewHeroItems.reversed()),
  ),
  continueWatching = listOf(
    ContinueWatchingEntry(
      entry = previewHeroItems.first().copy(libraryItemID = "series"),
      playableItem = MediaItem(id = "episode", kind = MediaKind.episode, name = "Hello, Ms. Cobel", seriesID = "series", seriesName = "Severance"),
      coordinates = null,
      state = ContinueWatchingEntry.State.resume,
      positionSeconds = 1_200.0,
      durationSeconds = 3_300.0,
    ),
  ),
)

@Composable
private fun HomeFeedPreview(content: LibraryHomeContent?, error: String? = null, dark: Boolean = true) {
  NavigatorTheme(darkTheme = dark) {
    Box(Modifier.background(NavigatorTheme.palette.background)) {
      HomeFeed(
        content = content,
        error = error,
        signedIn = true,
        metrics = LayoutMetrics(DpSize(390.dp, 844.dp)),
        leaving = emptySet(),
        usesLibraryMetadata = false,
        onRetry = {},
        onRemove = {},
        signIn = {},
      )
    }
  }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun HomeScreenPreview() = HomeFeedPreview(previewContent)

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun HomeLoadingPreview() = HomeFeedPreview(content = null, dark = false)

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun HomeErrorPreview() = HomeFeedPreview(content = null, error = "offline")

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun HomeEmptyPreview() = HomeFeedPreview(content = LibraryHomeContent())

/**
 * Returns once three frames in a row arrive within 20 ms of each other,
 * the sign that a burst of first composition and image decoding is over.
 */
private suspend fun awaitSmoothFrames() {
  var last = withFrameNanos { it }
  var smooth = 0
  while (smooth < 3) {
    val now = withFrameNanos { it }
    smooth = if (now - last < 20_000_000L) smooth + 1 else 0
    last = now
  }
}
