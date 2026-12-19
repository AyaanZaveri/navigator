package app.navigator.core.player

import app.navigator.core.Rect
import app.navigator.core.Size
import kotlin.math.max
import kotlin.math.min

/**
 * Places picture subtitles (PGS, DVB, DVD) where they were authored in the
 * video, not stretched over the letterboxed surface. Ported from
 * `renderSubtitles` in `mobile/native/aether/NavigatorAether.swift`.
 */
public object SubtitleBitmapLayout {
  /**
   * The rectangle the picture fills inside [bounds], for a display size
   * already corrected for pixel aspect.
   */
  public fun pictureRect(bounds: Rect, displaySize: Size, fill: Boolean): Rect {
    if (displaySize.width <= 0 || displaySize.height <= 0 || bounds.width <= 0 || bounds.height <= 0) return bounds
    val sx = bounds.width / displaySize.width
    val sy = bounds.height / displaySize.height
    val scale = if (fill) max(sx, sy) else min(sx, sy)
    val width = displaySize.width * scale
    val height = displaySize.height * scale
    return Rect(bounds.midX - width / 2, bounds.midY - height / 2, width, height)
  }

  /**
   * The frame of one picture cue.
   *
   * @param position the cue's rectangle, normalized to its canvas, top-left origin.
   * @param canvasSize the subtitle canvas, which may include bars a cropped encode removed.
   * @param codedSize the video's coded size in pixels.
   * @param picture where the picture sits on screen.
   */
  public fun frame(position: Rect, canvasSize: Size, codedSize: Size, picture: Rect): Rect {
    var canvasY = picture.minY
    var canvasHeight = picture.height
    if (canvasSize.width > 0 && canvasSize.height > 0 && codedSize.width > 0 && codedSize.height > 0) {
      // align the canvas width with the coded width, then map its height
      // into the displayed picture, anamorphic video included.
      val codedHeight = canvasSize.height * codedSize.width / canvasSize.width
      canvasHeight = codedHeight / codedSize.height * picture.height
      canvasY = picture.midY - canvasHeight / 2
    }
    return Rect(
      picture.minX + position.minX * picture.width,
      canvasY + position.minY * canvasHeight,
      position.width * picture.width,
      position.height * canvasHeight,
    )
  }
}
