package app.navigator.ui.components

import android.graphics.BitmapShader
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.navigator.core.ArtworkURL
import app.navigator.ui.theme.FixedPalette
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import kotlin.math.roundToInt
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive

/** How much progressive blur a backdrop gets. */
enum class ArtworkQuality {
  /** Title page headers: three blur planes. */
  full,

  /** Home hero slides: two planes, so paging stays light. */
  carousel,

  /**
   * Continue Watching cards: two planes in the lower third and a neutral
   * charcoal tint under the progress row. Always dark.
   */
  resume,

  /** Poster cards with a textless poster: two planes in the lower third and a dark shade under the logo. Always dark. */
  poster,
  ;

  /**
   * Blur planes from `mobile/lib/progressive-artwork.ts`. Each plane is the
   * whole image blurred by `radius` and masked in from `start` (clear) to
   * `end` (opaque), as fractions of the height.
   */
  val layers: List<BlurLayer>
    get() = when (this) {
      full -> listOf(BlurLayer(4f, 0.42f, 0.68f), BlurLayer(12f, 0.58f, 0.82f), BlurLayer(24f, 0.72f, 0.96f))
      carousel -> listOf(BlurLayer(4f, 0.42f, 0.68f), BlurLayer(24f, 0.72f, 0.96f))
      resume -> listOf(BlurLayer(6f, 0.70f, 0.86f), BlurLayer(22f, 0.78f, 1f))
      poster -> listOf(BlurLayer(6f, 0.62f, 0.80f), BlurLayer(20f, 0.74f, 0.98f))
    }
}

/** One blur plane. [radius] is the mobile `blurRadius`; the Gaussian sigma is half of it, in dp. */
data class BlurLayer(val radius: Float, val start: Float, val end: Float) {
  val sigma: Float get() = radius / 2
}

/**
 * The picture's downward offset in pixels for a parallax scroll. Compose
 * reads [offset] while drawing, so scrolling moves the picture without
 * recomposing the artwork.
 */
class ArtworkParallax(val offset: () -> Float) {
  companion object {
    /** A fixed offset, for a page that already tracks its scroll position. */
    fun fixed(value: Float): ArtworkParallax = ArtworkParallax { value }
  }
}

/**
 * A backdrop that sharpens toward the top: the image, progressively blurred
 * planes toward the bottom, and the theme scrim that keeps copy readable,
 * ported from `ProgressiveArtwork.swift`.
 *
 * The blurred planes are precomputed derivatives ([ImagePipeline.blurred])
 * masked by gradients, not live blur effects, so they work on every API
 * level and resizing never re-blurs per frame: derivatives are keyed to a
 * coarse size bucket and the current one stays until its replacement is
 * ready.
 *
 * [parallax] moves the sharp and blurred images only. The scrim and the
 * blur bands stay fixed to the frame, so the fade into the page never slides
 * below the caller's clip and leaves a hard edge. [onReady] runs once the
 * image and all its planes are drawn, or when every source failed.
 *
 * [urgent] loads the image ahead of other artwork, as a page's backdrop does.
 * The artwork is decorative and hidden from TalkBack.
 * [checkForText] screens title backdrops when the provider cannot identify textless art.
 */
@Composable
fun ProgressiveArtwork(
  sources: List<String>,
  modifier: Modifier = Modifier,
  quality: ArtworkQuality = ArtworkQuality.full,
  identity: String? = null,
  reveal: Boolean = true,
  onReady: (() -> Unit)? = null,
  parallax: ArtworkParallax? = null,
  checkForText: Boolean = false,
  urgent: Boolean = false,
) {
  val palette = NavigatorTheme.palette
  val density = LocalDensity.current
  val ready by rememberUpdatedState(onReady)
  // Gate both the sharp image and cached planes, including on the first frame.
  val checked = if (checkForText) checkedBackdrop(sources, identity) else null
  val sharp = if (checkForText) listOfNotNull(checked?.clean) else sources
  var displayedURL by remember(sharp) {
    mutableStateOf(sharp.map(::blurSource).firstOrNull { ImagePipeline.shared?.isCached(it) == true })
  }
  var size by remember { mutableStateOf(DpSize.Zero) }
  val placeholder = when (quality) {
    ArtworkQuality.resume -> FixedPalette.Resume.surface
    ArtworkQuality.poster -> palette.muted
    ArtworkQuality.full, ArtworkQuality.carousel -> palette.background
  }
  val light = quality != ArtworkQuality.resume && quality != ArtworkQuality.poster && !palette.isDark

  Box(
    modifier
      .clipToBounds()
      .onSizeChanged {
        val next = with(density) { DpSize(it.width.toDp(), it.height.toDp()) }
        size = next
        // title pages prefetched later draw at this size.
        if (quality == ArtworkQuality.full && next.width > 0.dp && next.height > 0.dp) ProgressiveArtwork.lastFullSize = next
      }
      .clearAndSetSemantics {},
  ) {
    if (checkForText && checked?.clean == null) {
      Spacer(Modifier.matchParentSize().background(placeholder))
      val fallback = checked?.blurred
      if (fallback != null && size.width > 0.dp && size.height > 0.dp) {
        var tint by remember(fallback) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(fallback, size, density) {
          tint = ImagePipeline.shared?.blurred(fallback, 48f, size, density.density)
          ready?.invoke()
        }
        tint?.let { Image(it, null, Modifier.matchParentSize().parallax(parallax), contentScale = ContentScale.Crop) }
      } else if (checked != null && fallback == null) {
        LaunchedEffect(checked) { ready?.invoke() }
      }
    } else {
      ArtworkImage(
        sources = sharp,
        modifier = Modifier
          .fillMaxSize()
          .parallax(parallax),
        placeholder = placeholder,
        reveal = reveal,
        identity = identity,
        symbol = false,
        previews = quality == ArtworkQuality.full,
        urgent = urgent || quality == ArtworkQuality.full,
        outline = false,
        onDisplay = { url ->
          if (url == null) {
            ready?.invoke()
          } else {
            val current = displayedURL
            displayedURL = if (current != null && current == ArtworkURL.preview(url)) current else blurSource(url)
          }
        },
      )
    }
    val url = displayedURL
    if (url != null && size.width > 0.dp && size.height > 0.dp) {
      BlurPlanes(url = url, layers = quality.layers, size = size, parallax = parallax, onReady = onReady)
    }
    ArtworkScrim(quality = quality, light = light, modifier = Modifier.matchParentSize())
  }
}

/**
 * The copy of a backdrop to blur: the lighter one while it is in memory.
 * Both blur to the same picture, so the planes a card made ahead of time
 * stay when the full backdrop takes over.
 */
private fun blurSource(url: String): String =
  ArtworkURL.preview(url)?.takeIf { ImagePipeline.shared?.isCached(it) == true } ?: url

/** One source, as `ProgressiveArtwork(url:)`. */
@Composable
fun ProgressiveArtwork(
  url: String?,
  modifier: Modifier = Modifier,
  quality: ArtworkQuality = ArtworkQuality.full,
  identity: String? = null,
  parallax: ArtworkParallax? = null,
) {
  ProgressiveArtwork(
    sources = listOfNotNull(url),
    modifier = modifier,
    quality = quality,
    identity = identity,
    parallax = parallax,
  )
}

/** Shared state and warm-up for [ProgressiveArtwork], as its Swift static members. */
object ProgressiveArtwork {
  /** The size of the last title page backdrop drawn. */
  @Volatile
  var lastFullSize: DpSize? = null

  /**
   * Downloads [url] and makes its blur planes for a backdrop of [size], so
   * a page that draws it later shows it whole on its first frame.
   */
  suspend fun prewarm(url: String, quality: ArtworkQuality, size: DpSize, density: Float, urgent: Boolean = false) {
    val pipeline = ImagePipeline.shared ?: return
    pipeline.image(url, urgent) ?: return
    coroutineScope {
      quality.layers.map { layer -> async { pipeline.blurred(url, layer.sigma, size, density) } }.awaitAll()
    }
  }
}

@Composable
private fun BoxScope.BlurPlanes(
  url: String,
  layers: List<BlurLayer>,
  size: DpSize,
  parallax: ArtworkParallax?,
  onReady: (() -> Unit)?,
) {
  val ready by rememberUpdatedState(onReady)
  // counted per url, so a new image reports ready again once its own planes land.
  val prepared = remember(url) { HashSet<BlurLayer>() }
  for (layer in layers) {
    androidx.compose.runtime.key(url, layer) {
      BlurPlane(url = url, layer = layer, size = size, parallax = parallax) {
        if (ready == null) return@BlurPlane
        prepared += layer
        if (prepared.size == layers.size) ready?.invoke()
      }
    }
  }
}

@Composable
private fun BoxScope.BlurPlane(
  url: String,
  layer: BlurLayer,
  size: DpSize,
  parallax: ArtworkParallax?,
  onReady: () -> Unit,
) {
  val density = LocalDensity.current.density
  val reduceMotion = NavigatorTheme.reduceMotion
  val pipeline = ImagePipeline.shared
  val bucket = DpSize(ImagePipeline.bucket(size.width.value).dp, ImagePipeline.bucket(size.height.value).dp)
  val cached = remember(url, bucket) { pipeline?.cachedBlur(url, layer.sigma, bucket, density) }
  var image by remember(url) { mutableStateOf<ImageBitmap?>(null) }
  val shown = cached ?: image
  val alpha = remember(url) { Animatable(if (shown != null) 1f else 0f) }
  val done by rememberUpdatedState(onReady)

  LaunchedEffect(url, bucket) {
    val blurred = pipeline?.blurred(url, layer.sigma, bucket, density)
    if (blurred != null) {
      val late = image == null && cached == null
      image = blurred
      // late planes dissolve in over 180ms; replacements swap at once.
      if (late && !reduceMotion) alpha.animateTo(1f, Motion.layerDissolve()) else alpha.snapTo(1f)
    }
    // a failed plane still counts, so the caller is never left waiting.
    if (isActive) done()
  }

  if (shown == null) return
  // Draw the blurred bitmap through a single ComposeShader (BitmapShader * vertical alpha mask)
  // directly onto the canvas: zero offscreen RenderTargets while matching ContentScale.Crop and
  // parallax shift (the blurred image moves with parallax; the gradient band stays fixed).
  Spacer(
    Modifier
      .matchParentSize()
      .drawWithCache {
        val w = this.size.width
        val h = this.size.height
        val bmp = shown.asAndroidBitmap()
        val bw = bmp.width.toFloat().coerceAtLeast(1f)
        val bh = bmp.height.toFloat().coerceAtLeast(1f)
        val scale = maxOf(w / bw, h / bh)
        val baseTx = (w - bw * scale) * 0.5f
        val baseTy = (h - bh * scale) * 0.5f
        val bitmapShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val maskShader = LinearGradient(
          0f,
          0f,
          0f,
          h,
          intArrayOf(0x00000000, 0x00000000, 0xFF000000.toInt(), 0xFF000000.toInt()),
          floatArrayOf(0f, layer.start, layer.end, 1f),
          Shader.TileMode.CLAMP,
        )
        val matrix = Matrix()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        var lastDy = Float.NaN

        onDrawBehind {
          val a = alpha.value.coerceIn(0f, 1f)
          if (a <= 0.001f || w <= 0f || h <= 0f) return@onDrawBehind
          val dy = parallax?.offset() ?: 0f
          if (dy != lastDy) {
            matrix.setScale(scale, scale)
            matrix.postTranslate(baseTx, baseTy + dy)
            bitmapShader.setLocalMatrix(matrix)
            paint.shader = ComposeShader(bitmapShader, maskShader, PorterDuff.Mode.DST_IN)
            lastDy = dy
          }
          val top = dy.coerceAtLeast(0f)
          val bottom = (h + dy).coerceAtMost(h)
          if (bottom <= top) return@onDrawBehind
          paint.alpha = (a * 255f).roundToInt()
          drawContext.canvas.nativeCanvas.drawRect(0f, top, w, bottom, paint)
        }
      },
  )
}

private fun Modifier.parallax(parallax: ArtworkParallax?): Modifier =
  if (parallax == null) this else graphicsLayer { translationY = parallax.offset() }

/**
 * The gradient that keeps text readable over artwork, ported from
 * `ArtworkScrim` in `ProgressiveArtwork.swift`. Dark mode uses the
 * rgb(6, 10, 12) scrim; light mode washes toward white behind the black
 * wordmark. Continue Watching tints the lower edge with charcoal, and
 * poster cards shade under a white logo.
 */
@Composable
fun ArtworkScrim(
  modifier: Modifier = Modifier,
  quality: ArtworkQuality = ArtworkQuality.full,
  light: Boolean = false,
) {
  val stops = remember(quality, light) { scrimStops(quality, light) }
  Canvas(modifier) {
    drawRect(Brush.verticalGradient(*stops, startY = 0f, endY = size.height), topLeft = Offset.Zero)
  }
}

private fun scrimStops(quality: ArtworkQuality, light: Boolean): Array<Pair<Float, Color>> {
  if (quality == ArtworkQuality.resume) {
    val tint = Color(48, 48, 52)
    return arrayOf(
      0f to tint.copy(alpha = 0f),
      0.66f to tint.copy(alpha = 0f),
      0.77f to tint.copy(alpha = 0.16f),
      0.89f to tint.copy(alpha = 0.38f),
      0.99f to tint.copy(alpha = 0.54f),
      1f to tint.copy(alpha = 0.56f),
    )
  }
  if (quality == ArtworkQuality.poster) {
    // keeps a white logo readable on a light poster.
    return arrayOf(
      0f to Color.Black.copy(alpha = 0f),
      0.56f to Color.Black.copy(alpha = 0f),
      0.70f to Color.Black.copy(alpha = 0.16f),
      0.86f to Color.Black.copy(alpha = 0.40f),
      1f to Color.Black.copy(alpha = 0.58f),
    )
  }
  if (light) {
    val locations = if (quality == ArtworkQuality.carousel) {
      listOf(0f, 0.30f, 0.44f, 0.59f, 0.84f, 0.98f, 1f)
    } else {
      listOf(0f, 0.34f, 0.49f, 0.67f, 0.90f, 0.98f, 1f)
    }
    val alphas = listOf(0.12f, 0.12f, 0.29f, 0.62f, 0.86f, 1f, 1f)
    return locations.zip(alphas).map { (location, alpha) -> location to Color.White.copy(alpha = alpha) }.toTypedArray()
  }
  val scrim = FixedPalette.scrim
  return arrayOf(
    0f to scrim.copy(alpha = 0.5f),
    0.26f to scrim.copy(alpha = 0f),
    0.60f to scrim.copy(alpha = 0.65f),
    0.89f to scrim.copy(alpha = 0.85f),
  )
}

@Preview
@Composable
private fun ProgressiveArtworkPreview() {
  NavigatorTheme(darkTheme = true) {
    Box(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.l)) {
      // previews load no images, so this shows the placeholder under the poster scrim.
      ProgressiveArtwork(
        sources = listOf("https://image.tmdb.org/t/p/w500/poster.jpg"),
        quality = ArtworkQuality.poster,
        modifier = Modifier.width(140.dp).height(210.dp),
      )
    }
  }
}
