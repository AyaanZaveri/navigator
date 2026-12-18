package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class GeneratedAvatarTests {
  @Test
  fun `the seed is the lowercased ID without dashes`() {
    assertEquals("f00dbeef", GeneratedAvatar.seed("F00D-BEEF"))
    assertEquals("0123456789abcdef0123456789abcdef", GeneratedAvatar.seed("0123456789abcdef0123456789abcdef"))
    assertEquals("", GeneratedAvatar.seed(""))
  }

  @Test
  fun `the hash is FNV1a over the seed`() {
    assertEquals(2_261_798_325L, GeneratedAvatar.hash("0123456789abcdef0123456789abcdef"))
    assertEquals(1_343_525_613L, GeneratedAvatar.hash("f00dbeef"))
    // the empty string is the FNV offset basis.
    assertEquals(2_166_136_261L, GeneratedAvatar.hash(""))
    assertEquals(440_920_331L, GeneratedAvatar.hash("abc"))
  }

  @Test
  fun `the colors follow the hash`() {
    assertEquals(5, GeneratedAvatar.paletteIndex("0123456789abcdef0123456789abcdef"))
    assertEquals(5, GeneratedAvatar.paletteIndex("F00D-BEEF"))
    assertEquals(5, GeneratedAvatar.paletteIndex(""))
    assertEquals(3, GeneratedAvatar.paletteIndex("abc"))
    assertEquals(2, GeneratedAvatar.paletteIndex("00000000-0000-0000-0000-000000000001"))
    // dashes and case do not change the colors.
    assertEquals(GeneratedAvatar.paletteIndex("f00dbeef"), GeneratedAvatar.paletteIndex("F00D-BEEF"))
    assertEquals(GeneratedAvatar.Colors(0xA266E0, 0x5E2AA6), GeneratedAvatar.colors("abc"))
    assertEquals(8, GeneratedAvatar.palette.size)
  }

  @Test
  fun `the initial is the first character of the trimmed name`() {
    assertEquals("A", GeneratedAvatar.initial(of = "ayaan"))
    assertEquals("Z", GeneratedAvatar.initial(of = "  zoë "))
    assertEquals("É", GeneratedAvatar.initial(of = "élodie"))
    assertEquals("7", GeneratedAvatar.initial(of = "7even"))
    assertNull(GeneratedAvatar.initial(of = "   "))
    assertNull(GeneratedAvatar.initial(of = ""))
    assertNull(GeneratedAvatar.initial(of = null))
    // a letter with its combining accent, a flag and a joined emoji each count as one character.
    assertEquals("E\u0301", GeneratedAvatar.initial(of = "e\u0301lodie"))
    assertEquals("🇨🇦", GeneratedAvatar.initial(of = "🇨🇦 Maple"))
    assertEquals("👨‍👩‍👧", GeneratedAvatar.initial(of = "👨‍👩‍👧 Home"))
  }
}
