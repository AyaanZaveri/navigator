package app.navigator.ui.live

import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import app.navigator.R
import app.navigator.core.LiveChannel
import app.navigator.core.MatchupTile
import app.navigator.core.feedName
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.SunghyunSans
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// parity: search.live-games
/** The picture of a row: a game's own art, or the channel's logo. */
@Composable
internal fun LiveRowPicture(
  channel: LiveChannel,
  size: DpSize,
  modifier: Modifier = Modifier,
  cornerRadius: Dp = Radius.large,
  hasEdge: Boolean = true,
) {
  // two sides without colors, such as two colleges, keep the logo of the channel that shows them.
  val tile = remember(channel.game) { channel.game?.let { MatchupTile(it) } }
  if (tile != null) {
    LiveGameArt(tile, size, modifier, cornerRadius, hasEdge)
  } else {
    LiveChannelLogo(channel, size, modifier, cornerRadius, hasEdge)
  }
}

/** Where a game is: "7 channels", or the one channel that has it. Null without a game. */
@Composable
internal fun LiveChannel.gamePlace(): String? {
  val game = game ?: return null
  return if (game.isOnSeveral) pluralStringResource(R.plurals.live_game_channels, game.channels.size, game.channels.size) else feedName
}

/** Two teams' crests on their colors, which meet on a slant ([LiveGameDrawing]). Decorative: the control around it names the game. */
@Composable
internal fun LiveGameArt(
  tile: MatchupTile,
  size: DpSize,
  modifier: Modifier = Modifier,
  cornerRadius: Dp = Radius.large,
  hasEdge: Boolean = true,
) {
  val density = LocalDensity.current
  val key = with(density) { LiveGameArtStore.Key(tile, size.width.roundToPx(), size.height.roundToPx()) }
  val state = rememberLiveGameArt(key)
  val shape = RoundedCornerShape(cornerRadius)
  // a scoreboard has the first side on the left in every language.
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Box(
      modifier
        .size(size)
        .clip(shape)
        .drawBehind {
          val art = state.art
          val alpha = state.reveal.value
          // the colors need nothing from the web, so they are there with the row's text.
          if (art?.image == null || alpha < 1f) {
            drawIntoCanvas { LiveGameDrawing.grounds(it.nativeCanvas, tile, this.size.width, this.size.height) }
          }
          art?.image?.let { drawImage(it, alpha = alpha) }
        }
        .then(if (hasEdge) Modifier.border(1.dp, liveChannelLogoEdge, shape) else Modifier)
        .clearAndSetSemantics { },
    ) {
      val missing = state.art?.missing
      if (missing != null && true in missing) {
        // the size of the letters comes from the tile, as in a logo: the row's text says the names and grows with the viewer's text size.
        val letters = with(density) { min(size.width * 0.17f, size.height * 0.34f).toSp() }
        val style = TextStyle(fontFamily = SunghyunSans, fontWeight = NavigatorFace.bold.weight, fontSize = letters)
        Row(Modifier.fillMaxSize().graphicsLayer { alpha = state.reveal.value }, verticalAlignment = Alignment.CenterVertically) {
          for ((side, half) in listOf(tile.leading, tile.trailing).withIndex()) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
              if (missing[side]) Text(half.code, style = style, color = half.ink.toColor(), maxLines = 1, softWrap = false)
            }
          }
        }
      }
    }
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
    // the codes stand in after the first try, as a channel's name does for its logo.
    for (wait in longArrayOf(4_000, 15_000, 0)) {
      val art = LiveGameArtStore.art(key)
      if (art.isWhole || state.art == null) {
        if (!reduceMotion) state.reveal.snapTo(0f)
        state.art = art
        if (!reduceMotion) state.reveal.animateTo(1f, Motion.revealTile())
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
  data class Key(val tile: MatchupTile, val width: Int, val height: Int)

  class Art(
    /** Null when neither crest is there. */
    val image: ImageBitmap?,
    /** The sides without a crest. */
    val missing: List<Boolean>,
  ) {
    val isWhole: Boolean get() = true !in missing
  }

  private const val MEMORY = 24 shl 20

  private val cache = object : LruCache<Key, Art>(MEMORY) {
    override fun sizeOf(key: Key, value: Art): Int = key.width * key.height * 4
  }
  private val inFlight = HashMap<Key, Deferred<Art>>()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  fun cached(key: Key): Art? = cache.get(key)

  /** Rows that ask for the same art share the work, on the main thread's own list. */
  suspend fun art(key: Key): Art {
    cached(key)?.let { return it }
    val task = inFlight.getOrPut(key) { scope.async { make(key) } }
    val art = task.await()
    inFlight.remove(key)
    // without a crest it is not kept, so the next look asks the web again.
    if (art.isWhole) cache.put(key, art)
    return art
  }

  private suspend fun make(key: Key): Art = coroutineScope {
    val halves = listOf(key.tile.leading, key.tile.trailing)
    // the decoded files do not stay: only the finished art is on screen.
    val pictures = halves.map { half -> async { half.icon?.let { LiveLogoTiles.shared?.load(it) } } }.awaitAll()
    withContext(Dispatchers.Default) {
      val crests = pictures.map { it?.let(LiveGameDrawing.Crest::of) }
      val missing = crests.map { it == null }
      if (false !in missing || key.width <= 0 || key.height <= 0) return@withContext Art(null, listOf(true, true))
      val image = LiveGameDrawing.image(key.tile, crests, key.width, key.height)
      image.prepareToDraw()
      Art(image.asImageBitmap(), missing)
    }
  }
}
