package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class AccountAvatarTests {
  @Test
  fun `the seed lower cases the user ID and drops its dashes`() {
    assertEquals("f00dbeef", AccountAvatar.seed("F00D-BEEF"))
    assertEquals("0123456789abcdef0123456789abcdef", AccountAvatar.seed("0123456789abcdef0123456789abcdef"))
    assertEquals(AccountAvatar.seed("F00D-BEEF"), AccountAvatar.seed("f00dbeef"))
    assertEquals("", AccountAvatar.seed(""))
  }

  @Test
  fun `the hash is FNV-1a over the UTF-8 bytes`() {
    // the empty string is the FNV offset basis.
    assertEquals(0x811c9dc5L, AccountAvatar.hash(""))
    assertEquals(0xe40c292cL, AccountAvatar.hash("a"))
    assertEquals(2261798325L, AccountAvatar.hash("0123456789abcdef0123456789abcdef"))
    assertEquals(1343525613L, AccountAvatar.hash("f00dbeef"))
  }

  @Test
  fun `a user ID picks its palette index from the hash modulo eight`() {
    assertEquals(5, AccountAvatar.paletteIndex("0123456789abcdef0123456789abcdef"))
    assertEquals(5, AccountAvatar.paletteIndex("F00D-BEEF"))
    assertEquals(5, AccountAvatar.paletteIndex(""))
    // the single letters a to h reach every gradient once.
    assertEquals(
      listOf(4, 5, 2, 3, 0, 1, 6, 7),
      "abcdefgh".map { AccountAvatar.paletteIndex(it.toString()) },
    )
  }

  @Test
  fun `the palette has eight gradients in a fixed order`() {
    assertEquals(
      listOf("teal", "sky", "indigo", "violet", "rose", "coral", "amber", "slate"),
      AccountAvatar.palette.map { it.name },
    )
    assertEquals(AccountAvatar.Swatch("teal", "#1FA394", "#0B5F59"), AccountAvatar.palette[0])
    assertEquals(AccountAvatar.Swatch("slate", "#7A8BA3", "#3F4B5E"), AccountAvatar.palette[7])
    assertEquals("coral", AccountAvatar.swatch("F00D-BEEF").name)
  }

  @Test
  fun `the initial is the first character of the trimmed name in upper case`() {
    assertEquals("A", AccountAvatar.initial(of = "ayaan"))
    assertEquals("Z", AccountAvatar.initial(of = "  zoe  "))
    assertEquals("4", AccountAvatar.initial(of = "42"))
    assertEquals("_", AccountAvatar.initial(of = "_zoe"))
  }

  @Test
  fun `the initial keeps a whole character together`() {
    assertEquals("É", AccountAvatar.initial(of = "élodie"))
    // a letter and its combining accent are one character.
    assertEquals("E\u0301", AccountAvatar.initial(of = "e\u0301lodie"))
    assertEquals("🇨🇦", AccountAvatar.initial(of = "🇨🇦 Maple"))
    // a family emoji is one grapheme made of several code points.
    assertEquals("👨‍👩‍👧", AccountAvatar.initial(of = "👨‍👩‍👧 Home"))
  }

  @Test
  fun `a blank name has no initial`() {
    assertNull(AccountAvatar.initial(of = ""))
    assertNull(AccountAvatar.initial(of = "   "))
    assertNull(AccountAvatar.initial(of = null))
  }
}
