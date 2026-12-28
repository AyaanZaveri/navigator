package app.navigator.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.ArtworkURL
import app.navigator.core.CardArtwork
import app.navigator.core.CardArtworkCache
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.ContinueWatchingEntry
import app.navigator.core.EpisodeCoordinates
import app.navigator.core.HapticFeedback
import app.navigator.core.HomeDetailCache
import app.navigator.core.Lucide
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.MetadataClient
import app.navigator.core.Route
import app.navigator.core.Wordmark
import app.navigator.core.runCatchingCancellable
import app.navigator.core.SeerrTitle
import app.navigator.platform.LocalHaptics
import app.navigator.player.PlaybackPrefetch
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.FixedPalette
import app.navigator.ui.theme.LocalPalette
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Palette
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.textShadow
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// MARK: Poster card

/**
 * A 2:3 poster with its title and year (`mobile/components/media/media-card.tsx`),
 * ported from `MediaCard` in `MediaCards.swift`. Tapping opens the title page;
 * the card presses to 97% with no ripple (mobile DESIGN.md, media cards).
 * Press and hold lifts the card with its menu ([cardMenuButton]) for title
 * details or direct playback.
 *
 * A TMDB or Cinemeta title ([artworkTitle]) draws a textless TMDB poster
 * with its logo near the bottom over a soft blur, so every card reads the
 * same way. The first genre sits under the logo, as on Apple TV. TMDB rows
 * carry that poster. A Cinemeta title looks it up when a TMDB token is set.
 * With no textless poster, a textless backdrop cropped around its subject
 * ([PosterCrop]) stands in under the logo. Without either, or for a Jellyfin
 * library poster, the card shows the ordinary poster.
 *
 * TalkBack reads one element: the title, year and type (and the genre on a
 * composed poster), with "Play" as a custom action.
 *
 * [preferPressScale] is kept for the Swift call sites. Android has no zoom
 * transition, so every card presses to scale.
 */
@Composable
fun MediaCard(
  item: MediaItem,
  width: Dp,
  modifier: Modifier = Modifier,
  /** Adds "Movie" or "TV series" after the year. */
  showType: Boolean = false,
  titleLines: Int = 1,
  /** A Search or catalog title: opens its catalog route and shows its poster. */
  catalog: CatalogEntry? = null,
  onOpen: (() -> Unit)? = null,
  catalogPoster: String? = null,
  @Suppress("UNUSED_PARAMETER") preferPressScale: Boolean = false,
  zoomSource: String? = null,
  /**
   * The TMDB or Cinemeta title whose textless poster and logo the card
   * draws. Null for Jellyfin library artwork, which stays as the server
   * draws it.
   */
  artworkTitle: CatalogTitle? = null,
  /**
   * Draws a 16:9 card with this art instead of the poster (the collection
   * rail). The caption and the tap and hold stay the same.
   */
  wideArt: WideCardArt? = null,
) {
  val inspection = LocalInspectionMode.current
  val container = if (inspection) null else LocalAppContainer.current
  val router = if (inspection) null else LocalAppRouter.current
  val haptics = LocalHaptics.current
  val density = LocalDensity.current.density
  val reduceMotion = NavigatorTheme.reduceMotion
  // collected so the server poster follows sign in and provider changes.
  val service = container?.appModel?.service?.collectAsStateWithLifecycle()?.value
  val titleRevision = container?.metadataSettings?.titleRevision?.collectAsStateWithLifecycle()?.value ?: 0
  val tmdbRevision = container?.metadataSettings?.tmdbRevision?.collectAsStateWithLifecycle()?.value ?: 0

  // a textless poster and logo found for a title that carries none.
  // read the memory cache synchronously so remounts and rail recycling never flash the uncomposed poster.
  val artworkCacheKey = artworkTitle?.let { CardArtworkCache.key(it.kind, it.id, tmdbRevision) }
  var foundArtwork by remember(artworkCacheKey) {
    mutableStateOf(artworkCacheKey?.let(CardArtworkCache.shared::cached))
  }
  // true only when the card had to wait for its lookup. home prefetches its rows, so most cards never do.
  var landedLate by remember(artworkCacheKey) { mutableStateOf(false) }

  val composed = composedArtwork(artworkTitle, foundArtwork)
  val genre = artworkTitle?.genres?.firstOrNull { it.isNotEmpty() }
  // a tmdb title carries its textless art; a cinemeta title looks it up.
  val needsLookup = artworkTitle != null && needsCardArtwork(artworkTitle)
  val lookupID = if (needsLookup) "${artworkTitle.kind.rawValue}:${artworkTitle.id}-$titleRevision-$tmdbRevision" else null
  // the card shows only its final art: while a lookup is out it keeps its plain surface, and the
  // ordinary poster shows only when the title has no textless poster or the lookup times out.
  var lookupSettled by remember(artworkCacheKey, lookupID) {
    mutableStateOf(lookupID == null || container == null || foundArtwork != null)
  }
  LaunchedEffect(lookupID) {
    val title = artworkTitle ?: return@LaunchedEffect
    if (lookupID == null || container == null) return@LaunchedEffect
    val client = container.metadataSettings.client
    if (!client.findsCardArtwork) {
      foundArtwork = null
      lookupSettled = true
      return@LaunchedEffect
    }
    val key = artworkCacheKey ?: return@LaunchedEffect
    // already showing the composed poster from the cache: nothing to swap.
    if (foundArtwork != null && CardArtworkCache.shared.cached(key) == foundArtwork) return@LaunchedEffect
    val started = System.nanoTime()
    val timeout = launch {
      delay(CARD_ARTWORK_WAIT_MILLIS)
      lookupSettled = true
    }
    val found = lookUpCardArtwork(client, title, key)
    // the logo and the poster's blur planes too, so poster, blur, logo and genre show together.
    composedArtwork(title, found)?.let { prepareComposedPoster(it, width, density) }
    timeout.cancel()
    // a card that timed out already shows its ordinary poster, and never swaps it.
    if (lookupSettled) return@LaunchedEffect
    landedLate = System.nanoTime() - started > lateLookupNanos
    foundArtwork = found
    lookupSettled = true
  }

  // the composed poster dissolves in over the ordinary one only when a lookup
  // lands late. a card whose artwork is cached starts at full opacity and stays.
  val composedAlpha = remember(artworkCacheKey) { Animatable(if (composed != null) 1f else 0f) }
  LaunchedEffect(composed != null) {
    when {
      composed == null -> composedAlpha.snapTo(0f)
      reduceMotion || !landedLate -> composedAlpha.snapTo(1f)
      else -> composedAlpha.animateTo(1f, Motion.reveal())
    }
  }

  val zoomID = zoomSource ?: "poster-${catalog?.id ?: item.id}"
  val posterSources = remember(catalogPoster, catalog, item.poster, width, density, service) {
    ArtworkURL.candidates(listOf(catalogPoster ?: catalog?.title?.poster), ArtworkURL.Usage.poster, pixelWidth = (width.value * density).toDouble()) +
      listOfNotNull(container?.appModel?.artworkURL(item.poster, width.value, density))
  }
  // cinemeta has no poster for some titles. seerr sends tmdb's, without a tmdb token, so a card with nothing to
  // draw asks it before it gives up.
  val seerrSession = container?.seerr?.session?.collectAsStateWithLifecycle()?.value
  val seerrPoster: (suspend () -> String?)? = remember(catalog, seerrSession, container, titleRevision, width, density) {
    if (container == null || catalog == null || seerrSession == null) {
      null
    } else {
      suspend {
        val poster = container.seerr.poster(SeerrTitle(catalog.title), container.metadataSettings.client)
        ArtworkURL.candidates(listOf(poster), ArtworkURL.Usage.poster, pixelWidth = (width.value * density).toDouble()).firstOrNull()
      }
    }
  }
  val pageArtwork = remember(catalog) { catalog?.let { catalogTitleArtwork(it.title) } }
  val pressBegan = rememberTitlePrefetch(catalog?.title, item = if (catalog == null) item else catalog.libraryPageItem, artwork = pageArtwork)

  fun open() {
    haptics.play(HapticFeedback.selection)
    onOpen?.invoke()
    router?.open(catalog?.let { Route.CatalogTitle(it) } ?: Route.title(item), zoomSourceID = zoomID, artwork = pageArtwork)
  }

  val year = item.year?.toString()
  val type = if (showType) stringResource(if (item.kind == MediaKind.series) R.string.media_card_tv_series else R.string.media_card_movie) else null
  val subtitle = listOfNotNull(year, type).joinToString(" · ")
  val spoken = (listOf(item.name) + listOfNotNull(subtitle, if (composed == null) null else genre).filter { it.isNotEmpty() })
    .joinToString(", ")
  val playLabel = stringResource(R.string.media_card_play)
  // the same hold as every title card: go to the title, or play it.
  val menuTarget = TitleCardTarget(item, catalog, artworkTitle)
  val menu = rememberTitleCardMenu(menuTarget, onOpen)

  Box(modifier.width(width)) {
    Column(
      Modifier
        .width(width)
        .testTag(catalog?.let { "media-card-${it.id}" } ?: "poster-${item.id}")
        // a hold shrinks the poster to 93% and lifts it with its menu (mobile card-menu.tsx).
        .titleCardMenu(menu, menuTarget, onClick = ::open, label = item.name, onPressBegan = pressBegan)
        .semantics {
          contentDescription = spoken
          customActions = listOf(CustomAccessibilityAction(playLabel) { menu.play(); true })
        },
    ) {
      if (wideArt != null) {
        val shape = RoundedCornerShape(Radius.large)
        val size = Modifier.size(width, (width.value * 9 / 16).roundToInt().dp)
        if (wideArt.logo != null) {
          // the poster card's treatment turned 16:9: the logo near the foot over the lower
          // blur and dark shade, since a centered logo lost its contrast on a sunlit backdrop.
          // the lettered backdrop is the fallback.
          CompositionLocalProvider(LocalPalette provides Palette.dark) {
            Box(size.clip(shape).clearAndSetSemantics {}) {
              ProgressiveArtwork(
                sources = wideArt.sources,
                quality = ArtworkQuality.poster,
                identity = item.id,
                modifier = Modifier.matchParentSize(),
              )
              TitleWordmark(
                url = wideArt.logo,
                title = item.name,
                slot = DpSize((width.value * 0.56f).roundToInt().dp, (width.value * 0.15f).roundToInt().dp),
                alignment = Alignment.BottomCenter,
                fallbackRole = TypeRole.resumeWordmarkFallback,
                fallbackColor = Color.White,
                modifier = Modifier
                  .align(Alignment.BottomCenter)
                  .padding(bottom = (width.value * 0.05f).roundToInt().dp),
              )
            }
          }
        } else {
          ArtworkImage(
            sources = wideArt.sources,
            identity = item.id,
            shape = shape,
            modifier = size.clip(shape).clearAndSetSemantics {},
          )
        }
      } else {
        PosterFace(
          item = item,
          width = width,
          pending = !lookupSettled && composed == null,
          composed = composed,
          composedAlpha = { composedAlpha.value },
          genre = genre,
          posterSources = posterSources,
          morePosters = seerrPoster,
        )
      }
      Column(
        Modifier
          .padding(top = Spacing.s)
          .width(width)
          .clearAndSetSemantics {},
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
      ) {
        Text(
          item.name,
          style = TypeRole.cardTitle.style,
          color = NavigatorTheme.palette.foreground,
          maxLines = titleLines,
          overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotEmpty()) {
          Text(
            subtitle,
            style = TypeRole.cardSubtitle.style.copy(fontFeatureSettings = "tnum"),
            color = NavigatorTheme.palette.mutedForeground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
    TitleCardMenuHost(menu)
  }
}

/** Two frames at 60 Hz: a lookup slower than this replaced a poster already on screen. */
private const val lateLookupNanos = 32_000_000L

/** How long a card waits for its textless poster before it shows the ordinary poster instead. */
private const val CARD_ARTWORK_WAIT_MILLIS = 6_000L

/**
 * Decodes a composed poster's blur planes and its logo with the ink
 * measurement, as [CardArtWarmer] does, so the card shows them on the
 * frame its poster appears.
 */
private suspend fun prepareComposedPoster(art: ComposedPoster, width: Dp, density: Float) {
  val pipeline = ImagePipeline.shared ?: return
  val size = DpSize(width, (width.value * 1.5f).roundToInt().dp)
  coroutineScope {
    launch { runCatchingCancellable { ProgressiveArtwork.prewarm(art.poster, ArtworkQuality.poster, size, density) } }
    art.logo?.let(ArtworkURL::cardLogo)?.let { logo ->
      launch { runCatchingCancellable { if (pipeline.image(logo) != null) pipeline.wordmark(logo) } }
    }
  }
}

/**
 * Starts the card artwork lookups for these titles as soon as they arrive,
 * so cards further along a grid or rail draw the composed poster on their
 * first frame. The lookups run in the cache's own scope and outlive the
 * screen; titles already cached or in flight are skipped. With a
 * [cardWidth], the cards' posters and logos are warmed once the lookups
 * land ([CardArtWarmer]).
 */
@Composable
fun PrefetchCardArtwork(titles: List<CatalogTitle>, cardWidth: Dp? = null, memory: Int = CardArtWarmer.ROW_MEMORY) {
  if (LocalInspectionMode.current) return
  val container = LocalAppContainer.current
  val tmdbRevision by container.metadataSettings.tmdbRevision.collectAsStateWithLifecycle()
  val density = LocalDensity.current.density
  LaunchedEffect(titles, tmdbRevision, cardWidth) {
    if (titles.isEmpty()) return@LaunchedEffect
    val lookups = CardArtworkCache.shared.prefetch(titles, container.metadataSettings.client, tmdbRevision)
    if (cardWidth == null) return@LaunchedEffect
    // the cards' own images come next, so a card that scrolls in draws its logo with its poster.
    lookups.join()
    CardArtWarmer.warm(
      listOf(titles), tmdbRevision, cardWidth, density,
      findsCardArtwork = container.metadataSettings.client.findsCardArtwork, memory = memory, lookedUp = true,
    )
  }
}

/** True for a title that carries no textless art, so a card looks it up. A tmdb title carries its own. */
internal fun needsCardArtwork(title: CatalogTitle): Boolean = title.textlessPoster == null && title.textlessBackdrop == null

/**
 * Looks up a title's card artwork through the cache Home shares, then loads
 * the poster it would draw, so a card swaps only to art that draws on its
 * first frame. Null when nothing was found or the poster did not load.
 * Downloads cards call this too, so both match.
 */
internal suspend fun lookUpCardArtwork(client: MetadataClient, title: CatalogTitle, key: String): CardArtwork? {
  val found = CardArtworkCache.shared.artwork(key) { runCatchingCancellable { client.cardArtwork(title) }.getOrNull() }
  val poster = found?.textlessPoster ?: found?.takeIf { it.logo != null }?.textlessBackdrop?.let(PosterCrop::url)
  val pipeline = ImagePipeline.shared
  if (poster != null && pipeline != null && !pipeline.isCached(poster)) {
    pipeline.load(poster) ?: return null
  }
  return found
}

/** A textless poster and the logo drawn over it. */
internal data class ComposedPoster(val poster: String, val logo: String?)

/**
 * The textless poster and logo, when the title has them or a lookup found
 * them. With no textless poster, a textless backdrop cropped to 2:3 stands
 * in, but only under a logo: a scene with the title in plain text reads
 * worse than the studio poster.
 */
internal fun composedArtwork(title: CatalogTitle?, found: CardArtwork?): ComposedPoster? {
  title ?: return null
  title.textlessPoster?.let { return ComposedPoster(it, title.logo ?: found?.logo) }
  val logo = found?.logo ?: title.logo
  found?.textlessPoster?.let { return ComposedPoster(it, logo) }
  val crop = (found?.textlessBackdrop ?: title.textlessBackdrop)?.let(PosterCrop::url)
  if (logo != null && crop != null) return ComposedPoster(crop, logo)
  return null
}

@Composable
private fun PosterFace(
  item: MediaItem,
  width: Dp,
  pending: Boolean,
  composed: ComposedPoster?,
  composedAlpha: () -> Float,
  genre: String?,
  posterSources: List<String>,
  morePosters: (suspend () -> String?)?,
) {
  val shape = RoundedCornerShape(Radius.large)
  val height = (width.value * 1.5f).roundToInt().dp
  Box(
    Modifier
      .size(width, height)
      .clip(shape)
      // the ci frame check: did the card draw its final art, not a waiting surface, on its first frame?
      .traceFirstFrame("poster-card") {
        val shown = composed?.poster ?: posterSources.firstOrNull()
        !pending && shown != null && ImagePipeline.shared?.isCached(shown) == true
      }
      .clearAndSetSemantics {},
  ) {
    if (composed == null && !pending) {
      ArtworkImage(sources = posterSources, identity = item.id, shape = shape, fallback = morePosters, modifier = Modifier.matchParentSize())
    } else if (composed == null || composedAlpha() < 1f) {
      // the card's plain surface while its final art is on the way, and under it as it dissolves in:
      // never the ordinary poster first.
      Box(Modifier.matchParentSize().background(NavigatorTheme.palette.muted, shape))
    }
    if (composed != null) {
      // the composed poster is always dark, so its wordmark treats logos for a dark surface.
      CompositionLocalProvider(LocalPalette provides Palette.dark) {
        Box(
          Modifier
            .matchParentSize()
            .graphicsLayer { alpha = composedAlpha() },
        ) {
          ProgressiveArtwork(
            sources = listOf(composed.poster),
            quality = ArtworkQuality.poster,
            identity = item.id,
            modifier = Modifier.matchParentSize(),
          )
          Column(
            Modifier
              .align(Alignment.BottomCenter)
              .padding(bottom = (width.value * (if (genre == null) 0.1f else 0.07f)).roundToInt().dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy((width.value * 0.055f).roundToInt().dp),
          ) {
            TitleWordmark(
              // the same small copy CardArtWarmer decodes, so a warmed logo draws on the first frame.
              url = composed.logo?.let(ArtworkURL::cardLogo),
              title = item.name,
              slot = DpSize((width.value * 0.8f).roundToInt().dp, (width.value * 0.34f).roundToInt().dp),
              alignment = Alignment.BottomCenter,
              fallbackRole = TypeRole.resumeWordmarkFallback,
              fallbackColor = Color.White,
              opticalSize = { aspect, bounds -> Wordmark.posterCardSize(width.value.toDouble(), aspect, bounds) },
            )
            if (genre != null) GenreLabel(genre)
          }
          Box(
            Modifier
              .matchParentSize()
              .border(1.dp, NavigatorTheme.palette.imageOutline, shape),
          )
        }
      }
    }
  }
}

/** The genre under a composed poster's logo. The card has a fixed size, so it grows with font size only one step. */
@Composable
private fun GenreLabel(genre: String) {
  val density = LocalDensity.current
  CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.15f))) {
    Text(
      genre,
      style = TypeRole.chip.style.copy(
        shadow = textShadow(alpha = 0.4f, radius = 4.dp, offsetY = 1.dp),
      ),
      color = Color.White.copy(alpha = 0.8f),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/**
 * A loading stand-in the size of a [MediaCard]: the poster, a title bar on
 * the title's line and, with [subtitle], a shorter bar on the year's line,
 * so real cards replace it without moving. Hide groups of skeletons from
 * TalkBack and label the group instead ("Loading results").
 */
@Composable
fun PosterCardSkeleton(width: Dp, modifier: Modifier = Modifier, subtitle: Boolean = true) {
  val palette = NavigatorTheme.palette
  val density = LocalDensity.current
  Column(modifier.width(width), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
    Box(
      Modifier
        .padding(bottom = Spacing.s - Spacing.xxs)
        .size(width, width * 1.5f)
        .background(palette.skeleton, RoundedCornerShape(Radius.large)),
    )
    SkeletonBar(width * 0.8f, 12.dp, with(density) { TypeRole.cardTitle.style.lineHeight.toDp() })
    if (subtitle) SkeletonBar(width * 0.45f, 10.dp, with(density) { TypeRole.cardSubtitle.style.lineHeight.toDp() })
  }
}

@Composable
private fun SkeletonBar(width: Dp, height: Dp, line: Dp) {
  Box(Modifier.height(line), contentAlignment = Alignment.CenterStart) {
    Box(
      Modifier
        .size(width, height)
        .background(NavigatorTheme.palette.skeleton, RoundedCornerShape(height / 2)),
    )
  }
}

// MARK: Continue Watching card

/** The logo a Continue Watching card draws: the title's, or Metahub's by IMDb id. */
internal fun continueLogo(title: CatalogTitle): String = title.logo ?: "https://images.metahub.space/logo/medium/${title.id}/img"

/**
 * A dark 16:9 resume card (`mobile/components/home/continue-watching.tsx`),
 * ported from `ContinueCard` in `MediaCards.swift`: the backdrop with a lower
 * blur, the title's logo centered (or its name when there is none), and a
 * row with the progress track, the episode code and the time left. Tapping
 * opens the saved title or episode. Press and hold lifts it with Resume,
 * the title page and Remove ([cardMenuButton]).
 *
 * TalkBack reads "Resume Severance, S2 • E3, 37 minutes left", with Resume,
 * the title page and Remove as custom actions. [remove] hides the card at
 * once; the feed then asks the server.
 */
@Composable
fun ContinueCard(
  entry: ContinueWatchingEntry,
  width: Dp,
  modifier: Modifier = Modifier,
  remove: () -> Unit,
) {
  val inspection = LocalInspectionMode.current
  val container = if (inspection) null else LocalAppContainer.current
  val router = if (inspection) null else LocalAppRouter.current
  val haptics = LocalHaptics.current
  val density = LocalDensity.current.density
  val titleRevision = container?.metadataSettings?.titleRevision?.collectAsStateWithLifecycle()?.value ?: 0
  // read so the server backdrop follows sign in.
  val service = container?.appModel?.service?.collectAsStateWithLifecycle()?.value

  val height = (width.value * 9 / 16).roundToInt().dp
  val cachedDetail = remember(entry.id, titleRevision) {
    HomeDetailCache.shared.cached(entry.entry.title.kind, entry.entry.title.id, titleRevision)
  }
  var detail by remember(entry.id, titleRevision) { mutableStateOf(cachedDetail) }
  LaunchedEffect(entry.id, titleRevision) {
    container ?: return@LaunchedEffect
    entry.entry.loadHomeDetail(container.metadataSettings.client) { loaded ->
      // warm the replacement backdrop and its blur planes before swapping sources, so the card never blanks to black.
      val merged = CatalogTitle.merge(entry.entry.title, loaded) ?: loaded
      val preferred = (
        ArtworkURL.candidates(listOf(merged.textlessBackdrop), ArtworkURL.Usage.episode) +
          ArtworkURL.candidates(listOf(loaded.backdrop, entry.entry.title.backdrop, loaded.poster, entry.entry.title.poster), ArtworkURL.Usage.episode)
        ).firstOrNull()
      if (preferred != null) {
        ProgressiveArtwork.prewarm(preferred, ArtworkQuality.resume, DpSize(width, height), density)
      }
      detail = loaded
    }
  }

  val item = entry.playableItem
  val catalog = CatalogTitle.merge(entry.entry.title, detail) ?: entry.entry.title
  val title = catalog.name
  val shape = RoundedCornerShape(Radius.card)
  // mobile's resumeArtwork: a textless backdrop first, then the ordinary
  // backdrop and poster, at the 16:9 card size.
  val artwork = remember(catalog, detail, entry, width, density, service) {
    (
      ArtworkURL.candidates(listOf(catalog.textlessBackdrop), ArtworkURL.Usage.episode) +
        ArtworkURL.candidates(
          listOf(detail?.backdrop, entry.entry.title.backdrop, detail?.poster, entry.entry.title.poster),
          ArtworkURL.Usage.episode,
        ) +
        listOfNotNull(service?.let { container?.appModel?.artworkURL(item.backdrop, width.value, density) })
      ).distinct()
  }
  val logo = continueLogo(catalog)
  val pageArtwork = remember(catalog, logo) { catalogTitleArtwork(catalog).copy(logo = logo) }
  val pressBegan = rememberTitlePrefetch(entry.entry.title, item = entry.entry.libraryPageItem, artwork = pageArtwork)
  val zoomID = "continue-${item.id}"

  fun open(selectEpisode: Boolean) {
    haptics.play(HapticFeedback.selection)
    // the card's logo is already decoded; the backdrop is the full-size one the title page draws.
    router?.open(Route.title(item, selectEpisode = selectEpisode), zoomSourceID = zoomID, artwork = pageArtwork)
  }

  fun resume() {
    haptics.play(HapticFeedback.selection)
    router?.open(Route.Player(item))
  }

  // parity: player.prefetch
  // resume is the menu's first action, and it skips the title page that would do this.
  fun prefetchResume() {
    val current = service ?: return
    val enabled = container?.playbackPreferences?.prefetchPlayback?.value ?: return
    if (PlaybackPrefetch.shared?.allowed(enabled) == true) PlaybackPrefetch.prepare(item, sourceID = null, service = current)
  }

  val spoken = buildList {
    add(
      stringResource(
        if ((entry.progress ?: 0.0) > 0) R.string.continue_card_resume_title else R.string.continue_card_play_title,
        title,
      ),
    )
    entry.caption?.let(::add)
    entry.timeLeft?.spoken?.let(::add)
  }.joinToString(", ")
  val resumeLabel = stringResource(R.string.continue_card_resume)
  val goTo = stringResource(if (item.kind == MediaKind.episode) R.string.media_card_go_to_series else R.string.media_card_go_to_movie)
  val removeLabel = stringResource(R.string.continue_card_remove)

  Box(modifier) {
    Box(
      Modifier
        .testTag("continue-${item.id}")
        // a hold shrinks the card to 96% and lifts it; a tap on the lifted card resumes, its first action.
        .cardMenuButton(
          onClick = { open(selectEpisode = true) },
          label = title,
          onLongClickLabel = stringResource(R.string.media_card_options),
          holdScale = CardMenuDefaults.wideHoldScale,
          pressScale = Motion.episodePressScale,
          liftedAction = ::resume,
          liftedActionLabel = resumeLabel,
          onPressBegan = pressBegan,
          menu = {
            // the menu composes when it opens, so this starts resume's lookup then.
            LaunchedEffect(Unit) { prefetchResume() }
            MenuItem(
              resumeLabel,
              icon = Lucide.play,
              subtitle = entry.resumeMenuSubtitle,
              onClick = ::resume,
              modifier = Modifier.testTag("continue-resume"),
            )
            // the menu names the series, so leave the title page on its default episode.
            MenuItem(goTo, icon = Lucide.info, onClick = { open(selectEpisode = false) }, modifier = Modifier.testTag("continue-view-details"))
            MenuDivider()
            MenuItem(
              removeLabel,
              icon = Lucide.circleMinus,
              destructive = true,
              onClick = remove,
              modifier = Modifier.testTag("continue-remove"),
            )
          },
        )
        .semantics {
          contentDescription = spoken
          customActions = listOf(
            CustomAccessibilityAction(resumeLabel) { resume(); true },
            CustomAccessibilityAction(goTo) { open(selectEpisode = false); true },
            CustomAccessibilityAction(removeLabel) { remove(); true },
          )
        },
    ) {
      // the card is always dark, whatever the theme.
      CompositionLocalProvider(LocalPalette provides Palette.dark) {
        Box(
          Modifier
            .size(width, height)
            .clip(shape)
            .border(1.dp, FixedPalette.Resume.outline, shape)
            .clearAndSetSemantics {},
        ) {
          ProgressiveArtwork(
            sources = artwork,
            quality = ArtworkQuality.resume,
            identity = item.id,
            modifier = Modifier.matchParentSize(),
          )
          TitleWordmark(
            url = logo,
            title = title,
            slot = DpSize((width.value * 0.78f).roundToInt().dp, (width.value * 0.2025f).roundToInt().dp),
            alignment = Alignment.Center,
            fallbackRole = TypeRole.resumeWordmarkFallback,
            fallbackColor = Color.White,
            modifier = Modifier
              .align(Alignment.Center)
              .padding(horizontal = Spacing.l),
          )
          ResumeStatus(entry, Modifier.align(Alignment.BottomStart))
        }
      }
    }
  }
}

/** The play icon, progress track, episode code and time left along the card's foot. */
@Composable
private fun ResumeStatus(entry: ContinueWatchingEntry, modifier: Modifier = Modifier) {
  val text = FixedPalette.Resume.text
  CompositionLocalProvider(LocalContentColor provides text) {
    ProvideTextStyle(TypeRole.footnote.style.copy(color = text)) {
      Row(
        modifier
          .fillMaxWidth()
          .padding(start = Spacing.m, end = Spacing.m, top = 6.dp, bottom = Spacing.m),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        // the leading group takes the room left by the time, so a long code truncates instead of the time.
        Row(
          Modifier.weight(1f),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          LucideIcon(Lucide.play, size = 12.dp, filled = true, tint = text)
          entry.progress?.let { progress ->
            ProgressCapsule(progress.toFloat(), fill = FixedPalette.Resume.fill, track = FixedPalette.Resume.track)
          }
          entry.caption?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        entry.timeLeft?.let {
          // tabular figures keep the time from shifting width as it counts down.
          Text(it.label, maxLines = 1, style = TypeRole.footnote.style.copy(color = text, fontFeatureSettings = "tnum"))
        }
      }
    }
  }
}

// MARK: Summaries

/**
 * The title's public metadata, as mobile's title query reads it: the cached
 * copy at once, then a fresh one, from Swift's `CatalogEntry.loadHomeDetail`
 * (HomeView.swift). Home copy (genres, logo) comes from this, not from the
 * library summary. [metadata] is the selected provider's client, so the
 * copy matches the title page.
 */
suspend fun CatalogEntry.loadHomeDetail(metadata: MetadataClient, update: suspend (CatalogTitle) -> Unit) {
  // with jellyfin as the source, a library title already carries the
  // server's copy and artwork. a provider copy would replace them.
  if (metadata.usesLibraryMetadata && libraryItemID != null) return
  runCatchingCancellable { metadata.cachedTitle(kind = title.kind, imdbID = title.id) }.getOrNull()?.let {
    HomeDetailCache.shared.put(it, metadata.titleRevision)
    update(it)
  }
  runCatchingCancellable { metadata.title(kind = title.kind, imdbID = title.id) }.getOrNull()?.let {
    HomeDetailCache.shared.put(it, metadata.titleRevision)
    update(it)
  }
}

/** The library summary the router and title page accept, from Swift's `CatalogEntry.homeItem` (HomeView.swift). */
val CatalogEntry.homeItem: MediaItem
  get() = MediaItem(
    id = libraryItemID ?: title.id,
    kind = if (title.kind == CatalogKind.movie) MediaKind.movie else MediaKind.series,
    name = title.name,
    overview = title.overview,
    year = title.year,
    officialRating = title.certification,
    communityRating = title.imdbRating,
    genres = title.genres ?: emptyList(),
  )

/** A catalog title as a media summary, from Swift's `CatalogTitle.mediaSummary` (SearchView.swift). */
val CatalogTitle.mediaSummary: MediaItem
  get() = MediaItem(
    id = id,
    kind = if (kind == CatalogKind.movie) MediaKind.movie else MediaKind.series,
    name = name,
    overview = overview,
    year = year,
    officialRating = certification,
    communityRating = imdbRating,
    genres = genres ?: emptyList(),
  )

// MARK: Previews

private val previewTitle = CatalogTitle(
  id = "tt11280740",
  kind = CatalogKind.series,
  name = "Severance",
  year = 2022,
  genres = listOf("Drama", "Mystery"),
)

@Preview
@Composable
private fun MediaCardPreview() {
  NavigatorTheme(darkTheme = true) {
    Row(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
      horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
      MediaCard(item = previewTitle.mediaSummary, width = 132.dp, showType = true)
      MediaCard(
        item = MediaItem(id = "1", kind = MediaKind.movie, name = "The Grand Budapest Hotel", year = 2014),
        width = 132.dp,
        titleLines = 2,
      )
      PosterCardSkeleton(width = 132.dp)
    }
  }
}

@Preview
@Composable
private fun ContinueCardPreview() {
  NavigatorTheme(darkTheme = false) {
    Box(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
    ) {
      ContinueCard(
        entry = ContinueWatchingEntry(
          entry = CatalogEntry(title = previewTitle, libraryItemID = "episode"),
          playableItem = MediaItem(
            id = "episode",
            kind = MediaKind.episode,
            name = "Hello, Ms. Cobel",
            seriesID = "series",
            seriesName = "Severance",
            seasonNumber = 2,
            episodeNumber = 1,
          ),
          coordinates = EpisodeCoordinates(season = 2, episode = 1),
          state = ContinueWatchingEntry.State.resume,
          positionSeconds = 1_200.0,
          durationSeconds = 3_300.0,
        ),
        width = 264.dp,
        remove = {},
      )
    }
  }
}
