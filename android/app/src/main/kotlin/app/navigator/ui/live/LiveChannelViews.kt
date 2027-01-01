package app.navigator.ui.live

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.LiveChannel
import app.navigator.core.LiveSearchHit
import app.navigator.core.LiveTVModel
import app.navigator.core.LogoTile
import app.navigator.core.Lucide
import app.navigator.core.SportsLeague
import app.navigator.core.TimeLeftLabel
import app.navigator.core.runCatchingCancellable
import app.navigator.core.station
import app.navigator.core.tileKey
import app.navigator.platform.LocalHaptics
import app.navigator.core.sportIcon
import app.navigator.ui.components.ArtworkQuality
import app.navigator.ui.components.ArtworkScrim
import app.navigator.ui.components.CardMenuDefaults
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.MenuItem
import app.navigator.ui.components.cardMenuButton
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import java.time.Duration
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A guide row shares one logo lookup and one fade between its tile and the color of its cells. */
@Stable
internal class LiveChannelLogoState(cached: LiveLogoTile?) {
  var logo by mutableStateOf(cached)
  var missed by mutableStateOf(false)
  val reveal = Animatable(1f)
}

@Composable
internal fun rememberLiveChannelLogo(channel: LiveChannel): LiveChannelLogoState {
  val container = LocalAppContainer.current
  val source by container.appSettings.channelLogoSource.collectAsStateWithLifecycle()
  val tiles = LiveLogoTiles.shared
  val reduceMotion = NavigatorTheme.reduceMotion
  // a recycled row starts with its own cached logo on the first frame.
  val state = remember(source.tileKey(channel)) { LiveChannelLogoState(tiles?.cached(channel, source)) }
  // the tabs stay composed, so a color that the guide found since is not in search yet. it comes with the change of tab.
  val tab by LocalAppRouter.current.tab.collectAsStateWithLifecycle()
  LaunchedEffect(state, tab) {
    val shown = state.logo ?: return@LaunchedEffect
    tiles?.cached(channel, source)?.takeIf { it.tile.color != shown.tile.color }?.let { state.logo = it }
  }
  LaunchedEffect(state) {
    if (state.logo != null || tiles == null) return@LaunchedEffect
    // a fling passes hundreds of rows; only the ones that stay load.
    delay(LOAD_DELAY_MILLIS)
    // the name stands in after the first try; a row still on screen gets two more.
    for (wait in RETRY_MILLIS) {
      val found = tiles.tile(channel, source, container.appModel.service.value)
      if (found != null || !state.missed) {
        if (!reduceMotion) state.reveal.snapTo(0f)
        state.logo = found
        state.missed = found == null
        if (!reduceMotion) state.reveal.animateTo(1f, Motion.revealTile())
      }
      if (found != null || wait == 0L) return@LaunchedEffect
      delay(wait)
    }
  }
  return state
}

// parity: browse.live-tv
/**
 * A channel's logo on a tile in the channel's own color ([LogoTile]), or its
 * name when it has none. Decorative: the control around it names the channel.
 *
 * [hasEdge] draws a line around the tile, for a page. Over video it only looks like a dark frame.
 */
@Composable
internal fun LiveChannelLogo(
  channel: LiveChannel,
  size: DpSize,
  modifier: Modifier = Modifier,
  cornerRadius: Dp = Radius.large,
  hasEdge: Boolean = true,
  state: LiveChannelLogoState = rememberLiveChannelLogo(channel),
  /** Moves the logo or the name apart from its tile. */
  ink: Modifier = Modifier,
  /** How much of what is on has aired, as a bar on the tile. */
  progress: Float? = null,
  fallbackIcon: Lucide? = null,
) {
  val logo = state.logo
  val isPicture = logo?.tile?.isPicture == true
  val lift = if (progress == null || isPicture) 0.dp else LiveTileBarLift
  val ink = if (lift > 0.dp) ink.offset(y = -lift) else ink
  val reveal = state.reveal
  val shape = RoundedCornerShape(cornerRadius)
  Box(
    modifier
      .size(size)
      .clip(shape)
      // the color comes in with the logo. read while drawing, so a fade composes nothing.
      .drawBehind { drawRect(lerp(LiveChannelLogoEmpty, logo?.tile?.color?.toColor() ?: LiveChannelLogoEmpty, reveal.value)) }
      // black tiles on the dark page and white ones on the light page need an edge, also over the guide's gray cells.
      .then(if (hasEdge) Modifier.border(1.dp, liveChannelLogoEdge, shape) else Modifier)
      .clearAndSetSemantics { },
    contentAlignment = Alignment.Center,
  ) {
    if (logo != null) {
      LogoArtwork(logo, ink, lift, alpha = { reveal.value })
    } else if (state.missed && fallbackIcon != null) {
      LucideIcon(fallbackIcon, ink.graphicsLayer { alpha = reveal.value }, size = size.height * 0.5f, tint = Color.White)
    } else if (state.missed) {
      Text(
        channel.name,
        ink.padding(Spacing.xs).graphicsLayer { alpha = reveal.value },
        style = TypeRole.chip.style.copy(lineBreak = LineBreak.Heading),
        color = Color.White,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
    // a tile is one flat color, so it needs no blur or shade: they only smear the letters and turn a white tile gray.
    if (progress != null) {
      if (isPicture) ArtworkScrim(Modifier.matchParentSize(), quality = ArtworkQuality.poster)
      LiveTileBar(progress, size.width, Modifier.align(Alignment.BottomCenter), logo?.tile)
    }
  }
}

/**
 * The canvas drawn so that its ink fills the middle of the tile. The sides
 * get more air than the top, or a wide wordmark towers over a square mark.
 */
@Composable
private fun LogoArtwork(logo: LiveLogoTile, modifier: Modifier, lift: Dp, alpha: () -> Float) {
  val corners = remember { Path() }
  Canvas(modifier.fillMaxSize()) {
    val boxWidth = size.width * 0.72f
    val boxHeight = if (lift > 0.dp) liveTileTallest(size.height, lift.toPx()) else size.height * 0.66f
    val place = logo.tile.placement(boxWidth.toDouble(), boxHeight.toDouble())
    val left = (size.width - boxWidth) / 2 + place.x.toFloat()
    val top = (size.height - boxHeight) / 2 + place.y.toFloat()
    val draw = {
      drawImage(
        logo.image,
        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
        dstSize = IntSize(place.width.roundToInt().coerceAtLeast(1), place.height.roundToInt().coerceAtLeast(1)),
        alpha = alpha(),
        filterQuality = FilterQuality.Medium,
      )
    }
    if (!logo.tile.isCard) {
      draw()
    } else {
      // a finished picture has corners of its own; every other logo ends in clear space or the tile's color.
      corners.rewind()
      corners.addRoundRect(
        RoundRect(Rect(left, top, left + place.width.toFloat(), top + place.height.toFloat()), CornerRadius(4.dp.toPx())),
      )
      clipPath(corners) { draw() }
    }
  }
}

internal fun LogoTile.RGB.toColor(): Color = Color(red, green, blue)

/** A channel's tile before its logo. */
internal val LiveChannelLogoEmpty: Color = LogoTile.base.toColor()

internal val liveChannelLogoEdge: Color
  @Composable get() = NavigatorTheme.palette.foreground.copy(alpha = 0.1f)

private const val LOAD_DELAY_MILLIS = 60L
private val RETRY_MILLIS = longArrayOf(4_000, 15_000, 0)

/**
 * What a channel's tap and its press-and-hold menu do. One for each page;
 * draw [LiveChannelActionsHost] once beside its channels for the error.
 */
@Stable
class LiveChannelActions internal constructor(
  private val live: () -> LiveTVModel?,
  private val scope: CoroutineScope,
  private val haptic: (HapticFeedback) -> Unit,
  private val open: (LiveChannel, List<LiveChannel>) -> Unit,
) {
  internal var failed by mutableStateOf(false)

  fun watch(channel: LiveChannel, lineup: List<LiveChannel>) {
    haptic(HapticFeedback.impact)
    open(channel, lineup)
  }

  fun setFavorite(favorite: Boolean, channel: LiveChannel) {
    val live = live() ?: return
    haptic(if (favorite) HapticFeedback.toggleOn else HapticFeedback.toggleOff)
    scope.launch {
      if (runCatchingCancellable { live.setFavorite(favorite, channel) }.isFailure) {
        haptic(HapticFeedback.failure)
        failed = true
      }
    }
  }
}

@Composable
fun rememberLiveChannelActions(): LiveChannelActions {
  val container = LocalAppContainer.current
  val router = LocalAppRouter.current
  val haptics = LocalHaptics.current
  val scope = rememberCoroutineScope()
  return remember(container, router, haptics) {
    LiveChannelActions(
      live = { container.appModel.liveTV.value },
      scope = scope,
      haptic = haptics::play,
      open = router.playback::watch,
    )
  }
}

@Composable
fun LiveChannelActionsHost(actions: LiveChannelActions) {
  if (!actions.failed) return
  AlertDialog(
    onDismissRequest = { actions.failed = false },
    confirmButton = { TextButton(onClick = { actions.failed = false }) { Text(stringResource(R.string.live_ok)) } },
    title = { Text(stringResource(R.string.live_favorite_failed)) },
    text = { Text(stringResource(R.string.live_favorite_failed_hint)) },
  )
}

/**
 * The rows under a held channel: watch it, read about the program, or
 * change the favorite. [lineup] runs only when the viewer chooses to watch.
 */
@Composable
internal fun LiveChannelMenu(
  channel: LiveChannel,
  actions: LiveChannelActions,
  lineup: () -> List<LiveChannel>,
  showInfo: (() -> Unit)? = null,
) {
  val live by LocalAppContainer.current.appModel.liveTV.collectAsStateWithLifecycle()
  val favorites = live?.favorites?.collectAsStateWithLifecycle()?.value.orEmpty()
  // the row stands for all its copies, so the favorite is by what the channel is.
  val station = channel.station
  val favorite = if (live != null) favorites.any { it.identity == station.identity } else channel.hasFavorite
  MenuItem(
    stringResource(if (channel.game == null) R.string.live_watch else R.string.live_watch_game),
    icon = Lucide.play,
    onClick = { actions.watch(channel, lineup()) },
    modifier = Modifier.testTag("live-menu-watch"),
  )
  if (showInfo != null) {
    MenuItem(
      stringResource(R.string.live_program_info),
      icon = Lucide.info,
      onClick = showInfo,
      modifier = Modifier.testTag("live-menu-info"),
    )
  }
  // a favorite is a channel, and a game on several does not say which.
  if (channel.game?.isOnSeveral == true) return
  MenuItem(
    stringResource(if (favorite) R.string.live_remove_favorite else R.string.live_add_favorite),
    icon = Lucide.heart,
    onClick = { actions.setFavorite(!favorite, station) },
    modifier = Modifier.testTag("live-menu-favorite"),
  )
}

// parity: search.live-tv
/**
 * A channel or a program in Search: the logo, the name that fits the search,
 * and under it when it is on and where. A later program opens its sheet, one
 * that is on plays.
 */
// a viewer types the name of a game or a show, so that name leads. the guide leads with the channel, because there it stays in place.
@Composable
internal fun LiveSearchRow(
  hit: LiveSearchHit,
  /** Another result has the same channel name, so this one says where its channel is from. */
  isNameShared: Boolean,
  /** The channels beside it, for channel up and down in the player. */
  lineup: List<LiveChannel>,
  actions: LiveChannelActions,
  showInfo: (LiveProgramInfo) -> Unit,
  modifier: Modifier = Modifier,
  section: SportsLeague? = null,
  onOpen: () -> Unit = {},
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val time = rememberLiveTime()
  val channel = hit.channel
  val program = hit.program ?: channel.current
  // what the feed of one event shows is only in its name.
  val event = if (program == null) channel.event else null
  val place = if (isNameShared) channel.nameWithCountry else channel.name
  val name = hit.title ?: event?.name ?: place
  // the minutes go down and the bar grows while the page is open.
  val now = rememberMinute()
  val airing = if (hit.isLater || hit.isIdle) null else program?.takeIf { !it.isOver(now) }
  val left = airing?.let { TimeLeftLabel(seconds = Duration.between(now, it.end).toMillis() / 1000.0) }
  // the minutes that are left and the channel, or "9:00 PM · VORN 1" for a later program. the time is first, so it is
  // never what a long name cuts off, and the rows can be compared down one edge.
  // it says how much is left and not when it ends, because an end time alone leaves the math to the viewer.
  // parity: search.live-games
  val game = channel.game
  val gamePlace = channel.gamePlace()
  fun detail(left: String?): String? = when {
    program == null -> {
      // the provider's own words for the time when it does not say of which country its clock is.
      val start = game?.start?.let(time::start) ?: listOfNotNull(game?.day?.let(time::day), game?.clock).joinToString(" ").ifEmpty { null }
      listOfNotNull(start, gamePlace ?: event?.feed).joinToString(" · ").ifEmpty { null }
    }
    hit.isIdle -> program.name
    else -> {
      // a game on one channel names it, with its country beside another of that name.
      val source = when {
        game != null && (game.isOnSeveral || !isNameShared) -> gamePlace ?: place
        hit.program == null && game == null -> program.name
        else -> place
      }
      when {
        hit.isLater -> "${time.start(program)} · $source"
        left != null -> "$left · $source"
        // it ended while the row was on screen. the channel is still a place to go, and the old program's name is not.
        hit.program == null && game == null -> null
        else -> source
      }
    }
  }
  val detail = detail(left?.label)
  val info = program?.let { { showInfo(LiveProgramInfo(channel, it, lineup)) } }
  val spoken = listOfNotNull(name, detail(left?.spoken)).joinToString()
  Row(
    modifier
      .fillMaxWidth()
      .cardMenuButton(
        onClick = {
          onOpen()
          if (hit.isLater && info != null) {
            haptics.play(HapticFeedback.selection)
            info()
          } else {
            actions.watch(channel, lineup)
          }
        },
        label = name,
        onClickLabel = stringResource(
          when {
            hit.isLater -> R.string.live_program_info
            game != null -> R.string.live_watch_game
            else -> R.string.live_watch
          },
        ),
        onLongClickLabel = stringResource(R.string.live_channel_options),
        holdScale = CardMenuDefaults.wideHoldScale,
        menu = { LiveChannelMenu(channel, actions, { lineup }, info) },
      )
      .semantics { contentDescription = spoken }
      .testTag("live-result-${channel.id}"),
    horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    LiveRowPicture(channel, liveSearchTile, progress = airing?.progress(now)?.toFloat(),
      searchIcon = section?.fallbackIcon ?: remember(hit) { hit.sportIcon ?: Lucide.tv }, competition = section?.darkIcon,
    )
    Column(Modifier.weight(1f).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
      Text(name, style = TypeRole.cardTitle.style, color = palette.foreground, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (detail != null) {
        Text(
          detail,
          // the name's size. the weight and the color already make it the quieter one.
          style = TypeRole.caption.style.copy(fontFeatureSettings = "tnum"),
          color = palette.mutedForeground,
          // a channel's own name is short, so what is on there has room for two lines. and large text must not hide how
          // many channels have a game.
          maxLines = if (hit.program == null || game != null) 2 else 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

/** Holds the place of a [LiveSearchRow] that is on its way. */
@Composable
internal fun LiveSearchRowSkeleton(modifier: Modifier = Modifier) {
  val color = NavigatorTheme.palette.skeleton
  val density = LocalDensity.current
  // the row's own line heights, so the bars grow with the text size.
  val title = with(density) { TypeRole.cardTitle.style.lineHeight.toDp() }
  val line = with(density) { TypeRole.caption.style.lineHeight.toDp() }
  Row(
    modifier.fillMaxWidth().clearAndSetSemantics { },
    horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(liveSearchTile).background(color, RoundedCornerShape(Radius.large)))
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
      Box(Modifier.height(title), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.size(160.dp, 12.dp).background(color, CircleShape))
      }
      Box(Modifier.height(line), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.size(112.dp, 10.dp).background(color, CircleShape))
      }
    }
  }
}

private val liveSearchTile = DpSize(112.dp, 63.dp)
