package app.navigator.ui.player.components

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import java.nio.ShortBuffer
import kotlinx.coroutines.delay
import kotlin.math.max

/**
 * A small live copy of the video frame, so the player's controls and menus
 * can blur the picture behind them.
 *
 * The video draws through a `SurfaceView` (HDR, Dolby Vision and frame
 * pacing need it), which Haze and other in-window blurs cannot sample, and
 * cross-window blur only works for whole windows. So while something that
 * uses it shows, this copies the surface with `PixelCopy` at 1/4 of its
 * size, and [PlayerGlassBlur] averages it down to 1/8 and blurs it once on
 * the copy thread, in floats, into a half-float bitmap. [videoGlass] draws
 * its slice of that under each control.
 *
 * Two glass bitmaps take turns: a blur always writes the one that is not
 * drawn, then the two swap. A new frame bumps a counter that only the draw
 * phase reads, so consumers redraw without recomposing.
 */
@Stable
class PlayerBackdrop {
  /**
   * One published copy: the image, its blurred pixels (for [VideoVeil] to
   * read the brightness under a control) and the surface's rect on screen
   * when it was taken, in px.
   */
  class Frame(val image: ImageBitmap, val pixels: IntArray, val surface: Rect) {
    /**
     * The image as a brush whose edge pixels stretch past it. Glass that
     * reaches into the letterbox bars (the drawer runs the full height)
     * carries the picture's edge on, as a blur would, instead of a flat
     * black band with a hard line at the bar.
     */
    val brush: ShaderBrush = ShaderBrush(ImageShader(image, TileMode.Clamp, TileMode.Clamp))

    /**
     * How bright the blurred video is under [screen] (screen px), 0 to 1 in
     * gamma-encoded luma: half the mean and half the brightest of a 5 by 5
     * grid of samples, so one bright patch behind the glyph still counts.
     * Outside the picture (letterbox bars) it reads the nearest edge, as [brush] draws it.
     */
    fun brightness(screen: Rect): Float {
      val width = image.width
      val height = image.height
      if (surface.width <= 0f || surface.height <= 0f) return 0f
      var sum = 0f
      var max = 0f
      for (row in 0 until GRID) {
        for (column in 0 until GRID) {
          val x = screen.left + screen.width * (column + 0.5f) / GRID
          val y = screen.top + screen.height * (row + 0.5f) / GRID
          val px = ((x - surface.left) / surface.width * width).toInt().coerceIn(0, width - 1)
          val py = ((y - surface.top) / surface.height * height).toInt().coerceIn(0, height - 1)
          val luma = luma(pixels[py * width + px])
          sum += luma
          if (luma > max) max = luma
        }
      }
      return 0.5f * sum / (GRID * GRID) + 0.5f * max
    }

    private companion object {
      const val GRID = 5
    }
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private var copyThread: HandlerThread? = null
  private var copyHandlerOrNull: Handler? = null
  // the copy target, written by PixelCopy and read only on the copy thread.
  private var source: Bitmap? = null
  // f16 copies keep an HDR surface's dark tones; some gpus cannot read back into f16.
  private var halfCopyFailures = 0
  private val bitmaps = arrayOfNulls<Bitmap>(2)
  private val pixelBuffers = arrayOfNulls<IntArray>(2)
  private val images = arrayOfNulls<ImageBitmap>(2)
  private var frontIndex = -1
  private var front: Frame? = null
  private val version = mutableIntStateOf(0)
  private var surfaceView: SurfaceView? = null

  /**
   * True while the video is HDR (PQ, HLG or Dolby Vision). `PixelCopy`
   * maps an HDR surface into the 8-bit sRGB copy about one gamma curve too
   * dark (on a pixel 10 a mid-tone copied near a third of what the screen
   * shows), which made every control look black, so the copy is lifted by
   * the sRGB curve. Read on the copy thread.
   */
  @Volatile
  var hdr: Boolean = false
  private var inFlight = false
  private var retryAt = 0L
  // a digest of the last published copy, so a still picture does not redraw every control.
  private var publishedDigest = 0L

  /**
   * Copies in a row that matched the one before, so the copier can slow
   * down over a still picture (paused, or a static shot). Main thread.
   */
  var unchangedCopies = 0
    private set
  private val location = IntArray(2)
  // used only on the copy thread.
  private val blur = PlayerGlassBlur()
  private var sourceArgb = IntArray(0)
  private var sourceHalf = ShortArray(0)
  private var outHalf = ShortArray(0)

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
    publishedDigest = 0L
    unchangedCopies = 0
    source = null
    bitmaps.fill(null)
    pixelBuffers.fill(null)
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
    val glassSize = copySize(width, height)
    val lift = hdr
    // an hdr copy into 8-bit loses its dark tones to rounding, so it reads back into half floats.
    val sourceConfig = if (lift && halfCopyFailures < HALF_COPY_TRIES) Bitmap.Config.RGBA_F16 else Bitmap.Config.ARGB_8888
    val sourceWidth = glassSize.width * 2
    val sourceHeight = glassSize.height * 2
    val copyTarget = source?.takeIf { it.width == sourceWidth && it.height == sourceHeight && it.config == sourceConfig }
      ?: createBitmap(sourceWidth, sourceHeight, sourceConfig).also { source = it }
    val reused = bitmaps[backIndex]?.takeIf { it.width == glassSize.width && it.height == glassSize.height }
    val target = reused ?: createBitmap(glassSize.width, glassSize.height, Bitmap.Config.RGBA_F16).also {
      bitmaps[backIndex] = it
      images[backIndex] = it.asImageBitmap()
      pixelBuffers[backIndex] = IntArray(it.width * it.height)
    }
    val image = images[backIndex] ?: return
    val pixels = pixelBuffers[backIndex] ?: return
    // the rect travels with the request, so a frame always maps with the layout it was taken in.
    view.getLocationOnScreen(location)
    val rect = Rect(location[0].toFloat(), location[1].toFloat(), (location[0] + width).toFloat(), (location[1] + height).toFloat())
    inFlight = true
    val publish = { result: Int, digest: Long ->
      inFlight = false
      if (view === surfaceView) {
        if (result == PixelCopy.SUCCESS) {
          if (sourceConfig == Bitmap.Config.RGBA_F16) halfCopyFailures = 0
          // a paused picture copies the same pixels again and again; only a change
          // (or a moved surface) swaps the bitmaps and redraws the glass.
          if (digest != publishedDigest || front?.surface != rect || frontIndex == -1) {
            unchangedCopies = 0
            publishedDigest = digest
            frontIndex = backIndex
            front = Frame(image, pixels, rect)
            version.intValue++
          } else {
            unchangedCopies++
          }
        } else {
          if (sourceConfig == Bitmap.Config.RGBA_F16) halfCopyFailures++
          // no frame yet, a protected stream or a surface going away: keep the
          // last copy (or the plain fill) and try again a little later, not every frame.
          retryAt = SystemClock.uptimeMillis() + RETRY_MILLIS
        }
      }
    }
    val handler = copyHandler()
    val finished = PixelCopy.OnPixelCopyFinishedListener { result ->
      // one blur of the small copy here replaces a render effect per control per frame,
      // which kept the render thread past its 120hz deadline on a pixel 10.
      val digest = if (result == PixelCopy.SUCCESS) process(copyTarget, target, pixels, lift) else 0L
      mainHandler.post { publish(result, digest) }
    }
    // up to android 13 the request waits for the readback on the calling thread,
    // so it runs off the main thread, and so does the blur.
    handler.post {
      try {
        PixelCopy.request(surface, copyTarget, finished, handler)
      } catch (_: IllegalArgumentException) {
        // the surface went away after the check.
        mainHandler.post { publish(PixelCopy.ERROR_SOURCE_INVALID, 0L) }
      }
    }
  }

  /** Averages, blurs and writes one copy into [target] and [pixels]. Copy thread only. */
  private fun process(copy: Bitmap, target: Bitmap, pixels: IntArray, lift: Boolean): Long {
    val count = copy.width * copy.height
    if (copy.config == Bitmap.Config.RGBA_F16) {
      if (sourceHalf.size != count * 4) sourceHalf = ShortArray(count * 4)
      copy.copyPixelsToBuffer(ShortBuffer.wrap(sourceHalf))
      blur.readHalf(sourceHalf, copy.width, copy.height, lift)
    } else {
      if (sourceArgb.size != count) sourceArgb = IntArray(count)
      copy.getPixels(sourceArgb, 0, copy.width, 0, 0, copy.width, copy.height)
      blur.readArgb(sourceArgb, copy.width, copy.height, lift)
    }
    blur.blur(BLUR_PASS_RADIUS)
    val glassCount = target.width * target.height
    if (blur.width * blur.height != glassCount) return 0L
    if (outHalf.size != glassCount * 4) outHalf = ShortArray(glassCount * 4)
    val digest = blur.write(outHalf, pixels)
    target.copyPixelsFromBuffer(ShortBuffer.wrap(outHalf))
    return digest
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
    // the glass is 1/8 of the surface, near 374x168 on a 2992x1344 screen: cheap to blur
    // and upload, and the blur hides the upscale. the copy is twice that on each side.
    private const val DOWNSCALE = 8
    private const val RETRY_MILLIS = 100L
    private const val HALF_COPY_TRIES = 3

    // linear light, as PlayerGlassBlur writes it; named, since a default could change.
    private val linearExtendedSrgb: ColorSpace by lazy { ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB) }

    private fun createBitmap(width: Int, height: Int, config: Bitmap.Config): Bitmap =
      if (config == Bitmap.Config.RGBA_F16) {
        Bitmap.createBitmap(width, height, config, true, linearExtendedSrgb)
      } else {
        Bitmap.createBitmap(width, height, config)
      }

    // three box passes of radius 4 at 1/8 scale come to about a 20dp gaussian on screen,
    // the radius the app's other glass uses, so the slice reads as frost, not as picture.
    private const val BLUR_PASS_RADIUS = 4

    /** The glass's size for a surface of [width] by [height] px: 1/8 on each side, at least 1. */
    fun copySize(width: Int, height: Int): IntSize = IntSize(max(1, width / DOWNSCALE), max(1, height / DOWNSCALE))
  }
}

/** True when the selected video track is HDR: PQ or HLG transfer, or Dolby Vision. */
internal fun isHdrVideo(tracks: Tracks): Boolean =
  tracks.groups.any { group ->
    group.type == C.TRACK_TYPE_VIDEO && (0 until group.length).any { index ->
      group.isTrackSelected(index) && group.getTrackFormat(index).let { format ->
        format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
          format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 ||
          format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG
      }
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
 * Drives [backdrop]'s copies. While [active] it copies about 30 times a
 * second, playing or paused, so a seek, a scrub or a buffering frame shows
 * in the glass right away, as live glass does. A copy that matches the last
 * one publishes nothing, so a still picture costs a small copy and no
 * redraw. It keeps copying briefly after [active] turns off, so the chrome
 * fades out over a moving picture, then stops entirely.
 */
@Composable
fun PlayerBackdropCopier(backdrop: PlayerBackdrop, active: Boolean) {
  LaunchedEffect(backdrop, active) {
    val stopAt = if (active) Long.MAX_VALUE else SystemClock.uptimeMillis() + LINGER_MILLIS
    // video runs at 24 to 60 fps; copying on every 120hz frame redrew every control four
    // times per picture, and waiting on each frame woke the main thread at 120hz. a timed
    // wait copies about 30 times a second. this used to key on playing, and a seek
    // (playing -> buffering -> playing) left the glass on the old picture for up to a second.
    while (SystemClock.uptimeMillis() < stopAt) {
      backdrop.requestCopy()
      delay(copyInterval(backdrop.unchangedCopies))
    }
  }
}

// a little over the 160ms chrome fade-out.
private const val LINGER_MILLIS = 240L

// about 30 copies a second.
private const val COPY_INTERVAL_MILLIS = 32L

// about 5 a second over a still picture: a seek while paused still reaches the glass within a beat.
private const val IDLE_COPY_INTERVAL_MILLIS = 200L

// a few repeats first, so a slow scene or a brief freeze does not drop to the idle rate.
private const val IDLE_AFTER_COPIES = 4

/**
 * The wait before the next copy: the full rate while the picture moves,
 * the idle rate once [unchanged] copies in a row matched. A paused player
 * with its controls up copied and blurred the same frame 30 times a second.
 */
internal fun copyInterval(unchanged: Int): Long =
  if (unchanged >= IDLE_AFTER_COPIES) IDLE_COPY_INTERVAL_MILLIS else COPY_INTERVAL_MILLIS

/**
 * True where [videoGlass] draws the video. The blur itself runs on the CPU,
 * but Android 12 (API 31) is where the app's other glass starts, so the
 * player matches it.
 */
val videoGlassAvailable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * The veil over a slice of blurred video, which adapts to what is under it
 * as liquid glass does: on dark video it stays thin, with a faint white
 * [lift], so the glass reads as glass and the picture shows through; on
 * bright video it darkens just enough to keep white content legible.
 *
 * Over a backdrop of brightness `v` (gamma-encoded luma, 0 to 1) the
 * [color] covers it at the alpha that brings the mix down to [target],
 * kept between [minAlpha] and [maxAlpha]. [target] sets the contrast: 0.5
 * keeps a white glyph near 3.9:1 (icons need 3:1), 0.46 keeps white text
 * near 4.5:1.
 */
@Immutable
class VideoVeil(
  val color: Color,
  val minAlpha: Float,
  val maxAlpha: Float,
  val target: Float,
  val lift: Float = 0f,
) {
  private val colorLuma = 0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue

  /** The veil's alpha over a backdrop of brightness [v]. */
  fun alpha(v: Float): Float {
    if (v <= target || v <= colorLuma) return minAlpha
    return ((v - target) / (v - colorLuma)).coerceIn(minAlpha, maxAlpha)
  }

  /** The white lift's alpha: full on dark video, gone by mid grey, where the veil takes over. */
  fun liftAlpha(v: Float): Float {
    if (lift == 0f) return 0f
    val t = ((v - LIFT_FADE_START) / (LIFT_FADE_END - LIFT_FADE_START)).coerceIn(0f, 1f)
    return lift * (1f - t * t * (3f - 2f * t))
  }

  /** A fixed veil, the same over any picture. */
  companion object {
    private const val LIFT_FADE_START = 0.3f
    private const val LIFT_FADE_END = 0.6f

    fun fixed(tint: Color): VideoVeil = VideoVeil(tint.copy(alpha = 1f), tint.alpha, tint.alpha, target = 1f)
  }
}

/** Gamma-encoded luma of an ARGB pixel, 0 to 1. */
internal fun luma(argb: Int): Float =
  (0.2126f * ((argb shr 16) and 0xFF) + 0.7152f * ((argb shr 8) and 0xFF) + 0.0722f * (argb and 0xFF)) / 255f

/**
 * Glass over the video: the blurred slice of the [LocalPlayerBackdrop]
 * frame that lies under this element, with [veil] over it, then the
 * content. Keep the caller's `clip(shape)` before it, as for `background`.
 *
 * It draws [fallback] instead below Android 12, with no backdrop, or before
 * the first frame is copied. Positions use screen coordinates, so it also
 * works in a `Popup`, which is its own window.
 */
fun Modifier.videoGlass(veil: VideoVeil, fallback: Color): Modifier =
  // the content gets its own layer, so a new video frame re-records only the
  // glass and not every row and glyph drawn on it.
  this then VideoGlassElement(veil, fallback) then Modifier.graphicsLayer { }

private data class VideoGlassElement(val veil: VideoVeil, val fallback: Color) : ModifierNodeElement<VideoGlassNode>() {
  override fun create() = VideoGlassNode(veil, fallback)

  override fun update(node: VideoGlassNode) {
    node.veil = veil
    node.fallback = fallback
    node.invalidateDraw()
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "videoGlass"
    properties["veil"] = veil
    properties["fallback"] = fallback
  }
}

private class VideoGlassNode(var veil: VideoVeil, var fallback: Color) :
  Modifier.Node(),
  DrawModifierNode,
  GlobalPositionAwareModifierNode,
  CompositionLocalConsumerModifierNode {

  private var bounds: Rect? = null

  override fun onDetach() {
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
    // local px per screen px: under 1 while a parent scales the element down.
    val kx = size.width / screen.width
    val ky = size.height / screen.height
    val surface = frame.surface
    val image = frame.image
    clipRect {
      // the copy is already blurred; the bilinear upscale of the small image keeps it soft.
      val sx = surface.width * kx / image.width
      val sy = surface.height * ky / image.height
      translate(left = (surface.left - screen.left) * kx, top = (surface.top - screen.top) * ky) {
        scale(scaleX = sx, scaleY = sy, pivot = Offset.Zero) {
          // this element's bounds in image pixels; the clamped brush fills any part past the picture.
          val left = (screen.left - surface.left) / surface.width * image.width
          val top = (screen.top - surface.top) / surface.height * image.height
          drawRect(
            brush = frame.brush,
            topLeft = Offset(left, top),
            size = androidx.compose.ui.geometry.Size(size.width / sx, size.height / sy),
          )
        }
      }
    }
    val brightness = frame.brightness(screen)
    drawRect(veil.color, alpha = veil.alpha(brightness))
    val lift = veil.liftAlpha(brightness)
    if (lift > 0f) drawRect(Color.White, alpha = lift)
    drawContent()
  }
}
