package app.navigator.ui.live

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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
import app.navigator.core.LiveTVModel
import app.navigator.core.LogoTile
import app.navigator.core.Lucide
import app.navigator.core.runCatchingCancellable
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.CardMenuDefaults
import app.navigator.ui.components.MenuItem
import app.navigator.ui.components.cardMenuButton
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The guide row shares one logo lookup and one fade with the program on now. */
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
  val state = remember(channel.id, channel.logo, source) { LiveChannelLogoState(tiles?.cached(channel, source)) }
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
) {
  val logo = state.logo
  val reveal = state.reveal
  val shape = RoundedCornerShape(cornerRadius)
  Box(
    modifier
      .size(size)
      .clip(shape)
      // the color comes in with the logo. read while drawing, so a fade composes nothing.
      .drawWithCache {
        val fill = logo?.tile?.color?.toColor() ?: LiveChannelLogoEmpty
        val brush = logo?.background?.let { background ->
          val colors = background.colors.map { it.toColor() }
          when (background.style) {
            LogoTile.Background.Style.diagonal -> Brush.linearGradient(colors)
            LogoTile.Background.Style.corner -> Brush.radialGradient(colors, Offset.Zero, this.size.width * 0.72f)
            LogoTile.Background.Style.glow -> Brush.verticalGradient(colors)
          }
        }
        onDrawBehind {
          if (brush == null) {
            drawRect(lerp(LiveChannelLogoEmpty, fill, reveal.value))
          } else {
            if (reveal.value < 1f) drawRect(LiveChannelLogoEmpty)
            drawRect(brush, alpha = reveal.value)
          }
        }
      }
      // black tiles on the dark page and white ones on the light page need an edge, also over the guide's gray cells.
      .then(if (hasEdge) Modifier.border(1.dp, liveChannelLogoEdge, shape) else Modifier)
      .clearAndSetSemantics { },
    contentAlignment = Alignment.Center,
  ) {
    if (logo != null) {
      LogoArtwork(logo, ink, alpha = { reveal.value })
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
  }
}

/**
 * The canvas drawn so that its ink fills the middle of the tile. The sides
 * get more air than the top, or a wide wordmark towers over a square mark.
 */
@Composable
private fun LogoArtwork(logo: LiveLogoTile, modifier: Modifier, alpha: () -> Float) {
  val corners = remember { Path() }
  Canvas(modifier.fillMaxSize()) {
    val boxWidth = size.width * 0.72f
    val boxHeight = size.height * 0.66f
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
  val favorite = if (live != null) favorites.any { it.identity == channel.identity } else channel.hasFavorite
  MenuItem(
    stringResource(R.string.live_watch),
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
  MenuItem(
    stringResource(if (favorite) R.string.live_remove_favorite else R.string.live_add_favorite),
    icon = Lucide.heart,
    onClick = { actions.setFavorite(!favorite, channel) },
    modifier = Modifier.testTag("live-menu-favorite"),
  )
}

/** A channel as a rail card on Home and in Search: its logo, its name and what is on now. */
@Composable
fun LiveChannelCard(
  channel: LiveChannel,
  width: Dp,
  /** The channels beside it, for channel up and down in the player. */
  lineup: List<LiveChannel>,
  actions: LiveChannelActions,
  modifier: Modifier = Modifier,
  onOpen: () -> Unit = {},
) {
  val palette = NavigatorTheme.palette
  val spoken = listOfNotNull(channel.name, channel.current?.name).joinToString()
  Column(
    modifier
      .width(width)
      .cardMenuButton(
        onClick = {
          onOpen()
          actions.watch(channel, lineup)
        },
        label = channel.name,
        onClickLabel = stringResource(R.string.live_watch),
        onLongClickLabel = stringResource(R.string.live_channel_options),
        holdScale = CardMenuDefaults.wideHoldScale,
        menu = { LiveChannelMenu(channel, actions, { lineup }) },
      )
      .semantics { contentDescription = spoken }
      .testTag("live-card-${channel.id}"),
    verticalArrangement = Arrangement.spacedBy(Spacing.s),
  ) {
    LiveChannelLogo(channel, DpSize(width, (width.value * 9 / 16).roundToInt().dp))
    Column(Modifier.clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
      Text(channel.name, style = TypeRole.cardTitle.style, color = palette.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
      // a space holds the line, so cards with and without a program line up.
      Text(
        channel.current?.name ?: " ",
        style = TypeRole.cardSubtitle.style,
        color = palette.mutedForeground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

/** Two and a bit on a phone, so the rail shows that it scrolls. */
fun liveChannelCardWidth(metrics: LayoutMetrics): Dp = if (metrics.isRoomy) 200.dp else 156.dp
