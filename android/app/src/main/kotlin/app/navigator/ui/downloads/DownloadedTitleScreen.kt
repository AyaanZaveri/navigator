package app.navigator.ui.downloads

import app.navigator.ui.components.backdrop.backdrops.layerBackdrop
import app.navigator.ui.components.rememberUsesLiquidGlass
import app.navigator.ui.components.rememberGlassBackdrop
import app.navigator.ui.components.LocalControlGlass
import androidx.compose.runtime.CompositionLocalProvider
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import app.navigator.ui.components.rememberCardSnapFling
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import app.navigator.core.ArtworkToolbar
import app.navigator.core.ArtworkURL
import app.navigator.core.CatalogEpisode
import app.navigator.core.DownloadArtwork
import app.navigator.core.DownloadManager
import app.navigator.core.DownloadRecord
import app.navigator.core.DownloadState
import app.navigator.core.EpisodeCardLayout
import app.navigator.core.HapticFeedback
import app.navigator.core.HeroPresentation
import app.navigator.core.Lucide
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.SeriesEpisode
import app.navigator.core.SeriesSeason
import app.navigator.core.TimeLeftLabel
import app.navigator.core.TitleFormat
import app.navigator.core.TitlePerson
import app.navigator.core.WordmarkAnalysis
import app.navigator.core.downloadAccount
import app.navigator.core.runCatchingCancellable
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.AnchoredMenu
import app.navigator.ui.components.MenuDrag
import app.navigator.ui.components.menuDragOnHold
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.ArtworkParallax
import app.navigator.ui.components.ArtworkQuality
import app.navigator.ui.components.BackControl
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.CardMenuDefaults
import app.navigator.ui.components.ElasticOverscrollEffect
import app.navigator.ui.components.HeaderEdge
import app.navigator.ui.components.HeaderSurface
import app.navigator.ui.components.ImagePipeline
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.MenuNote
import app.navigator.ui.components.MetadataFact
import app.navigator.ui.components.MetadataLine
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.PlainLogoTitle
import app.navigator.ui.components.PlayActionLabel
import app.navigator.ui.components.PlayProgress
import app.navigator.ui.components.ProgressiveArtwork
import app.navigator.ui.components.TitleWordmark
import app.navigator.ui.components.artworkURL
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.cardMenuButton
import app.navigator.ui.components.elasticBackdrop
import app.navigator.ui.components.elasticContent
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.components.rememberElasticOverscroll
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.navigation.LocalPageTransitioning
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics
import app.navigator.ui.title.CastRail
import app.navigator.ui.title.EpisodeCardArtwork
import app.navigator.ui.title.EpisodeFact
import app.navigator.ui.title.EpisodeFactsLine
import app.navigator.ui.title.SeasonMenu
import app.navigator.ui.title.Synopsis
import app.navigator.ui.title.TitleBadges
import app.navigator.ui.title.TitleCredits
import app.navigator.ui.title.TitleCreditsBlock
import app.navigator.ui.title.TitleFacts
import app.navigator.ui.title.TitleHeaderState
import app.navigator.ui.title.TitleModel
import app.navigator.ui.title.TitlePageGeometry
import app.navigator.ui.title.TitleState
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

// parity: downloads.offline-title
/**
 * A downloaded movie or show (`Route.DownloadedTitle`), laid out like its
 * title page, ported from `DownloadedTitleScreen.swift`: the backdrop and
 * logo, type and genres, the fact chips, Play, the synopsis and credits,
 * then the season menu over one rail. The rail holds only the saved
 * episodes. The art and episodes come from the files on the device; the
 * facts load as on the title page and come from its saved copy offline.
 */
@Composable
fun DownloadedTitleScreen(id: String) {
  val container = LocalAppContainer.current
  val router = LocalAppRouter.current
  val haptics = LocalHaptics.current
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val manager = rememberDownloadManager()
  val service by container.appModel.service.collectAsStateWithLifecycle()
  val records = manager.collectVisibleRecords(service?.downloadAccount)
  val live = remember(records, id) { DownloadTitle.title(id, records) }
  // once the last file goes, keep drawing it while the page pops, so it never goes blank mid-gesture.
  var lastTitle by remember { mutableStateOf(live) }
  if (live != null && live != lastTitle) lastTitle = live
  val title = live ?: lastTitle
  var errorMessage by remember { mutableStateOf<String?>(null) }
  var resuming by remember { mutableStateOf<Set<String>>(emptySet()) }

  // every file is gone, from here or from the shelf.
  val hadTitle = remember { mutableStateOf(false) }
  LaunchedEffect(live == null) {
    if (live != null) hadTitle.value = true else if (hadTitle.value) router.pop()
  }

  if (title == null || manager == null) {
    Box(Modifier.fillMaxSize().background(NavigatorTheme.palette.background))
    return
  }

  // the same load as the title page, which first draws its saved copy.
  val model: TitleModel = viewModel(key = "downloaded-title-$id") {
    TitleModel(summary = DownloadedTitle.summary(title), settings = appContainer.settingsStore)
  }
  val state by model.state.collectAsStateWithLifecycle()
  val revision by container.metadataSettings.titleRevision.collectAsStateWithLifecycle()
  val preferences by container.metadataSettings.preferences.collectAsStateWithLifecycle()
  val metadata = remember(revision, preferences) { container.metadataSettings.client }
  LaunchedEffect(service, metadata) { model.start(service, metadata) }
  val downloads = rememberTitleDownloadState(id)
  val density = LocalDensity.current.density

  fun play(record: DownloadRecord) {
    val reason = DownloadPlayback.unavailableMessage(record, manager)
    if (reason != null) {
      errorMessage = context.getString(reason)
      return
    }
    haptics.play(HapticFeedback.impact)
    router.open(DownloadPlayback.route(record, manager))
  }

  fun perform(action: DownloadRingAction, record: DownloadRecord) {
    when (action) {
      DownloadRingAction.play -> play(record)
      DownloadRingAction.pause -> {
        haptics.play(HapticFeedback.selection)
        manager.pause(record.id)
      }
      DownloadRingAction.resume -> {
        if (record.id in resuming) return
        resuming = resuming + record.id
        haptics.play(HapticFeedback.selection)
        scope.launch {
          val failure = runCatchingCancellable { manager.resume(context, record, service) }.exceptionOrNull()
          resuming = resuming - record.id
          if (failure != null) errorMessage = downloadErrorMessage(failure, context.resources)
        }
      }
    }
  }

  DownloadedTitleContent(
    title = title,
    state = state,
    usesLibraryMetadata = preferences.usesLibraryMetadata,
    artwork = { recordID, kind -> manager.artworkURL(recordID, kind) },
    canResume = manager::canResume,
    resuming = resuming,
    castImageURL = { person, points -> container.appModel.artworkURL(person.image, points = points, scale = density) ?: person.publicImage },
    onBack = { router.pop() },
    onPlay = ::play,
    onAction = ::perform,
    onRemove = { removed -> removed.forEach { manager.remove(it.id) } },
    downloadPill = { modifier ->
      if (downloads != null) {
        TitleDownloadButton(
          item = title.lead.item,
          state = downloads,
          manager = manager,
          service = service,
          seriesID = title.id,
          batch = null,
          modifier = modifier,
        )
      }
    },
  )

  if (downloads != null) DownloadStateHost(downloads, manager, service)
  errorMessage?.let { message -> DownloadErrorDialog(message) { errorMessage = null } }
}

/** The pure parts of the page, kept apart so JVM tests can check them. */
object DownloadedTitle {
  /** The show's own summary, as the title page builds it: a show's episodes carry the show's genres but not its other facts. */
  fun summary(title: DownloadTitle): MediaItem {
    if (!title.isSeries) return title.lead.item
    return MediaItem(id = title.id, kind = MediaKind.series, name = title.name, genres = title.lead.item.genres)
  }

  /** The seasons with saved episodes, in order, and the one the menu shows. A gone choice falls back to Play's episode. */
  fun seasons(title: DownloadTitle, chosen: Int?): Pair<List<Int>, Int> {
    val numbers = title.records.map { it.item.seasonNumber ?: 0 }.distinct().sorted()
    val fallback = title.next?.item?.seasonNumber ?: numbers.firstOrNull() ?: 0
    return numbers to (chosen?.takeIf { it in numbers } ?: fallback)
  }

  /**
   * Play is as wide as on the title page, where it shares the row with
   * Shuffle, Watched and Like for a show, or Watched and Like for a movie.
   * The offline row is then centered under the logo.
   */
  fun playWidth(isSeries: Boolean, bodyWidth: Dp): Dp {
    val buttons = if (isSeries) 3 else 2
    return maxOf(ControlMetrics.minHeight * 3, bodyWidth - (ControlMetrics.minHeight + Spacing.s) * buttons)
  }

  /** Hours and minutes of a runtime, rounded to the minute: (2, 46) or (0, 48). */
  fun runtime(seconds: Double): Pair<Int, Int> {
    val minutes = (seconds / 60).roundToInt()
    return (minutes / 60) to (minutes % 60)
  }
}

/**
 * An episode card's facts for its download, ported from
 * `DownloadEpisodeFacts`: the time left or runtime and the size once
 * saved, or the transfer while on its way.
 */
object DownloadEpisodeFacts {
  fun facts(context: Context, record: DownloadRecord, phase: DownloadPhase): List<EpisodeFact> {
    fun fact(text: String) = EpisodeFact(text = text, spoken = text)
    val resources = context.resources
    return when (phase) {
      DownloadPhase.Ready -> buildList {
        val left = SeriesEpisode(download = record)?.timeLeft
        val duration = record.durationSeconds
        when {
          left != null -> add(EpisodeFact(text = left.label, spoken = left.spoken))
          record.isPlayed -> add(fact(resources.getString(R.string.downloads_watched)))
          duration != null && duration > 0 -> add(fact(runtimeText(context, duration)))
        }
        add(fact(DownloadDisplay.bytes(context, record.receivedBytes)))
      }
      is DownloadPhase.Transferring -> if (phase.progress == null) {
        listOf(fact(resources.getString(phase.label)))
      } else {
        listOfNotNull(fact(DownloadDisplay.amount(context, record)), DownloadDisplay.speed(context, record)?.let(::fact))
      }
      is DownloadPhase.Paused -> listOf(fact(resources.getString(R.string.downloads_phase_paused)), fact(DownloadDisplay.amount(context, record)))
      else -> listOf(fact(resources.getString(phase.label)))
    }
  }

  /** The facts for a file that may not exist yet: a lookup shows only its phase. */
  fun factsOrPhase(context: Context, record: DownloadRecord?, phase: DownloadPhase): List<EpisodeFact> =
    if (record != null) facts(context, record, phase) else context.getString(phase.label).let { listOf(EpisodeFact(text = it, spoken = it)) }

  /**
   * Shorter transfer lines, tried in order when the full one does not fit
   * a narrow card: the amount saved with the speed, then the amount alone.
   */
  fun shorter(context: Context, record: DownloadRecord?): List<List<EpisodeFact>> {
    val speed = DownloadDisplay.speed(context, record) ?: return emptyList()
    val received = DownloadDisplay.bytes(context, record!!.receivedBytes)
    return listOf(
      listOf(EpisodeFact(text = received, spoken = received), EpisodeFact(text = speed, spoken = speed)),
      listOf(EpisodeFact(text = received, spoken = received)),
    )
  }

  /** "2h 46m" or "48m". */
  fun runtimeText(context: Context, seconds: Double): String {
    val (hours, minutes) = DownloadedTitle.runtime(seconds)
    return if (hours > 0) {
      context.getString(R.string.downloads_runtime_hours, hours, minutes)
    } else {
      context.getString(R.string.downloads_runtime_minutes, minutes)
    }
  }
}

// MARK: page

/** The page from plain values, so previews draw it without a manager. */
@Composable
internal fun DownloadedTitleContent(
  title: DownloadTitle,
  state: TitleState?,
  usesLibraryMetadata: Boolean = false,
  artwork: (String, DownloadArtwork) -> String?,
  canResume: (String) -> Boolean,
  resuming: Set<String>,
  castImageURL: (TitlePerson, Float) -> String?,
  onBack: () -> Unit,
  onPlay: (DownloadRecord) -> Unit,
  onAction: (DownloadRingAction, DownloadRecord) -> Unit,
  onRemove: (List<DownloadRecord>) -> Unit,
  downloadPill: @Composable (Modifier) -> Unit,
) {
  val metrics = rememberLayoutMetrics()
  val density = LocalDensity.current
  val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  val provider = if (usesLibraryMetadata) null else state?.details?.metadata
  val displayName = provider?.name?.takeIf { it.isNotBlank() } ?: title.name
  val logoURL = provider?.logo ?: title.artwork(DownloadArtwork.logo, artwork)
  // the title page's identity, with every source. without it, light mode kept the colored logo here.
  val plainTitle = state?.plainLogoTitle
  val waitsForPlainTitle = plainTitle == null && state?.isLoadingDetails == true
  val backdropSources = remember(provider, title, artwork) {
    (
      ArtworkURL.textlessHeader(provider).ifEmpty { listOfNotNull(provider?.backdrop) } +
        listOfNotNull(
          title.artwork(DownloadArtwork.backdrop, artwork),
          title.artwork(DownloadArtwork.still, artwork),
        )
      ).distinct()
  }
  // the logo's measured ink sizes the wordmark slot and the compact title, as on the title page.
  val pipeline = ImagePipeline.shared
  var logo by remember(logoURL) { mutableStateOf<WordmarkAnalysis?>(logoURL?.let { pipeline?.cachedWordmark(it) }) }
  LaunchedEffect(logoURL) {
    if (logo == null && logoURL != null) logo = pipeline?.wordmark(logoURL)
  }
  val page = remember(metrics, topInset, logo) { TitlePageGeometry(metrics, topInset, logo) }
  val scroll = rememberScrollState()
  val header = remember(scroll) { TitleHeaderState(scroll) }
  val overscroll = rememberElasticOverscroll(artworkHeight = page.artworkHeight)
  // the header blurs only the page under it, never itself. Wait until the enter slide settles so
  // Haze does not re-record the whole scrollable column and re-blur controls on every slide frame.
  val headerBlur = rememberBlurTarget()
  val activeHeaderBlur = if (LocalPageTransitioning.current) null else headerBlur
  // the page under back, for its liquid glass; like the header blur it waits for the slide to settle.
  val controlGlass = if (rememberUsesLiquidGlass()) rememberGlassBackdrop(NavigatorTheme.palette.background) else null
  val activeControlGlass = if (LocalPageTransitioning.current) null else controlGlass

  Box(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background)
      .testTag("downloaded-title-${title.id}"),
  ) {
    Column(
      Modifier
        .fillMaxSize()
        .then(if (activeHeaderBlur != null) Modifier.blurTarget(activeHeaderBlur) else Modifier)
        .then(if (activeControlGlass != null) Modifier.layerBackdrop(activeControlGlass) else Modifier)
        .verticalScroll(scroll, overscrollEffect = overscroll)
        .onPlaced { header.placeContent(it, density.density) },
    ) {
      DownloadedHero(title, displayName, page, header, logoURL, plainTitle, waitsForPlainTitle, backdropSources, overscroll)
      DownloadedDetails(
        title = title,
        state = state,
        usesLibraryMetadata = usesLibraryMetadata,
        page = page,
        artwork = artwork,
        canResume = canResume,
        resuming = resuming,
        castImageURL = castImageURL,
        onPlay = onPlay,
        onAction = onAction,
        onRemove = onRemove,
        downloadPill = downloadPill,
        // pushed pages cover the tab bar, so only the navigation bar is cleared.
        modifier = Modifier
          .elasticContent(overscroll)
          .padding(bottom = metrics.endClearance(bottomInset) + Spacing.l),
      )
    }
    CompositionLocalProvider(LocalControlGlass provides activeControlGlass) {
      DownloadedToolbar(header, page, displayName, logoURL, plainTitle, waitsForPlainTitle, onBack, blur = activeHeaderBlur)
    }
  }
}

@Composable
private fun DownloadedHero(
  title: DownloadTitle,
  displayName: String,
  page: TitlePageGeometry,
  header: TitleHeaderState,
  logoURL: String?,
  plainTitle: PlainLogoTitle?,
  waitsForPlainTitle: Boolean,
  backdropSources: List<String>,
  overscroll: ElasticOverscrollEffect? = null,
) {
  val density = LocalDensity.current.density
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  Box(
    Modifier
      .fillMaxWidth()
      .heightIn(min = page.artworkHeight),
  ) {
    // the offset is read while drawing, so scrolling never recomposes the artwork.
    val parallax = remember(header, reduceMotion) {
      if (reduceMotion) null else ArtworkParallax { Motion.backdropParallaxOffset(header.scroll.value.toFloat()) }
    }
    val dark = palette.isDark
    val background = palette.background
    ProgressiveArtwork(
      sources = backdropSources,
      checkForText = true, // Older sidecars can contain lettering.
      quality = ArtworkQuality.full,
      identity = title.id,
      parallax = parallax,
      modifier = Modifier
        .overhang(page.artworkHeight + page.overlap - 4.dp)
        .elasticBackdrop(overscroll)
        .then(
          if (!dark) {
            Modifier
          } else {
            // dark mode darkens the top for the status bar and fades the foot into the page, as the title page does.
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
        title = displayName,
        slot = page.wordmarkSlot,
        plainTitle = plainTitle,
        waitsForPlainTitle = waitsForPlainTitle,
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
          .testTag("downloaded-title-name"),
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

/** Lays the child out [height] tall at the top and reports no height, so the backdrop runs behind the content below. */
private fun Modifier.overhang(height: Dp): Modifier = layout { measurable, constraints ->
  val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, height.roundToPx()))
  layout(constraints.maxWidth, 0) { placeable.place(0, 0) }
}

/** Back, the header surface and the compact title, as on the title page. */
@Composable
private fun DownloadedToolbar(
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
  val toolbar: ArtworkToolbar = page.toolbar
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
          alignment = if (page.tablet) Alignment.CenterStart else Alignment.Center,
          fallbackRole = role,
          fallbackColor = NavigatorTheme.palette.foreground,
        )
      } else {
        Text(
          title,
          modifier = Modifier.semantics { heading() },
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
      testTag = "downloaded-title-back",
      blur = blur,
      // the 48dp target overhangs the 40dp circle, so the circle lines up with the gutter.
      modifier = Modifier.padding(
        start = (toolbar.backGutter.dp - (ControlMetrics.minHeight - ControlMetrics.compactHeight) / 2).coerceAtLeast(0.dp),
        top = toolbar.paddingTop.dp,
      ),
    )
  }
}

// MARK: details

@Composable
private fun DownloadedDetails(
  title: DownloadTitle,
  state: TitleState?,
  usesLibraryMetadata: Boolean,
  page: TitlePageGeometry,
  artwork: (String, DownloadArtwork) -> String?,
  canResume: (String) -> Boolean,
  resuming: Set<String>,
  castImageURL: (TitlePerson, Float) -> String?,
  onPlay: (DownloadRecord) -> Unit,
  onAction: (DownloadRingAction, DownloadRecord) -> Unit,
  onRemove: (List<DownloadRecord>) -> Unit,
  downloadPill: @Composable (Modifier) -> Unit,
  modifier: Modifier = Modifier,
) {
  val metrics = page.metrics
  val roomy = page.roomy
  val horizontal = if (roomy) Alignment.Start else Alignment.CenterHorizontally
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (roomy) 32.dp else 20.dp)) {
    Column(
      Modifier
        .align(horizontal)
        .padding(horizontal = metrics.gutter)
        .then(app.navigator.core.TitleLayout.contentMaxWidth(roomy)?.let { Modifier.widthIn(max = it.dp) } ?: Modifier)
        .fillMaxWidth()
        .semantics { isTraversalGroup = true },
      horizontalAlignment = horizontal,
      verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
      // the title page's spacing: the line reads with the logo, the chips a step under it.
      Column(Modifier.fillMaxWidth(), horizontalAlignment = horizontal, verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
        MetadataLine(
          facts = identityLine(title, state).map { MetadataFact(it) },
          role = if (roomy) TypeRole.metadataWide else TypeRole.metadata,
          textAlign = if (roomy) TextAlign.Start else TextAlign.Center,
        )
        if (state != null) TitleFacts(badges = TitleBadges.of(state), centered = !roomy)
      }
      // the title page's action row: Play, then one round button. a movie still on its way has no
      // Play yet, so its Download pill shows the transfer instead.
      val actionsWidth = app.navigator.core.TitleLayout.actionsMaxWidth(roomy)?.let { Modifier.widthIn(max = it.dp) } ?: Modifier
      val next = title.next
      if (next != null) {
        Row(actionsWidth, horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
          OfflinePlayButton(
            record = next,
            showsEpisode = title.isSeries,
            onClick = { onPlay(next) },
            modifier = if (roomy) Modifier.weight(1f) else Modifier.width(DownloadedTitle.playWidth(title.isSeries, page.bodyWidth)),
          )
          ManageButton(title, onRemove)
        }
      } else if (!title.isSeries) {
        downloadPill(actionsWidth.fillMaxWidth())
      }
      val overview = (state?.details?.overview ?: if (title.isSeries) null else title.lead.item.overview)?.takeIf { it.isNotEmpty() }
      overview?.let { Synopsis(it) }
      val credits = TitleCredits.rows(state?.details?.crew.orEmpty())
      if (credits.isNotEmpty()) {
        // as on the title page: the credits read with the synopsis.
        TitleCreditsBlock(credits, width = page.bodyWidth, modifier = Modifier.offset(y = -Spacing.s))
      }
    }
    if (title.isSeries) {
      SavedEpisodes(title, state, usesLibraryMetadata, page, artwork, canResume, resuming, onAction, onRemove)
    }
    // facts about what you saved, as on the title page; More like this is left out because it leads away from the downloads.
    val cast = state?.details?.cast.orEmpty()
    if (cast.isNotEmpty()) CastRail(people = cast, metrics = metrics, imageURL = castImageURL)
  }
}

/** "TV show · Comedy · Drama", as on the title page and the Home hero. */
private fun identityLine(title: DownloadTitle, state: TitleState?): List<String> {
  val base = state?.item ?: DownloadedTitle.summary(title)
  val genres = state?.details?.genres.orEmpty()
  return HeroPresentation.metadata(if (genres.isNotEmpty()) base.copy(genres = genres) else base, rating = false)
}

/** "3 episodes · 5.74 GB" or "21 GB". */
@Composable
private fun savedText(records: List<DownloadRecord>, episodes: Boolean): String {
  val context = LocalContext.current
  val bytes = DownloadDisplay.bytes(context, DownloadDisplay.receivedBytes(records))
  return if (episodes) listOf(DownloadDisplay.episodes(records.size).resolve(), bytes).joinToString(" · ") else bytes
}

// MARK: play and manage

/** The title page's Play for a file on the device: Play, or Resume with the bar and time left. A show names the episode. */
@Composable
private fun OfflinePlayButton(record: DownloadRecord, showsEpisode: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val duration = record.durationSeconds ?: 0.0
  val progress = if (!record.isPlayed && record.positionSeconds > 0 && duration > 0) {
    (record.positionSeconds / duration).coerceAtMost(1.0) to TimeLeftLabel(seconds = duration - record.positionSeconds)
  } else {
    null
  }
  val verb = stringResource(if (progress == null) R.string.title_play else R.string.title_resume)
  // "S01E04", as on the title page's Play.
  val detail = if (showsEpisode) {
    record.item.seasonNumber?.let { season -> record.item.episodeNumber?.let { TitleFormat.episodeCode(season, it) } }
  } else {
    null
  }
  val spoken = listOfNotNull(detail?.let { stringResource(R.string.title_play_spoken, verb, it) } ?: verb, progress?.second?.spoken).joinToString(", ")
  val hint = stringResource(R.string.downloads_plays_file)
  PillButton(
    onClick = onClick,
    kind = PillKind.action,
    haptic = HapticFeedback.none,
    modifier = modifier
      .testTag("downloaded-title-play")
      .semantics {
        contentDescription = spoken
        onClick(label = hint) {
          onClick()
          true
        }
      },
  ) {
    Row(Modifier.clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
      PlayActionLabel(verb = verb, detail = detail, progress = progress?.let { PlayProgress(it.first, it.second.label) })
    }
  }
}

/**
 * The title's download ring beside Play. It shows the combined progress,
 * or a check once every file is saved, and opens a menu to remove the
 * files. The confirmation asks first.
 */
@Composable
private fun ManageButton(title: DownloadTitle, onRemove: (List<DownloadRecord>) -> Unit) {
  val palette = NavigatorTheme.palette
  var menuOpen by remember { mutableStateOf(false) }
  val drag = remember { MenuDrag() }
  var confirming by remember { mutableStateOf(false) }
  val label = stringResource(R.string.downloads_manage)
  val value = title.phase.spokenValue()
  val saved = savedText(title.records, episodes = title.isSeries)
  Box {
    Box(
      Modifier
        .menuDragOnHold(drag) { menuOpen = true }
        .size(ControlMetrics.minHeight)
        .clip(CircleShape)
        .background(palette.secondary, CircleShape)
        .clickable(
          interactionSource = null,
          indication = ripple(bounded = true, color = palette.foreground),
          role = Role.Button,
        ) {
          // the anchored menu plays its own selection haptic as it opens.
          menuOpen = true
        }
        .semantics {
          contentDescription = label
          stateDescription = value
        }
        .testTag("downloaded-title-manage"),
      contentAlignment = Alignment.Center,
    ) {
      DownloadRing(title.phase, diameter = ControlMetrics.iconSize + 2.dp)
    }
    AnchoredMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, title = label, drag = drag) {
      // the whole title's files, where you remove them; the first row names what they hold.
      MenuNote(saved)
      DestructiveMenuItem(DownloadRemoval.action(title).resolve(), cancels = DownloadRemoval.cancels(title)) {
        confirming = true
      }
    }
  }
  if (confirming) {
    DownloadRemovalDialog(
      title = title,
      onConfirm = {
        confirming = false
        onRemove(title.records)
      },
      onDismiss = { confirming = false },
    )
  }
}

// MARK: episodes

/**
 * The title page's season menu over one rail of cards. The menu lists only
 * seasons with saved episodes, and the rail only those episodes, so
 * episodes 1, 3 and 5 show as those three cards.
 */
@Composable
private fun SavedEpisodes(
  title: DownloadTitle,
  state: TitleState?,
  usesLibraryMetadata: Boolean,
  page: TitlePageGeometry,
  artwork: (String, DownloadArtwork) -> String?,
  canResume: (String) -> Boolean,
  resuming: Set<String>,
  onAction: (DownloadRingAction, DownloadRecord) -> Unit,
  onRemove: (List<DownloadRecord>) -> Unit,
) {
  val metrics = page.metrics
  val density = LocalDensity.current
  val layout = remember(metrics.width, density.fontScale) {
    EpisodeCardLayout(availableWidth = metrics.width.value.toDouble(), fontScale = density.fontScale.toDouble())
  }
  var chosen by rememberSaveable(title.id) { mutableStateOf<Int?>(null) }
  val (numbers, season) = DownloadedTitle.seasons(title, chosen)
  val defaultName = stringResource(R.string.title_season_default, season)
  // the show's own season names when the details have them.
  val seasons = numbers.map { number ->
    state?.seasons?.firstOrNull { it.number == number }
      ?: SeriesSeason(id = "${title.id}-$number", number = number, name = stringResource(R.string.title_season_default, number), episodeCount = null)
  }
  val inSeason = title.records.filter { (it.item.seasonNumber ?: 0) == season }
  val fallback = title.artwork(DownloadArtwork.backdrop, artwork)
  Column(
    Modifier
      .testTag("episode-carousel")
      .semantics { isTraversalGroup = true },
  ) {
    Row(
      Modifier.padding(horizontal = metrics.gutter),
      horizontalArrangement = Arrangement.spacedBy(Spacing.s),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      SeasonMenu(
        seasons = seasons,
        selected = season,
        selectedName = seasons.firstOrNull { it.number == season }?.name ?: defaultName,
        onChoose = { chosen = it },
        modifier = Modifier.weight(1f, fill = false),
      )
      Spacer(Modifier.weight(1f).widthIn(min = Spacing.m))
      // what this season holds on the device; the title page has no place for it up top.
      Text(
        savedText(inSeason, episodes = true),
        style = TypeRole.footnote.style.copy(fontFeatureSettings = "tnum"),
        color = NavigatorTheme.palette.mutedForeground,
        maxLines = 1,
      )
    }
    // a new season starts its rail at the first card.
    key(season) {
      val listState = rememberLazyListState()
      LazyRow(
        state = listState,
        contentPadding = PaddingValues(start = metrics.gutter, end = metrics.gutter, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(EpisodeCardLayout.gap.dp),
        verticalAlignment = Alignment.Top,
        flingBehavior = rememberCardSnapFling(listState),
      ) {
        items(inSeason, key = { it.id }, contentType = { "episode" }) { record ->
          val catalog = if (usesLibraryMetadata) {
            null
          } else {
            SeriesEpisode(download = record)?.let { state?.catalogEpisode(it) }
          }
          val providerStill = catalog?.thumbnail?.let {
            ArtworkURL.candidates(listOf(it), ArtworkURL.Usage.episode).firstOrNull()
          }
          DownloadEpisodeCard(
            record = record,
            catalog = catalog,
            layout = layout,
            still = providerStill ?: artwork(record.id, DownloadArtwork.still) ?: fallback,
            phase = if (record.id in resuming) DownloadPhase.Preparing else DownloadPhase.of(record),
            action = DownloadRingAction.of(record, canResume(record.id)),
            onAction = { onAction(it, record) },
            onRemove = { onRemove(listOf(record)) },
            modifier = Modifier.animateItem(),
          )
        }
      }
    }
  }
}

private val cardSurface = Color(0xFF171717)

/**
 * A saved episode as a dark episode card: the still, "EPISODE n", the
 * title, the synopsis and the download facts. A ready episode plays on a
 * tap. One on its way shows its ring in the corner, and a tap pauses,
 * resumes or retries it. Press and hold lifts it with the same action and
 * removal.
 */
@Composable
private fun DownloadEpisodeCard(
  record: DownloadRecord,
  catalog: CatalogEpisode?,
  layout: EpisodeCardLayout,
  still: String?,
  phase: DownloadPhase,
  action: DownloadRingAction,
  onAction: (DownloadRingAction) -> Unit,
  onRemove: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val shape = RoundedCornerShape(Radius.card)
  val width = layout.width.dp
  val height = layout.height.dp
  val ready = record.state == DownloadState.ready
  var confirming by remember { mutableStateOf(false) }
  val episode = remember(record) { SeriesEpisode(download = record) }
  val number = record.item.episodeNumber ?: 0
  val name = catalog?.name?.takeIf { it.isNotBlank() }
    ?: record.item.name.ifEmpty { stringResource(R.string.title_episode_fallback, number) }
  val overview = catalog?.overview?.trim()?.takeIf { it.isNotEmpty() }
    ?: record.item.overview?.trim()?.takeIf { it.isNotEmpty() }
  val facts = remember(record, phase) { DownloadEpisodeFacts.facts(context, record, phase) }
  val code = TitleFormat.episodeCode(record.item.seasonNumber ?: 0, number)
  val spoken = (listOf(code, name) + facts.map { it.spoken ?: it.text } + listOfNotNull(overview)).joinToString(", ")
  val actionLabel = stringResource(if (ready) R.string.downloads_plays_file else action.title(record))
  val removal = DownloadRemoval.single(record)
  val removeLabel = removal.action.resolve()
  val optionsLabel = stringResource(R.string.title_episode_options)

  Box(modifier) {
    Box(
      Modifier
        .size(width, height)
        // the title page's episode card lift: 96% while held, then the shared card menu.
        .cardMenuButton(
          onClick = { onAction(action) },
          label = name,
          onLongClickLabel = optionsLabel,
          onClickLabel = actionLabel,
          holdScale = CardMenuDefaults.wideHoldScale,
          pressScale = Motion.episodePressScale,
          haptic = HapticFeedback.selection,
          menu = {
            val icon = when (action) {
              DownloadRingAction.play -> Lucide.play
              DownloadRingAction.pause -> Lucide.pause
              DownloadRingAction.resume -> if (record.state == DownloadState.failed) Lucide.rotateCcw else Lucide.circleArrowDown
            }
            MenuItem(stringResource(action.title(record)), icon) { onAction(action) }
            DestructiveMenuItem(removeLabel, cancels = !ready) { confirming = true }
          },
        )
        .clip(shape)
        .background(cardSurface)
        .border(1.dp, Color.White.copy(alpha = 0.12f), shape)
        .semantics {
          contentDescription = spoken
          customActions = listOf(CustomAccessibilityAction(removeLabel) { confirming = true; true })
        }
        .testTag("downloaded-episode-${record.item.seasonNumber}-$number"),
    ) {
      // the title page's still and frosted glass, from the saved still.
      EpisodeCardArtwork(still, identity = record.id, layout = layout, density = LocalDensity.current.density)
      Column(
        Modifier
          .clearAndSetSemantics { }
          .padding(top = layout.artworkHeight.dp)
          .width(width)
          .height(layout.copyHeight.dp)
          .padding(start = Spacing.m, end = Spacing.m, top = 6.dp, bottom = 10.dp),
      ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            stringResource(R.string.title_episode_eyebrow, number).uppercase(LocalConfiguration.current.locales[0]),
            style = TypeRole.episodeEyebrow.style,
            color = Color(0xFFE5E5E5),
            maxLines = 1,
          )
          Text(name, style = TypeRole.episodeTitle.style, color = Color.White, maxLines = layout.titleLines, overflow = TextOverflow.Ellipsis)
          overview?.let { Text(it, style = TypeRole.episodeSynopsis.style, color = Color(0xFFDEDEDE), maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
        Spacer(Modifier.heightIn(min = 6.dp).weight(1f))
        // a file on its way starts the line with its small ring, in place of the watch bar (swift factsRing).
        EpisodeFactsLine(
          facts = facts,
          progress = if (ready && episode?.timeLeft != null) episode.userData.progress else null,
          ring = if (ready) null else phase,
          alternatives = DownloadEpisodeFacts.shorter(LocalContext.current, record),
        )
      }
    }
  }
  if (confirming) {
    ConfirmDialog(
      title = removal.title.resolve(),
      message = removal.message.resolve(),
      confirm = removeLabel,
      dismiss = removal.keep.resolve(),
      onConfirm = {
        confirming = false
        onRemove()
      },
      onDismiss = { confirming = false },
    )
  }
}

// MARK: previews

@Preview(widthDp = 390, heightDp = 1100)
@Composable
private fun DownloadedShowPreview() {
  NavigatorTheme(darkTheme = true) {
    val title = DownloadSamples.titles().first { it.isSeries }
    DownloadedTitleContent(
      title = title,
      state = null,
      artwork = { _, _ -> null },
      canResume = { false },
      resuming = emptySet(),
      castImageURL = { _, _ -> null },
      onBack = {},
      onPlay = {},
      onAction = { _, _ -> },
      onRemove = {},
      downloadPill = {},
    )
  }
}

@Preview(widthDp = 390, heightDp = 900)
@Composable
private fun DownloadedMoviePreview() {
  NavigatorTheme(darkTheme = false) {
    val title = DownloadSamples.titles().first { !it.isSeries }
    DownloadedTitleContent(
      title = title,
      state = null,
      artwork = { _, _ -> null },
      canResume = { false },
      resuming = emptySet(),
      castImageURL = { _, _ -> null },
      onBack = {},
      onPlay = {},
      onAction = { _, _ -> },
      onRemove = {},
      downloadPill = {},
    )
  }
}
