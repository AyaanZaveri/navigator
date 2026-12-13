package app.navigator.ui.player.components

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A small live copy of the video frame, so the player's controls and menus
 * can blur the picture behind them.
 *
 * The video draws through a `SurfaceView` (HDR, Dolby Vision and frame
 * pacing need it), which Haze and other in-window blurs cannot sample, and
 * cross-window blur only works for whole windows. So while something that
 * uses it shows, this copies the surface with `PixelCopy` into a bitmap
 * about 1/8 of its size, and [videoGlass] draws the blurred slice under
 * each control.
 *
 * Two bitmaps take turns: a copy always writes the one that is not drawn,
 * then the two swap. A new frame bumps a counter that only the draw phase
 * reads, so consumers redraw without recomposing.
 */
@Stable
class PlayerBackdrop {
  /** One published copy: the image and the surface's rect on screen when it was taken, in px. */
  class Frame(val image: ImageBitmap, val surface: Rect)

  private val mainHandler = Handler(Looper.getMainLooper())
  private var copyThread: HandlerThread? = null
  private var copyHandlerOrNull: Handler? = null
  private val bitmaps = arrayOfNulls<Bitmap>(2)
  private val images = arrayOfNulls<ImageBitmap>(2)
  private var frontIndex = -1
  private var front: Frame? = null
  private val version = mutableIntStateOf(0)
  private var surfaceView: SurfaceView? = null
  private var inFlight = false
  private var retryAt = 0L
  private val location = IntArray(2)

  /**
   * The latest copy, or null before the first one. Read it only while
   * drawing: it reads the frame counter, so each new copy redraws the
   * reader without a recomposition.
   */
  fun frame(): Frame? {
    version.intValue
    return front
  }

  /** Points the copy at the player's video surface, or at nothing. A new surface drops the old copy. */
  fun attach(view: SurfaceView?) {
    if (view === surfaceView) return
    surfaceView = view
    front = null
    frontIndex = -1
    bitmaps.fill(null)
    images.fill(null)
    version.intValue++
  }

  /**
   * Starts one copy of the current video frame, unless one is still
   * running or a recent copy failed. Call it on the main thread.
   */
  fun requestCopy() {
    val view = surfaceView ?: return
    if (inFlight || SystemClock.uptimeMillis() < retryAt) return
    val width = view.width
    val height = view.height
    val surface = view.holder.surface
    if (width <= 0 || height <= 0 || !surface.isValid) return
    val backIndex = if (frontIndex == 0) 1 else 0
    val copySize = copySize(width, height)
    val reused = bitmaps[backIndex]?.takeIf { it.width == copySize.width && it.height == copySize.height }
    val target = reused ?: Bitmap.createBitmap(copySize.width, copySize.height, Bitmap.Config.ARGB_8888).also {
      bitmaps[backIndex] = it
      images[backIndex] = it.asImageBitmap()
    }
    val image = images[backIndex] ?: return
    // the rect travels with the request, so a frame always maps with the layout it was taken in.
    view.getLocationOnScreen(location)
    val rect = Rect(location[0].toFloat(), location[1].toFloat(), (location[0] + width).toFloat(), (location[1] + height).toFloat())
    inFlight = true
    val finished = PixelCopy.OnPixelCopyFinishedListener { result ->
      inFlight = false
      if (view !== surfaceView) return@OnPixelCopyFinishedListener
      if (result == PixelCopy.SUCCESS) {
        frontIndex = backIndex
        front = Frame(image, rect)
        version.intValue++
      } else {
        // no frame yet, a protected stream or a surface going away: keep the
        // last copy (or the plain fill) and try again a little later, not every frame.
        retryAt = SystemClock.uptimeMillis() + RETRY_MILLIS
      }
    }
    // up to android 13 the request waits for the readback on the calling thread,
    // so it runs off the main thread; the result comes back on the main thread.
    copyHandler().post {
      try {
        PixelCopy.request(surface, target, finished, mainHandler)
      } catch (_: IllegalArgumentException) {
        // the surface went away after the check.
        mainHandler.post { finished.onPixelCopyFinished(PixelCopy.ERROR_SOURCE_INVALID) }
      }
    }
  }

  /** Stops the copy thread. The player calls this when it leaves. */
  fun release() {
    attach(null)
    copyThread?.quitSafely()
    copyThread = null
    copyHandlerOrNull = null
  }

  private fun copyHandler(): Handler = copyHandlerOrNull ?: run {
    val thread = HandlerThread("PlayerBackdrop").also { it.start() }
    copyThread = thread
    Handler(thread.looper).also { copyHandlerOrNull = it }
  }

  internal companion object {
    // 1/8 keeps the copy near 374x168 on a 2992x1344 screen: cheap to copy and
    // upload, and the blur hides the upscale.
    private const val DOWNSCALE = 8
    private const val RETRY_MILLIS = 250L

    /** The copy's size for a surface of [width] by [height] px: 1/8 on each side, at least 1. */
    fun copySize(width: Int, height: Int): IntSize = IntSize(max(1, width / DOWNSCALE), max(1, height / DOWNSCALE))
  }
}

/** A [PlayerBackdrop] for the player screen, released when the screen leaves. */
@Composable
fun rememberPlayerBackdrop(): PlayerBackdrop {
  val backdrop = remember { PlayerBackdrop() }
  DisposableEffect(backdrop) {
    onDispose { backdrop.release() }
  }
  return backdrop
}

/** The player's [PlayerBackdrop], provided by `PlayerScreen`. Null in previews and tests, where glass draws its fill. */
val LocalPlayerBackdrop = staticCompositionLocalOf<PlayerBackdrop?> { null }

/**
 * Drives [backdrop]'s copies. While [active] and [playing] it copies once
 * per frame; while [active] and paused it copies a few times after each
 * change of [pausedFrame] (a seek moves the picture without playing), then
 * idles. It keeps copying briefly after [active] turns off, so the chrome
 * fades out over a moving picture, then stops entirely.
 */
@Composable
fun PlayerBackdropCopier(backdrop: PlayerBackdrop, active: Boolean, playing: Boolean, pausedFrame: Any?) {
  LaunchedEffect(backdrop, active, playing, if (playing) null else pausedFrame) {
    if (playing) {
      val stopAt = if (active) Long.MAX_VALUE else SystemClock.uptimeMillis() + LINGER_MILLIS
      while (SystemClock.uptimeMillis() < stopAt) {
        withFrameNanos { }
        backdrop.requestCopy()
      }
    } else if (active) {
      // a seek lands a moment after the state says so; copy again until the new frame shows.
      for (wait in PAUSED_COPIES) {
        delay(wait)
        backdrop.requestCopy()
      }
    }
  }
}

// a little over the 160ms chrome fade-out.
private const val LINGER_MILLIS = 240L
private val PAUSED_COPIES = longArrayOf(0L, 120L, 350L, 700L)

/** True where [videoGlass] can blur: `RenderEffect` blur needs Android 12 (API 31). */
val videoGlassAvailable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * Glass over the video: the blurred slice of the [LocalPlayerBackdrop]
 * frame that lies under this element, with [tint] over it, then the
 * content. Keep the caller's `clip(shape)` before it, as for `background`.
 *
 * It draws [fallback] instead below Android 12, with no backdrop, or before
 * the first frame is copied. Positions use screen coordinates, so it also
 * works in a `Popup`, which is its own window.
 */
fun Modifier.videoGlass(tint: Color, fallback: Color): Modifier =
  // the content gets its own layer, so a new video frame re-records only the
  // glass and not every row and glyph drawn on it.
  this then VideoGlassElement(tint, fallback) then Modifier.graphicsLayer { }

private data class VideoGlassElement(val tint: Color, val fallback: Color) : ModifierNodeElement<VideoGlassNode>() {
  override fun create() = VideoGlassNode(tint, fallback)

  override fun update(node: VideoGlassNode) {
    node.tint = tint
    node.fallback = fallback
    node.invalidateDraw()
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "videoGlass"
    properties["tint"] = tint
    properties["fallback"] = fallback
  }
}

private class VideoGlassNode(var tint: Color, var fallback: Color) :
  Modifier.Node(),
  DrawModifierNode,
  GlobalPositionAwareModifierNode,
  CompositionLocalConsumerModifierNode {

  private var layer: GraphicsLayer? = null
  private var bounds: Rect? = null
  private var blurPx = 0f
  private var blur: BlurEffect? = null

  override fun onDetach() {
    layer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
    layer = null
    bounds = null
  }

  override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
    // both corners, so a scaled parent (the menu and card entrances) maps to the right slice.
    val size = coordinates.size
    val topLeft = coordinates.localToScreen(Offset.Zero)
    val bottomRight = coordinates.localToScreen(Offset(size.width.toFloat(), size.height.toFloat()))
    val next = Rect(topLeft, bottomRight)
    if (next != bounds) {
      bounds = next
      invalidateDraw()
    }
  }

  override fun ContentDrawScope.draw() {
    val backdrop = if (videoGlassAvailable) currentValueOf(LocalPlayerBackdrop) else null
    val frame = backdrop?.frame()
    val screen = bounds
    if (frame == null || screen == null || screen.width <= 0f || screen.height <= 0f) {
      drawRect(fallback)
      drawContent()
      return
    }
    val glass = layer ?: requireGraphicsContext().createGraphicsLayer().also { layer = it }
    val radius = BLUR_RADIUS.toPx()
    if (blur == null || radius != blurPx) {
      blurPx = radius
      // clamp, so the blur does not fade to clear at the element's edges.
      blur = BlurEffect(radius, radius, TileMode.Clamp)
    }
    glass.renderEffect = blur
    glass.clip = true
    // local px per screen px: under 1 while a parent scales the element down.
    val kx = size.width / screen.width
    val ky = size.height / screen.height
    val surface = frame.surface
    val image = frame.image
    glass.record(IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))) {
      // the player is black wherever the surface does not reach (letterbox bars).
      drawRect(Color.Black)
      translate(left = (surface.left - screen.left) * kx, top = (surface.top - screen.top) * ky) {
        scale(scaleX = surface.width * kx / image.width, scaleY = surface.height * ky / image.height, pivot = Offset.Zero) {
          drawImage(image)
        }
      }
    }
    drawLayer(glass)
    drawRect(tint)
    drawContent()
  }

  private companion object {
    // about the Haze radius the app's other glass uses, so the slice reads as frost, not as picture.
    val BLUR_RADIUS = 20.dp
  }
}
