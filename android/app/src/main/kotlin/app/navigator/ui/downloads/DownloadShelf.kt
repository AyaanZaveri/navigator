package app.navigator.ui.downloads

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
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
import app.navigator.core.CardArtworkCache
import app.navigator.core.CatalogTitle
import app.navigator.core.DownloadArtwork
import app.navigator.core.DownloadRecord
import app.navigator.core.DownloadState
import app.navigator.core.Lucide
import app.navigator.core.MediaKind
import app.navigator.core.Wordmark
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.CardMenuDefaults
import app.navigator.ui.components.ArtworkQuality
import app.navigator.ui.components.ImagePipeline
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.MenuDivider
import app.navigator.ui.components.PosterCrop
import app.navigator.ui.components.ProgressiveArtwork
import app.navigator.ui.components.TitleWordmark
import app.navigator.ui.components.cardMenuButton
import app.navigator.ui.components.composedArtwork
import app.navigator.ui.components.lookUpCardArtwork
import app.navigator.ui.components.needsCardArtwork
import app.navigator.ui.theme.LocalPalette
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Palette
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.textShadow
import java.time.Instant
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// MARK: title

/**
 * One movie or show on the Downloads shelf, with every file saved for it:
 * the versions of a movie, or the episodes of a show in season and episode
 * order. Ported from `DownloadTitle` in `DownloadShelf.swift`.
 */
data class DownloadTitle(
  /** The movie's item ID or the show's series ID. The offline title page finds the title again by it. */
  val id: String,
  val isSeries: Boolean,
  val records: List<DownloadRecord>,
) {
  /** The record whose item names the title and carries its genres. */
  val lead: DownloadRecord get() = records[0]

  val name: String get() = if (isSeries) lead.item.seriesName ?: lead.item.name else lead.item.name

  /** The first genre any file saved. A show's episodes carry the show's. */
  val genre: String? get() = records.firstNotNullOfOrNull { record -> record.item.genres.firstOrNull { it.isNotEmpty() } }

  val year: Int? get() = if (isSeries) null else lead.item.year

  val receivedBytes: Long get() = DownloadDisplay.receivedBytes(records)

  val ready: List<DownloadRecord> get() = records.filter { it.state == DownloadState.ready }
  val pending: List<DownloadRecord> get() = records.filter { it.state != DownloadState.ready }

  /** The newest file, so a title you just downloaded moves to the front. */
  val added: Instant get() = records.maxOfOrNull { it.createdAt } ?: Instant.MIN

  /**
   * One phase for the whole title. Transfers show their combined progress
   * by bytes. Otherwise a failed, then a paused file shows, and the title
   * is ready only when every file is.
   */
  val phase: DownloadPhase
    get() {
      val pending = pending
      if (pending.isEmpty()) return DownloadPhase.Ready
      val active = pending.filter {
        it.state == DownloadState.transferring || it.state == DownloadState.queued || it.state == DownloadState.waiting
      }
      if (active.isNotEmpty()) {
        if (active.none { it.state == DownloadState.transferring }) {
          return if (active.any { it.state == DownloadState.waiting }) DownloadPhase.Waiting else DownloadPhase.Queued
        }
        val expected = pending.mapNotNull { it.expectedBytes }.sum()
        if (expected <= 0) return DownloadPhase.Transferring(null)
        val received = pending.sumOf { min(it.receivedBytes, it.expectedBytes ?: it.receivedBytes) }
        return DownloadPhase.Transferring(min(1.0, received.toDouble() / expected.toDouble()))
      }
      if (pending.any { it.state == DownloadState.failed }) return DownloadPhase.Failed
      return DownloadPhase.Paused(DownloadDisplay.fraction(pending[0]))
    }

  /** What Play starts: the movie, or the first ready episode you have not finished, else the first ready episode. */
  val next: DownloadRecord?
    get() {
      val ready = ready
      if (isSeries) return ready.firstOrNull { !it.isPlayed } ?: ready.firstOrNull()
      return ready.maxByOrNull { it.positionSeconds }
    }

  /** The provider title the first file saved, for Home's card art. */
  val artworkTitle: CatalogTitle? get() = records.firstNotNullOfOrNull { it.artworkTitle }

  /** The first saved artwork of [kind] among the title's files. */
  fun artwork(kind: DownloadArtwork, lookup: (String, DownloadArtwork) -> String?): String? =
    records.firstNotNullOfOrNull { lookup(it.id, kind) }

  companion object {
    /** Shelf order: the most recently added title first. */
    fun titles(records: List<DownloadRecord>): List<DownloadTitle> =
      records.groupBy(::key).map { (id, group) -> make(id, group) }.sortedByDescending { it.added }

    fun title(id: String, records: List<DownloadRecord>): DownloadTitle? {
      val matching = records.filter { key(it) == id }
      return if (matching.isEmpty()) null else make(id, matching)
    }

    fun key(record: DownloadRecord): String =
      if (record.item.kind == MediaKind.episode) record.item.seriesID ?: record.item.seriesName ?: record.item.id else record.item.id

    private fun make(id: String, records: List<DownloadRecord>): DownloadTitle {
      val isSeries = records.any { it.item.kind == MediaKind.episode }
      val sorted = if (isSeries) {
        records.sortedWith(compareBy({ it.item.seasonNumber ?: 0 }, { it.item.episodeNumber ?: 0 }, { it.createdAt }))
      } else {
        records.sortedBy { it.createdAt }
      }
      return DownloadTitle(id, isSeries, sorted)
    }
  }
}

/** The pause or resume a title offers: pause while any file moves, else resume or retry a stopped one. */
fun DownloadTitle.transferAction(canResume: (String) -> Boolean): DownloadRingAction? {
  val actions = pending.map { DownloadRingAction.of(it, canResume(it.id)) }
  if (DownloadRingAction.pause in actions) return DownloadRingAction.pause
  return if (DownloadRingAction.resume in actions) DownloadRingAction.resume else null
}

// MARK: card

/**
 * A downloaded title as a Home poster card, ported from
 * `DownloadShelfCard`: the textless poster or a backdrop cropped to 2:3
 * under the progressive blur, the logo and the first genre. While files
 * download, a small ring and the percent take the genre's place. Online,
 * the art comes from the metadata provider as on Home's `MediaCard`;
 * offline, the saved files stand in. Without either, the plain poster
 * shows with the same status at its foot.
 *
 * It presses with no ripple. Press and hold lifts it with its menu (Play,
 * Pause or Resume, Show, Remove) like home's posters; TalkBack offers the
 * same as custom actions. Removal asks first, from a dialog the screen shows.
 */
@Composable
fun DownloadShelfCard(
  title: DownloadTitle,
  width: Dp,
  artwork: (String, DownloadArtwork) -> String?,
  canResume: (String) -> Boolean,
  onOpen: () -> Unit,
  onPlay: (DownloadRecord) -> Unit,
  onPause: () -> Unit,
  onResume: () -> Unit,
  onRemove: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val resources = LocalContext.current.resources
  val reduceMotion = NavigatorTheme.reduceMotion
  val phase = title.phase

  // keeps "Downloaded" on the card for a moment after the last file finishes, before the genre returns.
  var holdsRing by remember { mutableStateOf(false) }
  var wasActive by remember { mutableStateOf(phase.isActive) }
  LaunchedEffect(phase.isActive) {
    val finished = wasActive && !phase.isActive && phase == DownloadPhase.Ready
    wasActive = phase.isActive
    if (finished) {
      holdsRing = true
      delay(2_000)
      holdsRing = false
    }
  }
  val showsStatus = phase != DownloadPhase.Ready || holdsRing

  val next = title.next
  val transfer = title.transferAction(canResume)
  val failed = title.pending.any { it.state == DownloadState.failed }
  val playLabel = next?.let { stringResource(if (it.positionSeconds > 0 && !it.isPlayed) R.string.downloads_resume else R.string.downloads_play) }
  val transferLabel = when (transfer) {
    DownloadRingAction.pause -> stringResource(if (title.pending.size == 1) R.string.downloads_pause_download else R.string.downloads_pause_downloads)
    DownloadRingAction.resume -> stringResource(if (failed) R.string.downloads_retry_download else R.string.downloads_resume_download)
    else -> null
  }
  val showLabel = stringResource(if (title.isSeries) R.string.downloads_show_episodes else R.string.downloads_show_download)
  val removeLabel = DownloadRemoval.action(title).resolve()
  val spoken = buildList {
    add(title.name)
    title.genre?.let(::add)
    if (title.isSeries) add(DownloadDisplay.episodes(title.records.size).resolve(resources)) else title.year?.let { add(it.toString()) }
    if (phase != DownloadPhase.Ready) add(phase.spokenValue(resources))
  }.joinToString(", ")

  Box(modifier.width(width)) {
    Column(
      Modifier
        .width(width)
        .testTag("download-title-${title.id}")
        // a poster: a hold shrinks it to 93% and lifts it with its menu, as home's cards.
        .cardMenuButton(
          onClick = onOpen,
          label = title.name,
          onLongClickLabel = stringResource(R.string.downloads_card_options),
          onClickLabel = stringResource(if (title.isSeries) R.string.downloads_card_hint_series else R.string.downloads_card_hint_movie),
          holdScale = CardMenuDefaults.posterHoldScale,
          bottomPadding = CardMenuDefaults.posterBottomPadding,
          menu = {
            if (next != null && playLabel != null) MenuItem(playLabel, Lucide.play) { onPlay(next) }
            if (transferLabel != null) {
              val icon = when {
                transfer == DownloadRingAction.pause -> Lucide.pause
                failed -> Lucide.rotateCcw
                else -> Lucide.circleArrowDown
              }
              MenuItem(transferLabel, icon) {
                if (transfer == DownloadRingAction.pause) onPause() else onResume()
              }
            }
            MenuItem(showLabel, Lucide.info) { onOpen() }
            DestructiveMenuItem(removeLabel, cancels = DownloadRemoval.cancels(title)) { onRemove() }
          },
        )
        .semantics {
          contentDescription = spoken
          customActions = buildList {
            if (next != null && playLabel != null) add(CustomAccessibilityAction(playLabel) { onPlay(next); true })
            if (transferLabel != null) add(CustomAccessibilityAction(transferLabel) { if (transfer == DownloadRingAction.pause) onPause() else onResume(); true })
            add(CustomAccessibilityAction(removeLabel) { onRemove(); true })
          }
        },
    ) {
      ShelfPoster(title, width, phase, showsStatus, holdsRing, artwork, reduceMotion)
      Column(
        Modifier
          .padding(top = Spacing.s)
          .width(width)
          .clearAndSetSemantics { },
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
      ) {
        Text(title.name, style = TypeRole.cardTitle.style, color = NavigatorTheme.palette.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // the year, as on home's cards, or how many episodes are saved. sizes live on the title's page.
        val subtitle = if (title.isSeries) DownloadDisplay.episodes(title.records.size).resolve() else title.year?.toString().orEmpty()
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
}

/** What the poster draws: art under the logo, or the plain poster. */
private data class PosterArt(val sources: List<String>, val logo: String?, val composed: Boolean)

@Composable
private fun ShelfPoster(
  title: DownloadTitle,
  width: Dp,
  phase: DownloadPhase,
  showsStatus: Boolean,
  holdsRing: Boolean,
  artwork: (String, DownloadArtwork) -> String?,
  reduceMotion: Boolean,
) {
  val shape = RoundedCornerShape(Radius.large)
  val height = (width.value * 1.5f).roundToInt().dp
  val inspection = LocalInspectionMode.current
  val container = if (inspection) null else LocalAppContainer.current
  val density = LocalDensity.current.density
  val titleRevision = container?.metadataSettings?.titleRevision?.collectAsStateWithLifecycle()?.value ?: 0
  val tmdbRevision = container?.metadataSettings?.tmdbRevision?.collectAsStateWithLifecycle()?.value ?: 0

  // the provider title, unless the library's own metadata is chosen.
  val catalogTitle = title.artworkTitle?.takeIf { container?.metadataSettings?.client?.usesLibraryMetadata != true }
  // read the memory cache synchronously, so a card made again draws its last poster on the first frame.
  val cacheKey = catalogTitle?.takeIf(::needsCardArtwork)?.let { CardArtworkCache.key(it.kind, it.id, tmdbRevision) }
  var found by remember(cacheKey) { mutableStateOf(cacheKey?.let(CardArtworkCache.shared::cached)) }
  val lookupID = if (catalogTitle != null && cacheKey != null) "${catalogTitle.kind.rawValue}:${catalogTitle.id}-$titleRevision-$tmdbRevision" else null
  // a cinemeta title looks up its textless poster and logo, sharing home's cache, so the card matches the one on home.
  LaunchedEffect(lookupID) {
    if (lookupID == null || catalogTitle == null || cacheKey == null || container == null) return@LaunchedEffect
    val client = container.metadataSettings.client
    if (!client.findsCardArtwork) return@LaunchedEffect
    CardArtworkCache.shared.cached(cacheKey)?.let { found = it; return@LaunchedEffect }
    found = lookUpCardArtwork(client, catalogTitle, cacheKey)
  }

  val logoURL = title.artwork(DownloadArtwork.logo, artwork)
  val backdropCrop = title.artwork(DownloadArtwork.backdrop, artwork)?.let(PosterCrop::url)
  val savedPoster = title.artwork(DownloadArtwork.poster, artwork)
  val savedStill = title.artwork(DownloadArtwork.still, artwork)
  // whether home's card for this title puts a logo over a textless picture. the others show the
  // poster as it is, as every card does with jellyfin as the source.
  val composesPosters = catalogTitle != null &&
    (!needsCardArtwork(catalogTitle) || container?.metadataSettings?.client?.findsCardArtwork == true)
  // a saved textless poster has no title on it, so it cannot stand alone.
  val needsLogo = composesPosters || title.artworkTitle?.textlessPoster != null || (savedPoster == null && savedStill == null)
  // the art in order of preference: what the title's card shows on home, then the saved art. a crop
  // needs a logo, as on home: a scene with the title as text reads worse than the studio poster.
  val candidates = remember(catalogTitle, found, logoURL, backdropCrop, savedPoster, savedStill, needsLogo, width, density) {
    buildList {
      composedArtwork(catalogTitle, found)?.let { add(PosterArt(listOf(it.poster), it.logo?.let(ArtworkURL::cardLogo), composed = true)) }
      val crop = if (logoURL != null && backdropCrop != null) PosterArt(listOf(backdropCrop), logoURL, composed = true) else null
      if (needsLogo && crop != null) add(crop)
      val provider = catalogTitle?.poster?.let { ArtworkURL.candidates(listOf(it), ArtworkURL.Usage.poster, pixelWidth = (width.value * density).toDouble()) }.orEmpty()
      add(PosterArt(provider + listOfNotNull(savedPoster, savedStill), logo = null, composed = false))
    }
  }

  // the art on screen changes only once the next art has loaded, so the card never blanks or shows a half-built poster.
  var shown by remember { mutableStateOf<PosterArt?>(null) }
  // until something settles: composed art already in memory, so a remount draws on its first frame. else
  // an empty card, so the first art fades in once instead of showing one poster and then another.
  fun fallback(list: List<PosterArt>): PosterArt? =
    list.firstOrNull { art -> art.composed && art.sources.firstOrNull()?.let { ImagePipeline.shared?.isCached(it) } == true }
  val art = shown ?: fallback(candidates)
  LaunchedEffect(candidates) {
    val pipeline = ImagePipeline.shared
    for (next in candidates) {
      if (next == (shown ?: fallback(candidates))) break
      if (next.composed) {
        val poster = next.sources.firstOrNull() ?: continue
        if (pipeline != null && !pipeline.isCached(poster) && pipeline.load(poster) == null) continue
        // the logo loads before the swap too, so both draw on its first frame and fade in together.
        next.logo?.let { logo -> if (pipeline != null && !pipeline.isCached(logo)) pipeline.load(logo) }
      } else {
        // the plain poster is the last resort: it shows even when this load fails, and the image view tries its other sources.
        next.sources.firstOrNull()?.let { poster -> if (pipeline != null && !pipeline.isCached(poster)) pipeline.load(poster) }
      }
      shown = next
      return@LaunchedEffect
    }
    // pin what is on screen, so later cache changes never swap it unanimated.
    if (shown == null) fallback(candidates)?.let { shown = it }
  }

  Box(
    Modifier
      .size(width, height)
      .clip(shape)
      .clearAndSetSemantics { },
  ) {
    // a new art crossfades over the old one, as home's cards do. reduce motion keeps a quick fade.
    Crossfade(
      targetState = art,
      animationSpec = if (reduceMotion) Motion.easeOut(200) else Motion.reveal(),
      label = "download poster art",
    ) { current ->
      Box(Modifier.fillMaxSize()) {
        if (current == null) {
          Box(Modifier.matchParentSize().background(NavigatorTheme.palette.muted))
        } else if (current.composed) {
          // the composed poster is always dark, so its wordmark treats logos for a dark surface.
          CompositionLocalProvider(LocalPalette provides Palette.dark) {
            ProgressiveArtwork(sources = current.sources, quality = ArtworkQuality.poster, identity = title.id, modifier = Modifier.matchParentSize())
            Column(
              Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = (width.value * 0.07f).roundToInt().dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy((width.value * 0.055f).roundToInt().dp),
            ) {
              TitleWordmark(
                url = current.logo,
                title = title.name,
                slot = DpSize((width.value * 0.8f).roundToInt().dp, (width.value * 0.34f).roundToInt().dp),
                alignment = Alignment.BottomCenter,
                fallbackRole = TypeRole.resumeWordmarkFallback,
                fallbackColor = Color.White,
                opticalSize = { aspect, bounds -> Wordmark.posterCardSize(width.value.toDouble(), aspect, bounds) },
              )
              BandLabel(title, phase, holdsRing, reduceMotion)
            }
            Box(
              Modifier
                .matchParentSize()
                .border(1.dp, NavigatorTheme.palette.imageOutline, shape),
            )
          }
        } else {
          ArtworkImage(sources = current.sources, identity = title.id, shape = shape, modifier = Modifier.matchParentSize())
          // status always sits at the bottom of a poster, never in a corner. the poster shows its own
          // title and genre, so only the status shows, on a scrim that keeps it readable.
          CompositionLocalProvider(LocalPalette provides Palette.dark) {
            val scrim by animateFloatAsState(if (showsStatus) 1f else 0f, Motion.easeOut(200), label = "download scrim")
            Box(
              Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height((width.value * 0.4f).roundToInt().dp)
                .graphicsLayer { alpha = scrim }
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f)))),
            )
            Box(
              Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = (width.value * 0.07f).roundToInt().dp),
            ) {
              BandLabel(title, phase, holdsRing, reduceMotion, statusOnly = true)
            }
          }
        }
      }
    }
  }
}

private sealed interface BandText {
  data object Progress : BandText
  data object Finished : BandText
  data class Genre(val text: String) : BandText
  data object Empty : BandText
}

/**
 * The genre under the logo, or the download status. Each label replaces
 * the one before it whole: the old one lifts and fades out quickly, the
 * new one rises from just below on a soft spring, so two centered labels
 * of different widths never sit over each other. Reduce motion keeps a fade.
 */
@Composable
private fun BandLabel(title: DownloadTitle, phase: DownloadPhase, holdsRing: Boolean, reduceMotion: Boolean, statusOnly: Boolean = false) {
  val label: BandText = when {
    phase != DownloadPhase.Ready -> BandText.Progress
    holdsRing -> BandText.Finished
    statusOnly -> BandText.Empty
    else -> title.genre?.let { BandText.Genre(it) } ?: BandText.Empty
  }
  val density = LocalDensity.current
  val style = TypeRole.chip.style.copy(
    shadow = textShadow(alpha = 0.4f, radius = 4.dp, offsetY = 1.dp),
    fontFeatureSettings = "tnum",
  )
  val color = Color.White.copy(alpha = 0.8f)
  // the card has a fixed size, so the label grows with font size only one step.
  CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.15f))) {
    AnimatedContent(
      targetState = label,
      transitionSpec = {
        if (reduceMotion) {
          ContentTransform(fadeIn(Motion.easeOut(200)), fadeOut(Motion.easeOut(200)))
        } else {
          val spring = Motion.spring<Float>(0.55f, bounce = 0.3f)
          (fadeIn(Motion.easeOut(250)) + scaleIn(spring, initialScale = 0.8f) + slideInVertically(Motion.spring(0.55f, bounce = 0.3f)) { (6 * density.density).toInt() })
            .togetherWith(fadeOut(Motion.easeOut(180)) + scaleOut(Motion.easeOut(180), targetScale = 0.9f) + slideOutVertically(Motion.easeOut(180)) { -(6 * density.density).toInt() })
        }
      },
      contentAlignment = Alignment.Center,
      label = "download band label",
    ) { shown ->
      when (shown) {
        BandText.Progress -> Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
          // a ring a little taller than the digits, a line about as heavy as the text's strokes.
          DownloadRing(phase, diameter = 11.dp, tint = color, track = Color.White.copy(alpha = 0.25f), stroke = 1.4.dp)
          Text(statusText(phase), style = style, color = color, maxLines = 1)
        }
        BandText.Finished -> Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
          DownloadRing(DownloadPhase.Ready, diameter = 11.dp, tint = color, track = Color.White.copy(alpha = 0.25f), stroke = 1.4.dp)
          Text(stringResource(R.string.downloads_phase_ready), style = style, color = color, maxLines = 1)
        }
        is BandText.Genre -> Text(shown.text, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BandText.Empty -> Box(Modifier.size(1.dp))
      }
    }
  }
}

@Composable
private fun statusText(phase: DownloadPhase): String = when (phase) {
  is DownloadPhase.Transferring -> phase.percent?.takeIf { (phase.progress ?: 0.0) > 0 }?.let { stringResource(R.string.downloads_percent, it) }
    ?: stringResource(R.string.downloads_phase_transferring)
  // the ring's stop square already names the state, and the card's spoken label still says it.
  is DownloadPhase.Paused -> phase.percent?.let { stringResource(R.string.downloads_percent, it) } ?: stringResource(R.string.downloads_phase_paused)
  DownloadPhase.Failed -> stringResource(R.string.downloads_failed_short)
  DownloadPhase.Queued -> stringResource(R.string.downloads_phase_queued)
  DownloadPhase.Waiting -> stringResource(R.string.downloads_waiting_short)
  DownloadPhase.Preparing -> stringResource(R.string.downloads_phase_transferring)
  DownloadPhase.Ready, DownloadPhase.None -> stringResource(R.string.downloads_phase_ready)
}

// MARK: menus

/** One item in a download menu, with its Lucide icon: the shared menu row. */
@Composable
internal fun MenuItem(text: String, icon: Lucide, enabled: Boolean = true, onClick: () -> Unit) {
  app.navigator.ui.components.MenuItem(text, onClick = onClick, icon = icon, enabled = enabled)
}

/**
 * Remove (a bin) or Cancel (an X) in red, last in the menu after a thin
 * rule, as the Swift destructive menu label and the expo card menu.
 */
@Composable
internal fun DestructiveMenuItem(text: String, cancels: Boolean, onClick: () -> Unit) {
  MenuDivider()
  app.navigator.ui.components.MenuItem(
    text,
    onClick = onClick,
    destructive = true,
    icon = if (cancels) Lucide.x else null,
    iconContent = if (cancels) null else ({ tint -> TrashIcon(tint = tint) }),
  )
}

@Preview(widthDp = 390)
@Composable
private fun DownloadShelfCardPreview() {
  NavigatorTheme(darkTheme = false) {
    Row(Modifier.padding(Spacing.l), horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
      DownloadSamples.titles().take(3).forEach { title ->
        DownloadShelfCard(
          title = title,
          width = 110.dp,
          artwork = { _, _ -> null },
          canResume = { true },
          onOpen = {},
          onPlay = {},
          onPause = {},
          onResume = {},
          onRemove = {},
        )
      }
    }
  }
}
