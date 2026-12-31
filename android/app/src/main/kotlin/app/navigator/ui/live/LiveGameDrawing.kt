package app.navigator.ui.live

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import app.navigator.core.LogoTile
import app.navigator.core.MatchupCrest
import app.navigator.core.MatchupTile
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// parity: search.live-games
/**
 * Draws a game's art: two grounds that meet on a slant, each with its team's
 * crest and a giant, faint copy of the crest behind it. Port of
 * `LiveGameDrawing.swift`, with the same numbers.
 */
// one picture that is drawn once: a row that scrolls has no blend modes, shadows or clips to work out on every frame.
internal object LiveGameDrawing {
  /** How far the slant leans, as a share of the height. It is the same angle in every shape. */
  private const val LEAN = 0.178f

  /** The most of the height, and of the width, that a crest takes. */
  private const val CREST_HEIGHT = 0.68f
  private const val CREST_WIDTH = 0.38f

  /** Enough for the largest art on a tablet, and little to read. */
  private const val CREST_EDGE = 512

  /** A crest that is ready to draw. */
  class Crest private constructor(val bitmap: Bitmap, val read: MatchupCrest) {
    companion object {
      /** Null for a picture with nothing on it. */
      fun of(source: Bitmap): Crest? {
        if (source.width <= 0 || source.height <= 0) return null
        val scale = min(1f, CREST_EDGE / max(source.width, source.height).toFloat())
        val sized = source.scaled(max(1, (source.width * scale).toInt()), max(1, (source.height * scale).toInt()))
        val bitmap = if (sized.config == Bitmap.Config.ARGB_8888) sized else sized.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return MatchupCrest.read(pixels, bitmap.width, bitmap.height)?.let { Crest(bitmap, it) }
      }
    }
  }

  /** The finished art. [crests] has the first side's and the second side's. */
  fun image(tile: MatchupTile, crests: List<Crest?>, width: Int, height: Int): Bitmap {
    val halves = listOf(tile.leading, tile.trailing).mapIndexed { side, half ->
      Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        ground(canvas, half, side, width.toFloat(), height.toFloat())
        crests[side]?.let { crest ->
          echo(canvas, crest, side, width.toFloat(), height.toFloat())
          sign(canvas, crest, half, side, width.toFloat(), height.toFloat())
        }
      }
    }
    // the second side is painted over the first with a shader, whose edge is smooth on every canvas. a clip's edge is not.
    val over = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(halves[1], Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    Canvas(halves[0]).drawPath(trailing(width.toFloat(), height.toFloat()), over)
    halves[1].recycle()
    return halves[0]
  }

  /** The two grounds alone, for the moment before the crests are here. */
  fun grounds(canvas: Canvas, tile: MatchupTile, width: Float, height: Float) {
    ground(canvas, tile.leading, 0, width, height)
    canvas.save()
    canvas.clipPath(trailing(width, height))
    ground(canvas, tile.trailing, 1, width, height)
    canvas.restore()
  }

  private fun trailing(width: Float, height: Float) = Path().apply {
    moveTo(width / 2 + height * LEAN, 0f)
    lineTo(width, 0f)
    lineTo(width, height)
    lineTo(width / 2 - height * LEAN, height)
    close()
  }

  private fun ground(canvas: Canvas, half: MatchupTile.Half, side: Int, width: Float, height: Float) {
    canvas.drawRect(0f, 0f, width, height, Paint().apply { color = half.ground.argb() })
    light(canvas, half.glow, if (side == 0) 0.08f else 0.92f, if (side == 0) -0.1f else 1.1f, 0.75f, 1.1f, width, height)
    // the shadow at the seam keeps two teams in blue apart.
    light(canvas, half.shade, 0.5f, 0.5f, 0.42f, 1.2f, width, height)
  }

  /** A soft oval of light. The center and the reach are shares of the size. */
  private fun light(canvas: Canvas, rgb: LogoTile.RGB, x: Float, y: Float, wide: Float, high: Float, width: Float, height: Float) {
    // eased, or the light has an edge where it ends.
    val steps = FloatArray(7) { it / 6f }
    val colors = IntArray(7) { rgb.argb((255 * (1 - steps[it]).pow(1.6f)).toInt()) }
    val gradient = RadialGradient(0f, 0f, 1f, colors, steps, Shader.TileMode.CLAMP)
    gradient.setLocalMatrix(
      Matrix().apply {
        setScale(wide * width, high * height)
        postTranslate(x * width, y * height)
      },
    )
    canvas.drawRect(0f, 0f, width, height, Paint(Paint.DITHER_FLAG).apply { shader = gradient })
  }

  /** The crest far larger than its side and in the ground's own color. */
  private fun echo(canvas: Canvas, crest: Crest, side: Int, width: Float, height: Float) {
    canvas.save()
    canvas.translate(width * (if (side == 0) 0.12f else 0.88f), height / 2)
    canvas.rotate(-12f)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
      colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
      blendMode = BlendMode.OVERLAY
      alpha = (255 * 0.34f).toInt()
    }
    canvas.drawBitmap(crest.bitmap, null, whole(crest, height * 2.3f, height * 2.3f, 0f, 0f), paint)
    canvas.restore()
  }

  private fun sign(canvas: Canvas, crest: Crest, half: MatchupTile.Half, side: Int, width: Float, height: Float) {
    val tall = min(height * CREST_HEIGHT, width * CREST_WIDTH)
    // a flag is a full block of color, so it looks as large as a crest when it is smaller. a wide crest is low and has the room beside it.
    val frame = whole(
      crest, tall * (if (half.isFlag) 0.98f else 1.08f), tall * (if (half.isFlag) 0.72f else 1f),
      width * (if (side == 0) 0.255f else 0.745f), height / 2,
    )
    val picture = crest.bitmap.scaled(max(1, frame.width().toInt()), max(1, frame.height().toInt()))
    // on a layer of its own, so that the line and the crest have one shadow.
    val layer = Bitmap.createBitmap(width.toInt(), height.toInt(), Bitmap.Config.ARGB_8888)
    val sheet = Canvas(layer)
    val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    if (half.isFlag) {
      // the flags' files have a dark line around them, so a little of each side is cut off.
      val flag = RectF(
        frame.left + crest.read.left.toFloat() * frame.width(), frame.top + crest.read.top.toFloat() * frame.height(),
        frame.left + (crest.read.left + crest.read.width).toFloat() * frame.width(), frame.top + (crest.read.top + crest.read.height).toFloat() * frame.height(),
      ).apply { inset(tall * 0.02f, tall * 0.02f) }
      val round = tall * 0.09f
      smooth.shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        setLocalMatrix(
          Matrix().apply {
            setScale(frame.width() / picture.width, frame.height() / picture.height)
            postTranslate(frame.left, frame.top)
          },
        )
      }
      sheet.drawRoundRect(flag, round, round, smooth)
      // a red flag on red still ends somewhere.
      flag.inset(0.5f, 0.5f)
      sheet.drawRoundRect(
        flag, round, round,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
          style = Paint.Style.STROKE
          strokeWidth = 1f
          color = Color.argb(72, 255, 255, 255)
        },
      )
    } else {
      if (crest.read.needsLine(half.ground)) {
        val line = max(0.7f * (height / 63f), height * 0.011f)
        val white = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN) }
        for (step in 0 until 16) {
          val turn = step / 16.0 * 2 * PI
          sheet.drawBitmap(picture, null, RectF(frame).apply { offset(line * cos(turn).toFloat(), line * sin(turn).toFloat()) }, white)
        }
      }
      sheet.drawBitmap(picture, null, frame, smooth)
    }
    val offset = IntArray(2)
    val shadow = layer.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(height * 0.05f, BlurMaskFilter.Blur.NORMAL) }, offset)
    canvas.drawBitmap(shadow, offset[0].toFloat(), offset[1] + height * 0.02f, Paint().apply { color = Color.argb(107, 0, 0, 0) })
    canvas.drawBitmap(layer, 0f, 0f, null)
    shadow.recycle()
    layer.recycle()
  }

  /** Where the whole picture goes so that the drawn part of it fits the room. The files have margins of any size. */
  private fun whole(crest: Crest, roomWidth: Float, roomHeight: Float, centerX: Float, centerY: Float): RectF {
    val read = crest.read
    val wide = crest.bitmap.width.toDouble()
    val high = crest.bitmap.height.toDouble()
    val scale = min(roomWidth / (wide * read.width), roomHeight / (high * read.height))
    val left = (centerX - (read.left + read.width / 2) * wide * scale).toFloat()
    val top = (centerY - (read.top + read.height / 2) * high * scale).toFloat()
    return RectF(left, top, left + (wide * scale).toFloat(), top + (high * scale).toFloat())
  }

  /** By halves: one bilinear step to under half the size skips pixels, and thin lines break. */
  private fun Bitmap.scaled(width: Int, height: Int): Bitmap {
    var small = this
    while (small.width > width * 2) small = Bitmap.createScaledBitmap(small, max(1, small.width / 2), max(1, small.height / 2), true)
    return if (small.width == width && small.height == height) small else Bitmap.createScaledBitmap(small, width, height, true)
  }

  private fun LogoTile.RGB.argb(alpha: Int = 255): Int = Color.argb(alpha, red, green, blue)
}
