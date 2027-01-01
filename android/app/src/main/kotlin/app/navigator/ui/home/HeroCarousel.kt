package app.navigator.ui.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.ArtworkURL
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.HapticFeedback
import app.navigator.core.HeroPresentation
import app.navigator.core.HomeDetailCache
import app.navigator.core.JellyfinService
import app.navigator.core.Lucide
import app.navigator.core.MediaItem
import app.navigator.core.PlaybackPrefetchPolicy
import app.navigator.core.PlayerArtwork
import app.navigator.core.ResolvedPlayTarget
import app.navigator.core.Route
import app.navigator.core.runCatchingCancellable
import app.navigator.platform.LocalHaptics
import app.navigator.player.PlaybackPrefetch
import app.navigator.ui.components.ArtworkParallax
import app.navigator.ui.components.ArtworkQuality
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.blurAvailable
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.controlGlass
import app.navigator.ui.components.rememberUsesLiquidGlass
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.components.ElasticOverscrollEffect
import app.navigator.ui.components.GlassIconButton
import app.navigator.ui.components.MetadataFact
import app.navigator.ui.components.MetadataLine
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.PlainLogoTitle
import app.navigator.ui.components.PlainLogos
import app.navigator.ui.components.PlayActionLabel
import app.navigator.ui.components.ProgressiveArtwork
import app.navigator.ui.components.TitleWordmark
import app.navigator.ui.components.catalogTitleArtwork
import app.navigator.ui.components.elasticBackdrop
import app.navigator.ui.components.elasticContent
import app.navigator.ui.components.focusRing
import app.navigator.ui.components.homeItem
import app.navigator.ui.components.libraryPageItem
import app.navigator.ui.components.loadHomeDetail
import app.navigator.ui.components.rememberTitlePrefetch
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// parity: home.hero
/**
 * The full-bleed featured carousel at the top of Home, ported from
 * `HeroCarousel.swift`.
 *
 * Slides crossfade rather than slide: the artwork blends between the two
 * slides under the finger while each slide's copy drifts a short way and
 * fades. The swipe is the Expo Android one ([detectHeroSwipe] and
 * [HeroCarouselState], from `mobile/components/home/use-hero-carousel.ts`):
 * it tracks the finger 1:1 over 65% of the width, wraps from the last slide
 * to the first, and settles with a velocity-aware 330ms response. Every
 * per-frame value is read in draw lambdas, so a swipe never recomposes the
 * slides.
 *
 * - The current slide and its two neighbors compose first; once the first
 *   backdrop is ready (or the dot rail begins scrubbing), the remaining
 *   slides compose too so scrubbing across the rail reaches every slide.
 * - A tap on the artwork, logo or text opens the title. A touch on a moving
 *   carousel holds it still and only stops it; lifting without a drag lets
 *   the settle finish. A still 350ms hold calls [onLongPress] and never
 *   opens the title. TalkBack uses View instead.
 * - The dot rail selects a slide on tap and scrubs on a horizontal drag.
 * - [scrolled] is how far the page has scrolled up, in pixels: the
 *   backdrop moves at 70% of the scroll speed. Reduce motion drops the
 *   parallax, the copy drift and the settle animations.
 */
@Composable
internal fun HeroCarousel(
  items: List<CatalogEntry>,
  metrics: LayoutMetrics,
  signIn: () -> Unit,
  modifier: Modifier = Modifier,
  scrolled: () -> Float = { 0f },
  overscroll: ElasticOverscrollEffect? = null,
  heroBlur: BlurTarget = rememberBlurTarget(),
  onLongPress: ((CatalogEntry) -> Unit)? = null,
  /** False while the pictures at the top of Home load. Nothing out of sight loads until then. */
  loadsAhead: Boolean = true,
  /** The backdrop on screen is drawn, or has no source that works. */
  onArtwork: () -> Unit = {},
) {
  val inspection = LocalInspectionMode.current
  val container = if (inspection) null else LocalAppContainer.current
  val router = if (inspection) null else LocalAppRouter.current
  val haptics = LocalHaptics.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val palette = NavigatorTheme.palette
  val light = !palette.isDark
  val density = LocalDensity.current
  val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1.0 else 1.0
  val scope = rememberCoroutineScope()
  val service = container?.appModel?.service?.collectAsStateWithLifecycle()?.value
  val titleRevision = container?.metadataSettings?.titleRevision?.collectAsStateWithLifecycle()?.value ?: 0
  val tmdbToken = container?.metadataSettings?.preferences?.collectAsStateWithLifecycle()?.value?.tmdbToken

  val count = items.size
  val ids = remember(items) { items.map { it.id } }
  val currentItems by rememberUpdatedState(items)
  val currentOnArtwork by rememberUpdatedState(onArtwork)

  var details by remember(titleRevision) {
    mutableStateOf(
      items.mapNotNull { entry ->
        HomeDetailCache.shared.cached(entry.title.kind, entry.title.id, titleRevision)?.let { entry.id to it }
      }.toMap(),
    )
  }
  // titles whose fresh metadata already arrived during this visit.
  var refreshed by remember(titleRevision) { mutableStateOf(emptySet<String>()) }
  var ready by remember { mutableStateOf(emptySet<String>()) }
  var warmRail by remember { mutableStateOf(false) }
  var resolving by remember { mutableStateOf(false) }
  // what play starts for the slide on screen, found while it was shown.
  var playTarget by remember { mutableStateOf<ResolvedPlayTarget?>(null) }
  var playError by remember { mutableStateOf<String?>(null) }

  val currentReduceMotion by rememberUpdatedState(reduceMotion)
  // the slide on screen, so new featured titles keep it when it is still there.
  val shown = remember { arrayOfNulls<String>(1) }
  val carousel = remember(ids) {
    HeroCarouselState(
      ids = ids,
      initial = ids.indexOf(shown[0]).coerceAtLeast(0),
      scope = scope,
      readyIDs = { ready },
      reduceMotion = { currentReduceMotion },
      haptic = haptics::play,
    )
  }
  DisposableEffect(carousel) { onDispose { carousel.dispose() } }
  val selected = carousel.selected
  SideEffect { shown[0] = ids.getOrNull(selected) }

  // once the top of home has its pictures (or the rail begins scrubbing), compose
  // every slide so their artwork loads and reports ready for rail scrubbing.
  // until then only the slide on screen: its neighbors' pictures took part of its connection.
  val composed by remember(carousel, count, loadsAhead) {
    derivedStateOf {
      if ((warmRail && loadsAhead) || carousel.isScrubbing) {
        (0 until count).toList()
      } else {
        // a waiting dot tap or flick composes its slide so the artwork can load.
        val near = if (loadsAhead) HeroLoop.neighbors(carousel.selected, count) else setOf(carousel.selected)
        (near + carousel.frame.visibleSlides + listOfNotNull(carousel.pending?.index))
          .filter { it in 0 until count }
          .sorted()
      }
    }
  }

  fun merged(entry: CatalogEntry): CatalogEntry =
    CatalogEntry(title = CatalogTitle.merge(entry.title, details[entry.id]) ?: entry.title, libraryItemID = entry.libraryItemID)

  fun current(): CatalogEntry = merged(currentItems[HeroLoop.index(carousel.selected, currentItems.size)])

  // the hero opens its title with the standard push, not the card zoom; the
  // page draws the hero's backdrop and logo from the image cache on its first frame.
  fun openCurrent() {
    haptics.play(HapticFeedback.impact)
    val entry = current()
    router?.open(Route.title(entry.homeItem), artwork = catalogTitleArtwork(entry.title))
  }

  fun readyTarget(item: MediaItem, current: JellyfinService): MediaItem? = playTarget
    ?.takeIf { it.serves(item.id, current.session, container?.appModel?.watchProgressRevision?.value ?: 0) }
    ?.target

  fun play() {
    val current = service
    if (current == null) return signIn()
    if (resolving) return
    val entry = current()
    val item = entry.homeItem
    // a title outside the library has no jellyfin item to play yet.
    if (item.id.startsWith("tt")) return openCurrent()
    // the catalog summary has no library images, so the hero's art stands in on the player's loading screen.
    // the backdrop on screen may be a later fallback; the first candidate could be missing and draw black.
    val artwork = PlayerArtwork(backdrop = catalogTitleArtwork(entry.title, forPlayback = true).backdrop, logo = entry.title.logo)
    haptics.play(HapticFeedback.impact)
    resolving = true
    scope.launch {
      try {
        val target = readyTarget(item, current) ?: current.playTarget(item)
        if (container.appModel.service.value?.session != current.session) return@launch
        router?.open(Route.Player(target, artwork = artwork))
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Exception) {
        playError = error.message ?: error.toString()
      } finally {
        resolving = false
      }
    }
  }

  // a waiting selection settles as soon as its artwork is ready.
  LaunchedEffect(carousel) {
    snapshotFlow { ready to carousel.pending }.collect { carousel.resolvePending() }
  }

  // new featured titles drop the old titles' metadata.
  LaunchedEffect(ids) {
    details = details.filterKeys { it in ids }
    refreshed = refreshed.filterTo(HashSet()) { it in ids }
  }

  // the current slide first, then its neighbors, so a swipe lands on the
  // provider's backdrop instead of swapping to it on arrival. once the rail
  // warms or is scrubbed, load the rest so scrubbing shows their wordmarks.
  val currentID = items.getOrNull(selected)?.id
  LaunchedEffect(ids, currentID, titleRevision) {
    val metadata = (container ?: return@LaunchedEffect).metadataSettings.client
    val list = currentItems
    suspend fun load(index: Int) {
      val entry = list.getOrNull(index) ?: return
      if (entry.id in refreshed) return
      entry.loadHomeDetail(metadata) { details = details + (entry.id to it) }
      refreshed = refreshed + entry.id
    }
    val neighbors = listOf(selected, selected + 1, selected - 1).map { HeroLoop.index(it, list.size) }.distinct()
    for (index in neighbors) load(index)
    if (!warmRail && !carousel.isScrubbing) {
      snapshotFlow { warmRail || carousel.isScrubbing }.first { it }
    }
    for (index in HeroLoop.order(selected, list.size)) load(index)
  }

  // parity: player.prefetch
  // play's lookup starts once the slide has been on screen a moment, as on the
  // title page. only the slide on screen: every lookup costs the server a search.
  val playing = router?.playback?.request?.collectAsStateWithLifecycle()?.value
  val watchRevision = container?.appModel?.watchProgressRevision?.collectAsStateWithLifecycle()?.value ?: 0
  val lifecycle = LocalLifecycleOwner.current
  LaunchedEffect(currentID, playing == null, watchRevision, service, lifecycle, loadsAhead) {
    // it ends with megabytes of the video, which must not share the connection with the pictures on screen.
    if (!loadsAhead) return@LaunchedEffect
    val model = container ?: return@LaunchedEffect
    val current = service ?: return@LaunchedEffect
    val prefetch = PlaybackPrefetch.shared ?: return@LaunchedEffect
    val entry = currentItems.firstOrNull { it.id == currentID }?.takeIf { it.libraryItemID != null } ?: return@LaunchedEffect
    if (playing != null) return@LaunchedEffect
    val item = entry.homeItem
    // swiping on, or a page over home, cancels the wait.
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      if (!prefetch.allowed(model.playbackPreferences.prefetchPlayback.value)) return@repeatOnLifecycle
      delay(PlaybackPrefetchPolicy.titleDwell)
      val target = readyTarget(item, current) ?: run {
        // play asks again and shows the error if this fails.
        val found = runCatchingCancellable { current.playTarget(item) }.getOrNull() ?: return@repeatOnLifecycle
        if (model.appModel.service.value?.session != current.session) return@repeatOnLifecycle
        playTarget = ResolvedPlayTarget(item.id, found, current.session, watchRevision)
        found
      }
      PlaybackPrefetch.prepare(target, sourceID = null, service = current)
    }
  }

  // in light mode, every slide's plain logo, current slide first.
  LaunchedEffect(ids, light, tmdbToken) {
    val logos = PlainLogos.shared ?: return@LaunchedEffect
    if (!light || count == 0) return@LaunchedEffect
    val titles = HeroLoop.order(selected, count).mapNotNull { index ->
      val title = merged(currentItems[index]).title
      PlainLogoTitle(kind = title.kind, imdbID = title.id, tmdbID = title.tmdbID)
    }
    logos.prefetch(titles, token = tmdbToken)
  }

  val artworkHeight = (metrics.heroHeight - 4.dp).coerceAtLeast(1.dp)

  // scrolling up moves the images slower than the page; their fade and blend stay fixed to the hero.
  val parallax = remember(reduceMotion, scrolled) {
    if (reduceMotion) null else ArtworkParallax { Motion.backdropParallaxOffset(scrolled()) }
  }
  val travel = with(density) { min(160.dp, metrics.width * 0.32f).toPx() }
  val wide = metrics.isWide
  val copyAlignment = if (wide) Alignment.BottomStart else Alignment.BottomCenter

  Box(
    modifier
      .fillMaxWidth()
      .height(metrics.heroHeight)
      .background(palette.background)
      .testTag("home-hero")
      .semantics { isTraversalGroup = true },
  ) {
    Box(
      Modifier
        .fillMaxWidth()
        .height(artworkHeight)
        // The account pill, info button and dots all sample this artwork.
        .blurTarget(heroBlur)
        .elasticBackdrop(overscroll)
        .clipToBounds()
        .clearAndSetSemantics {},
    ) {
      for (index in composed) {
        val entry = items[index]
        key(entry.id) {
          // as every card below does: the details, seasons and episodes, before the tap.
          val shown = merged(entry).title
          rememberTitlePrefetch(entry.title, item = entry.libraryPageItem, artwork = remember(shown) { catalogTitleArtwork(shown) }, glass = true)
          ProgressiveArtwork(
            sources = ArtworkURL.hero(merged(entry).title),
            quality = ArtworkQuality.carousel,
            identity = entry.id,
            reveal = !warmRail && index == selected,
            parallax = parallax,
            onReady = {
              ready = ready + entry.id
              if (entry.id == currentItems.getOrNull(carousel.selected)?.id) {
                warmRail = true
                currentOnArtwork()
              }
            },
            // kept as it began, since a change would start the picture again.
            urgent = remember { !warmRail && index == selected },
            modifier = Modifier
              .fillMaxSize()
              // slides draw in index order, each over the ones before it; skip hidden slides to save GPU work.
              .graphicsLayer { alpha = carousel.frame.artworkOpacity(index).toFloat() }
              .drawWithContent {
                if (carousel.frame.artworkOpacity(index) > 0.001) drawContent()
              },
          )
        }
      }
      HeroBlend(wide = wide, light = light, modifier = Modifier.fillMaxSize())
    }

    // the swipe surface sits under the copy and beside the actions and dots,
    // so a touch that starts on Play, View or the rail never pages the hero.
    val longPress by rememberUpdatedState(onLongPress)
    val openTitle by rememberUpdatedState<() -> Unit>({ openCurrent() })
    val currentEntry by rememberUpdatedState<() -> CatalogEntry>({ current() })
    val forward = if (direction < 0) 1f else -1f
    val handler = remember(carousel) {
      object : HeroSwipeHandler {
        override fun press(): Boolean = carousel.press()

        override fun hold(): Boolean {
          val open = longPress ?: return false
          open(currentEntry())
          return true
        }

        override fun dragStart() = carousel.dragStart()

        override fun drag(translation: Float, distance: Float) = carousel.drag(translation, distance)

        override fun dragEnd(translation: Float, velocity: Float, distance: Float, success: Boolean) =
          carousel.dragEnd(translation, velocity, distance, success)

        override fun lift(tap: Boolean) {
          carousel.lift()
          if (tap) openTitle()
        }
      }
    }
    Spacer(
      Modifier
        .fillMaxSize()
        .clearAndSetSemantics {}
        .testTag("hero-swipe-surface")
        .pointerInput(handler, count > 1, forward) { detectHeroSwipe(canPage = count > 1, forward = forward, handler = handler) },
    )

    Column(
      Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .elasticContent(overscroll)
        .padding(horizontal = metrics.heroPadding)
        .padding(bottom = metrics.heroBottomGap),
      horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
    ) {
      // touches pass through the copy to the swipe surface underneath.
      Box(Modifier.fillMaxWidth(), contentAlignment = copyAlignment) {
        for (index in composed) {
          val source = items[index]
          val entry = merged(source)
          key(source.id) {
            HeroCopy(
              entry = entry,
              metrics = metrics,
              // no text title while the provider's details may still bring a logo.
              waitsForLogo = entry.title.logo == null && source.id !in refreshed,
              urgent = remember { !warmRail && index == selected },
              modifier = Modifier
                .graphicsLayer {
                  val frame = carousel.frame
                  alpha = frame.copyWeights[index].coerceAtLeast(0.0).pow(1.35).toFloat()
                  translationX = if (reduceMotion) 0f else (frame.offsets[index] * direction * travel).toFloat()
                }
                .drawWithContent {
                  if (carousel.frame.copyWeights[index] > 0.001) drawContent()
                }
                .then(if (index == selected) Modifier.testTag("hero-current-$index") else Modifier.clearAndSetSemantics {}),
            )
          }
        }
      }

      val name = items.getOrNull(selected)?.let { merged(it).title.name }.orEmpty()
      val playLabel = stringResource(R.string.home_hero_play_title, name)
      val viewLabel = stringResource(R.string.home_hero_view_title, name)
      // one prominent action, as on the title page: play leads; view is a
      // round icon button with info, because a lone arrow in a carousel reads as "next slide".
      Row(
        Modifier.padding(top = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        PillButton(
          onClick = ::play,
          kind = PillKind.action,
          minWidth = ControlMetrics.pillMinWidth,
          enabled = !resolving,
          modifier = Modifier
            .testTag("hero-play")
            .semantics { contentDescription = playLabel },
        ) {
          // the button already says "play <title>"; the visible verb would be read a second time.
          Row(
            Modifier.clearAndSetSemantics {},
            // the same gap the pill button puts between its icon and label.
            horizontalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            PlayActionLabel(verb = stringResource(R.string.home_hero_play), isLoading = resolving)
          }
        }
        GlassIconButton(
          icon = Lucide.info,
          contentDescription = viewLabel,
          onClick = ::openCurrent,
          modifier = Modifier.testTag("hero-view"),
          blur = heroBlur,
        )
      }

      if (count > 1) {
        HeroPageDots(
          count = count,
          selected = selected,
          titles = remember(items, details) { items.map { merged(it).title.name } },
          weights = { carousel.dotWeights },
          onSelect = carousel::choose,
          onScrubStart = carousel::scrubStart,
          onScrub = carousel::scrub,
          onScrubEnd = carousel::scrubEnd,
          blur = heroBlur,
          modifier = Modifier
            .padding(top = 12.dp)
            .align(Alignment.CenterHorizontally),
        )
      }
    }
  }

  playError?.let { message ->
    AlertDialog(
      onDismissRequest = { playError = null },
      confirmButton = { TextButton(onClick = { playError = null }) { Text(stringResource(R.string.home_ok)) } },
      title = { Text(stringResource(R.string.home_hero_play_failed)) },
      text = { Text(message) },
    )
  }
}

/** The wordmark, the facts and, on wide windows, the synopsis of one slide. */
@Composable
private fun HeroCopy(
  entry: CatalogEntry,
  metrics: LayoutMetrics,
  waitsForLogo: Boolean,
  modifier: Modifier = Modifier,
  urgent: Boolean = false,
) {
  val wide = metrics.isWide
  val palette = NavigatorTheme.palette
  val facts = remember(entry) { HeroPresentation.metadata(entry.homeItem).map { MetadataFact(it) } }
  Column(
    modifier.width(metrics.heroCopyWidth),
    horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
  ) {
    Box(
      Modifier
        .fillMaxWidth()
        .height(metrics.logoSize.height),
      contentAlignment = if (wide) Alignment.BottomStart else Alignment.BottomCenter,
    ) {
      TitleWordmark(
        url = entry.title.logo,
        title = entry.title.name,
        slot = DpSize(metrics.logoSize.width, (metrics.logoSize.height.value * 0.92f).roundToInt().dp),
        plainTitle = PlainLogoTitle(kind = entry.title.kind, imdbID = entry.title.id, tmdbID = entry.title.tmdbID),
        waitsForLogo = waitsForLogo,
        urgent = urgent,
        alignment = if (wide) Alignment.BottomStart else Alignment.BottomCenter,
        canvasWidth = metrics.heroCopyWidth,
      )
    }
    MetadataLine(
      facts = facts,
      modifier = Modifier.padding(top = metrics.heroIdentityGap),
      role = if (wide) TypeRole.metadataWide else TypeRole.metadata,
      textAlign = if (wide) TextAlign.Start else TextAlign.Center,
    )
    if (wide) {
      Text(
        entry.title.overview.orEmpty(),
        modifier = Modifier
          .padding(top = Spacing.m)
          .fillMaxWidth()
          .heightIn(min = 44.dp),
        style = TypeRole.heroDescription.style,
        color = palette.onArtwork.description,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

/**
 * The hero's extra washes from `mobile/components/home/home-hero.tsx`: a
 * diagonal shade behind leading copy on wide windows, and in dark mode a
 * fade into the page background at the bottom edge.
 */
@Composable
private fun HeroBlend(wide: Boolean, light: Boolean, modifier: Modifier = Modifier) {
  val background = NavigatorTheme.palette.background
  Spacer(
    modifier.drawWithCache {
      val shade = if (wide) {
        val base = if (light) Color.White else Color(0xFF0A0A0A)
        Brush.linearGradient(
          0f to base.copy(alpha = if (light) 0.38f else 0.44f),
          0.42f to base.copy(alpha = if (light) 0.14f else 0.16f),
          1f to base.copy(alpha = 0f),
          start = Offset(0f, size.height * 0.7f),
          end = Offset(size.width * 0.8f, size.height * 0.15f),
        )
      } else {
        null
      }
      val fade = if (!light) {
        Brush.verticalGradient(
          0f to background.copy(alpha = 0f),
          0.74f to background.copy(alpha = 0f),
          0.89f to background.copy(alpha = 0.16f),
          0.96f to background,
          1f to background,
        )
      } else {
        null
      }
      onDrawBehind {
        shade?.let { drawRect(it) }
        fade?.let { drawRect(it) }
      }
    },
  )
}

private val dotStep = 24.dp
private val dotPadding = 6.dp

/**
 * The hero page indicator, ported from `PageDots` in `Labels.swift`: 6dp
 * dots on a 24dp step that stretch to a 16dp capsule when selected, on a
 * pill with a 44dp touch height. Tapping a dot selects it; dragging along
 * the rail, or holding it for 180ms, scrubs (as the Expo rail recognizers).
 * [weights] is read while drawing, so the dots follow a swipe without
 * recomposing. TalkBack reads one button per dot.
 */
@Composable
private fun HeroPageDots(
  count: Int,
  selected: Int,
  titles: List<String>,
  weights: () -> List<Double>,
  onSelect: (Int) -> Unit,
  onScrubStart: (Double) -> Unit,
  onScrub: (Double) -> Unit,
  onScrubEnd: (position: Double, success: Boolean) -> Unit,
  modifier: Modifier = Modifier,
  blur: BlurTarget? = null,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val active = palette.onArtwork.dotActive
  val inactive = palette.onArtwork.dotInactive
  var touching by remember { mutableStateOf(false) }
  // solid fallbacks swell a little under the finger; reduce motion keeps them still.
  val scale by animateFloatAsState(
    targetValue = if (touching && !reduceMotion) 1.05f else 1f,
    animationSpec = tween(if (touching) 110 else 150, easing = Motion.easeOutCurve),
    label = "dot rail press",
  )
  val select by rememberUpdatedState(onSelect)
  val scrubStart by rememberUpdatedState(onScrubStart)
  val scrub by rememberUpdatedState(onScrub)
  val scrubEnd by rememberUpdatedState(onScrubEnd)
  val railWidth = dotStep * count + dotPadding * 2
  val dotsLabel = stringResource(R.string.home_hero_dots)
  val dotsValue = stringResource(R.string.home_hero_dots_value, selected + 1, count)

  Box(
    modifier
      .size(railWidth, ControlMetrics.railHeight)
      .testTag("hero-dots")
      .semantics {
        contentDescription = dotsLabel
        stateDescription = dotsValue
        isTraversalGroup = true
      }
      .pointerInput(count, rtl) {
        val step = dotStep.toPx().toDouble()
        val pad = dotPadding.toPx().toDouble()
        val slop = HeroGesture.railSlop.dp.toPx()
        val failSlop = HeroGesture.railFailSlop.dp.toPx()
        fun position(x: Float): Double = HeroMotion.railPosition(x.toDouble(), pad, step, count, rtl)
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          // the press tick and swell come on touch-down, even when the finger only holds.
          touching = true
          haptics.play(HapticFeedback.railPress)
          var scrubbing = false
          var ended = false
          var x = down.position.x
          var last = down.uptimeMillis
          try {
            while (true) {
              val event = if (scrubbing) {
                awaitPointerEvent()
              } else {
                withTimeoutOrNull((HeroGesture.railHoldMillis - (last - down.uptimeMillis)).coerceAtLeast(0)) { awaitPointerEvent() }
              }
              if (event == null) {
                // a still hold starts the scrub where the finger rests.
                scrubbing = true
                scrubStart(position(x))
                continue
              }
              val change = event.changes.firstOrNull { it.id == down.id } ?: break
              last = change.uptimeMillis
              x = change.position.x
              if (!change.pressed) {
                // the final touch picks the dot, even when the last move never drew.
                if (scrubbing) scrubEnd(position(x), true) else select(position(x).roundToInt())
                ended = true
                change.consume()
                break
              }
              if (!scrubbing) {
                if (change.isConsumed || event.changes.count { it.pressed } > 1) break
                when (HeroGesture.claim(x - down.position.x, change.position.y - down.position.y, slop, failSlop)) {
                  // a vertical drag belongs to the Home scroll.
                  HeroGesture.Claim.vertical -> break
                  HeroGesture.Claim.horizontal -> {
                    scrubbing = true
                    scrubStart(position(x))
                  }
                  HeroGesture.Claim.none -> {
                    // the Home scroll sees this event after the rail; when it claims the drag, give it up.
                    if (awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id }?.isConsumed == true) break
                    continue
                  }
                }
              }
              change.consume()
              scrub(position(x))
            }
          } finally {
            touching = false
            if (scrubbing && !ended) scrubEnd(position(x), false)
          }
        }
      },
  ) {
    // rebuilt when the setting changes: changing a chain that holds the frosted blur hangs in Haze.
    key(rememberUsesLiquidGlass()) {
    Canvas(
      Modifier
        .align(Alignment.Center)
        .size(railWidth, ControlMetrics.railHeight - dotPadding * 2)
        // scale only the visual rail, leaving touch and scrub coordinates unscaled.
        .graphicsLayer {
          scaleX = scale
          scaleY = scale
        }
        // frosted over the artwork where android can blur it, the solid fill elsewhere; with liquid
        // glass on, it also gains the glass rim, as swift draws the rail on glass. it sits inside the
        // home list's recording, so it cannot take the lens.
        .controlGlass(
          CircleShape,
          blur,
          if (blur != null && blurAvailable) palette.secondary.copy(alpha = 0.6f) else palette.secondary,
          glass = null,
        ),
    ) {
      val step = dotStep.toPx()
      val pad = dotPadding.toPx()
      val height = 6.dp.toPx().roundToInt().toFloat()
      val values = weights()
      for (dot in 0 until count) {
        val weight = values.getOrElse(dot) { 0.0 }.toFloat()
        // whole pixels keep the inactive dots round.
        val width = (6.dp.toPx() + 10.dp.toPx() * weight).roundToInt().toFloat()
        val slot = if (rtl) count - 1 - dot else dot
        val center = pad + step * slot + step / 2
        val topLeft = Offset(center - width / 2, (size.height - height) / 2)
        val dotSize = Size(width, height)
        val radius = CornerRadius(height / 2)
        drawRoundRect(inactive, topLeft, dotSize, radius)
        if (weight > 0f) drawRoundRect(active, topLeft, dotSize, radius, alpha = weight.coerceIn(0f, 1f))
      }
    }
    }
    // one focusable, clickable node per dot for TalkBack and keyboards; touch goes to the rail gesture.
    Row(Modifier.padding(horizontal = dotPadding)) {
      for (dot in 0 until count) {
        val interaction = remember { MutableInteractionSource() }
        val label = stringResource(R.string.home_hero_dot, dot + 1, titles.getOrElse(dot) { "" })
        Box(
          Modifier
            .size(dotStep, ControlMetrics.railHeight)
            .focusRing(interaction, CircleShape)
            .focusable(interactionSource = interaction)
            .onKeyEvent { event ->
              val activate = event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.DirectionCenter || event.key == Key.Spacebar
              if (activate && event.type == KeyEventType.KeyUp) {
                select(dot)
                true
              } else {
                false
              }
            }
            .testTag("hero-slide-$dot")
            .semantics {
              contentDescription = label
              role = Role.Button
              this.selected = dot == selected
              onClick {
                select(dot)
                true
              }
            },
        )
      }
    }
  }
}

// MARK: Previews

internal val previewHeroItems = listOf(
  CatalogEntry(
    title = CatalogTitle(
      id = "tt11280740",
      kind = CatalogKind.series,
      name = "Severance",
      overview = "Mark leads a team of office workers whose memories have been surgically divided between their work and personal lives.",
      certification = "TV-MA",
      genres = listOf("Drama", "Mystery"),
    ),
  ),
  CatalogEntry(
    title = CatalogTitle(
      id = "tt15239678",
      kind = CatalogKind.movie,
      name = "Dune: Part Two",
      certification = "PG-13",
      genres = listOf("Science Fiction", "Adventure"),
    ),
  ),
  CatalogEntry(
    title = CatalogTitle(id = "tt14452776", kind = CatalogKind.series, name = "The Bear", genres = listOf("Comedy", "Drama")),
  ),
)

@Preview(widthDp = 390, heightDp = 700)
@Composable
private fun HeroCarouselPreview() {
  NavigatorTheme(darkTheme = true) {
    HeroCarousel(items = previewHeroItems, metrics = LayoutMetrics(DpSize(390.dp, 844.dp)), signIn = {})
  }
}

@Preview(widthDp = 1024, heightDp = 640)
@Composable
private fun HeroCarouselWidePreview() {
  NavigatorTheme(darkTheme = false) {
    HeroCarousel(items = previewHeroItems, metrics = LayoutMetrics(DpSize(1024.dp, 768.dp)), signIn = {})
  }
}
