package app.navigator.ui.title

import app.navigator.core.EpisodeGlass
import app.navigator.ui.components.ImagePipeline
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class EpisodeGlassRendererTests {
  private val width = 520
  private val stillHeight = 293
  private val height = 490

  /** Hard edged blocks over a gradient: harder on a blur than a photo. */
  private val still = IntArray(width * stillHeight) { i ->
    val x = i % width
    val y = i / width
    val block = (x / 40 * 7 + y / 40 * 13) * 37 % 200
    val r = (block + x / 10) and 0xFF
    val g = (block * 2 + y / 4) and 0xFF
    val b = (block * 3) and 0xFF
    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
  }

  @Test
  fun theSmallBlursMatchFullSizeOnes() {
    val fast = EpisodeGlassRenderer.composite(still, width, stillHeight, height)
    val full = fullSize()
    var sum = 0L
    var worst = 0
    for (i in fast.indices) {
      for (shift in intArrayOf(16, 8, 0)) {
        val difference = abs((fast[i] shr shift and 0xFF) - (full[i] shr shift and 0xFF))
        sum += difference
        worst = max(worst, difference)
      }
    }
    val average = sum.toDouble() / (fast.size * 3)
    assertTrue(average < 1.0, "average $average")
    assertTrue(worst <= 8, "worst $worst")
  }

  @Test
  fun theStillAboveTheGlassIsUntouched() {
    val glass = EpisodeGlassRenderer.composite(still, width, stillHeight, height)
    val start = EpisodeGlass.position(EpisodeGlass.layers.first().start, imageEnd = stillHeight.toDouble() / height)
    val rows = (start * height).toInt()
    assertContentEquals(still.copyOf(rows * width), glass.copyOf(rows * width))
  }

  @Test
  fun aFlatStillStaysFlat() {
    val gray = (0xFF shl 24) or (120 shl 16) or (120 shl 8) or 120
    val glass = EpisodeGlassRenderer.composite(IntArray(width * stillHeight) { gray }, width, stillHeight, height)
    assertTrue(glass.all { it == gray })
  }

  @Test
  fun aWiderBlurRunsSmaller() {
    assertEquals(listOf(1, 1, 2, 4, 8, 16), listOf(1.8, 7.9, 8.0, 18.0, 50.0, 400.0).map(EpisodeGlassRenderer::shrink))
  }

  /** Every pass over the whole card at its full size, as the glass was first drawn. */
  private fun fullSize(): IntArray {
    var composite = IntArray(width * height)
    for (y in 0 until height) System.arraycopy(still, minOf(y, stillHeight - 1) * width, composite, y * width, width)
    val imageEnd = stillHeight.toDouble() / height
    for (layer in EpisodeGlass.layers) {
      val blurred = composite.copyOf()
      ImagePipeline.boxBlur(blurred, width, height, (layer.sigma * width / EpisodeGlass.referenceWidth).toFloat())
      for (i in blurred.indices) {
        val c = blurred[i]
        val luma = 0.2125 * (c shr 16 and 0xFF) + 0.7154 * (c shr 8 and 0xFF) + 0.0721 * (c and 0xFF)
        fun channel(v: Int): Int = (luma + (v - luma) * layer.saturation).roundToInt().coerceIn(0, 255)
        blurred[i] = (0xFF shl 24) or (channel(c shr 16 and 0xFF) shl 16) or (channel(c shr 8 and 0xFF) shl 8) or channel(c and 0xFF)
      }
      val start = EpisodeGlass.position(layer.start, imageEnd = imageEnd)
      val end = EpisodeGlass.position(layer.end, imageEnd = imageEnd)
      val next = composite.copyOf()
      for (y in 0 until height) {
        val mask = (((y + 0.5) / height - start) / (end - start)).coerceIn(0.0, 1.0)
        if (mask <= 0.0) continue
        for (x in y * width until (y + 1) * width) {
          fun lerp(shift: Int): Int {
            val a = composite[x] shr shift and 0xFF
            val b = blurred[x] shr shift and 0xFF
            return (a + (b - a) * mask).roundToInt().coerceIn(0, 255) shl shift
          }
          next[x] = (0xFF shl 24) or lerp(16) or lerp(8) or lerp(0)
        }
      }
      composite = next
    }
    return composite
  }
}
