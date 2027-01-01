package app.navigator.ui.components

import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

// the cases from mobile/tests/anchored-menu.test.mjs and card-menu.test.mjs, with the same numbers.
class MenuGeometryTest {
  private val androidInsets = MenuInsets(top = 24f, bottom = 24f)
  private val tablet = MenuInsets(top = 24f, bottom = 20f)
  private val frame = MenuRect(0f, 0f, 400f, 800f)
  private val insets = MenuInsets(top = 40f, bottom = 20f)

  private fun near(expected: Float, actual: Float, tolerance: Float = 1e-3f) =
    assertTrue(abs(expected - actual) < tolerance, "expected $expected, got $actual")

  // MARK: anchored menu

  @Test
  fun `android opens a 240dp menu below the heading with full sized rows and no overflow for two seasons`() {
    val anchor = MenuRect(16f, 400f, 112f, 48f)
    val layout = AnchoredMenuGeometry.layout(411f, 915f, androidInsets, anchor, AnchoredMenuGeometry.contentHeight(2))
    assertEquals(240f, layout.width)
    assertEquals(48f, layout.rowHeight)
    assertEquals(6f, layout.padding)
    assertEquals(108f, layout.maxHeight)
    assertEquals(452f, layout.top)
    assertEquals(16f, layout.left)
    assertTrue(layout.opensBelow)
    assertFalse(layout.scrollable)
    val long = AnchoredMenuGeometry.layout(411f, 915f, androidInsets, anchor, AnchoredMenuGeometry.contentHeight(25, 2f), fontScale = 2f)
    assertTrue(long.rowHeight > 48f)
    assertTrue(long.scrollable)
    assertEquals(320f, long.width)
  }

  @Test
  fun `the wide filter picker stays under the trailing segment and inside both safe edges`() {
    val wide = AnchoredMenuVariant.Wide
    val anchor = MenuRect(290f, 160f, 100f, 36f)
    val rows = AnchoredMenuGeometry.contentHeight(2, variant = wide)
    val menu = AnchoredMenuGeometry.layout(411f, 915f, androidInsets, anchor, rows, variant = wide)
    assertEquals(300f, menu.width)
    assertEquals(390f, menu.left + menu.width)
    assertEquals(200f, menu.top)
    assertEquals(108f, menu.maxHeight)
    val rtl = AnchoredMenuGeometry.layout(411f, 915f, androidInsets, anchor.copy(x = 21f), rows, rtl = true, variant = wide)
    assertEquals(21f, rtl.left)
    val narrow = AnchoredMenuGeometry.layout(320f, 640f, MenuInsets(left = 12f, right = 12f), anchor, rows, fontScale = 2f, variant = wide)
    assertEquals(280f, narrow.width)
    assertEquals(20f, narrow.left)
  }

  @Test
  fun `the menu opens above a trigger near the bottom of the window`() {
    val anchor = MenuRect(16f, 800f, 112f, 48f)
    val layout = AnchoredMenuGeometry.layout(411f, 915f, androidInsets, anchor, AnchoredMenuGeometry.contentHeight(6))
    assertFalse(layout.opensBelow)
    assertEquals(anchor.y - 4f, layout.top + layout.maxHeight)
    assertEquals(300f, layout.maxHeight)
  }

  @Test
  fun `a long list stays scrollable inside the safe window at large text sizes`() {
    for ((size, safe) in listOf(320f to 600f to androidInsets, 1024f to 768f to tablet, 768f to 420f to tablet)) {
      val (width, height) = size
      val layout = AnchoredMenuGeometry.layout(width, height, safe, MenuRect(width - 130f, height / 2, 110f, 48f), AnchoredMenuGeometry.contentHeight(30, 2f), 2f)
      assertTrue(layout.left >= safe.left + 8f)
      assertTrue(layout.left + layout.width <= width - safe.right + 0.001f - 8f)
      assertTrue(layout.top >= safe.top + 8f)
      assertTrue(layout.top + layout.maxHeight <= height - safe.bottom - 8f + 0.001f)
      assertTrue(layout.maxHeight <= 340f)
      assertTrue(layout.scrollable)
    }
  }

  @Test
  fun `right to left menus align with the trigger's right edge`() {
    val layout = AnchoredMenuGeometry.layout(1024f, 768f, tablet, MenuRect(800f, 300f, 110f, 48f), AnchoredMenuGeometry.contentHeight(2), rtl = true)
    assertEquals(910f, layout.left + layout.width)
  }

  @Test
  fun `a menu at the trailing edge stays 8dp inside the window`() {
    val layout = AnchoredMenuGeometry.layout(411f, 915f, androidInsets, MenuRect(300f, 200f, 100f, 48f), AnchoredMenuGeometry.contentHeight(3))
    assertEquals(411f - 8f - 240f, layout.left)
  }

  @Test
  fun `a compact menu centers above the circular trigger when all rates fit`() {
    val anchor = MenuRect(810f, 400f, 48f, 48f)
    val layout = AnchoredMenuGeometry.layout(1000f, 510f, tablet, anchor, AnchoredMenuGeometry.contentHeight(7, variant = AnchoredMenuVariant.Compact), variant = AnchoredMenuVariant.Compact)
    assertEquals(144f, layout.width)
    assertEquals(anchor.x + anchor.width / 2, layout.left + layout.width / 2)
    assertEquals(72f, layout.anchorCenterX)
    assertEquals(344f, layout.maxHeight)
    assertEquals(anchor.y - 4f, layout.top + layout.maxHeight)
    assertFalse(layout.opensBelow)
    assertFalse(layout.scrollable)
  }

  @Test
  fun `a compact menu shifts toward the window edge to reveal all seven rates`() {
    val safe = MenuInsets(left = 56f, top = 24f, bottom = 24f)
    val anchor = MenuRect(837f, 333f, 48f, 48f)
    val layout = AnchoredMenuGeometry.layout(1000f, 449f, safe, anchor, AnchoredMenuGeometry.contentHeight(7, variant = AnchoredMenuVariant.Compact), variant = AnchoredMenuVariant.Compact)
    assertEquals(safe.top + 8f, layout.top)
    assertEquals(7 * layout.rowHeight + 2 * layout.padding, layout.maxHeight)
    assertTrue(layout.top + layout.maxHeight <= 449f - safe.bottom - 8f)
    assertFalse(layout.scrollable)
  }

  // MARK: card menu

  private fun plated(anchor: MenuRect) = MenuRect(anchor.x - 12f, anchor.y - 12f, anchor.width + 24f, anchor.height + 24f)

  @Test
  fun `menu rows keep 48dp, grow with text size and separate the destructive action`() {
    assertEquals(48f, CardMenuGeometry.rowHeight(1f, subtitle = false))
    assertTrue(CardMenuGeometry.rowHeight(1f, subtitle = true) > 48f)
    assertEquals(12f + 48f * 2, CardMenuGeometry.menuHeight(listOf(false, false), 0, 1f))
    val resume = CardMenuGeometry.menuHeight(listOf(true, false, false), 1, 1f)
    assertEquals(12f + 17f + 54f + 48f + 48f, resume)
    assertTrue(CardMenuGeometry.menuHeight(listOf(true, false, false), 1, 2f) > resume)
    assertEquals(256f, CardMenuGeometry.menuWidth(1f))
    assertEquals(320f, CardMenuGeometry.menuWidth(2f))
  }

  @Test
  fun `the card lifts in place and the menu opens below, then above, then moves the card up to fit`() {
    val card = MenuRect(24f, 100f, 140f, 240f)
    val below = CardMenuGeometry.layout(frame, insets, card, 256f, 200f)
    assertEquals(plated(card), below.plate)
    assertEquals(0f, below.fromX)
    assertEquals(0f, below.fromY)
    assertTrue(below.opensBelow)
    assertEquals(100f + 240f + 12f + 16f, below.menuTop)
    val above = CardMenuGeometry.layout(frame, insets, MenuRect(16f, 500f, 140f, 240f), 256f, 200f)
    assertFalse(above.opensBelow)
    assertEquals(500f - 12f - 16f - 200f, above.menuTop)
    val tall = CardMenuGeometry.layout(frame, insets, MenuRect(16f, 260f, 140f, 400f), 256f, 200f)
    assertTrue(tall.opensBelow)
    assertTrue(tall.plate.y < 260f - 12f && tall.plate.y >= insets.top + 8f)
    assertTrue(tall.fromY > 0f)
    assertTrue(tall.menuTop + 200f <= frame.height - insets.bottom - 8f)
  }

  @Test
  fun `a view of its own lifts from the part of the card that shows, at full size`() {
    // a day without a schedule: it reaches 20dp under a 90dp logo and is scrolled 1000dp in.
    val day = MenuRect(-930f, 300f, 7200f, 64f)
    val lifted = CardMenuGeometry.lifted(day, frame.width, width = 298f, lead = 90f, from = 1020f)
    assertEquals(MenuRect(0f, 300f, 298f, 64f), lifted)
    assertEquals(1f, CardMenuGeometry.layout(frame, MenuInsets(), lifted, 256f, 200f).scale)
    // a later program has its logo added before it.
    assertEquals(10f, CardMenuGeometry.lifted(MenuRect(100f, 300f, 150f, 64f), frame.width, 298f, 90f, from = 0f).x)
    // it starts at the right edge in a right to left layout.
    val mirrored = CardMenuGeometry.lifted(MenuRect(100f, 300f, 150f, 64f), frame.width, 298f, 90f, from = 20f, rtl = true)
    assertEquals(250f + 70f, mirrored.x + mirrored.width)
    assertEquals(frame.width - 48f, CardMenuGeometry.lifted(day, frame.width, width = 900f, lead = 90f, from = 1020f).width)
  }

  @Test
  fun `a view wider than its card starts exactly over the held card`() {
    val held = 0.96f
    // the second card is at the trailing edge, so its view also moves into the window.
    for (card in listOf(MenuRect(120f, 300f, 170f, 64f), MenuRect(300f, 300f, 96f, 64f))) {
      val lifted = CardMenuGeometry.lifted(card, frame.width, width = 298f, lead = 90f, from = 0f)
      val layout = CardMenuGeometry.layout(frame, MenuInsets(), lifted, 256f, 200f, heldCenterX = card.x + card.width / 2)
      // where the start of the card's words is drawn, on the page and in the view.
      fun inView(pose: CardMenuPose) = layout.plate.x + layout.plate.width / 2 + pose.x + (90f - 298f / 2) * pose.scale
      val center = card.x + card.width / 2
      near(center + (card.x - center) * held, inView(CardMenuGeometry.pose(layout, held, 0f, 0f)))
      near(card.x, inView(CardMenuGeometry.pose(layout, held, 1f, 1f)))
    }
  }

  @Test
  fun `a view opens from its card and never cuts the picture before it`() {
    assertEquals(CardMenuSpan(90f, 260f), CardMenuGeometry.span(298f, lead = 90f, shown = 260f, open = 0f))
    assertEquals(CardMenuSpan(0f, 298f), CardMenuGeometry.span(298f, lead = 90f, shown = 260f, open = 1f))
    // a card longer than the view shows all of it from the start.
    assertEquals(298f, CardMenuGeometry.span(298f, lead = 0f, shown = 7000f, open = 0f).end)
    for (step in 0..100) {
      val open = step / 100f
      if (CardMenuGeometry.leadInkAlpha(open) > 0f) assertTrue(0.72f * CardMenuGeometry.leadInkScale(open) <= open + 0.001f)
    }
    assertEquals(0f, CardMenuGeometry.leadAlpha(0.1f))
    assertEquals(1f, CardMenuGeometry.leadInkAlpha(1f))
    assertEquals(1f, CardMenuGeometry.leadInkScale(1f))
  }

  @Test
  fun `a measured multiline menu keeps a 16dp gap from the plate throughout the lift`() {
    for (anchor in listOf(MenuRect(24f, 100f, 264f, 149f), MenuRect(24f, 570f, 264f, 149f), MenuRect(0f, 540f, 400f, 225f))) {
      val layout = CardMenuGeometry.layout(frame, insets, anchor, 256f, 223f)
      assertEquals(223f, layout.menuHeight)
      for (progress in listOf(0f, 0.25f, 0.6f, 1f, 1.04f)) for (dismissal in listOf(0f, 0.25f, 0.75f, 1f)) {
        val pose = CardMenuGeometry.pose(layout, 0.96f, progress, dismissal)
        val menu = CardMenuGeometry.surfacePose(layout, pose, progress, dismissal)
        val centerY = layout.plate.y + layout.plate.height / 2 + pose.y
        val edge = centerY + (if (layout.opensBelow) 1 else -1) * layout.plate.height * pose.scale / 2
        val nearEdge = layout.menuTop + menu.y + (if (layout.opensBelow) 0f else layout.menuHeight)
        near(16f, if (layout.opensBelow) nearEdge - edge else edge - nearEdge)
      }
    }
  }

  @Test
  fun `the menu hangs off the nearer edge and stays inside the side margins`() {
    val left = CardMenuGeometry.layout(frame, insets, MenuRect(16f, 100f, 140f, 200f), 256f, 120f)
    assertFalse(left.alignEnd)
    assertEquals(12f, left.menuLeft)
    val right = CardMenuGeometry.layout(frame, insets, MenuRect(236f, 100f, 140f, 200f), 256f, 120f)
    assertTrue(right.alignEnd)
    assertEquals(236f + 140f + 12f - 256f, right.menuLeft)
    val narrow = CardMenuGeometry.layout(MenuRect(0f, 0f, 200f, 800f), insets, MenuRect(20f, 100f, 100f, 150f), 256f, 120f)
    assertEquals(176f, narrow.menuWidth)
  }

  @Test
  fun `a plate wider than the window scales down to clear the edges`() {
    val wide = CardMenuGeometry.layout(frame, insets, MenuRect(0f, 100f, 400f, 225f), 256f, 120f)
    assertEquals((400f - 24f) / (400f + 24f), wide.scale)
    assertEquals(200f, wide.plate.x + wide.plate.width / 2)
  }

  @Test
  fun `short landscape windows keep room for a scrollable menu`() {
    val layout = CardMenuGeometry.layout(MenuRect(0f, 0f, 800f, 300f), insets, MenuRect(24f, 60f, 220f, 330f), 256f, 220f)
    assertTrue(layout.scale < 1f)
    assertTrue(layout.menuHeight >= 48f + 12f)
    assertTrue(layout.menuTop + layout.menuHeight <= 300f - insets.bottom - 8f + 0.001f)
  }

  @Test
  fun `a card under the bottom edge moves into view before the menu is placed`() {
    val layout = CardMenuGeometry.layout(frame, insets, MenuRect(16f, 650f, 140f, 240f), 256f, 200f)
    assertEquals(800f - 20f - 8f, layout.plate.y + layout.plate.height)
    assertFalse(layout.opensBelow)
    assertEquals(layout.plate.y - 16f - 200f, layout.menuTop)
    assertTrue(layout.fromY > 0f)
  }

  @Test
  fun `only poster cards get extra room below their captions`() {
    val anchor = MenuRect(24f, 100f, 140f, 240f)
    val resume = CardMenuGeometry.layout(frame, insets, anchor, 256f, 200f)
    val poster = CardMenuGeometry.layout(frame, insets, anchor, 256f, 200f, bottomPadding = CardMenuGeometry.POSTER_BOTTOM_PADDING)
    assertEquals(anchor.height + 24f, resume.plate.height)
    assertEquals(anchor.height + 28f, poster.plate.height)
    assertEquals(resume.plate.y, poster.plate.y)
    assertEquals(4f, poster.menuTop - resume.menuTop)
  }

  @Test
  fun `the lifted artwork aligns at the held size and at full size on return`() {
    for (bottom in listOf(12f, 16f)) for (anchor in listOf(MenuRect(24f, 100f, 140f, 240f), MenuRect(0f, 650f, 400f, 225f), MenuRect(0f, 400f, 140f, 400f))) {
      val layout = CardMenuGeometry.layout(frame, insets, anchor, 256f, 200f, bottomPadding = bottom)
      val held = 0.93f
      fun centerX(pose: CardMenuPose) = layout.plate.x + layout.plate.width / 2 + pose.x
      fun centerY(pose: CardMenuPose) = layout.plate.y + layout.plate.height / 2 + pose.y + layout.previewOffsetY * pose.scale
      val opening = CardMenuGeometry.pose(layout, held, 0f, 0f)
      assertEquals(held, opening.scale)
      near(anchor.x + anchor.width / 2, centerX(opening))
      near(anchor.y + anchor.height / 2, centerY(opening))
      for (progress in listOf(0.15f, 0.6f, 1f, 1.04f)) {
        val atClose = CardMenuGeometry.pose(layout, held, progress, 0f)
        val next = CardMenuGeometry.pose(layout, held, progress, 0.00001f)
        assertTrue(abs(atClose.scale - next.scale) < 0.001f)
        val landed = CardMenuGeometry.pose(layout, held, progress, 1f)
        assertEquals(1f, landed.scale)
        near(anchor.x + anchor.width / 2, centerX(landed))
        near(anchor.y + anchor.height / 2, centerY(landed))
      }
    }
  }

  @Test
  fun `the copy stays opaque while returning, then fades only after the plate and blur are gone`() {
    for (dismissal in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
      val alphas = CardMenuGeometry.alphas(1f, dismissal, 0f, false)
      assertEquals(1f, alphas.preview)
      near(1 - dismissal, alphas.chrome)
      near(1 - dismissal, alphas.backdrop)
    }
    assertEquals(CardMenuAlphas(0f, 0f, 0.5f), CardMenuGeometry.alphas(1f, 1f, 0.5f, false))
    assertEquals(CardMenuAlphas(0f, 0f, 0f), CardMenuGeometry.alphas(1f, 1f, 1f, false))
    assertEquals(0.5f, CardMenuGeometry.alphas(1f, 0.5f, 0f, true).preview)
    assertEquals(CardMenuAlphas(0f, 0f, 1f), CardMenuGeometry.alphas(1f, 1.04f, 0f, false))
  }

  @Test
  fun `the menu is solid by the middle of the lift and until the middle of the return`() {
    assertEquals(0f, CardMenuGeometry.menuAlpha(0.1f, 0f))
    assertEquals(1f, CardMenuGeometry.menuAlpha(0.61f, 0f))
    assertEquals(1f, CardMenuGeometry.menuAlpha(1f, 0.39f))
    assertEquals(1f, CardMenuGeometry.menuAlpha(1f, 0f))
    assertEquals(0f, CardMenuGeometry.menuAlpha(1f, 1f))
  }

  @Test
  fun `a hold opens after 350ms unless the system asks for longer`() {
    assertEquals(350L, CardMenuGeometry.holdMillis(400L))
    assertEquals(350L, CardMenuGeometry.holdMillis(300L))
    assertEquals(1000L, CardMenuGeometry.holdMillis(1000L))
  }
}
