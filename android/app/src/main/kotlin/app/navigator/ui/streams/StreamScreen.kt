package app.navigator.ui.streams

import app.navigator.ui.components.backdrop.backdrops.layerBackdrop
import app.navigator.ui.components.rememberGlassBackdrop
import app.navigator.ui.components.LocalControlGlass
import androidx.compose.runtime.CompositionLocalProvider
import app.navigator.ui.components.rememberUsesLiquidGlass
import app.navigator.ui.components.controlGlass
import androidx.compose.runtime.key
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.ArtworkToolbar
import app.navigator.core.HapticFeedback
import app.navigator.core.JellyfinMediaSource
import app.navigator.core.JellyfinService
import app.navigator.core.Lucide
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.PlaybackPrefetchPolicy
import app.navigator.core.StreamLayout
import app.navigator.core.StreamSelection
import app.navigator.core.TitleLayout
import app.navigator.core.WordmarkAnalysis
import app.navigator.core.downloadAccount
import app.navigator.core.loadMediaSources
import app.navigator.platform.LocalHaptics
import app.navigator.player.PlaybackPrefetch
import app.navigator.ui.components.ArtworkParallax
import app.navigator.ui.components.ArtworkQuality
import app.navigator.ui.components.BackControl
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.ElasticOverscrollEffect
import app.navigator.ui.components.HeaderEdge
import app.navigator.ui.components.HeaderSurface
import app.navigator.ui.components.ImagePipeline
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.ProgressiveArtwork
import app.navigator.ui.components.ShimmerText
import app.navigator.ui.components.TitleWordmark
import app.navigator.ui.components.artworkURL
import app.navigator.ui.components.blurAvailable
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.controlFill
import app.navigator.ui.components.elasticBackdrop
import app.navigator.ui.components.elasticContent
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.components.rememberElasticOverscroll
import app.navigator.ui.downloads.DownloadPhase
import app.navigator.ui.downloads.collectVisibleRecords
import app.navigator.ui.downloads.rememberDownloadManager
import app.navigator.ui.navigation.PredictiveBackContent
import app.navigator.ui.navigation.PredictiveBackMotion
import app.navigator.ui.navigation.PredictiveBackPose
import app.navigator.ui.navigation.PredictiveBackPreview
import app.navigator.ui.navigation.rememberLeavingPages
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.FixedPalette
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics
import app.navigator.ui.title.Synopsis
import app.navigator.ui.title.TitleBadge
import app.navigator.ui.title.TitleFacts
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// parity: streams.picker
/**
 * The stream (version) page for a title with several files
 * (`mobile/components/details/stream-results-screen.tsx`), ported from
 * `StreamScreen.swift`.
 *
 * It covers the title page. On a phone the artwork, the identity, the
 * server heading and the cards scroll together under a collapsing header
 * that keeps Back, the compact title, Refresh and Filters in reach. On a
 * roomy, tall window the identity stays in a column beside the results
 * over the full backdrop. System Back and the predictive gesture close the
 * filter pane first, then the page; the gesture previews closing the page
 * with [backPreview], which [StreamPageHost] reads to skip its own exit.
 * [active] is false while the page leaves, so Back no longer reaches it.
 */
@Composable
internal fun StreamScreen(
  request: StreamRequest,
  onClose: () -> Unit,
  onChoose: (StreamRequest, JellyfinMediaSource) -> Unit,
  modifier: Modifier = Modifier,
  onDownload: ((StreamRequest, JellyfinMediaSource) -> Unit)? = null,
  active: Boolean = true,
  backPreview: PredictiveBackPreview = remember { PredictiveBackPreview() },
) {
  val preview = LocalInspectionMode.current
  val container = if (preview) null else LocalAppContainer.current
  val service: JellyfinService? = container?.appModel?.service?.collectAsStateWithLifecycle()?.value
  val model = remember(request.id) { StreamPageModel(request.selection) }
  val scope = rememberCoroutineScope()
  // each version's saved file, for the ring after its size (swift `downloadPhase(_:)`).
  val records = rememberDownloadManager().collectVisibleRecords(service?.downloadAccount)
  val downloadsFile = request.purpose == StreamRequest.Purpose.download
  fun downloadPhase(source: JellyfinMediaSource): DownloadPhase? {
    val phase = DownloadPhase.of(records.firstOrNull { it.item.id == request.item.id && it.mediaSourceID == source.id })
    // the download page always shows the ring, since the whole card downloads; play shows it once a file exists.
    return if (downloadsFile || phase != DownloadPhase.None) phase else null
  }

  fun back() {
    if (model.filterPane) model.filterPane = false else onClose()
  }

  fun refresh() {
    val current = service ?: return
    if (model.refreshing) return
    model.refreshing = true
    scope.launch {
      try {
        // the playback info body is read off the main thread, as every network body must be on android.
        val fresh = withContext(Dispatchers.IO) { current.loadMediaSources(request.item, reload = true) }
        model.replace(fresh)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Exception) {
        // a failed refresh keeps the versions already on screen.
      } finally {
        model.refreshing = false
      }
    }
  }

  // back closes the filter pane first; the gesture previews closing the page only when back would close it.
  val backState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
  NavigationBackHandler(
    state = backState,
    isBackEnabled = active,
    onBackCancelled = {
      // a cancelled swipe settles the filters back in place.
      if (model.filterPane) {
        scope.launch {
          model.pane.animateTo(true)
          model.paneGesture = false
        }
      }
    },
    onBackCompleted = {
      // the previewed surface (the phone filter pane, or the page) is thrown off the edge, as a title page leaves.
      if (model.filterPane) model.paneBack?.commit() else backPreview.commit()
      back()
    },
  )
  LaunchedEffect(backState, backPreview) {
    backPreview.follow(snapshotFlow { backState.transitionState }) { !model.filterPane }
  }
  // with the filters open, the swipe seeks the move back toward the list. on a phone the list then
  // holds still while the pane takes a title page's back pose; the tablet column scrubs its shared axis.
  LaunchedEffect(backState, model) {
    combine(snapshotFlow { backState.transitionState }, snapshotFlow { model.pane.currentState }) { gesture, _ -> gesture }.collect { gesture ->
      // a seek that interrupts the pane's open move has nothing to move between, so it waits for the move to settle.
      val settled = model.pane.currentState && model.pane.targetState
      if (gesture is NavigationEventTransitionState.InProgress && model.filterPane && (model.paneGesture || settled)) {
        model.paneGesture = true
        model.pane.seekTo(gesture.latestEvent.progress.coerceIn(0f, 1f), targetState = false)
      }
    }
  }

  // the top of the list is what most people pick: look those streams up
  // and warm their first bytes while the list is read. filters change the
  // top, so they restart it. download pages skip it.
  LaunchedEffect(model, service) {
    val current = service ?: return@LaunchedEffect
    val prefetch = PlaybackPrefetch.shared ?: return@LaunchedEffect
    val preferences = container?.playbackPreferences ?: return@LaunchedEffect
    if (request.purpose != StreamRequest.Purpose.play) return@LaunchedEffect
    snapshotFlow { model.results.take(PlaybackPrefetchPolicy.streamCount).map { it.id } }
      .distinctUntilChanged()
      .collectLatest { top ->
        if (top.isEmpty() || !prefetch.allowed(preferences.prefetchPlayback.value)) return@collectLatest
        delay(PlaybackPrefetchPolicy.streamDwell)
        for (id in top) PlaybackPrefetch.prepare(request.item, sourceID = id, service = current)
      }
  }

  val density = LocalDensity.current.density
  val reduceMotion = NavigatorTheme.reduceMotion
  // the expo stream page's own back preview: the same pose as a pushed page, over the still title page.
  PredictiveBackPose(backPreview, reduceMotion, modifier) {
    StreamPage(
      request = request,
      model = model,
      artworkURL = { points ->
        container?.appModel?.artworkURL(request.artwork, points = points, scale = density) ?: request.fallbackArtworkURL
      },
      onBack = ::back,
      onRefresh = ::refresh,
      onChoose = { source -> onChoose(request, source) },
      onDownload = onDownload?.let { download -> { source -> download(request, source) } },
      downloadPhase = ::downloadPhase,
      active = active,
    )
  }
}

/**
 * The page's own state (`@State` in `StreamScreen.swift`): the versions,
 * seeded once from the request and replaced by Refresh, the quality
 * filters, the filter pane and Refresh's progress.
 */
@Stable
internal class StreamPageModel(
  selection: StreamSelection,
  filters: Set<String> = emptySet(),
  filterPane: Boolean = false,
  refreshing: Boolean = false,
) {
  var selection by mutableStateOf(selection)
    private set
  var filters by mutableStateOf(filters)
  var filterPane by mutableStateOf(filterPane)
  var refreshing by mutableStateOf(refreshing)

  /** The move between the list and the filters, seekable so the back gesture can scrub it. */
  val pane = SeekableTransitionState(filterPane)

  /** True while a back gesture seeks [pane] closed, so the phone pane leaves in its back pose. */
  var paneGesture by mutableStateOf(false)

  /** The phone filter pane's back preview while it shows; the tablet column has none. */
  var paneBack: PredictiveBackPreview? = null

  val results: List<JellyfinMediaSource> get() = StreamFilterRules.results(selection, filters)

  /** Takes Refresh's versions and drops filters they no longer offer. */
  fun replace(fresh: StreamSelection) {
    selection = fresh
    filters = StreamFilterRules.kept(filters, fresh)
  }
}

/** The page from plain values, so previews draw it without a server. */
@Composable
internal fun StreamPage(
  request: StreamRequest,
  model: StreamPageModel,
  artworkURL: (Float) -> String?,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  onChoose: (JellyfinMediaSource) -> Unit,
  modifier: Modifier = Modifier,
  onDownload: ((JellyfinMediaSource) -> Unit)? = null,
  downloadPhase: (JellyfinMediaSource) -> DownloadPhase? = { null },
  active: Boolean = true,
) {
  val metrics = rememberLayoutMetrics()
  val density = LocalDensity.current
  val direction = LocalLayoutDirection.current
  val safe = WindowInsets.safeDrawing.asPaddingValues()
  val insets = StreamInsets(
    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
    start = safe.calculateStartPadding(direction),
    end = safe.calculateEndPadding(direction),
  )

  // the logo's measured ink sizes the wordmark slots.
  val pipeline = ImagePipeline.shared
  val logoURL = request.logoURL
  var logo by remember(logoURL) { mutableStateOf(logoURL?.let { pipeline?.cachedWordmark(it) }) }
  LaunchedEffect(logoURL) {
    if (logo == null && logoURL != null) logo = pipeline?.wordmark(logoURL)
  }
  val page = remember(metrics, insets, density.fontScale, request.hasArtwork, logo) {
    StreamPageGeometry(metrics, insets, density.fontScale.toDouble(), request.hasArtwork, logo)
  }
  val artwork = artworkURL(max(page.window.width.value, page.artworkHeight.value * 16 / 9))
  val actions = StreamActions(
    onBack = onBack,
    onRefresh = onRefresh,
    onChoose = onChoose,
    onDownload = onDownload,
    downloadsFile = request.purpose == StreamRequest.Purpose.download,
    downloadPhase = downloadPhase,
  )

  Box(
    modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background)
      .semantics { isTraversalGroup = true }
      .testTag("stream-selector"),
  ) {
    if (page.fullBackdrop) FullBackdrop(url = artwork, identity = request.item.id, columns = page.columns != null)
    val columns = page.columns
    // the filter pane is a level below the list, so it moves along material's shared x axis instead of blinking in.
    LaunchedEffect(model.filterPane) {
      model.pane.animateTo(model.filterPane)
      model.paneGesture = false
    }
    if (columns != null) {
      TabletPage(request, model, page, columns, actions, active)
    } else {
      val paneMotion = FilterPaneMotion.rememberTransition()
      val reduceMotion = NavigatorTheme.reduceMotion
      val leaving = rememberLeavingPages()
      rememberTransition(model.pane, label = "filter pane").AnimatedContent(
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
          // a back gesture keeps the list still under the pane, which draws its own pose, as a title page pop does.
          if (!targetState && model.paneGesture) FilterPaneMotion.predictiveClose() else paneMotion(targetState)
        },
      ) { filters ->
        if (filters) {
          val paneBack = remember { PredictiveBackPreview(holdMillis = PredictiveBackMotion.pageHoldMillis) }
          leaving.attach(paneBack)
          DisposableEffect(paneBack) {
            model.paneBack = paneBack
            onDispose { if (model.paneBack === paneBack) model.paneBack = null }
          }
          PredictiveBackContent(paneBack, this.transition, reduceMotion) { PhoneFilterPane(request, model, page, onBack) }
        } else {
          PhonePage(request, model, page, artwork, actions, active)
        }
      }
      // a pane a gesture closed is thrown off the edge here, after it has gone.
      leaving.Overlay(reduceMotion)
    }
  }
}

/**
 * The move between the stream list and its filter pane: material's
 * shared x axis. Opening slides both 30dp toward the start while the list
 * fades out and the pane fades in after it; closing reverses it. The fade
 * goes through, so the two headers never draw over each other. Reduce
 * motion keeps the fade without the slide.
 */
internal object FilterPaneMotion {
  private const val millis = 300
  private const val fadeOutMillis = 90
  private val slideDistance = 30.dp

  /** The transform for a move to the pane ([opening]) or back to the list. */
  @Composable
  fun rememberTransition(): (opening: Boolean) -> ContentTransform {
    val reduceMotion = NavigatorTheme.reduceMotion
    val distance = with(LocalDensity.current) { slideDistance.roundToPx() }
    // the axis follows reading direction: forward is toward the end edge.
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    return remember(reduceMotion, distance, forward) {
      { opening -> transform(opening, reduceMotion, distance * forward) }
    }
  }

  private fun transform(opening: Boolean, reduceMotion: Boolean, distance: Int): ContentTransform {
    val fadeIn = fadeIn(tween(millis - fadeOutMillis, delayMillis = fadeOutMillis, easing = LinearOutSlowInEasing))
    val fadeOut = fadeOut(tween(fadeOutMillis, easing = FastOutLinearInEasing))
    if (reduceMotion) return fadeIn togetherWith fadeOut
    val slide = tween<IntOffset>(millis, easing = FastOutSlowInEasing)
    val toward = if (opening) distance else -distance
    return (fadeIn + slideInHorizontally(slide) { toward }) togetherWith (fadeOut + slideOutHorizontally(slide) { -toward })
  }

  /**
   * The phone pane's close under a back gesture. Nothing moves: the list
   * stays still and the pane draws its own back pose. The exit only keeps
   * the pane composed while its cancel or commit plays (see
   * [PredictiveBackMotion.pageHoldMillis]).
   */
  fun predictiveClose(): ContentTransform =
    (EnterTransition.None togetherWith PredictiveBackMotion.hold(PredictiveBackMotion.pageHoldMillis))
      // animatedcontent draws the incoming list on top by default, which hid the shrinking pane behind it.
      .apply { targetContentZIndex = -1f }
}

/** The page's callbacks, passed down together. */
private class StreamActions(
  val onBack: () -> Unit,
  val onRefresh: () -> Unit,
  val onChoose: (JellyfinMediaSource) -> Unit,
  val onDownload: ((JellyfinMediaSource) -> Unit)?,
  /** Download mode: a tap saves the file instead of playing it. */
  val downloadsFile: Boolean = false,
  /** Each version's saved file, or null to hide its ring. */
  val downloadPhase: (JellyfinMediaSource) -> DownloadPhase? = { null },
)

// MARK: geometry

/** The window insets the page pads by itself, since it lays out edge to edge. */
internal data class StreamInsets(val top: Dp, val bottom: Dp, val start: Dp, val end: Dp)

/** Sizes for one layout of the stream page (`StreamPageGeometry` in Swift). */
internal class StreamPageGeometry(metrics: LayoutMetrics, val insets: StreamInsets, val fontScale: Double, hasArtwork: Boolean, logo: WordmarkAnalysis?) {
  val window: DpSize = metrics.size
  private val safeWidth = max(1.0, (window.width - insets.start - insets.end).value.toDouble())
  private val height = window.height.value.toDouble()
  private val tablet = TitleLayout.isTablet(width = window.width.value.toDouble(), height = height)
  val column: StreamLayout.Column = StreamLayout.column(
    safeWidth = safeWidth,
    height = height,
    topInset = insets.top.value.toDouble(),
    hasArtwork = hasArtwork,
    fontScale = fontScale,
    tablet = tablet,
  )
  val toolbar: ArtworkToolbar get() = column.toolbar
  val columns: StreamLayout.TabletColumns? = StreamLayout.tabletColumns(
    safeWidth = safeWidth,
    availableHeight = height - column.toolbar.height - insets.bottom.value,
    fontScale = fontScale,
    tablet = tablet,
  )
  val fullBackdrop: Boolean = tablet && hasArtwork
  private val roomy = safeWidth >= 720
  val contentWidth: Dp = (columns?.rightWidth ?: column.contentWidth).dp
  val artworkHeight: Dp = column.artworkHeight.dp
  val sidePadding: Dp = insets.start + column.sidePadding.dp
  val movieWordmark: DpSize = StreamLayout.movieWordmark(
    contentWidth = contentWidth.value.toDouble(),
    roomy = roomy,
    windowHeight = height,
    aspect = logo?.aspect,
    bounds = logo?.bounds,
  ).let { DpSize(it.width.dp, it.height.dp) }
  val tabletWordmark: DpSize = StreamLayout.movieWordmark(
    contentWidth = columns?.leftWidth ?: contentWidth.value.toDouble(),
    roomy = true,
    windowHeight = height,
    aspect = logo?.aspect,
    bounds = logo?.bounds,
  ).let { DpSize(it.width.dp, it.height.dp) }
  val compact: TitleLayout.CompactWordmark = TitleLayout.compactWordmark(
    safeWidth = safeWidth,
    gutter = column.gutter,
    roomy = roomy,
    aspect = logo?.aspect,
    bounds = logo?.bounds,
    leadingTablet = false,
  )
}

/**
 * The scroll position and the large title's frame in the list's first row,
 * so the header surface and the compact title follow the scroll. Every
 * scroll read happens in a draw lambda or behind `derivedStateOf`.
 */
@Stable
private class StreamHeaderState(val list: LazyListState) {
  private var row: LayoutCoordinates? = null
  private var title: LayoutCoordinates? = null
  var titleTop by mutableFloatStateOf(0f)
    private set
  var titleHeight by mutableFloatStateOf(0f)
    private set

  /** How far the first row has scrolled, in dp. Past it, the header is fully collapsed. */
  fun scrolled(density: Float): Double =
    if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset / density.toDouble() else 100_000.0

  fun placeRow(coordinates: LayoutCoordinates, density: Float) {
    row = coordinates
    measure(density)
  }

  fun placeTitle(coordinates: LayoutCoordinates, density: Float) {
    title = coordinates
    measure(density)
  }

  private fun measure(density: Float) {
    val row = row?.takeIf { it.isAttached } ?: return
    val title = title?.takeIf { it.isAttached } ?: return
    titleTop = row.localPositionOf(title, Offset.Zero).y / density
    titleHeight = title.size.height / density
  }

  fun progress(toolbarHeight: Double, density: Float): ArtworkToolbar.Progress =
    ArtworkToolbar.progress(
      scrollY = scrolled(density),
      titleTop = titleTop.toDouble(),
      titleHeight = titleHeight.toDouble(),
      toolbarHeight = toolbarHeight,
    )
}

// MARK: phone

@Composable
private fun PhonePage(
  request: StreamRequest,
  model: StreamPageModel,
  page: StreamPageGeometry,
  artwork: String?,
  actions: StreamActions,
  active: Boolean,
) {
  val density = LocalDensity.current.density
  // a new list each time the filter pane closes, so the page starts at its top, as swift resets the header.
  val list = rememberLazyListState()
  val header = remember(list) { StreamHeaderState(list) }
  val progress = remember(header, page) { derivedStateOf { header.progress(page.toolbar.height, density) } }
  val collapsed by remember(progress) { derivedStateOf { progress.value.surface > 0.5 } }
  val results = model.results
  val findingStreams = model.refreshing && results.isEmpty() && model.filters.isEmpty()
  val showsArtwork = request.hasArtwork && !page.fullBackdrop
  val overscroll = rememberElasticOverscroll(
    artworkHeight = if (showsArtwork) page.artworkHeight else 0.dp,
    enabled = active && !model.filterPane,
    translateContainer = !showsArtwork,
  )
  val itemOverscroll = if (showsArtwork) overscroll else null
  // the header blurs only the list under it, never itself.
  val headerBlur = rememberBlurTarget()
  // the list under back and the stream controls, for their liquid glass.
  val controlGlass = if (rememberUsesLiquidGlass()) rememberGlassBackdrop(NavigatorTheme.palette.background) else null

  Box(Modifier.fillMaxSize()) {
    LazyColumn(
      state = list,
      overscrollEffect = overscroll,
      modifier = Modifier
        .fillMaxSize()
        .blurTarget(headerBlur)
        .then(if (controlGlass != null) Modifier.layerBackdrop(controlGlass) else Modifier)
        .testTag("stream-results"),
      contentPadding = PaddingValues(bottom = page.insets.bottom + 20.dp),
    ) {
      item(key = "header", contentType = "header") {
        PhoneHeader(request, page, header, artwork, showsArtwork = showsArtwork, overscroll = itemOverscroll) { progress.value.title }
      }
      if (!request.isMovie) {
        item(key = "identity", contentType = "identity") {
          EpisodeIdentity(
            request = request,
            modifier = Modifier
              .elasticContent(itemOverscroll)
              .padding(horizontal = page.sidePadding)
              .padding(bottom = Spacing.xl),
          )
        }
      }
      item(key = "heading", contentType = "heading") {
        ListHeading(
          request = request,
          selection = model.selection,
          findingStreams = findingStreams,
          active = active,
          modifier = Modifier
            .elasticContent(itemOverscroll)
            .padding(horizontal = page.sidePadding)
            .padding(vertical = Spacing.s),
        )
      }
      streamResults(results, model, page.sidePadding, actions, findingStreams = findingStreams, overscroll = itemOverscroll)
    }
    CompositionLocalProvider(LocalControlGlass provides controlGlass) {
    StreamToolbar(
      request = request,
      page = page,
      progress = { progress.value },
      filterPane = false,
      onBack = actions.onBack,
      controls = {
        StreamControlGroup(
          refreshing = model.refreshing,
          filterCount = model.filters.size,
          collapsed = collapsed,
          onRefresh = actions.onRefresh,
          onOpenFilters = { model.filterPane = true },
          blur = headerBlur,
        )
      },
      controlsWidth = StreamControlGroup.width(model.filters.size),
      blur = headerBlur,
    )
    }
  }
}

/** The cards, or the empty state, keyed by version id so filtering keeps each card's state. */
private fun androidx.compose.foundation.lazy.LazyListScope.streamResults(
  results: List<JellyfinMediaSource>,
  model: StreamPageModel,
  horizontal: Dp,
  actions: StreamActions,
  findingStreams: Boolean = false,
  overscroll: ElasticOverscrollEffect? = null,
) {
  if (results.isEmpty()) {
    if (!findingStreams) {
      item(key = "empty", contentType = "empty") {
        EmptyResults(
          filtered = model.filters.isNotEmpty(),
          onClear = { model.filters = emptySet() },
          modifier = Modifier
            .elasticContent(overscroll)
            .padding(horizontal = horizontal),
        )
      }
    }
    return
  }
  items(results, key = { it.id }, contentType = { "stream" }) { source ->
    StreamCard(
      source = source,
      onSelect = { actions.onChoose(source) },
      onDownload = actions.onDownload?.let { download -> { download(source) } },
      downloadsFile = actions.downloadsFile,
      downloadPhase = actions.downloadPhase(source),
      modifier = Modifier
        .elasticContent(overscroll)
        .padding(horizontal = horizontal)
        .padding(bottom = Spacing.m),
    )
  }
}

/**
 * The phone header: the artwork behind the identity, which fades as the
 * compact title takes over. The movie shows its wordmark; an episode its
 * code, title and show name.
 */
@Composable
private fun PhoneHeader(
  request: StreamRequest,
  page: StreamPageGeometry,
  header: StreamHeaderState,
  artwork: String?,
  showsArtwork: Boolean,
  overscroll: ElasticOverscrollEffect? = null,
  titleProgress: () -> Double,
) {
  val density = LocalDensity.current.density
  val hidden by remember { derivedStateOf { titleProgress() >= 0.5 } }
  Box(
    Modifier
      .fillMaxWidth()
      .heightIn(min = page.artworkHeight)
      .onPlaced { header.placeRow(it, density) },
    contentAlignment = Alignment.BottomStart,
  ) {
    if (showsArtwork) {
      StreamArtworkStage(
        header = header,
        url = artwork,
        identity = request.item.id,
        modifier = Modifier
          .matchParentSize()
          .elasticBackdrop(overscroll),
      )
    }
    Box(
      Modifier
        .fillMaxWidth()
        .padding(horizontal = page.sidePadding)
        .padding(top = page.toolbar.height.dp + Spacing.m, bottom = if (request.isMovie) Spacing.xxl else Spacing.l)
        .onPlaced { header.placeTitle(it, density) }
        .graphicsLayer {
          alpha = 1f - titleProgress().toFloat()
          translationY = overscroll?.offsetYPx ?: 0f
        }
        .then(if (hidden) Modifier.clearAndSetSemantics { } else Modifier)
        .testTag("stream-selector-title"),
      // the wordmark slot is narrower than the row; centered, as swift's frame(maxWidth: .infinity).
      // it once filled the row instead, which stretched the slot's box and drew the logo from the leading edge.
      contentAlignment = Alignment.BottomCenter,
    ) {
      if (request.isMovie) {
        TitleWordmark(
          url = request.logoURL,
          title = request.title,
          slot = page.movieWordmark,
          plainTitle = request.plainTitle,
          alignment = Alignment.BottomCenter,
          canvasWidth = page.contentWidth,
          fallbackRole = TypeRole.detailWordmarkFallback,
          fallbackColor = NavigatorTheme.palette.foreground,
        )
      } else {
        EpisodeTitle(request)
      }
    }
  }
}

@Composable
private fun EpisodeTitle(request: StreamRequest) {
  val palette = NavigatorTheme.palette
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
    request.episodeCode?.let { Text(it, style = TypeRole.metadata.face(NavigatorFace.semibold).style, color = palette.mutedForeground) }
    Text(
      request.episodeTitle ?: request.title,
      modifier = Modifier.semantics { heading() },
      style = TypeRole.largeTitle.style,
      color = palette.foreground,
    )
    if (request.episodeTitle != null) Text(request.title, style = TypeRole.body.style, color = palette.mutedForeground)
  }
}

/** An episode's facts and synopsis under its title ("About the show" when the synopsis is the show's). */
@Composable
private fun EpisodeIdentity(request: StreamRequest, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
    TitleFacts(badges = request.facts, centered = false)
    if (request.synopsisIsShow) {
      Text(stringResource(R.string.streams_about_show), style = TypeRole.caption.style, color = NavigatorTheme.palette.mutedForeground)
    }
    request.synopsis?.takeIf { it.isNotEmpty() }?.let { Synopsis(it, Modifier.testTag("stream-overview")) }
  }
}

/** The phone filter pane: the header stays collapsed with "Filters" as its title. */
@Composable
private fun PhoneFilterPane(request: StreamRequest, model: StreamPageModel, page: StreamPageGeometry, onBack: () -> Unit) {
  val top = page.toolbar.height.dp + Spacing.m
  val bottom = page.insets.bottom + Spacing.xxl
  val headerBlur = rememberBlurTarget()
  val scroll = rememberScrollState()
  // the title always shows; the scroll edge (and its divider) only once the filters scroll under it.
  val progress by remember(scroll) { derivedStateOf { ArtworkToolbar.Progress(if (scroll.value > 0) 1.0 else 0.0, 1.0) } }
  // opaque, so the list under it never shows through while the back gesture shrinks the pane.
  Box(Modifier.fillMaxSize().background(NavigatorTheme.palette.background)) {
    StreamFilterPane(
      groups = model.selection.filterGroups,
      selected = model.filters,
      onSelectedChange = { model.filters = it },
      resultCount = model.results.size,
      contentWidth = page.contentWidth,
      showsHeading = false,
      onApply = { model.filterPane = false },
      minHeight = page.window.height - top - bottom,
      modifier = Modifier
        .blurTarget(headerBlur)
        .verticalScroll(scroll)
        .padding(top = top, bottom = bottom)
        .padding(horizontal = page.sidePadding),
    )
    StreamToolbar(
      request = request,
      page = page,
      progress = { progress },
      filterPane = true,
      onBack = onBack,
      blur = headerBlur,
    )
  }
}

// MARK: tablet

/** The identity column beside the results over the full backdrop. Back sits over the identity. */
@Composable
private fun TabletPage(
  request: StreamRequest,
  model: StreamPageModel,
  page: StreamPageGeometry,
  columns: StreamLayout.TabletColumns,
  actions: StreamActions,
  active: Boolean,
) {
  val trailing = page.insets.end + columns.inset.dp
  val results = model.results
  val findingStreams = model.refreshing && results.isEmpty() && model.filters.isEmpty()
  Box(Modifier.fillMaxSize()) {
    Row(
      Modifier
        .fillMaxSize()
        .padding(start = page.insets.start + columns.inset.dp),
    ) {
      TabletIdentity(request, page, Modifier.width(columns.leftWidth.dp))
      Spacer(Modifier.width(columns.gap.dp))
      val transition = FilterPaneMotion.rememberTransition()
      rememberTransition(model.pane, label = "filter pane").AnimatedContent(
        modifier = Modifier.fillMaxHeight(),
        transitionSpec = { transition(targetState) },
      ) { filterPane ->
        if (filterPane) {
          val top = page.insets.top + Spacing.s + Spacing.s
          val bottom = page.insets.bottom + Spacing.xl
          StreamFilterPane(
            groups = model.selection.filterGroups,
            selected = model.filters,
            onSelectedChange = { model.filters = it },
            resultCount = results.size,
            contentWidth = page.contentWidth,
            showsHeading = true,
            onApply = { model.filterPane = false },
            minHeight = page.window.height - top - bottom,
            modifier = Modifier
              .width(columns.rightWidth.dp + trailing)
              .verticalScroll(rememberScrollState())
              .padding(top = top, bottom = bottom, end = trailing),
          )
        } else {
          LazyColumn(
            modifier = Modifier
              .width(columns.rightWidth.dp + trailing)
              .fillMaxHeight()
              .testTag("stream-tablet-results"),
            contentPadding = PaddingValues(top = page.insets.top + Spacing.s, bottom = page.insets.bottom + 20.dp, end = trailing),
          ) {
            item(key = "heading", contentType = "heading") {
              Row(
                Modifier
                  .fillMaxWidth()
                  // the 40dp control sits 4dp inside its 48dp row, so this leaves 12dp over the first card.
                  .padding(bottom = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
              ) {
                ListHeading(
                  request = request,
                  selection = model.selection,
                  findingStreams = findingStreams,
                  active = active,
                  modifier = Modifier.weight(1f),
                )
                StreamControlGroup(
                  refreshing = model.refreshing,
                  filterCount = model.filters.size,
                  collapsed = true,
                  onRefresh = actions.onRefresh,
                  onOpenFilters = { model.filterPane = true },
                )
              }
            }
            streamResults(results, model, 0.dp, actions, findingStreams = findingStreams)
          }
        }
      }
    }
    StreamToolbar(request = request, page = page, progress = { ArtworkToolbar.Progress(0.0, 0.0) }, filterPane = model.filterPane, onBack = actions.onBack)
  }
}

/** The wordmark, episode, facts and as much synopsis as fits. */
@Composable
private fun TabletIdentity(request: StreamRequest, page: StreamPageGeometry, modifier: Modifier = Modifier) {
  val palette = NavigatorTheme.palette
  val density = LocalDensity.current
  var titleHeight by remember { mutableStateOf<Double?>(null) }
  val scale = max(1.0, page.fontScale)
  val lines = StreamLayout.tabletSynopsisLines(
    availableHeight = (page.window.height - page.toolbar.height.dp - page.insets.bottom - Spacing.xxl).value.toDouble(),
    titleHeight = titleHeight ?: (page.tabletWordmark.height.value + (if (request.isMovie) 56 else 160) * scale),
    fontScale = page.fontScale,
    movie = request.isMovie,
    showsFallbackLabel = request.synopsisIsShow,
  )
  Column(
    modifier
      .fillMaxHeight()
      .padding(top = page.toolbar.height.dp, bottom = page.insets.bottom + Spacing.xxl)
      .semantics { isTraversalGroup = true }
      .testTag("stream-tablet-identity"),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(Spacing.l, Alignment.CenterVertically),
  ) {
    Column(
      Modifier.onSizeChanged { titleHeight = it.height / density.density.toDouble() },
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(TitleLayout.identityGap(roomy = true).dp),
    ) {
      TitleWordmark(
        url = request.logoURL,
        title = request.title,
        slot = page.tabletWordmark,
        plainTitle = request.plainTitle,
        alignment = Alignment.Center,
        canvasWidth = identityCanvasWidth(page),
        fallbackRole = TypeRole.detailWordmarkFallback,
        fallbackColor = palette.foreground,
        modifier = Modifier.testTag("stream-selector-title"),
      )
      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        if (!request.isMovie && (request.episodeCode != null || request.episodeTitle != null)) {
          Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            request.episodeCode?.let { Text(it, style = TypeRole.metadata.face(NavigatorFace.semibold).style, color = palette.foreground) }
            request.episodeTitle?.let {
              Text(
                it,
                modifier = Modifier.semantics { heading() },
                style = TypeRole.streamEpisodeTitle.style,
                color = palette.foreground,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
        TitleFacts(badges = request.facts, centered = true)
      }
    }
    if (request.synopsisIsShow && lines > 0) {
      Text(stringResource(R.string.streams_about_show), style = TypeRole.caption.style, color = palette.mutedForeground)
    }
    val synopsis = request.synopsis
    if (!synopsis.isNullOrEmpty() && lines > 0) {
      Text(
        synopsis,
        // talkback reads the whole synopsis even when the column cuts it short.
        modifier = Modifier.semantics { contentDescription = synopsis },
        style = TypeRole.synopsis.style,
        color = palette.foreground,
        textAlign = TextAlign.Center,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

private fun identityCanvasWidth(page: StreamPageGeometry): Dp = page.columns?.leftWidth?.dp ?: page.contentWidth

// MARK: shared parts

/** The server heading, the request's own heading and note, or the shimmering finding-streams status while refreshing an empty list. */
@Composable
private fun ListHeading(
  request: StreamRequest,
  selection: StreamSelection,
  modifier: Modifier = Modifier,
  findingStreams: Boolean = false,
  active: Boolean = true,
) {
  val palette = NavigatorTheme.palette
  if (findingStreams) {
    // wraps tightly around the label so the shimmer band tracks only the text width.
    Box(modifier.fillMaxWidth()) {
      ShimmerText(
        text = stringResource(R.string.streams_finding_ellipsis),
        role = TypeRole.bodyMedium.face(NavigatorFace.bold),
        color = palette.mutedForeground,
        highlight = palette.foreground,
        active = active,
      )
    }
    return
  }
  val text = request.heading
    ?: if (request.purpose == StreamRequest.Purpose.download) stringResource(R.string.streams_download_from, selection.serverName) else selection.serverName
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
    Text(
      text,
      modifier = Modifier.semantics { heading() },
      style = TypeRole.bodyMedium.face(NavigatorFace.bold).style,
      color = palette.foreground,
    )
    request.note?.let { Text(it, style = TypeRole.caption.style, color = palette.mutedForeground) }
  }
}

/** No versions, or none that match the filters, with Clear filters for the second. */
@Composable
private fun EmptyResults(filtered: Boolean, onClear: () -> Unit, modifier: Modifier = Modifier) {
  val palette = NavigatorTheme.palette
  Column(
    modifier
      .fillMaxWidth()
      .padding(top = Spacing.xxxl, bottom = Spacing.xxl),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    LucideIcon(Lucide.searchX, size = 30.dp, tint = palette.mutedForeground)
    Text(
      stringResource(if (filtered) R.string.streams_none_matching else R.string.streams_none_found),
      style = TypeRole.headline.face(NavigatorFace.semibold).style,
      color = palette.foreground,
      textAlign = TextAlign.Center,
    )
    Text(
      stringResource(if (filtered) R.string.streams_none_matching_detail else R.string.streams_none_found_detail),
      style = TypeRole.caption.style,
      color = palette.mutedForeground,
      textAlign = TextAlign.Center,
    )
    if (filtered) {
      PillButton(onClick = onClear, kind = PillKind.secondary, haptic = HapticFeedback.selection, modifier = Modifier.testTag("stream-empty-clear")) {
        Text(stringResource(R.string.streams_clear_filters), style = TypeRole.notice.face(NavigatorFace.semibold).style)
      }
    }
  }
}

// MARK: artwork

/**
 * The phone header artwork. Scrolling up moves it slower than the page,
 * under the fixed fade (none under reduce motion); a pull past the top
 * scales it from its top edge through [ElasticOverscrollEffect]. Both themes
 * fade it into the page under the large title. Dark mode darkens the top
 * behind the status bar and Back; light mode lays a lighter wash over it
 * instead, so the dark status bar icons never sit on a dark band.
 */
@Composable
private fun StreamArtworkStage(header: StreamHeaderState, url: String?, identity: String, modifier: Modifier = Modifier) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val density = LocalDensity.current.density
  // the offset is read while drawing, so scrolling never recomposes the artwork.
  val parallax = remember(header, reduceMotion, density) {
    if (reduceMotion) null else ArtworkParallax { Motion.backdropParallaxOffset((header.scrolled(density) * density).toFloat().coerceAtMost(4_000f)) }
  }
  val dark = palette.isDark
  val background = palette.background
  ProgressiveArtwork(
    url = url,
    quality = ArtworkQuality.full,
    identity = identity,
    parallax = parallax,
    modifier = modifier
      .clearAndSetSemantics { }
      .drawWithCache {
        val brush = if (dark) {
          Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0xA6 / 255f),
            0.12f to Color.Black.copy(alpha = 0x70 / 255f),
            0.46f to Color.Transparent,
            0.88f to background,
            1f to background,
          )
        } else {
          Brush.verticalGradient(
            0f to background.copy(alpha = 0.38f),
            0.12f to background.copy(alpha = 0.24f),
            0.46f to background.copy(alpha = 0.16f),
            0.88f to background,
            1f to background,
          )
        }
        onDrawWithContent {
          drawContent()
          drawRect(brush)
        }
      },
  )
}

/** The tablet backdrop behind both columns, under a scrim that darkens (or lightens) toward the results. */
@Composable
private fun FullBackdrop(url: String?, identity: String, columns: Boolean) {
  val dark = NavigatorTheme.palette.isDark
  ProgressiveArtwork(
    url = url,
    quality = ArtworkQuality.full,
    identity = identity,
    modifier = Modifier
      .fillMaxSize()
      .clearAndSetSemantics { }
      .testTag("stream-ipad-backdrop")
      .drawWithCache {
        val ink = if (dark) Color.Black else Color.White
        val stops = if (dark) listOf(0xA8, 0xC4, 0xC4) else listOf(0xD2, 0xD9, 0xD9)
        val colors = arrayOf(0f to ink.copy(alpha = stops[0] / 255f), 0.35f to ink.copy(alpha = stops[1] / 255f), 1f to ink.copy(alpha = stops[2] / 255f))
        val brush = if (columns) Brush.horizontalGradient(*colors) else Brush.verticalGradient(*colors)
        onDrawWithContent {
          drawContent()
          drawRect(brush)
        }
      },
  )
}

// MARK: toolbar

/**
 * Back, the header surface and the compact title. The filter pane keeps
 * the header collapsed with "Filters" as its title. On a phone [controls]
 * (Refresh and Filters) ride at the trailing edge, across from Back, where
 * they stay in reach as the page scrolls.
 */
@Composable
private fun StreamToolbar(
  request: StreamRequest,
  page: StreamPageGeometry,
  progress: () -> ArtworkToolbar.Progress,
  filterPane: Boolean,
  onBack: () -> Unit,
  controls: (@Composable () -> Unit)? = null,
  controlsWidth: Double = 0.0,
  blur: BlurTarget? = null,
) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val toolbar = page.toolbar
  val phone = page.columns == null
  val collapsed by remember(progress) { derivedStateOf { progress().surface > 0.5 } }
  val titleShown by remember(progress) { derivedStateOf { progress().title >= 0.5 } }
  val lift = with(LocalDensity.current) { 4.dp.toPx() }
  // a movie's collapsed title is its logo; it leads after back, as a show's text title does.
  val movieLogo = request.isMovie && !filterPane
  val surface = if (page.fullBackdrop) {
    if (palette.isDark) Color(0xFF0A0A0A).copy(alpha = 0xE0 / 255f) else Color.White.copy(alpha = 0xF0 / 255f)
  } else {
    palette.background
  }
  val backInset = (toolbar.backGutter.dp - (ControlMetrics.minHeight - ControlMetrics.compactHeight) / 2).coerceAtLeast(0.dp)
  Box(
    Modifier
      .fillMaxWidth()
      .height(toolbar.height.dp),
  ) {
    if (phone) {
      // the scroll edge blur fades in as the list scrolls under the header.
      HeaderSurface(
        modifier = Modifier.fillMaxSize(),
        progress = { progress().surface.toFloat() },
        color = surface,
        fade = toolbar.paddingBottom.dp,
        target = blur,
        edge = HeaderEdge.hard,
      )
    }
    Row(
      Modifier
        .fillMaxWidth()
        .padding(start = page.insets.start + backInset, end = page.insets.end + page.column.gutter.dp, top = toolbar.paddingTop.dp),
      horizontalArrangement = Arrangement.spacedBy(Spacing.m),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      BackControl(
        onBack = onBack,
        collapsed = collapsed || filterPane,
        contentDescription = stringResource(if (filterPane) R.string.streams_back_to_streams else R.string.streams_back_to_title),
        testTag = "stream-selector-close",
        blur = blur,
      )
      if (phone) {
        val titleModifier = Modifier
          .weight(1f)
          .graphicsLayer {
            val shown = progress().title.toFloat()
            alpha = shown
            translationY = if (reduceMotion || filterPane) 0f else lift * (1f - shown)
          }
          .then(if (titleShown) Modifier else Modifier.clearAndSetSemantics { })
        if (movieLogo) {
          val leading = page.insets.start + backInset + ControlMetrics.minHeight + Spacing.m
          // the row's spacing falls on both sides of the controls, so the logo keeps 24dp from them.
          val trailing = page.insets.end + page.column.gutter.dp + if (controls == null) 0.dp else controlsWidth.dp + Spacing.m * 2
          val width = min(page.compact.width, (page.window.width - leading - trailing).value.toDouble()).coerceAtLeast(1.0)
          Box(titleModifier) {
            TitleWordmark(
              url = request.logoURL,
              title = request.title,
              slot = DpSize(width.dp, page.compact.height.dp),
              plainTitle = request.plainTitle,
              alignment = Alignment.CenterStart,
              fallbackRole = TypeRole.bodyMedium.face(NavigatorFace.semibold),
              fallbackColor = palette.foreground,
            )
          }
        } else {
          Column(titleModifier) {
            Text(
              if (filterPane) stringResource(R.string.streams_filters) else request.episodeTitle ?: request.title,
              modifier = Modifier.semantics { heading() },
              style = TypeRole.headline.face(NavigatorFace.semibold).style,
              color = palette.foreground,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            val subtitle = if (filterPane) null else if (request.episodeTitle != null) request.title else request.episodeCode
            subtitle?.let { Text(it, style = TypeRole.caption.style, color = palette.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis) }
          }
        }
      } else {
        Spacer(Modifier.weight(1f))
      }
      controls?.invoke()
    }
  }
}

/**
 * Refresh and Filters in one compact capsule (`StreamControlGroup` in
 * Swift). Over the artwork it uses Back's static translucent tint; once the
 * header collapses it turns to Back's solid fill. Each half has a 48dp row
 * and lights its own half of the capsule while pressed. With filters on,
 * the count follows the Filters icon.
 */
@Composable
private fun StreamControlGroup(
  refreshing: Boolean,
  filterCount: Int,
  collapsed: Boolean,
  onRefresh: () -> Unit,
  onOpenFilters: () -> Unit,
  blur: BlurTarget? = null,
) {
  val palette = NavigatorTheme.palette
  val fill by animateColorAsState(controlFill(collapsed, glass = blur != null && blurAvailable), Motion.select(), label = "controls fill")
  val tint by animateColorAsState(if (collapsed) palette.foreground else Color.White, Motion.select(), label = "controls tint")
  // over artwork the glass takes back's full dark veil, so the white glyphs keep their contrast.
  val veil by animateColorAsState(if (collapsed) controlFill(collapsed = true, glass = true) else FixedPalette.detailControlTint, Motion.select(), label = "controls veil")
  Box(Modifier.height(ControlMetrics.minHeight).testTag("stream-controls"), contentAlignment = Alignment.Center) {
  // a new capsule when liquid glass turns on or off: haze swapped into a live chain hangs.
  key(rememberUsesLiquidGlass()) {
  // the visible capsule is 40dp tall; each half keeps the full 48dp row as its touch target.
  Box(
    Modifier
      .matchParentSize()
      .padding(vertical = (ControlMetrics.minHeight - ControlMetrics.compactHeight) / 2)
      .controlGlass(CircleShape, blur, fill, veil = veil),
  )
  }
  Row(
    Modifier.padding(horizontal = StreamControlGroup.inset.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    ControlSegment(
      label = stringResource(if (refreshing) R.string.streams_finding else R.string.streams_refresh),
      enabled = !refreshing,
      tint = tint,
      selected = false,
      leading = true,
      onClick = onRefresh,
      modifier = Modifier.testTag("stream-refresh"),
    ) {
      RefreshGlyph(spinning = refreshing, tint = tint)
    }
    ControlSegment(
      label = if (filterCount > 0) stringResource(R.string.streams_filters_selected, filterCount) else stringResource(R.string.streams_filters),
      enabled = true,
      tint = tint,
      selected = filterCount > 0,
      leading = false,
      onClick = onOpenFilters,
      modifier = Modifier.testTag("stream-quality-filter"),
    ) {
      Row(
        Modifier.padding(end = if (filterCount > 0) Spacing.xs else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        LucideIcon(Lucide.slidersHorizontal, size = 18.dp, tint = tint)
        if (filterCount > 0) {
          Text("$filterCount", style = TypeRole.control.style.copy(fontFeatureSettings = "tnum"), color = tint)
        }
      }
    }
  }
  }
}

private object StreamControlGroup {
  const val segment = 44.0
  const val inset = 2.0

  /** About how wide the capsule is, to keep the compact logo clear of it. */
  fun width(filterCount: Int): Double = 2 * inset + 2 * segment + if (filterCount > 0) 18 else 0
}

/**
 * One half of the control capsule: a 48dp tall touch target. A press
 * lights this half of the 40dp capsule: rounded with the capsule's own
 * radius on the outer end, straight at the divider.
 *
 * The highlight is a filled shape, not a clipped ripple: android's ripple
 * ignores clips that are not a plain rect or an even round rect, so a
 * ripple under a one-sided rounded clip showed as a hard rectangle past
 * the capsule's curve.
 */
@Composable
private fun ControlSegment(
  label: String,
  enabled: Boolean,
  tint: Color,
  selected: Boolean,
  leading: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit,
) {
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  // the ripple also drew keyboard focus; the ring now traces the same half instead.
  val focused by interaction.collectIsFocusedAsState()
  val ring = NavigatorTheme.palette.ring
  // the press layer fades in fast and out a little slower, as the solid buttons press.
  val highlight by animateFloatAsState(
    if (pressed) 1f else 0f,
    if (pressed) Motion.buttonPressIn() else Motion.buttonPressOut(),
    label = "segment press",
  )
  Box(
    modifier
      .height(ControlMetrics.minHeight)
      .widthIn(min = StreamControlGroup.segment.dp)
      .drawBehind {
        if (highlight <= 0f && !focused) return@drawBehind
        val visible = ControlMetrics.compactHeight.toPx()
        val inset = StreamControlGroup.inset.dp.toPx()
        val radius = CornerRadius(visible / 2)
        val top = (size.height - visible) / 2
        // the leading half's outer end is on the left, except in rtl, where the row mirrors.
        val outerLeft = leading == (layoutDirection == LayoutDirection.Ltr)
        // the half reaches past the 2dp group inset to the capsule's own edge, so its curve matches the capsule.
        val shape = if (outerLeft) {
          RoundRect(-inset, top, size.width, top + visible, topLeftCornerRadius = radius, bottomLeftCornerRadius = radius)
        } else {
          RoundRect(0f, top, size.width + inset, top + visible, topRightCornerRadius = radius, bottomRightCornerRadius = radius)
        }
        val path = Path().apply { addRoundRect(shape) }
        if (highlight > 0f) drawPath(path, tint.copy(alpha = pressedLayerAlpha * highlight))
        if (focused) drawPath(path, ring, style = Stroke(2.dp.toPx()))
      }
      .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button) {
        haptics.play(HapticFeedback.selection)
        onClick()
      }
      .semantics {
        contentDescription = label
        this.selected = selected
      },
    contentAlignment = Alignment.Center,
  ) {
    content()
  }
}

/** The pressed layer's strength: material's pressed state layer, which Back's ripple also uses. */
private const val pressedLayerAlpha = 0.1f

/**
 * The Refresh arrows turn while streams load, instead of giving way to a
 * spinner, so the control keeps its shape. A turn takes 0.8 seconds on a
 * linear clock. When the load ends, the arrows finish the turn they are on
 * and stop upright, so even a fast refresh shows one full turn. Under
 * reduce motion the arrows dim instead.
 */
@Composable
private fun RefreshGlyph(spinning: Boolean, tint: Color) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val rotation = remember { Animatable(0f) }
  LaunchedEffect(spinning, reduceMotion) {
    if (reduceMotion) {
      rotation.snapTo(0f)
      return@LaunchedEffect
    }
    if (spinning) {
      while (true) {
        val left = 1f - rotation.value / 360f
        rotation.animateTo(360f, tween((turnMillis * left).toInt().coerceAtLeast(1), easing = LinearEasing))
        rotation.snapTo(0f)
      }
    } else if (rotation.value > 0f) {
      val left = 1f - rotation.value / 360f
      rotation.animateTo(360f, tween((turnMillis * left).toInt().coerceAtLeast(1), easing = LinearEasing))
      rotation.snapTo(0f)
    }
  }
  LucideIcon(
    Lucide.refreshCw,
    size = 18.dp,
    tint = tint,
    modifier = Modifier
      .graphicsLayer { rotationZ = rotation.value }
      .alpha(if (reduceMotion && spinning) 0.45f else 1f),
  )
}

private const val turnMillis = 800f

// MARK: previews

private val previewMovie = MediaItem(id = "movie", kind = MediaKind.movie, name = "Dune: Part Two", year = 2024)
private val previewEpisode = MediaItem(
  id = "episode",
  kind = MediaKind.episode,
  name = "The Rains of Castamere",
  seriesName = "Game of Thrones",
  seasonNumber = 3,
  episodeNumber = 9,
)

private fun previewRequest(item: MediaItem, sources: List<JellyfinMediaSource>, movie: Boolean): StreamRequest =
  StreamRequest(
    item = item,
    selection = StreamSelection(serverName = "Living room", sources = sources),
    title = if (movie) item.name else "Game of Thrones",
    isMovie = movie,
    episodeCode = if (movie) null else "S03E09",
    episodeTitle = if (movie) null else item.name,
    facts = listOf(TitleBadge.Release("Jun 2, 2013"), TitleBadge.Runtime("51m", "51 minutes"), TitleBadge.IMDb("9.9")),
    synopsis = "Robb presents himself to Walder Frey, and Jon proves himself to the wildlings.",
    synopsisIsShow = false,
    artwork = null,
    logoURL = null,
    plainTitle = null,
  )

private val previewSources = listOf(
  previewSource("a", stars = listOf(true, true, true, false), lightning = true),
  previewSource("b", resolution = "1080p", source = "WEB-DL", size = "6.1 GB", badges = listOf("SDR", "DD+"), tags = setOf("1080p", "webdl", "sdr", "ddp")),
)

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun StreamPageMoviePreview() {
  NavigatorTheme(darkTheme = true) {
    val request = previewRequest(previewMovie, previewSources, movie = true)
    StreamPage(request, StreamPageModel(request.selection), artworkURL = { null }, onBack = {}, onRefresh = {}, onChoose = {})
  }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun StreamPageEpisodePreview() {
  NavigatorTheme(darkTheme = false) {
    val request = previewRequest(previewEpisode, previewSources, movie = false)
    StreamPage(request, StreamPageModel(request.selection, filters = setOf("2160p")), artworkURL = { null }, onBack = {}, onRefresh = {}, onChoose = {})
  }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun StreamPageFiltersPreview() {
  NavigatorTheme(darkTheme = true) {
    val request = previewRequest(previewMovie, previewSources, movie = true)
    StreamPage(request, StreamPageModel(request.selection, filters = setOf("2160p"), filterPane = true), artworkURL = { null }, onBack = {}, onRefresh = {}, onChoose = {})
  }
}

@Preview(widthDp = 390, heightDp = 640)
@Composable
private fun StreamPageEmptyPreview() {
  NavigatorTheme(darkTheme = true) {
    val request = previewRequest(previewMovie, previewSources, movie = true)
    StreamPage(request, StreamPageModel(request.selection, filters = setOf("720p")), artworkURL = { null }, onBack = {}, onRefresh = {}, onChoose = {})
  }
}

@Preview(widthDp = 1180, heightDp = 820)
@Composable
private fun StreamPageTabletPreview() {
  NavigatorTheme(darkTheme = true) {
    val request = previewRequest(previewEpisode, previewSources, movie = false)
    StreamPage(request, StreamPageModel(request.selection), artworkURL = { null }, onBack = {}, onRefresh = {}, onChoose = {})
  }
}
