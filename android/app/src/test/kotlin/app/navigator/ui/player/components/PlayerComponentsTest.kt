package app.navigator.ui.player.components

import app.navigator.core.player.PlayerDrawerSizes
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import app.navigator.core.SkipSegment
import app.navigator.core.player.PlayerTimelineMath
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class PlayerGestureTest {
  @Test
  fun `a second tap inside 220ms is a double tap`() {
    val taps = PlayerTapSequence()
    assertEquals(PlayerTapSequence.Result.Pending, taps.tap(1_000, 40f))
    assertEquals(PlayerTapSequence.Result.Double(60f), taps.tap(1_220, 60f))
    // the pair is spent: the next tap starts a new sequence.
    assertEquals(PlayerTapSequence.Result.Pending, taps.tap(1_300, 60f))
  }

  @Test
  fun `a slow second tap is another single tap`() {
    val taps = PlayerTapSequence()
    assertEquals(PlayerTapSequence.Result.Pending, taps.tap(1_000, 40f))
    taps.singleFired()
    assertEquals(PlayerTapSequence.Result.Pending, taps.tap(1_221, 40f))
  }

  @Test
  fun `the release that ends a hold is not a tap`() {
    val taps = PlayerTapSequence()
    taps.tap(1_000, 40f)
    taps.holdBegan()
    taps.holdEnded(2_000)
    assertEquals(PlayerTapSequence.Result.Ignored, taps.tap(2_100, 40f))
    // a hold clears a waiting tap, so this is a fresh single tap, not a double.
    assertEquals(PlayerTapSequence.Result.Pending, taps.tap(2_200, 40f))
  }

  @Test
  fun `gesture timing matches the mobile player`() {
    assertEquals(220, PlayerGestureRules.doubleTapWindowMillis)
    assertEquals(380, PlayerGestureRules.holdMillis)
    assertEquals(28f, PlayerGestureRules.holdSlopDp)
  }

  @Test
  fun `swipes run on the half they start in`() {
    assertEquals(PlayerSwipeZone.leading, PlayerGestureRules.swipeZone(100f, 800f))
    assertEquals(PlayerSwipeZone.trailing, PlayerGestureRules.swipeZone(400f, 800f))
    assertNull(PlayerGestureRules.swipeZone(10f, 0f))
    assertNull(PlayerGestureRules.swipeZone(Float.NaN, 800f))
    assertTrue(PlayerGestureRules.isVerticalSwipe(dx = 10f, dy = -40f))
    assertFalse(PlayerGestureRules.isVerticalSwipe(dx = 40f, dy = 10f))
  }

  @Test
  fun `swipe rules match the swift gesture plane`() {
    assertEquals(12f, PlayerGestureRules.swipeSlopDp)
    assertEquals(44f, PlayerGestureRules.edgeGuardDp)
  }

  @Test
  fun `swipes never start at the top or bottom edge`() {
    assertFalse(PlayerGestureRules.clearOfEdges(y = 44f, height = 400f, guard = 44f))
    assertFalse(PlayerGestureRules.clearOfEdges(y = 10f, height = 400f, guard = 44f))
    assertFalse(PlayerGestureRules.clearOfEdges(y = 356f, height = 400f, guard = 44f))
    assertFalse(PlayerGestureRules.clearOfEdges(y = 390f, height = 400f, guard = 44f))
    assertTrue(PlayerGestureRules.clearOfEdges(y = 45f, height = 400f, guard = 44f))
    assertTrue(PlayerGestureRules.clearOfEdges(y = 200f, height = 400f, guard = 44f))
    assertFalse(PlayerGestureRules.clearOfEdges(y = Float.NaN, height = 400f, guard = 44f))
    assertFalse(PlayerGestureRules.clearOfEdges(y = 50f, height = 60f, guard = 44f))
  }

  @Test
  fun `a drag decides once it passes the swipe slop`() {
    assertNull(PlayerGestureRules.swipeDecision(dx = 3f, dy = -11f, slop = 12f))
    assertEquals(true, PlayerGestureRules.swipeDecision(dx = 4f, dy = -13f, slop = 12f))
    assertEquals(true, PlayerGestureRules.swipeDecision(dx = 0f, dy = 20f, slop = 12f))
    assertEquals(false, PlayerGestureRules.swipeDecision(dx = 13f, dy = 5f, slop = 12f))
    // a diagonal is not a swipe: it needs more vertical than horizontal travel.
    assertEquals(false, PlayerGestureRules.swipeDecision(dx = 10f, dy = 10f, slop = 12f))
  }

  @Test
  fun `swipe travel is the share of the height since the press, up positive`() {
    assertEquals(0.25f, PlayerGestureRules.swipeTravel(startY = 300f, y = 200f, height = 400f))
    assertEquals(-0.5f, PlayerGestureRules.swipeTravel(startY = 100f, y = 300f, height = 400f))
    assertEquals(0f, PlayerGestureRules.swipeTravel(startY = 100f, y = 300f, height = 0f))
  }

  @Test
  fun `a swipe clears a waiting tap`() {
    val taps = PlayerTapSequence()
    assertEquals(PlayerTapSequence.Result.Pending, taps.tap(1_000, 40f))
    taps.swipeBegan()
    assertEquals(PlayerTapSequence.Result.Pending, taps.tap(1_100, 40f))
  }

  @Test
  fun `the level pill picks its icon from the kind and level`() {
    assertEquals(PlayerIcon.brightness, PlayerAdjustLevel(PlayerAdjustKind.brightness, 0f).icon)
    assertEquals(PlayerIcon.volumeMuted, PlayerAdjustLevel(PlayerAdjustKind.volume, 0f).icon)
    assertEquals(PlayerIcon.volumeLow, PlayerAdjustLevel(PlayerAdjustKind.volume, 0.49f).icon)
    assertEquals(PlayerIcon.volume, PlayerAdjustLevel(PlayerAdjustKind.volume, 0.5f).icon)
    assertEquals(PlayerAdjustKind.brightness, PlayerAdjustKind.of(PlayerSwipeZone.leading))
    assertEquals(PlayerAdjustKind.volume, PlayerAdjustKind.of(PlayerSwipeZone.trailing))
  }

  @Test
  fun `double taps on the outer thirds seek and the middle toggles`() {
    // the layer reports x and width; the model maps them with the shared zones.
    assertEquals(PlayerTimelineMath.TapZone.backward, PlayerTimelineMath.doubleTapZone(100.0, 852.0))
    assertEquals(PlayerTimelineMath.TapZone.center, PlayerTimelineMath.doubleTapZone(426.0, 852.0))
    assertEquals(PlayerTimelineMath.TapZone.forward, PlayerTimelineMath.doubleTapZone(800.0, 852.0))
  }
}

class PlayerMenuAndDrawerTest {
  private val window = IntSize(2000, 900)

  @Test
  fun `speed menu centers over its button and sits above it`() {
    val anchor = IntRect(left = 1700, top = 700, right = 1796, bottom = 796)
    val menu = IntSize(288, 300)
    assertEquals(IntOffset(1604, 392), PlayerSpeedMenuMetrics.position(anchor, window, menu, gapPx = 8, marginPx = 16))
  }

  @Test
  fun `speed menu stays inside the window`() {
    // near the trailing edge: pinned to the margin.
    val edge = IntRect(left = 1900, top = 700, right = 1996, bottom = 796)
    assertEquals(2000 - 16 - 288, PlayerSpeedMenuMetrics.position(edge, window, IntSize(288, 300), 8, 16).x)
    // no room above: below the button.
    val high = IntRect(left = 900, top = 100, right = 996, bottom = 196)
    assertEquals(204, PlayerSpeedMenuMetrics.position(high, window, IntSize(288, 300), 8, 16).y)
    // no room either way: pinned inside the bottom margin.
    val tall = IntSize(288, 860)
    assertEquals(900 - 16 - 860, PlayerSpeedMenuMetrics.position(high, window, tall, 8, 16).y)
  }

  @Test
  fun `a drawer swipe closes past 28 percent or on a fling`() {
    assertFalse(PlayerDrawerMetrics.shouldDismiss(drag = 80f, width = 320f, velocity = 100f))
    assertTrue(PlayerDrawerMetrics.shouldDismiss(drag = 100f, width = 320f, velocity = 0f))
    assertTrue(PlayerDrawerMetrics.shouldDismiss(drag = 10f, width = 320f, velocity = 700f))
  }

  @Test
  fun `the drawer's trailing corners follow the display corner`() {
    // a 47dp display corner with the drawer 8dp in: concentric at 39dp.
    assertEquals(39f, PlayerDrawerMetrics.trailingRadius(displayRadius = 47.3f, inset = 8f))
    // a cutout pushes the drawer far in: back to the plain 22dp.
    assertEquals(22f, PlayerDrawerMetrics.trailingRadius(displayRadius = 47f, inset = 40f))
    // no rounded corner reported (before android 12, or a window off the corner).
    assertEquals(22f, PlayerDrawerMetrics.trailingRadius(displayRadius = 0f, inset = 8f))
  }

  @Test
  fun `chapter frames take a quarter of the drawer within bounds`() {
    assertEquals(56.0, PlayerDrawerSizes.compact.chapterWidth(180.0))
    assertEquals(77.0, PlayerDrawerSizes.compact.chapterWidth(308.0))
    assertEquals(96.0, PlayerDrawerSizes.compact.chapterWidth(420.0))
  }

  @Test
  fun `timing repeats speed up after a second and a half`() {
    assertFalse(PlayerSyncRepeat.large(1_500))
    assertTrue(PlayerSyncRepeat.large(1_501))
    assertEquals(80, PlayerSyncRepeat.interval(large = false))
    assertEquals(250, PlayerSyncRepeat.interval(large = true))
  }
}

class PlayerPresentationLogicTest {
  @Test
  fun `countdown drains while running and holds while paused`() {
    val start = Instant.ofEpochSecond(1_000)
    val running = PlayerCountdownState(total = 10.0, remaining = 8.0, anchor = start, running = true)
    assertEquals(6.0, running.remaining(start.plusSeconds(2)))
    assertEquals(0.6, running.fraction(start.plusSeconds(2)), 1e-9)
    assertEquals(6, running.seconds(start.plusSeconds(2)))
    assertEquals(7, running.seconds(start.plusMillis(1_500)))
    assertEquals(0, running.seconds(start.plusSeconds(20)))
    assertEquals(0.0, running.fraction(start.plusSeconds(20)))
    val paused = running.copy(running = false)
    assertEquals(8.0, paused.remaining(start.plusSeconds(5)))
    assertEquals(0.0, running.copy(total = 0.0).fraction(start))
  }

  @Test
  fun `segment ranges clamp to the runtime and drop empty ones`() {
    val segments = listOf(
      SkipSegment(SkipSegment.Kind.intro, 30.0, 90.0, SkipSegment.Source.jellyfin),
      SkipSegment(SkipSegment.Kind.credits, 580.0, 700.0, SkipSegment.Source.jellyfin),
      SkipSegment(SkipSegment.Kind.recap, 50.0, 50.0, SkipSegment.Source.jellyfin),
    )
    assertEquals(listOf(0.05..0.15, (580.0 / 600)..1.0), PlayerTimelineMetrics.segmentRanges(segments, 600.0))
    assertTrue(PlayerTimelineMetrics.segmentRanges(segments, 0.0).isEmpty())
  }

  @Test
  fun `loading breath runs between its bounds`() {
    assertEquals(0.95f, PlayerLoadingMotion.breathAlpha(0f, reduceMotion = false), 1e-6f)
    assertEquals(0.72f, PlayerLoadingMotion.breathAlpha(0.5f, reduceMotion = false), 1e-6f)
    assertEquals(1.015f, PlayerLoadingMotion.breathScale(0f, reduceMotion = false), 1e-6f)
    assertEquals(0.985f, PlayerLoadingMotion.breathScale(0.5f, reduceMotion = false), 1e-6f)
    // reduce motion: opacity only.
    assertEquals(0.8f, PlayerLoadingMotion.breathAlpha(0.5f, reduceMotion = true), 1e-6f)
    assertEquals(1f, PlayerLoadingMotion.breathScale(0.5f, reduceMotion = true))
    assertEquals(2880, PlayerLoadingMotion.breathMillis)
  }

  @Test
  fun `framing cycles fit, fill and stretch`() {
    assertEquals(PlayerFraming.fill, PlayerFraming.fit.next)
    assertEquals(PlayerFraming.stretch, PlayerFraming.fill.next)
    assertEquals(PlayerFraming.fit, PlayerFraming.stretch.next)
  }

  @Test
  fun `the icons the shared set lacks draw from path data`() {
    for (icon in PlayerIcon.entries) {
      assertTrue(icon.lucide != null || icon.paths.isNotEmpty(), "${icon.name} has no drawing")
    }
    assertTrue(PlayerIcon.play.filled)
    assertEquals(1.75f, PlayerIcon.seekBack.strokeWidth)
  }
}

class PlayerVideoGlassTest {
  @Test
  fun `the video copy is an eighth of the surface on each side`() {
    assertEquals(IntSize(374, 168), PlayerBackdrop.copySize(2992, 1344))
    // a tiny surface still copies one pixel.
    assertEquals(IntSize(1, 1), PlayerBackdrop.copySize(5, 3))
  }

  @Test
  fun `white keeps its contrast over each glass veil at any video brightness`() {
    // icons need 3:1; text needs 4.5:1, measured with its own alpha where it is dimmed.
    assertTrue(worstContrast(PlayerColors.controlGlass) >= 3.0)
    assertTrue(worstContrast(PlayerColors.statusGlass) >= 4.5)
    assertTrue(worstContrast(PlayerColors.menuGlass) >= 4.5)
    assertTrue(worstContrast(PlayerColors.drawerGlass, textAlpha = PlayerColors.drawerDetail.alpha) >= 4.5)
    // the on veil stays visibly lighter than the off veil over black video.
    assertTrue(veiledOver(PlayerColors.controlActiveGlass, 0f) - veiledOver(PlayerColors.controlGlass, 0f) > 0.1f)
  }

  @Test
  fun `a veil stays thin over dark video and darkens over bright video`() {
    val veil = PlayerColors.controlGlass
    assertEquals(veil.minAlpha, veil.alpha(0.1f))
    assertTrue(veil.liftAlpha(0.1f) > 0f)
    assertEquals(0f, veil.liftAlpha(0.9f))
    assertTrue(veil.alpha(0.9f) > veil.alpha(0.6f))
    assertTrue(veil.alpha(1f) <= veil.maxAlpha)
    // a fixed veil ignores the picture.
    val fixed = VideoVeil.fixed(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.4f))
    assertEquals(0.4f, fixed.alpha(0f), 0.001f)
    assertEquals(0.4f, fixed.alpha(1f), 0.001f)
  }

  @Test
  fun `luma reads an argb pixel`() {
    assertEquals(0f, luma(0xFF000000.toInt()), 0.001f)
    assertEquals(1f, luma(0xFFFFFFFF.toInt()), 0.001f)
  }

  /** The lowest WCAG contrast of white text at [textAlpha] over [veil] on grey frames from black to white. */
  private fun worstContrast(veil: VideoVeil, textAlpha: Float = 1f): Double =
    (0..100).minOf { step ->
      val background = veiledOver(veil, step / 100f)
      val text = background + (1f - background) * textAlpha
      (luminance(text) + 0.05) / (luminance(background) + 0.05)
    }

  /** The grey sRGB channel of [veil] drawn over a grey frame of [frame] (0 to 1); the veils are near neutral. */
  private fun veiledOver(veil: VideoVeil, frame: Float): Float {
    val alpha = veil.alpha(frame)
    val lift = veil.liftAlpha(frame)
    val veiled = frame * (1f - alpha) + veil.color.red * alpha
    return veiled * (1f - lift) + lift
  }

  private fun luminance(channel: Float): Double {
    val c = channel.toDouble()
    return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
  }

  @Test
  fun `the scrim's darkness follows its gradient`() {
    assertEquals(0.49f, PlayerColors.scrimAlpha(-1f), 1e-4f)
    assertEquals(0.22f, PlayerColors.scrimAlpha(0.4f), 1e-4f)
    assertEquals(0.39f, PlayerColors.scrimAlpha(0.67f), 1e-4f)
    assertEquals(0.88f, PlayerColors.scrimAlpha(1f), 1e-4f)
  }
}
