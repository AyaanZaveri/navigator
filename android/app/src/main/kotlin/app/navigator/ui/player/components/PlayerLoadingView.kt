package app.navigator.ui.player.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.player.PlayerLayoutMetrics
import app.navigator.core.player.PlayerMetadata
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.TitleWordmark
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.TypeRole
import kotlin.math.PI
import kotlin.math.cos

/** Loop timing for the loading screen (mobile DESIGN.md, Video player). */
object PlayerLoadingMotion {
  /** The wordmark breathes once every 2.88 seconds. */
  const val breathMillis: Int = 2880

  /** With reduce motion, an opacity-only pulse every 4.8 seconds. */
  const val reducedBreathMillis: Int = 4800

  /** The bar's segment crosses the track every 1.4 seconds, ease-in-out (expo). */
  const val barMillis: Int = 1400

  /** The segment is 40% of the track and travels from -100% to 250% of its own width. */
  const val segmentShare: Float = 0.4f

  /** The segment's leading x as a share of the track at [phase] (already eased). */
  fun segmentStart(phase: Float): Float = segmentShare * (-1f + 3.5f * phase)

  /** The layer fades in over 180ms (expo). */
  const val fadeInMillis: Int = 180

  /** The whole layer fades out over 240ms after the first frame. */
  const val fadeOutMillis: Int = 240

  /** 1 at the start of a loop, 0 halfway, 1 again at its end. */
  fun wave(phase: Float): Float = ((1 + cos(phase * 2 * PI)) / 2).toFloat()

  /** The breathing opacity: 0.72 to 0.95, or 0.8 to 0.95 with reduce motion. */
  fun breathAlpha(phase: Float, reduceMotion: Boolean): Float =
    if (reduceMotion) 0.8f + 0.15f * wave(phase) else 0.72f + 0.23f * wave(phase)

  /** The breathing scale: 0.985 to 1.015, still with reduce motion. */
  fun breathScale(phase: Float, reduceMotion: Boolean): Float = if (reduceMotion) 1f else 0.985f + 0.03f * wave(phase)

  /** CSS ease-in-out. */
  val barEasing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)
}

// parity: player.loading-view
/**
 * Shown until the first frame: the full-bleed backdrop under an even dark
 * scrim, the centered title wordmark breathing slowly, and a thin 3dp
 * indeterminate bar 24dp under it. No label, spinner or metadata (mobile
 * DESIGN.md). The title shows when there is no logo.
 *
 * Keep it composed and pass [active] false once the first frame renders:
 * the whole layer fades out over 240ms. It never takes touches.
 */
@Composable
fun PlayerLoadingView(
  metadata: PlayerMetadata,
  modifier: Modifier = Modifier,
  active: Boolean = true,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val alpha by animateFloatAsState(
    targetValue = if (active) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (active) PlayerLoadingMotion.fadeInMillis else PlayerLoadingMotion.fadeOutMillis),
    label = "loading layer",
  )
  val loading = stringResource(R.string.player_loading)
  if (alpha == 0f && !active) return

  BoxWithConstraints(
    modifier
      .fillMaxSize()
      .graphicsLayer { this.alpha = alpha }
      .background(Color.Black)
      .clearAndSetSemantics {
        contentDescription = loading
        liveRegion = LiveRegionMode.Polite
      },
    contentAlignment = Alignment.Center,
  ) {
    val slot = PlayerLayoutMetrics.loadingWordmarkSlot(maxWidth.value.toDouble(), maxHeight.value.toDouble())
    val shortSide = minOf(maxWidth, maxHeight)
    val sources = listOfNotNull(metadata.artwork, metadata.fallbackArtwork)
    if (sources.isNotEmpty()) {
      ArtworkImage(
        sources = sources,
        modifier = Modifier
          .fillMaxSize()
          .graphicsLayer { this.alpha = 0.72f },
        placeholder = Color.Black,
        symbol = false,
        outline = false,
      )
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.28f)))

    // one clock for both loops while active, so they stay in step.
    val loops = rememberInfiniteTransition(label = "loading")
    val breath by loops.animateFloat(
      initialValue = 0f,
      targetValue = 1f,
      animationSpec = infiniteRepeatable(
        tween(if (reduceMotion) PlayerLoadingMotion.reducedBreathMillis else PlayerLoadingMotion.breathMillis, easing = LinearEasing),
        RepeatMode.Restart,
      ),
      label = "breath",
    )
    val sweep by loops.animateFloat(
      initialValue = 0f,
      targetValue = 1f,
      animationSpec = if (reduceMotion) {
        infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart)
      } else {
        infiniteRepeatable(tween(PlayerLoadingMotion.barMillis, easing = PlayerLoadingMotion.barEasing), RepeatMode.Restart)
      },
      label = "sweep",
    )

    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
      TitleWordmark(
        url = metadata.logo,
        title = metadata.title,
        slot = DpSize(slot.width.dp, slot.height.dp),
        modifier = Modifier.graphicsLayer {
          this.alpha = PlayerLoadingMotion.breathAlpha(breath, reduceMotion)
          val scale = PlayerLoadingMotion.breathScale(breath, reduceMotion)
          scaleX = scale
          scaleY = scale
        },
        alignment = Alignment.Center,
        fallbackRole = TypeRole(NavigatorFace.semibold, 24f),
        fallbackColor = Color.White,
      )
      PlayerLoadingBar(
        width = minOf(shortSide * 0.36f, 180.dp),
        phase = sweep,
        reduceMotion = reduceMotion,
      )
    }
  }
}

/**
 * A 3dp track at 18% white with a 40% segment at 85% white that slides in
 * from the left and out at the right every 1.4 seconds, as the expo
 * loader. With reduce motion the track's fill pulses instead.
 */
@Composable
fun PlayerLoadingBar(width: Dp, phase: Float, reduceMotion: Boolean, modifier: Modifier = Modifier) {
  Canvas(modifier.width(width).height(3.dp)) {
    val radius = CornerRadius(size.height / 2, size.height / 2)
    drawRoundRect(Color.White.copy(alpha = 0.18f), cornerRadius = radius)
    if (reduceMotion) {
      val wave = 1f - PlayerLoadingMotion.wave(phase)
      drawRoundRect(Color.White.copy(alpha = 0.6f * (0.35f + 0.5f * wave)), cornerRadius = radius)
    } else {
      val start = PlayerLoadingMotion.segmentStart(phase) * size.width
      // the track clips the segment as it enters and leaves.
      clipRect {
        drawRoundRect(
          Color.White.copy(alpha = 0.85f),
          topLeft = Offset(start, 0f),
          size = Size(size.width * PlayerLoadingMotion.segmentShare, size.height),
          cornerRadius = radius,
        )
      }
    }
  }
}

/**
 * The playback error: a near-black layer with the message and a
 * high-contrast Retry. Close stays available in the top bar above it. The
 * title announces itself to TalkBack when it appears.
 */
@Composable
fun PlayerErrorView(
  onRetry: () -> Unit,
  modifier: Modifier = Modifier,
  horizontalInset: Dp = 16.dp,
) {
  Box(
    modifier
      .fillMaxSize()
      .background(Color.Black.copy(alpha = 0.92f))
      .padding(horizontal = horizontalInset),
    contentAlignment = Alignment.Center,
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      Text(
        stringResource(R.string.player_error_title),
        modifier = Modifier.semantics {
          heading()
          liveRegion = LiveRegionMode.Assertive
        },
        style = PlayerType.errorTitle,
        color = Color.White,
        textAlign = TextAlign.Center,
      )
      Text(
        stringResource(R.string.player_error_detail),
        modifier = Modifier
          .padding(top = 10.dp, bottom = 18.dp)
          .widthIn(max = 320.dp),
        style = PlayerType.errorDetail,
        color = Color.White.copy(alpha = 0.68f),
        textAlign = TextAlign.Center,
      )
      PlayerChromePill(contentDescription = stringResource(R.string.player_retry_label), onClick = onRetry) {
        PlayerIconView(PlayerIcon.replay, size = 17.dp)
        Text(stringResource(R.string.player_retry), style = PlayerType.retry, color = Color.White)
      }
    }
  }
}

@Preview(name = "Loading", widthDp = 852, heightDp = 393)
@Composable
private fun PlayerLoadingPreview() {
  NavigatorTheme(darkTheme = true) {
    PlayerLoadingView(PlayerMetadata(title = "Severance"))
  }
}

@Preview(name = "Error", widthDp = 852, heightDp = 393)
@Composable
private fun PlayerErrorPreview() {
  NavigatorTheme(darkTheme = true) {
    PlayerErrorView(onRetry = {})
  }
}
