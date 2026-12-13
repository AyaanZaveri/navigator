package app.navigator.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.ArtworkURL
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.HapticFeedback
import app.navigator.core.HeroPresentation
import app.navigator.core.Lucide
import app.navigator.core.PlayerArtwork
import app.navigator.core.Route
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.ArtworkParallax
import app.navigator.ui.components.ArtworkQuality
import app.navigator.ui.components.GlassFallback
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
import app.navigator.ui.components.focusRing
import app.navigator.ui.components.glassSurface
import app.navigator.ui.components.homeItem
import app.navigator.ui.components.loadHomeDetail
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * The full-bleed featured carousel at the top of Home, ported from
 * `HeroCarousel.swift`.
 *
 * Slides crossfade rather than slide: the artwork blends between the two
 * slides under the finger while each slide's copy drifts a short way and
 * fades. A [HorizontalPager] owns the drag, the fling and the snap (the
 * Swift version runs its own pan and display link); [HeroFrame.pager] maps
 * the pager position onto the Swift composition, and every per-frame value
 * is read in draw lambdas, so a swipe never recomposes the slides.
 *
 * - The current slide and its two neighbors stay composed; once the first
 *   backdrop is ready, the others warm in the background.
 * - A tap on the artwork, logo or text opens the title; a tap that stops a
 *   moving carousel only stops it. TalkBack uses View instead.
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
  val pagerState = rememberPagerState(initialPage = HeroLoop.startPage(count)) { HeroLoop.pageCount(count) }

  var details by remember { mutableStateOf(emptyMap<String, CatalogTitle>()) }
  // titles whose fresh metadata already arrived during this visit.
  var refreshed by remember { mutableStateOf(emptySet<String>()) }
  var ready by remember { mutableStateOf(emptySet<String>()) }
  var warmRail by remember { mutableStateOf(false) }
  var transition by remember { mutableStateOf<HeroTransition?>(null) }
  var scrub by remember { mutableStateOf<RailScrub?>(null) }
  var resolving by remember { mutableStateOf(false) }
  var playError by remember { mutableStateOf<String?>(null) }
  val ticks = remember { TickGate() }

  val selected = HeroLoop.index(pagerState.currentPage, count)

  // one composition per frame, shared by every slide's draw lambda.
  val frameState = remember(pagerState) {
    derivedStateOf {
      val list = currentItems
      val n = list.size
      val rail = scrub
      val settle = transition
      when {
        rail != null -> {
          val loaded = list.indices.filterTo(HashSet()) { list[it].id in ready }
          HeroFrame.rail(n, rail.position, loaded, fallback = HeroLoop.index(pagerState.currentPage, n))
        }
        settle != null && settle.from.weights.size == n ->
          settle.from.toward(settle.index, settle.side, settle.fraction.value.toDouble())
        else -> HeroFrame.pager(n, pagerState.currentPage + pagerState.currentPageOffsetFraction.toDouble())
      }
    }
  }
  // the dots stay under the finger during a scrub, even over slides that have not loaded.
  val dotWeights: () -> List<Double> = remember(frameState) {
    {
      val rail = scrub
      if (rail != null) HeroFrame.rail(currentItems.size, rail.position).weights else frameState.value.weights
    }
  }
  val visibleSlides by remember(frameState) { derivedStateOf { frameState.value.visibleSlides } }
  val composed = (HeroLoop.neighbors(selected, count) + visibleSlides).filter { it in items.indices }.sorted()

  fun merged(entry: CatalogEntry): CatalogEntry =
    CatalogEntry(title = CatalogTitle.merge(entry.title, details[entry.id]) ?: entry.title, libraryItemID = entry.libraryItemID)

  fun current(): CatalogEntry = merged(currentItems[HeroLoop.index(pagerState.currentPage, currentItems.size)])

  // the hero opens its title with the standard push, not the card zoom; the
  // page draws the hero's backdrop and logo from the image cache on its first frame.
  fun openCurrent() {
    haptics.play(HapticFeedback.impact)
    val entry = current()
    router?.open(Route.title(entry.homeItem), artwork = catalogTitleArtwork(entry.title))
  }

  fun play() {
    val current = service
    if (current == null) return signIn()
    if (resolving) return
    val entry = current()
    val item = entry.homeItem
    // a title outside the library has no jellyfin item to play yet.
    if (item.id.startsWith("tt")) return openCurrent()
    // the catalog summary has no library images, so the hero's art stands in on the player's loading screen.
    val artwork = PlayerArtwork(backdrop = ArtworkURL.hero(entry.title).firstOrNull(), logo = entry.title.logo)
    haptics.play(HapticFeedback.impact)
    resolving = true
    scope.launch {
      try {
        val target = current.playTarget(item)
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

  // a dot tap or scrub release crossfades straight to the slide, as swift
  // settles toward it, instead of paging through every slide between.
  fun settle(index: Int, from: HeroFrame, millis: Int, tick: Boolean) {
    val n = currentItems.size
    if (index !in 0 until n) return
    val origin = HeroLoop.index(pagerState.currentPage, n)
    if (index == origin && scrub == null && transition == null) return
    scrub = null
    if (tick) haptics.play(HapticFeedback.carousel)
    val target = HeroLoop.page(index, pagerState.currentPage, n)
    ticks.expected = target
    val next = if (reduceMotion) null else HeroTransition(from, index, side = if (index >= origin) 1.0 else -1.0)
    transition = next
    scope.launch {
      pagerState.scrollToPage(target)
      if (next == null) return@launch
      next.fraction.animateTo(1f, tween(millis, easing = { HeroMotion.easeOut(it.toDouble()).toFloat() }))
      if (transition === next) transition = null
    }
  }

  LaunchedEffect(pagerState) {
    // one tick each time the slide under the midpoint changes during a swipe.
    launch {
      snapshotFlow { pagerState.currentPage }.drop(1).collect { page ->
        if (ticks.expected == page) ticks.expected = null else haptics.play(HapticFeedback.carousel)
      }
    }
    // a new drag takes over from a dot settle or scrub.
    launch {
      pagerState.interactionSource.interactions.collect { interaction ->
        if (interaction is DragInteraction.Start) {
          transition = null
          scrub = null
        }
      }
    }
  }

  // new featured titles keep the slide on screen when it is still there.
  var shownIDs by remember { mutableStateOf(ids) }
  LaunchedEffect(ids) {
    if (ids == shownIDs) return@LaunchedEffect
    val keep = shownIDs.getOrNull(HeroLoop.index(pagerState.currentPage, shownIDs.size))
    shownIDs = ids
    details = details.filterKeys { it in ids }
    refreshed = refreshed.filterTo(HashSet()) { it in ids }
    transition = null
    scrub = null
    val target = HeroLoop.startPage(ids.size, ids.indexOf(keep).coerceAtLeast(0))
    ticks.expected = target
    pagerState.scrollToPage(target)
  }

  // the current slide first, then its neighbors, so a swipe lands on the
  // provider's backdrop instead of swapping to it on arrival.
  val currentID = items.getOrNull(selected)?.id
  LaunchedEffect(currentID, titleRevision) {
    val metadata = (container ?: return@LaunchedEffect).metadataSettings.client
    val list = currentItems
    for (index in listOf(selected, selected + 1, selected - 1).map { HeroLoop.index(it, list.size) }.distinct()) {
      val entry = list.getOrNull(index) ?: continue
      if (entry.id in refreshed) continue
      entry.loadHomeDetail(metadata) { details = details + (entry.id to it) }
      refreshed = refreshed + entry.id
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

  // after the first backdrop, warm the other slides' backdrops and blur
  // planes in order, so a swipe or dot tap never lands on a blank slide.
  val artworkHeight = (metrics.heroHeight - 4.dp).coerceAtLeast(1.dp)
  LaunchedEffect(warmRail, ids, metrics.width, artworkHeight) {
    if (!warmRail) return@LaunchedEffect
    val size = DpSize(metrics.width, artworkHeight)
    for (index in HeroLoop.order(selected, count)) {
      val url = ArtworkURL.hero(merged(currentItems[index]).title).firstOrNull() ?: continue
      ProgressiveArtwork.prewarm(url, ArtworkQuality.carousel, size, density.density)
    }
  }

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
        .clipToBounds()
        .clearAndSetSemantics {},
    ) {
      for (index in composed) {
        val entry = items[index]
        key(entry.id) {
          ProgressiveArtwork(
            sources = ArtworkURL.hero(merged(entry).title),
            quality = ArtworkQuality.carousel,
            identity = entry.id,
            reveal = !warmRail && index == selected,
            parallax = parallax,
            onReady = {
              ready = ready + entry.id
              if (entry.id == currentItems.getOrNull(HeroLoop.index(pagerState.currentPage, currentItems.size))?.id) warmRail = true
            },
            modifier = Modifier
              .fillMaxSize()
              // slides draw in index order, each over the ones before it.
              .graphicsLayer { alpha = frameState.value.artworkOpacity(index).toFloat() },
          )
        }
      }
      HeroBlend(wide = wide, light = light, modifier = Modifier.fillMaxSize())
    }

    if (count > 1) {
      HorizontalPager(
        state = pagerState,
        modifier = Modifier
          .fillMaxSize()
          .clearAndSetSemantics {}
          .pointerInput(pagerState) {
            var stopped = false
            detectTapGestures(
              onPress = { stopped = pagerState.isScrollInProgress || transition != null || scrub != null },
              onTap = { if (!stopped) openCurrent() },
            )
          },
        beyondViewportPageCount = 0,
        flingBehavior = PagerDefaults.flingBehavior(
          state = pagerState,
          snapAnimationSpec = Motion.spring(HeroMotion.swipeSettleMillis / 1000f),
          snapPositionalThreshold = HeroMotion.swipeThreshold,
        ),
      ) {
        Spacer(Modifier.fillMaxSize())
      }
    } else {
      Spacer(
        Modifier
          .fillMaxSize()
          .clearAndSetSemantics {}
          .pointerInput(Unit) { detectTapGestures(onTap = { openCurrent() }) },
      )
    }

    Column(
      Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .padding(horizontal = metrics.heroPadding)
        .padding(bottom = metrics.heroBottomGap),
      horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
    ) {
      // taps pass through the copy to the pager underneath.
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
              modifier = Modifier
                .graphicsLayer {
                  val frame = frameState.value
                  alpha = frame.copyWeights[index].coerceAtLeast(0.0).pow(1.35).toFloat()
                  translationX = if (reduceMotion) 0f else (frame.offsets[index] * direction * travel).toFloat()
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
        )
      }

      if (count > 1) {
        HeroPageDots(
          count = count,
          selected = selected,
          titles = remember(items, details) { items.map { merged(it).title.name } },
          weights = dotWeights,
          onSelect = { index -> settle(index, frameState.value, HeroMotion.tapSettleMillis, tick = index != selected) },
          onScrub = { position ->
            val rail = scrub ?: RailScrub(detent = selected, position = selected.toDouble())
            if (scrub == null) transition = null
            val detent = if (position >= rail.detent) kotlin.math.floor(position).toInt() else kotlin.math.ceil(position).toInt()
            if (detent != rail.detent) haptics.play(HapticFeedback.railDot)
            scrub = RailScrub(detent = detent, position = position)
          },
          onRelease = { index ->
            val tick = index != (scrub?.detent ?: selected) && index != selected
            settle(index, frameState.value, HeroMotion.scrubSettleMillis, tick)
          },
          onCancel = { settle(selected, frameState.value, HeroMotion.scrubSettleMillis, tick = false) },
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

/** A dot tap or scrub release: the composition it starts from and the slide it settles on. */
@Stable
private class HeroTransition(val from: HeroFrame, val index: Int, val side: Double) {
  val fraction = Animatable(0f)
}

/** The rail position under the finger and the dot it last ticked on. */
private data class RailScrub(val detent: Int, val position: Double)

/** The page a dot settle scrolls to, so its page change does not tick a second time. */
private class TickGate {
  var expected: Int? = null
}

/** The wordmark, the facts and, on wide windows, the synopsis of one slide. */
@Composable
private fun HeroCopy(entry: CatalogEntry, metrics: LayoutMetrics, waitsForLogo: Boolean, modifier: Modifier = Modifier) {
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
 * the rail scrubs. [weights] is read while drawing, so the dots follow a
 * swipe without recomposing. TalkBack reads one button per dot.
 */
@Composable
private fun HeroPageDots(
  count: Int,
  selected: Int,
  titles: List<String>,
  weights: () -> List<Double>,
  onSelect: (Int) -> Unit,
  onScrub: (Double) -> Unit,
  onRelease: (Int) -> Unit,
  onCancel: () -> Unit,
  modifier: Modifier = Modifier,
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
  val scrub by rememberUpdatedState(onScrub)
  val release by rememberUpdatedState(onRelease)
  val cancel by rememberUpdatedState(onCancel)
  val railWidth = dotStep * count + dotPadding * 2
  val dotsLabel = stringResource(R.string.home_hero_dots)
  val dotsValue = stringResource(R.string.home_hero_dots_value, selected + 1, count)

  Box(
    modifier
      .size(railWidth, ControlMetrics.railHeight)
      .graphicsLayer {
        scaleX = scale
        scaleY = scale
      }
      .testTag("hero-dots")
      .semantics {
        contentDescription = dotsLabel
        stateDescription = dotsValue
        isTraversalGroup = true
      }
      .pointerInput(count, rtl) {
        val step = dotStep.toPx()
        val pad = dotPadding.toPx()
        val slop = 3.dp.toPx()
        fun position(x: Float): Double {
          val raw = ((x - pad) / step - 0.5f).toDouble().coerceIn(0.0, (count - 1).toDouble())
          return if (rtl) (count - 1) - raw else raw
        }
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          touching = true
          haptics.play(HapticFeedback.railPress)
          var scrubbing = false
          try {
            while (true) {
              val event = awaitPointerEvent()
              val change = event.changes.firstOrNull { it.id == down.id } ?: break
              if (!change.pressed) {
                val target = position(change.position.x).roundToInt()
                if (scrubbing) release(target) else select(target)
                scrubbing = false
                change.consume()
                break
              }
              // the page scroll took a vertical drag: give it up.
              if (change.isConsumed && !scrubbing) break
              if (!scrubbing && abs(change.position.x - down.position.x) > slop) scrubbing = true
              if (scrubbing) {
                change.consume()
                scrub(position(change.position.x))
              }
            }
          } finally {
            touching = false
            if (scrubbing) cancel()
          }
        }
      },
  ) {
    Canvas(
      Modifier
        .align(Alignment.Center)
        .size(railWidth, ControlMetrics.railHeight - dotPadding * 2)
        .glassSurface(CircleShape, fallback = GlassFallback.Fill(palette.secondary), target = null),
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
