package app.navigator.ui.title

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import app.navigator.player.PlaybackPrefetch
import app.navigator.ui.components.CardArtWarmer
import app.navigator.ui.components.rememberCardSnapFling
import app.navigator.ui.components.traceFirstFrame
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.CatalogEpisode
import app.navigator.core.EpisodeCardLayout
import app.navigator.core.EpisodeCoordinates
import app.navigator.core.EpisodeGlass
import app.navigator.core.HapticFeedback
import app.navigator.core.LibraryUserData
import app.navigator.core.Lucide
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.SeriesEpisode
import app.navigator.core.SeriesSeason
import app.navigator.core.TitleFormat
import app.navigator.ui.components.AnchoredMenu
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.ImagePipeline
import app.navigator.ui.components.CardMenuDefaults
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.ProgressCapsule
import app.navigator.ui.components.MenuChoice
import app.navigator.ui.components.MenuDrag
import app.navigator.ui.components.menuDragOnHold
import app.navigator.ui.components.MenuItem
import app.navigator.ui.components.cardMenuButton
import app.navigator.ui.components.focusRing
import app.navigator.ui.downloads.DownloadEpisodeFacts
import app.navigator.ui.downloads.DownloadPhase
import app.navigator.ui.downloads.DownloadRing
import app.navigator.ui.downloads.EpisodeDownload
import app.navigator.ui.downloads.EpisodeDownloadContext
import app.navigator.ui.downloads.EpisodeDownloadMenuItems
import app.navigator.ui.downloads.LocalEpisodeDownloadContext
import app.navigator.ui.downloads.episodeDownload
import app.navigator.ui.downloads.spokenValue
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.textShadow
import java.time.Instant

// MARK: rail

// parity: title.episodes
/**
 * The season menu and the selected season's episode cards
 * (`episode-rail.tsx`), ported from `EpisodeRail.swift`. The rail starts at
 * the gutter and scrolls through it to the window edge. It moves on its own
 * only for the episode route and Shuffle ([TitleState.railFocus]), never
 * for an ordinary tap.
 *
 * [stillURL] turns an episode's server image into a sized URL; it is
 * resolved here, once, so the lazy cards read no composition locals.
 */
@Composable
internal fun EpisodeRail(
  state: TitleState,
  metrics: LayoutMetrics,
  fallback: String?,
  stillURL: (SeriesEpisode, Float) -> String?,
  onPlay: (SeriesEpisode) -> Unit,
  onSelectSeason: (Int) -> Unit,
  modifier: Modifier = Modifier,
  onChooseVersion: ((SeriesEpisode) -> Unit)? = null,
  access: CatalogAccess? = null,
  /** A control at the trailing end of the season header, such as Seerr's "Request seasons". */
  seasonAction: (@Composable () -> Unit)? = null,
) {
  val density = LocalDensity.current
  val layout = remember(metrics.width, density.fontScale) {
    EpisodeCardLayout(availableWidth = metrics.width.value.toDouble(), fontScale = density.fontScale.toDouble())
  }
  val season = state.season
  val episodes = state.seasonEpisodes
  val defaultName = stringResource(R.string.title_season_default, season)
  // the next season's stills reach the disk. its cards decode them when it is picked. the first of
  // them get their glass too, so the season opens with it.
  val nextStills = state.nextSeason?.let { state.episodesBySeason[it] }.orEmpty()
    .mapNotNull { episodeStill(stillURL(it, layout.width.toFloat()), state.catalogEpisode(it), fallback) }
  LaunchedEffect(nextStills) {
    if (PlaybackPrefetch.shared?.isConstrained == true) return@LaunchedEffect
    CardArtWarmer.warmImages(nextStills, memory = 0)
    warmGlass(nextStills.take(layout.visibleCards(availableWidth = metrics.width.value.toDouble())), focus = 0, layout, density.density)
  }
  // downloads: the season the episode menus offer to download.
  val downloadContext = EpisodeDownloadContext(state.summary.id, season, state.seasonName(), episodes)
  Column(
    modifier
      .testTag("episode-carousel")
      .semantics { isTraversalGroup = true },
  ) {
    Row(
      Modifier
        .fillMaxWidth()
        .padding(horizontal = metrics.gutter),
      horizontalArrangement = Arrangement.spacedBy(Spacing.s),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      SeasonMenu(
        seasons = state.seasons,
        selected = season,
        selectedName = state.seasonName() ?: defaultName,
        onChoose = onSelectSeason,
        modifier = Modifier.weight(1f, fill = false),
      )
      if (seasonAction != null) {
        Spacer(Modifier.weight(1f))
        seasonAction()
      }
    }
    when {
      state.isLoadingEpisodes -> Box(
        Modifier
          .fillMaxWidth()
          // as tall as the cards and their 6dp bottom inset, so nothing moves when they arrive.
          .heightIn(min = layout.height.dp + 6.dp),
        contentAlignment = Alignment.Center,
      ) {
        CircularProgressIndicator(Modifier.size(24.dp), color = NavigatorTheme.palette.foreground, strokeWidth = 2.dp)
      }
      episodes.isEmpty() -> Text(
        stringResource(R.string.title_episodes_unavailable),
        modifier = Modifier.padding(horizontal = metrics.gutter),
        style = TypeRole.caption.style,
        color = NavigatorTheme.palette.mutedForeground,
      )
      // a new season starts its rail at the first card.
      else -> key(season) {
        val listState = rememberLazyListState()
        val focus = state.railFocus
        LaunchedEffect(focus, episodes) {
          val index = focus?.let { target -> episodes.indexOfFirst { it.coordinates == target } } ?: -1
          if (index >= 0) listState.scrollToItem(index)
        }
        // the whole season's stills and glass, before the cards scroll in. keyed by the stills, so
        // catalog thumbnails that land later warm too.
        val stills = episodes.map { episodeStill(stillURL(it, layout.width.toFloat()), state.catalogEpisode(it), fallback) }
        LaunchedEffect(stills, layout, focus) {
          val index = focus?.let { target -> episodes.indexOfFirst { it.coordinates == target } }?.takeIf { it >= 0 } ?: 0
          warmGlass(stills, focus = index, layout, density.density)
        }
        LazyRow(
          state = listState,
          // a screen of cards ahead composes in idle frames, so a swipe never waits on a card.
          cacheWindow = EpisodeRailCacheWindow,
          contentPadding = PaddingValues(start = metrics.gutter, end = metrics.gutter, bottom = 6.dp),
          horizontalArrangement = Arrangement.spacedBy(EpisodeCardLayout.gap.dp),
          verticalAlignment = Alignment.Top,
          flingBehavior = rememberCardSnapFling(listState),
        ) {
          items(episodes, key = { it.id }, contentType = { "episode" }) { episode ->
            // downloads: tells the card's menu and badge which show and season it belongs to (ui/downloads).
            CompositionLocalProvider(LocalEpisodeDownloadContext provides downloadContext) {
            EpisodeCard(
              episode = episode,
              catalog = state.catalogEpisode(episode),
              layout = layout,
              stillURL = stillURL(episode, layout.width.toFloat()),
              fallback = fallback,
              density = density.density,
              onPlay = { onPlay(episode) },
              onChooseVersion = onChooseVersion?.takeIf { episode.isPlayable }?.let { choose -> { choose(episode) } },
              access = access,
            )
            }
          }
        }
      }
    }
  }
}

// MARK: season menu

/**
 * The season label and its menu, which drops below the label like the Apple
 * TV app. One season shows a plain heading. The label is an inline control:
 * it dims while pressed and has no ripple.
 */
@Composable
internal fun SeasonMenu(
  seasons: List<SeriesSeason>,
  selected: Int,
  selectedName: String,
  onChoose: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  val palette = NavigatorTheme.palette
  val several = seasons.size > 1
  var expanded by remember { mutableStateOf(false) }
  val drag = remember { MenuDrag() }
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val chooseLabel = stringResource(R.string.title_choose_season, selectedName)
  Box(modifier) {
    Row(
      Modifier
        .heightIn(min = ControlMetrics.minHeight)
        .then(
          if (several) {
            Modifier
              .menuDragOnHold(drag) { expanded = true }
              .focusRing(interaction, RoundedCornerShape(Radius.medium))
              .clickable(interactionSource = interaction, indication = null, role = Role.Button) { expanded = true }
              .clearAndSetSemantics {
                contentDescription = chooseLabel
              }
              .testTag("season-picker")
          } else {
            Modifier
              .semantics { heading() }
              .testTag("season-heading")
          },
        )
        .alpha(if (pressed) Motion.pressedOpacity else 1f),
      horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      // the name gives way first, so a long season name never pushes the chevron off the row.
      Text(selectedName, modifier = Modifier.weight(1f, fill = false), style = TypeRole.railTitle.style, color = palette.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (several) LucideIcon(Lucide.chevronsUpDown, size = 20.dp, strokeWidth = 2.25f, tint = palette.mutedForeground)
    }
    // the shared anchored menu, 4dp under the heading without dimming the page (mobile season-menu.tsx).
    AnchoredMenu(expanded = expanded, onDismissRequest = { expanded = false }, title = chooseLabel, drag = drag) {
      seasons.forEach { season ->
        MenuChoice(
          season.name,
          selected = season.number == selected,
          onClick = { if (season.number != selected) onChoose(season.number) },
          modifier = Modifier.testTag("season-option-${season.number}"),
        )
      }
    }
  }
}

// MARK: episode card

private val cardSurface = Color(0xFF171717)

/** The episode rail's cache window: one screen ahead and half a screen behind. */
private val EpisodeRailCacheWindow = LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 0.5f)

/** The still an episode card draws: the server's image, then the catalog's, then the show's. The warmer uses the same one. */
internal fun episodeStill(stillURL: String?, catalog: CatalogEpisode?, fallback: String?): String? =
  stillURL ?: catalog?.thumbnail ?: fallback

/** Renders the glass of [stills] for cards of [layout], [focus] first. */
internal suspend fun warmGlass(stills: List<String?>, focus: Int, layout: EpisodeCardLayout, density: Float) {
  EpisodeGlassWarmer.warm(
    stills = stills,
    focus = focus,
    width = layout.width.dp,
    height = layout.height.dp,
    imageHeight = layout.imageHeight.dp,
    contentStart = layout.artworkHeight / layout.height,
    density = density,
  )
}

/**
 * A dark episode card (`episode-card.tsx`), ported from `EpisodeCard` in
 * Swift: the still at the top, frosted glass under it, then "EPISODE n",
 * the title, three lines of synopsis and the facts. It presses to 98.5%
 * like the Swift card. Press and hold lifts it with a menu of Play and,
 * with [onChooseVersion], "Choose a version", which opens the stream page
 * for the episode ([cardMenuButton]).
 *
 * Downloads add "Download episode" and "Download season" to the menu and
 * a ring in the corner (ui/downloads/TitleDownloads.kt).
 */
@Composable
internal fun EpisodeCard(
  episode: SeriesEpisode,
  catalog: CatalogEpisode?,
  layout: EpisodeCardLayout,
  stillURL: String?,
  fallback: String?,
  density: Float,
  onPlay: () -> Unit,
  modifier: Modifier = Modifier,
  onChooseVersion: (() -> Unit)? = null,
  access: CatalogAccess? = null,
) {
  val shape = RoundedCornerShape(Radius.card)
  val width = layout.width.dp
  val height = layout.height.dp
  val still = episodeStill(stillURL, catalog, fallback)

  val title = episode.item.name.ifEmpty { catalog?.name ?: stringResource(R.string.title_episode_fallback, episode.coordinates.episode) }
  val overview = episode.item.overview?.trim()?.takeIf { it.isNotEmpty() } ?: catalog?.overview
  val download = episodeDownload(episode)
  val context = LocalContext.current
  // the transfer takes the date's place until the file is saved.
  val facts = if (download != null && download.phase != DownloadPhase.Ready) {
    DownloadEpisodeFacts.factsOrPhase(context, download.record, download.phase)
  } else {
    remember(episode, catalog) { EpisodeFact.facts(episode, catalog) }
  }
  val spokenFacts = facts.map { spokenFact(it) }
  val spoken = (
    listOf(TitleFormat.episodeCode(episode.coordinates.season, episode.coordinates.episode), title) +
      listOfNotNull(download?.phase?.spokenValue()) + spokenFacts + listOfNotNull(overview)
    ).joinToString(", ")
  val playLabel = stringResource(R.string.title_play)
  // catalog episodes may offer sign-in or a retry while the library match is unavailable.
  val menuPlayEnabled = when (access) {
    CatalogAccess.checking, CatalogAccess.missing -> false
    CatalogAccess.signedOut, CatalogAccess.unknown -> true
    null -> episode.isPlayable
  }
  val menuPlayLabel = if (access == CatalogAccess.unknown) stringResource(R.string.title_try_again) else playLabel

  Box(modifier) {
    Box(
      Modifier
        .size(width, height)
        // a hold shrinks the card to 96% and lifts it on the shared card menu.
        .cardMenuButton(
          onClick = onPlay,
          label = title,
          onLongClickLabel = stringResource(R.string.title_episode_options),
          onClickLabel = playLabel,
          holdScale = CardMenuDefaults.wideHoldScale,
          pressScale = Motion.episodePressScale,
          haptic = HapticFeedback.selection,
          liftedAction = onPlay.takeIf { menuPlayEnabled },
          menu = {
            MenuItem(
              menuPlayLabel,
              icon = Lucide.play,
              enabled = menuPlayEnabled,
              subtitle = TitleFormat.episodeCode(episode.coordinates.season, episode.coordinates.episode),
              onClick = onPlay,
              modifier = Modifier.testTag("episode-menu-play"),
            )
            onChooseVersion?.let { choose ->
              MenuItem(
                stringResource(R.string.streams_choose_version),
                icon = Lucide.list,
                onClick = choose,
                modifier = Modifier.testTag("episode-menu-versions"),
              )
            }
            // downloads: "Download episode" and "Download Season n".
            EpisodeDownloadMenuItems(episode)
          },
        )
        .clip(shape)
        .background(cardSurface)
        .border(1.dp, Color.White.copy(alpha = 0.12f), shape)
        .semantics { contentDescription = spoken }
        .testTag("episode-card-${episode.coordinates.season}-${episode.coordinates.episode}"),
    ) {
      EpisodeCardArtwork(still, identity = episode.id, layout = layout, density = density)
      EpisodeCopy(episode, title, overview, facts, layout, download)
    }
  }
}

/**
 * An episode card's artwork: the still at the top of the frosted glass the
 * copy sits on (Swift `EpisodeCard`). The title page and the downloads page
 * share it, so a saved still gets the same glass as one from the server.
 *
 * The glass holds the still too, so the two arrive as one picture. On its
 * own first, the glass came over the still half a second later. A material
 * already rendered draws on the first frame, one that needed only the disk
 * appears at once, and one from the network fades in.
 */
@Composable
internal fun EpisodeCardArtwork(still: String?, identity: String, layout: EpisodeCardLayout, density: Float) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val width = layout.width.dp
  val height = layout.height.dp
  val imageHeight = layout.imageHeight.dp
  var material by remember(still, layout) { mutableStateOf(still?.let { EpisodeGlassCache.cached(it, width, height, imageHeight) }) }
  // the still gave no picture to make glass from.
  var failed by remember(still, layout) { mutableStateOf(false) }
  val materialAlpha = remember(still, layout) { Animatable(if (material != null) 1f else 0f) }
  LaunchedEffect(still, layout) {
    if (material != null || still == null) return@LaunchedEffect
    val asked = System.nanoTime()
    val rendered = EpisodeGlassCache.material(still, width, height, imageHeight, layout.artworkHeight / layout.height, density)
    if (rendered == null) {
      failed = true
      return@LaunchedEffect
    }
    material = rendered
    val quick = System.nanoTime() - asked < QUICK_GLASS_NANOS
    if (reduceMotion || quick) materialAlpha.snapTo(1f) else materialAlpha.animateTo(1f, Motion.reveal())
  }
  val imageEnd = EpisodeGlass.imageEnd(imageHeight = layout.imageHeight, cardHeight = layout.height).toFloat()
  // the ci frame check: was the glass ready when the card first drew?
  Box(Modifier.fillMaxSize().traceFirstFrame("episode-glass") { material != null }) {
    val glass = material
    if (glass != null) {
      Box(
        Modifier
          .fillMaxSize()
          .graphicsLayer { alpha = materialAlpha.value },
      ) {
        Image(glass.image, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        val veil = glass.veil
        val tint = Color(red = (veil.red / 255).toFloat(), green = (veil.green / 255).toFloat(), blue = (veil.blue / 255).toFloat())
        val stops = EpisodeGlass.veilStops(imageEnd.toDouble())
          .map { it.location.toFloat() to tint.copy(alpha = (it.alpha * veil.alpha).toFloat()) }
          .toTypedArray()
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(*stops)))
      }
    } else if (still == null) {
      Box(
        Modifier
          .fillMaxWidth()
          .height(layout.artworkHeight.dp),
        contentAlignment = Alignment.Center,
      ) { LucideIcon(Lucide.film, size = 28.dp, tint = Color(0xFFA3A3A3)) }
    } else if (failed) {
      // the still alone, which keeps trying to load.
      ArtworkImage(
        sources = listOf(still),
        modifier = Modifier
          .fillMaxWidth()
          .height(imageHeight),
        placeholder = cardSurface,
        identity = identity,
        symbol = false,
        outline = false,
      )
      // feathers the still into the card in place of the glass.
      Box(
        Modifier
          .fillMaxSize()
          .background(
            Brush.verticalGradient(
              0f to Color.Transparent,
              imageEnd * 0.60f to Color.Transparent,
              imageEnd * 0.80f to cardSurface.copy(alpha = 0.35f),
              imageEnd * 0.93f to cardSurface.copy(alpha = 0.82f),
              imageEnd to cardSurface,
              1f to cardSurface,
            ),
          ),
      )
    }
  }
}

/** Glass that comes within this time appears at once, as artwork from the disk does. */
private const val QUICK_GLASS_NANOS = 100_000_000L

/** The card's copy, below the artwork band. The facts line keeps the bottom; the space above it gives way. */
@Composable
private fun EpisodeCopy(
  episode: SeriesEpisode,
  title: String,
  overview: String?,
  facts: List<EpisodeFact>,
  layout: EpisodeCardLayout,
  download: EpisodeDownload? = null,
) {
  // the veil carries contrast. a light lift on the eyebrow and title keeps the copy crisp.
  val lift = textShadow(alpha = 0.26f, radius = 1.dp, offsetY = 1.dp)
  // the card's label reads the copy, so the copy itself stays out of talkback.
  Column(
    Modifier
      .clearAndSetSemantics { }
      .padding(top = layout.artworkHeight.dp)
      .width(layout.width.dp)
      .height(layout.copyHeight.dp)
      .padding(start = Spacing.m, end = Spacing.m, top = 6.dp, bottom = 10.dp),
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        // the copy stays in natural case; the eyebrow style sets the case.
        stringResource(R.string.title_episode_eyebrow, episode.coordinates.episode).uppercase(LocalConfiguration.current.locales[0]),
        style = TypeRole.episodeEyebrow.style.copy(shadow = lift),
        color = Color(0xFFE5E5E5),
        maxLines = 1,
      )
      Text(
        title,
        style = TypeRole.episodeTitle.style.copy(shadow = lift),
        color = Color.White,
        maxLines = layout.titleLines,
        overflow = TextOverflow.Ellipsis,
      )
      overview?.let {
        Text(it, style = TypeRole.episodeSynopsis.style, color = Color(0xFFDEDEDE), maxLines = 3, overflow = TextOverflow.Ellipsis)
      }
    }
    // the 6dp minimum is the gap mobile keeps above the facts.
    Spacer(Modifier.heightIn(min = 6.dp).weight(1f))
    // while the file downloads its ring takes the watch bar's place, so the line never shows two kinds of
    // progress. once saved, the check stays beside the bar and the time left.
    val ring = download?.phase
    EpisodeFactsLine(
      facts = facts,
      progress = if (episode.timeLeft == null || (ring != null && ring != DownloadPhase.Ready)) null else episode.userData.progress,
      ring = ring,
      alternatives = if (ring != null && ring != DownloadPhase.Ready) DownloadEpisodeFacts.shorter(LocalContext.current, download.record) else emptyList(),
    )
  }
}

@Composable
private fun spokenFact(fact: EpisodeFact): String = when (fact.mark) {
  EpisodeFact.Mark.imdb -> stringResource(R.string.title_imdb_spoken, fact.text)
  EpisodeFact.Mark.star -> stringResource(
    R.string.title_rating_spoken,
    fact.ratingSource ?: stringResource(R.string.title_episode_rating_source),
    fact.text,
  )
  null -> fact.spoken ?: fact.text
}

private val factText = TypeRole.fact
private val factSeparator = TypeRole(NavigatorFace.bold, 14f, 18f)

/**
 * Episode facts in one line, as mobile's metadata line at 13sp: medium text
 * and bold middle dots, the IMDb wordmark in IMDb yellow or a star before a
 * rating, and a progress track before the time left. The card's label
 * already reads the facts, so the line is hidden from TalkBack.
 *
 * A download [ring] starts the line, sized to the 13sp digits with a line
 * about as heavy as their strokes, in the progress bar's colors. When the
 * facts do not fit, the first of [alternatives] that does shows instead,
 * as swift's ViewThatFits.
 */
@Composable
internal fun EpisodeFactsLine(
  facts: List<EpisodeFact>,
  progress: Double?,
  modifier: Modifier = Modifier,
  color: Color = Color(0xFFDEDEDE),
  separatorColor: Color = Color(0xFFC7C7C7),
  imdbColor: Color = Color(0xFFF5C518),
  ring: DownloadPhase? = null,
  alternatives: List<List<EpisodeFact>> = emptyList(),
) {
  if (alternatives.isEmpty()) {
    FactsRow(facts, progress, modifier, color, separatorColor, imdbColor, ring)
    return
  }
  val options = listOf(facts) + alternatives
  SubcomposeLayout(modifier) { constraints ->
    // measure each line at its natural width and keep the first that fits.
    val loose = constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity)
    val index = options.indices.firstOrNull { i ->
      subcompose("probe-$i") { FactsRow(options[i], progress, Modifier, color, separatorColor, imdbColor, ring) }
        .first().measure(loose).width <= constraints.maxWidth
    } ?: options.lastIndex
    val shown = subcompose("shown") { FactsRow(options[index], progress, Modifier, color, separatorColor, imdbColor, ring) }
      .first().measure(constraints.copy(minWidth = 0))
    layout(shown.width, shown.height) { shown.place(0, 0) }
  }
}

@Composable
private fun FactsRow(
  facts: List<EpisodeFact>,
  progress: Double?,
  modifier: Modifier,
  color: Color,
  separatorColor: Color,
  imdbColor: Color,
  ring: DownloadPhase?,
) {
  Row(modifier.clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
    ring?.let { DownloadRing(it, diameter = 12.dp, tint = color, track = Color.White.copy(alpha = 0.25f), stroke = 1.5.dp, modifier = Modifier.padding(end = 6.dp)) }
    if (progress != null) {
      ProgressCapsule(progress.toFloat(), fill = color, track = Color.White.copy(alpha = 0.25f), modifier = Modifier.padding(end = 6.dp))
    }
    facts.forEachIndexed { index, fact ->
      if (index > 0) {
        // three-per-em spaces around the dot, as the swift line.
        Text(buildAnnotatedString { append(" · ") }, style = factSeparator.style, color = separatorColor, maxLines = 1)
      }
      when (fact.mark) {
        EpisodeFact.Mark.imdb -> IMDbWordmark(
          color = imdbColor,
          modifier = Modifier
            .padding(end = Spacing.xs)
            .size(width = (13 * 0.82f * 2.47f).dp, height = (13 * 0.82f).dp),
        )
        EpisodeFact.Mark.star -> LucideIcon(Lucide.star, size = 12.dp, filled = true, tint = color, modifier = Modifier.padding(end = Spacing.xs))
        null -> Unit
      }
      Text(
        fact.text,
        style = factText.style.copy(fontFeatureSettings = "tnum"),
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

// MARK: previews

internal fun previewEpisode(number: Int, name: String, watched: Double = 0.0): SeriesEpisode {
  val coordinates = EpisodeCoordinates(season = 1, episode = number)!!
  return SeriesEpisode(
    item = MediaItem(
      id = "episode-$number",
      kind = MediaKind.episode,
      name = name,
      overview = "The crew follows a signal into the old shipping lanes, where nothing has moved for a century.",
      seriesID = "show",
      seasonNumber = 1,
      episodeNumber = number,
    ),
    coordinates = coordinates,
    lastEpisodeNumber = number,
    image = null,
    releaseDate = Instant.parse("2024-03-0${number.coerceIn(1, 9)}T00:00:00Z"),
    userData = LibraryUserData(
      isPlayed = false,
      isFavorite = false,
      likes = null,
      playCount = null,
      unplayedCount = null,
      positionSeconds = watched * 2700,
      progress = watched.takeIf { it > 0 },
      lastPlayed = null,
    ),
    durationSeconds = 2700.0,
    isPlayable = true,
  )
}

@Preview(widthDp = 390)
@Composable
private fun EpisodeRailPreview() {
  NavigatorTheme(darkTheme = true) {
    val seasons = listOf(SeriesSeason(id = "s1", number = 1, name = null, episodeCount = 3), SeriesSeason(id = "s2", number = 2, name = null, episodeCount = 8))
    val episodes = listOf(previewEpisode(1, "Pilot", watched = 0.4), previewEpisode(2, "The long dark"), previewEpisode(3, "Signal"))
    EpisodeRail(
      state = TitleState(
        summary = MediaItem(id = "show", kind = MediaKind.series, name = "Northern Reach"),
        seasons = seasons,
        episodesBySeason = mapOf(1 to episodes),
      ),
      metrics = LayoutMetrics(DpSize(390.dp, 844.dp)),
      fallback = null,
      stillURL = { _, _ -> null },
      onPlay = {},
      onSelectSeason = {},
      modifier = Modifier
        .background(NavigatorTheme.palette.background)
        .padding(vertical = Spacing.l),
    )
  }
}

@Preview
@Composable
private fun EpisodeFactsLinePreview() {
  NavigatorTheme(darkTheme = true) {
    Box(Modifier.background(cardSurface).padding(Spacing.m)) {
      EpisodeFactsLine(
        facts = listOf(EpisodeFact("27m left", spoken = "27 minutes left"), EpisodeFact("8.4", EpisodeFact.Mark.imdb), EpisodeFact("Mar 1, 2024")),
        progress = 0.4,
      )
    }
  }
}
