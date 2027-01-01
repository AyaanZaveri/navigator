package app.navigator.ui.live

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import app.navigator.core.MatchupCrest
import app.navigator.core.MatchupGround
import app.navigator.core.MatchupTile
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// parity: search.live-games
/**
 * Draws a game's art: the two teams' colors as they flow around each other
 * ([MatchupGround]), with fine grain and each team's crest on its side. Port
 * of `LiveGameDrawing.swift`, with the same numbers.
 */
// one picture that is drawn once: a row that scrolls has no grain, shadows or clips to work out on every frame.
internal object LiveGameDrawing {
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

  /** Where a side's crest is, or its letters, and how high. */
  class Spot(val x: Float, val y: Float, val tall: Float)

  /** With [lift], a tile's crests are that much higher and a little smaller, over a progress bar. */
  fun spot(side: Int, shape: MatchupGround.Shape, width: Float, height: Float, lift: Float = 0f): Spot {
    val turn = if (side == 0) -1 else 1
    // the crests of a wide sheet stay together in its middle.
    val wide = min(width, height * 1.45f)
    return when (shape) {
      MatchupGround.Shape.Tile -> Spot(width * (0.5f + 0.245f * turn), height / 2 - lift, min(if (lift > 0) liveTileTallest(height, lift) else height * 0.68f, width * 0.38f))
      MatchupGround.Shape.Sheet -> Spot(width / 2 + wide * 0.193f * turn, height * 0.485f, wide * 0.296f)
    }
  }

  /** Only the colors, small, to be shown larger while the crests load. */
  fun ground(ground: MatchupGround): Bitmap = Bitmap.createBitmap(ground.pixels, ground.width, ground.height, Bitmap.Config.ARGB_8888)

  /** The finished art. [crests] has the first side's and the second side's, and a side without one is only its colors. [grain] is how many pixels wide one grain is, and [lift] is in pixels. */
  fun image(
    tile: MatchupTile, shape: MatchupGround.Shape, isDark: Boolean, crests: List<Crest?>, width: Int, height: Int, grain: Int, lift: Float,
    portraits: List<Bitmap>?, soften: (Bitmap) -> Unit,
  ): Bitmap {
    val ground = MatchupGround(tile, shape, isDark)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawBitmap(ground(ground), null, RectF(0f, 0f, width.toFloat(), height.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
    grain(bitmap, if (isDark) 20 else 13, grain)
    val halves = listOf(tile.leading, tile.trailing)
    if (portraits == null) {
      halves.forEachIndexed { side, half ->
        crests[side]?.let { sign(canvas, it, half, ground, spot(side, shape, width.toFloat(), height.toFloat(), lift), width.toFloat(), height.toFloat()) }
      }
      soften(bitmap)
    } else {
      val layout = Shoulders(width, height)
      portraits.forEachIndexed { side, photo ->
        val mirror = halves[side].portrait?.mirrored(leading = side == 0) == true
        portrait(canvas, photo, layout, side, mirror)
      }
      if (shape == MatchupGround.Shape.Tile) {
        canvas.drawPaint(Paint().apply {
          shader = LinearGradient(0f, height * 0.6f, 0f, height.toFloat(), 0x00060515, 0x8A020311.toInt(), Shader.TileMode.CLAMP)
        })
      }
      soften(bitmap)
      crests.forEachIndexed { side, flag -> if (flag != null) shoulderFlag(canvas, flag, layout, side) }
    }
    return bitmap
  }

  // parity: search.tennis-portraits
  /** Keep the same centered 16:9 composition on the larger program sheet. */
  class Shoulders(width: Int, height: Int) {
    private val unit = min(width / 112f, height / 63f)
    private val center = width / 2f
    val centerY = height / 2f
    val size = 63f * unit
    val flagWidth = 16f * unit
    val flagHeight = flagWidth * 2f / 3f
    val flagY = centerY + 10.5f * unit
    fun portraitX(side: Int): Float = center + (if (side == 0) -22.4f else 22.4f) * unit
    fun flagX(side: Int): Float = center + (if (side == 0) -40f else 40f) * unit
  }

  /** An empty, opaque or differently cropped response cannot use the normalized placement. */
  fun isPortrait(image: Bitmap): Boolean =
    image.width == 252 && image.height == 252 && image.hasAlpha() &&
      Color.alpha(image.getPixel(126, 100)) > 120 && Color.alpha(image.getPixel(126, 249)) < 20

  private fun portrait(canvas: Canvas, image: Bitmap, layout: Shoulders, side: Int, mirror: Boolean) {
    // The transparent margins encode the face size, eye position and room for hair or a hat.
    val half = layout.size / 2f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
      setShadowLayer(layout.size * 0.03f, 0f, layout.size * 0.02f, 0x600A0219)
    }
    val save = canvas.save()
    canvas.translate(layout.portraitX(side), layout.centerY)
    if (mirror) canvas.scale(-1f, 1f)
    canvas.drawBitmap(image, null, RectF(-half, -half, half, half), paint)
    canvas.restoreToCount(save)
  }

  private fun shoulderFlag(canvas: Canvas, crest: Crest, layout: Shoulders, side: Int) {
    val w = layout.flagWidth
    val x = layout.flagX(side)
    val y = layout.flagY
    val bounds = RectF(x - w / 2, y - layout.flagHeight / 2, x + w / 2, y + layout.flagHeight / 2)
    val radius = w * 0.085f
    // Flags have different heights. Trim the outer keyline relative to each measured flag.
    val edge = (w / crest.read.width).roundToInt().coerceIn(1, crest.bitmap.width)
    val image = crest.bitmap.scaled(edge, max(1, (edge * crest.bitmap.height.toFloat() / crest.bitmap.width).roundToInt()))
    val source = with(crest.read) {
      RectF(
        left.toFloat() * image.width, top.toFloat() * image.height,
        (left + width).toFloat() * image.width, (top + height).toFloat() * image.height,
      ).apply { inset(image.width * 0.022f, image.height * 0.023f) }
    }
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
      shader = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        setLocalMatrix(Matrix().apply { setRectToRect(source, bounds, Matrix.ScaleToFit.FILL) })
      }
      setShadowLayer(w * 0.15f, 0f, w * 0.055f, 0x99090818.toInt())
    }
    canvas.drawRoundRect(bounds, radius, radius, paint)
    paint.clearShadowLayer()
    paint.shader = null
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = w * 0.038f
    paint.color = Color.argb(74, 255, 255, 255)
    bounds.inset(paint.strokeWidth / 2, paint.strokeWidth / 2)
    canvas.drawRoundRect(bounds, radius, radius, paint)
  }

  private fun grain(bitmap: Bitmap, amount: Int, size: Int) {
    val row = IntArray(bitmap.width)
    for (y in 0 until bitmap.height) {
      bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
      for (x in row.indices) {
        val color = row[x]
        if (color ushr 24 == 0) continue
        val change = (MatchupGround.grain(x / size, y / size) * amount).roundToInt()
        fun moved(shift: Int) = ((color shr shift and 0xFF) + change).coerceIn(0, 255) shl shift
        row[x] = (color and (0xFF shl 24)) or moved(16) or moved(8) or moved(0)
      }
      bitmap.setPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
    }
  }

  private fun sign(canvas: Canvas, crest: Crest, half: MatchupTile.Half, ground: MatchupGround, spot: Spot, width: Float, height: Float) {
    val tall = spot.tall
    // a flag is a full block of color, so it looks as large as a crest when it is smaller. a wide crest is low and has the room beside it.
    val frame = whole(
      crest, tall * (if (half.isFlag) 0.98f else 1.12f), tall * (if (half.isFlag) 0.72f else 1f), spot.x, spot.y,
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
      val behind = ground.color((spot.x / width).toDouble(), (spot.y / height).toDouble())
      if (crest.read.needsLine(behind)) {
        val line = tall * 0.0165f
        val color = if (MatchupCrest.isLight(behind)) Color.BLACK else Color.WHITE
        val plain = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN) }
        for (step in 0 until 16) {
          val turn = step / 16.0 * 2 * PI
          sheet.drawBitmap(picture, null, RectF(frame).apply { offset(line * cos(turn).toFloat(), line * sin(turn).toFloat()) }, plain)
        }
      }
      sheet.drawBitmap(picture, null, frame, smooth)
    }
    val offset = IntArray(2)
    val shadow = layer.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(tall * 0.095f, BlurMaskFilter.Blur.NORMAL) }, offset)
    canvas.drawBitmap(shadow, offset[0].toFloat(), offset[1] + tall * 0.035f, Paint().apply { color = Color.argb(94, 0, 0, 0) })
    canvas.drawBitmap(layer, 0f, 0f, null)
    shadow.recycle()
    layer.recycle()
  }

  /** Where the whole picture goes so that the drawn part of it fits the room. The files have margins of any size. */
  private fun whole(crest: Crest, roomWidth: Float, roomHeight: Float, centerX: Float, centerY: Float): RectF {
    val read = crest.read
    val wide = crest.bitmap.width.toDouble()
    val high = crest.bitmap.height.toDouble()
    val across = wide * read.width
    val down = high * read.height
    // a round crest fills the room and a long one does not, so the round one is held back until they look as large.
    val scale = minOf(roomWidth / across, roomHeight / down, roomHeight * 0.95 / sqrt(across * down))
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
}
