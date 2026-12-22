package app.navigator.ui.player.components

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class PlayerGlassBlurTest {
  @Test fun `half floats round trip through the bit conversion`() {
    for (value in listOf(0f, 1f, 0.5f, 0.25f, 0.001f, 1e-5f, 2f, 1000f)) {
      val back = PlayerGlassBlur.halfToFloat(PlayerGlassBlur.halfBits(value))
      assertEquals(value, back, value * 1e-3f + 1e-7f, "value $value")
    }
    assertEquals(0x3C00, PlayerGlassBlur.halfBits(1f))
    assertEquals(0x3800, PlayerGlassBlur.halfBits(0.5f))
    assertEquals(0, PlayerGlassBlur.halfBits(-1f))
  }

  @Test fun `each glass pixel averages its whole 2 by 2 patch`() {
    // black and white columns alternate; a bilinear 1/2 read could land on either.
    val source = IntArray(4 * 4) { if (it % 2 == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    val blur = PlayerGlassBlur()
    blur.readArgb(source, 4, 4, lift = false)
    assertEquals(2, blur.width)
    assertEquals(2, blur.height)
    for (y in 0 until 2) for (x in 0 until 2) assertEquals(0.5f, blur.value(0, x, y), 1e-6f)
  }

  @Test fun `a lifted dark tone stays smooth instead of jumping between 8-bit steps`() {
    // a dark ramp from 0 to 8 (of 255) across 64 px, as an hdr copy of a night scene gives.
    val width = 64
    val height = 4
    val source = IntArray(width * height) { i ->
      val v = (i % width) * 8 / width
      (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    }
    val blur = PlayerGlassBlur()
    blur.readArgb(source, width, height, lift = true)
    blur.blur(4)
    val half = ShortArray(blur.width * blur.height * 4)
    val argb = IntArray(blur.width * blur.height)
    blur.write(half, argb)
    // after the blur the ramp rises in small steps; 8-bit lift-after-blur jumped about 13 levels.
    var biggest = 0
    for (x in 1 until blur.width) {
      biggest = maxOf(biggest, ((argb[x] shr 16) and 0xFF) - ((argb[x - 1] shr 16) and 0xFF))
    }
    assertTrue(biggest <= 6, "largest step $biggest")
  }

  @Test fun `a flat picture stays flat and keeps its level`() {
    val grey = 0xFF808080.toInt()
    val blur = PlayerGlassBlur()
    blur.readArgb(IntArray(16 * 8) { grey }, 16, 8, lift = false)
    blur.blur(4)
    val half = ShortArray(blur.width * blur.height * 4)
    val argb = IntArray(blur.width * blur.height)
    blur.write(half, argb)
    assertTrue(argb.all { it == grey })
    // the half output is the same grey in linear light, with opaque alpha.
    val linear = PlayerGlassBlur.halfToFloat(half[0].toInt() and 0xFFFF)
    assertEquals(PlayerGlassBlur.srgbDecode(128 / 255.0).toFloat(), linear, 2e-3f)
    assertEquals(1f, PlayerGlassBlur.halfToFloat(half[3].toInt() and 0xFFFF))
  }

  @Test fun `a half float copy reads as gamma encoded working values`() {
    // two by two linear pixels of 0.2140 light (sRGB 128), alpha 1.
    val h = PlayerGlassBlur.halfBits(PlayerGlassBlur.srgbDecode(128 / 255.0).toFloat()).toShort()
    val one = PlayerGlassBlur.halfBits(1f).toShort()
    val source = ShortArray(2 * 2 * 4) { if (it % 4 == 3) one else h }
    val blur = PlayerGlassBlur()
    blur.readHalf(source, 2, 2, lift = false)
    assertEquals(128 / 255f, blur.value(1, 0, 0), 2e-3f)
  }

  @Test fun `a black bar stays dark and the screen's edge keeps the picture`() {
    val white = IntArray(80 * 80) { 0xFFFFFFFF.toInt() }
    val blur = PlayerGlassBlur()
    blur.readArgb(white, 80, 80, lift = false, pad = 13, bars = PlayerGlassBlur.Bars(left = true))
    assertEquals(66, blur.width)
    blur.blur(4)
    val middle = 33
    assertEquals(0f, blur.value(0, 0, middle), 1e-4f)
    // half way at the picture's own edge.
    assertEquals(0.5f, blur.value(0, 13, middle), 0.08f)
    assertEquals(1f, blur.value(0, middle, middle), 1e-4f)
    assertEquals(1f, blur.value(0, 65, middle), 1e-4f)
    assertEquals(1f, blur.value(0, middle, 0), 1e-4f)
  }
}
