package app.navigator.ui.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import app.navigator.ui.components.ImagePipeline
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A copy of the video, and where it was in the player, so it can take the
 * video's place without a shift.
 */
internal class LivePicture(
  val bitmap: Bitmap,
  /** The video surface in the player, in px. It can reach past the edges when the picture fills the screen. */
  val bounds: IntRect,
  /** The player's size when the copy was made. */
  val screen: IntSize,
) {
  val image: ImageBitmap = bitmap.asImageBitmap()
}

/**
 * The last picture of a channel, port of the `PlayerStill` that the Swift
 * player holds through a channel change. The video stays on its
 * `SurfaceView`, which nothing can blur or fade, so this takes one copy of
 * it. Without a copy (a protected stream, or a copy that fails) the surface
 * itself shows the last frame.
 */
internal class LiveStill(private val player: View) {
  var picture by mutableStateOf<LivePicture?>(null)
    private set

  private var thread: HandlerThread? = null

  /**
   * Copies what the video surface shows now. Call it on the main thread,
   * while the stream still holds the picture. [screen] is the player's size.
   * An HDR surface copies too dark, so [isHdr] takes none.
   */
  suspend fun keep(screen: IntSize, isHdr: Boolean) {
    // an older channel's picture must never stand in for this one.
    picture = null
    if (isHdr) return
    val surface = player.findVideoSurface() ?: return
    if (surface.width <= 0 || surface.height <= 0 || !surface.holder.surface.isValid) return
    // live channels are 1080p at most, so a wider copy has nothing more to show.
    val width = min(surface.width, MAX_WIDTH)
    val height = max(1, (width.toLong() * surface.height / surface.width).toInt())
    val at = IntArray(2).also(surface::getLocationInWindow)
    val origin = IntArray(2).also(player::getLocationInWindow)
    val left = at[0] - origin[0]
    val top = at[1] - origin[1]
    val bounds = IntRect(left, top, left + surface.width, top + surface.height)
    val bitmap = createBitmap(width, height)
    // the next channel waits for this, so a slow copy is not worth it.
    val copied = withTimeoutOrNull(LIMIT_MILLIS) { copy(surface, bitmap) } ?: false
    if (copied) picture = LivePicture(bitmap, bounds, screen)
  }

  /** Lets the copy go. The next picture is up, or there is none to hold. */
  fun clear() {
    picture = null
  }

  /**
   * Takes the video off the screen. Its surface ignores the fade of the
   * layer it is in, so it would stand on the page while the player leaves.
   * Call it only when something else covers the video.
   */
  fun hideVideo() {
    player.findVideoSurface()?.visibility = View.INVISIBLE
  }

  fun release() {
    clear()
    thread?.quitSafely()
    thread = null
  }

  private suspend fun copy(surface: SurfaceView, into: Bitmap): Boolean {
    val handler = Handler((thread ?: HandlerThread("LiveStill").also { it.start(); thread = it }).looper)
    // up to android 13 the request waits for the readback on the calling thread.
    return withContext(Dispatchers.Default) {
      suspendCancellableCoroutine { continuation ->
        try {
          PixelCopy.request(surface, into, { result -> continuation.resume(result == PixelCopy.SUCCESS) }, handler)
        } catch (_: IllegalArgumentException) {
          // the surface went away after the check.
          continuation.resume(false)
        }
      }
    }
  }

  private companion object {
    const val MAX_WIDTH = 1920
    const val LIMIT_MILLIS = 250L
  }
}

/** The surface that the player's video draws on. */
@OptIn(UnstableApi::class)
private fun View.findVideoSurface(): SurfaceView? = when (this) {
  is PlayerView -> videoSurfaceView as? SurfaceView
  is ViewGroup -> (childCount - 1 downTo 0).firstNotNullOfOrNull { getChildAt(it).findVideoSurface() }
  else -> null
}

/** Softer from the middle down, as the art of a title page is behind its words. */
private class MeltLayer(val radius: Float, val start: Float, val end: Float)

private val MeltLayers = listOf(MeltLayer(8f, 0.34f, 0.60f), MeltLayer(24f, 0.50f, 0.76f), MeltLayer(48f, 0.66f, 0.94f))

// the blur is a share of the picture, so one size does for every screen. the radii are for this width.
private const val MELT_RADIUS_WIDTH = 800f
private const val MELT_WIDTH = 640

/**
 * The three soft copies of [picture], each from its own height down, drawn
 * into one image the shape of the player. Over the sharp copy it looks the
 * same as three layers, and costs one draw a frame. Run it off the main thread.
 */
internal fun meltPlanes(picture: LivePicture): Bitmap? {
  if (picture.screen.width <= 0 || picture.screen.height <= 0 || picture.bounds.width <= 0) return null
  val toPlanes = MELT_WIDTH / picture.screen.width.toFloat()
  val planes = createBitmap(MELT_WIDTH, max(1, (picture.screen.height * toPlanes).roundToInt()))
  var source = picture.bitmap
  // by halves first: one bilinear step to under half the size skips pixels, and edges shimmer.
  while (source.width >= MELT_WIDTH * 2) source = source.scale(source.width / 2, max(1, source.height / 2))
  val width = MELT_WIDTH
  val height = max(1, (MELT_WIDTH.toLong() * picture.bitmap.height / picture.bitmap.width).toInt())
  source = source.scale(width, height)
  val pixels = IntArray(width * height)
  val blurred = createBitmap(width, height)
  val canvas = Canvas(planes)
  val bounds = picture.bounds
  val place = RectF(bounds.left * toPlanes, bounds.top * toPlanes, bounds.right * toPlanes, bounds.bottom * toPlanes)
  val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
  for (layer in MeltLayers) {
    source.getPixels(pixels, 0, width, 0, 0, width, height)
    // a gaussian's sigma is half the radius, as in swift.
    ImagePipeline.boxBlur(pixels, width, height, layer.radius / 2 * width / MELT_RADIUS_WIDTH)
    blurred.setPixels(pixels, 0, width, 0, 0, width, height)
    canvas.saveLayer(null, null)
    canvas.drawBitmap(blurred, null, place, smooth)
    val mask = Paint().apply {
      shader = LinearGradient(
        0f, planes.height * layer.start, 0f, planes.height * layer.end,
        android.graphics.Color.TRANSPARENT, android.graphics.Color.BLACK, Shader.TileMode.CLAMP,
      )
      xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    canvas.drawRect(0f, 0f, planes.width.toFloat(), planes.height.toFloat(), mask)
    canvas.restore()
  }
  return planes
}
