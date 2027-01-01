package app.navigator.ui.live

import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.R
import app.navigator.core.LiveChannel
import app.navigator.core.SportsLeague
import app.navigator.ui.components.ArtworkImage
import app.navigator.core.LiveGame
import app.navigator.core.LogoTile
import app.navigator.core.Lucide
import app.navigator.core.MatchupGround
import app.navigator.core.MatchupTile
import app.navigator.core.TennisArtwork
import app.navigator.core.feedName
import app.navigator.core.runCatchingCancellable
import app.navigator.ui.components.ArtworkQuality
import app.navigator.ui.components.ArtworkScrim
import app.navigator.ui.components.ImagePipeline
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.ProgressCapsule
import app.navigator.ui.components.ProgressCapsuleHeight
import app.navigator.ui.theme.FixedPalette
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.SunghyunSans
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/** A roster change only invalidates rows that can show player flags. */
@Composable
internal fun rememberMatchupTile(game: LiveGame?): MatchupTile? {
  if (game == null) return null
  if (!TennisArtwork.needsPlayers(game)) return remember(game) { MatchupTile(game) }
  val artwork by TennisArtwork.current.collectAsStateWithLifecycle()
  return remember(game, artwork) { artwork.tile(game) }
}

// parity: search.live-games
/** The picture of a row: a game's own art, or the channel's logo. */
@Composable
internal fun LiveRowPicture(
  channel: LiveChannel,
  size: DpSize,
  modifier: Modifier = Modifier,
  cornerRadius: Dp = Radius.large,
  hasEdge: Boolean = true,
  /** How much of what is on has aired, as a bar on the picture. */
  progress: Float? = null,
  /** Search names the channel beside the tile and can identify individual sports. */
  searchIcon: Lucide? = null,
  competition: SportsLeague.Logo? = null,
) {
  val tile = rememberMatchupTile(channel.game)
  if (tile != null) {
    LiveGameArt(tile, size, modifier, cornerRadius = cornerRadius, hasEdge = hasEdge, progress = progress)
  } else if (searchIcon != null && searchIcon != Lucide.tv) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
      modifier.size(size).background(LiveChannelLogoEmpty, shape)
        .then(if (hasEdge) Modifier.border(1.dp, liveChannelLogoEdge, shape) else Modifier)
        .clearAndSetSemantics { },
      contentAlignment = Alignment.Center,
    ) {
      val lift = if (progress == null) 0.dp else LiveTileBarLift
      var displayed by remember(competition) { mutableStateOf(false) }
      if (competition != null) {
        val mark = competition.size(tallest = size.height.value * 0.62)
        val tint = if (competition.monochrome) ColorFilter.tint(Color.White) else null
        ArtworkImage(
          sources = remember(competition) { listOf(competition.url) },
          modifier = Modifier.offset(y = -lift).size(mark.side.dp)
            .then(if (tint == null) Modifier else Modifier.graphicsLayer { colorFilter = tint }),
          contentScale = ContentScale.Fit, placeholder = Color.Transparent, symbol = false, outline = false,
          onDisplay = { displayed = it != null },
        )
      }
      if (!displayed) LucideIcon(searchIcon, Modifier.offset(y = -lift), size = size.height * 0.5f, tint = Color.White)
      if (progress != null) LiveTileBar(progress, size.width, Modifier.align(Alignment.BottomCenter))
    }
  } else {
    LiveChannelLogo(channel, size, modifier, cornerRadius, hasEdge, progress = progress, fallbackIcon = searchIcon)
  }
}

/**
 * The progress bar on a row's picture, with the shape of [ProgressCapsule]. [width] is the picture's.
 * With a channel's [tile] it has the logo's color. A game has two sides, so its bar takes neither's.
 */
@Composable
internal fun LiveTileBar(progress: Float, width: Dp, modifier: Modifier = Modifier, tile: LogoTile? = null) {
  val brand = tile?.barColor?.toColor()
  val isLight = tile?.isLight == true
  ProgressCapsule(
    progress,
    fill = brand ?: if (isLight) FixedPalette.Resume.fillOnLight else FixedPalette.Resume.fill,
    track = if (isLight) brand?.copy(alpha = 0.2f) ?: FixedPalette.Resume.trackOnLight else FixedPalette.Resume.track,
    modifier = modifier.padding(bottom = LiveTileBarBottom),
    width = width - 16.dp,
  )
}

private val LiveTileBarBottom = 6.dp

/** How much higher the logo or the crests are, so they are in the middle of the room over the bar. */
internal val LiveTileBarLift = (LiveTileBarBottom + ProgressCapsuleHeight) / 2

/** How high they can be over a bar that lifts them by [lift], so a tall one is as far from the bar as from the top edge. */
internal fun liveTileTallest(height: Float, lift: Float): Float = (height - 2 * lift) * 0.7f

/** Where a game is: "7 channels", or the one channel that has it. Null without a game. */
@Composable
internal fun LiveChannel.gamePlace(): String? {
  val game = game ?: return null
  return if (game.isOnSeveral) pluralStringResource(R.plurals.live_game_channels, game.channels.size, game.channels.size) else feedName
}

/** Two teams' crests on their colors, which flow around each other ([LiveGameDrawing]). Decorative: the control around it names the game. */
@Composable
internal fun LiveGameArt(
  tile: MatchupTile,
  size: DpSize,
  modifier: Modifier = Modifier,
  shape: MatchupGround.Shape = MatchupGround.Shape.Tile,
  cornerRadius: Dp = Radius.large,
  hasEdge: Boolean = true,
  /** Only for a tile. */
  progress: Float? = null,
) {
  val density = LocalDensity.current
  val isSheet = shape == MatchupGround.Shape.Sheet
  // a tile is a picture of its own, as a poster is, so it is the same in light mode. only the sheet's art is a part of the page behind it.
  val isDark = !isSheet || NavigatorTheme.isDark
  val key = with(density) {
    LiveGameArtStore.Key(
      LiveGameArtStore.Ground(tile, shape, isDark), size.width.roundToPx(), size.height.roundToPx(),
      grain = if (isSheet) (this.density * 0.67f).roundToInt().coerceAtLeast(1) else 1,
      bar = if (progress == null) null else Density(this.density),
    )
  }
  val state = rememberLiveGameArt(key)
  // the colors need nothing from the web, so they are there with the row's text.
  val ground = remember(key.ground) { LiveGameArtStore.ground(key.ground) }
  val corners = RoundedCornerShape(cornerRadius)
  // a scoreboard has the first side on the left in every language.
  val direction = LocalLayoutDirection.current
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Box(
      modifier
        .size(size)
        .clip(corners)
        // a sheet's colors are half clear, so the two pictures would add up. each gives way to the other, and the sum stays the same.
        .then(if (isSheet) Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen) else Modifier)
        .drawBehind {
          val art = state.art
          val alpha = if (art == null) 0f else state.reveal.value
          val room = IntSize(this.size.width.roundToInt(), this.size.height.roundToInt())
          if (alpha < 1f) drawImage(ground, dstSize = room, alpha = if (isSheet) 1f - alpha else 1f)
          art?.let { drawImage(it.image, alpha = alpha, blendMode = if (isSheet) BlendMode.Plus else BlendMode.SrcOver) }
        }
        .then(if (hasEdge) Modifier.border(1.dp, liveChannelLogoEdge, corners) else Modifier)
        .clearAndSetSemantics { },
    ) {
      state.art?.missing?.forEachIndexed { side, isMissing ->
        if (isMissing) Code(if (side == 0) tile.leading else tile.trailing, LiveGameDrawing.spot(side, shape, size.width.value, size.height.value, if (progress == null) 0f else LiveTileBarLift.value), state)
      }
      if (progress != null) {
        // the poster cards' shade, since a team's gold or white can be under the bar.
        ArtworkScrim(Modifier.matchParentSize(), quality = ArtworkQuality.poster)
        CompositionLocalProvider(LocalLayoutDirection provides direction) { LiveTileBar(progress, size.width, Modifier.align(Alignment.BottomCenter)) }
      }
    }
  }
}

/** The letters of a side without its crest. */
@Composable
private fun Code(half: MatchupTile.Half, spot: LiveGameDrawing.Spot, state: LiveGameArtState) {
  // the size of the letters comes from the tile, as in a logo: the row's text says the names and grows with the viewer's text size.
  val density = LocalDensity.current
  val letters = with(density) { (spot.tall * 0.5f).dp.toSp() }
  // white letters can reach into the yellow between the two sides.
  val shadow = if (half.ink.red < 128) null else with(density) {
    Shadow(Color.Black.copy(alpha = 0.3f), Offset(0f, (spot.tall * 0.02f).dp.toPx()), (spot.tall * 0.1f).dp.toPx())
  }
  val room = (spot.tall * 1.4f).dp
  Box(Modifier.offset(spot.x.dp - room / 2, spot.y.dp - room / 2).size(room).graphicsLayer { alpha = state.reveal.value }, contentAlignment = Alignment.Center) {
    Text(
      half.code,
      style = TextStyle(fontFamily = SunghyunSans, fontWeight = NavigatorFace.bold.weight, fontSize = letters, shadow = shadow),
      color = half.ink.toColor(), maxLines = 1, softWrap = false,
    )
  }
}

@Stable
private class LiveGameArtState(cached: LiveGameArtStore.Art?) {
  var art by mutableStateOf(cached)
  val reveal = Animatable(1f)
}

@Composable
private fun rememberLiveGameArt(key: LiveGameArtStore.Key): LiveGameArtState {
  val reduceMotion = NavigatorTheme.reduceMotion
  // a row that is used again for another game must not show the last one.
  val state = remember(key) { LiveGameArtState(LiveGameArtStore.cached(key)) }
  LaunchedEffect(state) {
    if (state.art != null) return@LaunchedEffect
    // Keep a complete pair of flags visible if the photos load slowly.
    if (key.ground.tile.leading.portrait != null) launch {
      delay(180)
      if (state.art == null) {
        val flags = LiveGameArtStore.art(key.copy(flagsOnly = true))
        if (state.art == null) state.art = flags
      }
    }
    // the codes stand in after the first try, as a channel's name does for its logo.
    for (wait in longArrayOf(4_000, 15_000, 0)) {
      val art = LiveGameArtStore.art(key)
      val current = state.art
      if (current == null || art.isWhole || art.missing.count { it } < current.missing.count { it }) {
        if (!reduceMotion && current == null) state.reveal.snapTo(0f)
        state.art = art
        if (!reduceMotion && current == null) state.reveal.animateTo(1f, Motion.revealTile())
      }
      if (art.isWhole || wait == 0L) return@LaunchedEffect
      delay(wait)
    }
  }
  return state
}

/**
 * Draws the art of each game once for each size and keeps it in memory. The
 * crests are in the disk cache with every other picture from the web.
 */
internal object LiveGameArtStore {
  /** The colors without the crests. They are the same at every size. */
  data class Ground(val tile: MatchupTile, val shape: MatchupGround.Shape, val isDark: Boolean)

  /** With [bar], the screen's density, the art gets softer under a progress bar. */
  data class Key(val ground: Ground, val width: Int, val height: Int, val grain: Int, val bar: Density? = null, val flagsOnly: Boolean = false)

  class Art(
    val image: ImageBitmap,
    /** The sides without a crest. */
    val missing: List<Boolean>,
    private val waitingForPhotos: Boolean,
  ) {
    val isWhole: Boolean get() = true !in missing && !waitingForPhotos
  }

  private const val MEMORY = 24 shl 20

  private val cache = object : LruCache<Key, Art>(MEMORY) {
    override fun sizeOf(key: Key, value: Art): Int = key.width * key.height * 4
  }
  private val grounds = LruCache<Ground, ImageBitmap>(60)
  private val inFlight = HashMap<Key, Deferred<Art>>()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  fun cached(key: Key): Art? = cache.get(key)

  // it is small and only a formula, so it is made at once, in the row's first frame.
  fun ground(ground: Ground): ImageBitmap = grounds.get(ground)
    ?: LiveGameDrawing.ground(MatchupGround(ground.tile, ground.shape, ground.isDark)).asImageBitmap().also { grounds.put(ground, it) }

  /** Rows that ask for the same art share the work, on the main thread's own list. */
  suspend fun art(key: Key): Art {
    cached(key)?.let { return it }
    val task = inFlight.getOrPut(key) { scope.async { make(key) } }
    val art = task.await()
    inFlight.remove(key)
    // A temporary failure must not leave a flag-only result in the portrait cache.
    if (art.isWhole) cache.put(key, art)
    return art
  }

  private suspend fun make(key: Key): Art = coroutineScope {
    val (tile, shape, isDark) = key.ground
    val halves = listOf(tile.leading, tile.trailing)
    // The same disk cache holds flags and normalized WebPs. Only request a complete portrait pair.
    val flags = halves.map { half -> async { half.icon?.let { LiveLogoTiles.shared?.load(it) } } }
    val sources = halves.mapNotNull { it.portrait }.takeIf { !key.flagsOnly && it.size == 2 }
    val photos = sources?.map { source ->
      async { runCatchingCancellable { LiveLogoTiles.shared?.load(source.url) }.getOrNull() }
    }
    val pictures = flags.awaitAll()
    val players = photos?.awaitAll()
    withContext(Dispatchers.Default) {
      val crests = pictures.map { it?.let(LiveGameDrawing.Crest::of) }
      val portraits = players?.filterNotNull()?.takeIf { images ->
        images.size == 2 && halves.indices.all { !halves[it].isFlag || crests[it] != null } &&
          images.all(LiveGameDrawing::isPortrait)
      }
      val lift = key.bar?.run { LiveTileBarLift.toPx() } ?: 0f
      val image = LiveGameDrawing.image(
        tile, shape, isDark, crests, key.width.coerceAtLeast(1), key.height.coerceAtLeast(1), key.grain, lift, portraits,
      ) { bitmap ->
        // Bake the progressive blur into scrolling artwork, below the small shoulder flags.
        key.bar?.let { ImagePipeline.blurProgressively(bitmap, ArtworkQuality.resume.layers, it.density) }
      }
      image.prepareToDraw()
      Art(image.asImageBitmap(), missing = crests.map { portraits == null && it == null }, waitingForPhotos = sources != null && portraits == null)
    }
  }
}
