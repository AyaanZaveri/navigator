package app.navigator.ui.player.components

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
  fun `double taps on the outer thirds seek and the middle toggles`() {
    // the layer reports x and width; the model maps them with the shared zones.
    assertEquals(PlayerTimelineMath.TapZone.backward, PlayerTimelineMath.doubleTapZone(100.0, 852.0))
    assertEquals(PlayerTimelineMath.TapZone.center, PlayerTimelineMath.doubleTapZone(426.0, 852.0))
    assertEquals(PlayerTimelineMath.TapZone.forward, PlayerTimelineMath.doubleTapZone(800.0, 852.0))
  }
}

class PlayerAutoHideTest {
  private val playing = PlayerTimelineMath.AutoHideInput(
    firstFrame = true, isPlaying = true, ended = false, failed = false,
    isBuffering = false, isScrubbing = false, hasOpenPanel = false, isSpeedBoost = false,
  )

  @Test
  fun `chrome hides after five seconds of playback`() {
    assertEquals(5_000L, PlayerChromeAutoHide.hideDelay(visible = true, input = playing, touchExploration = false))
  }

  @Test
  fun `chrome stays while hidden, paused, browsing or with talkback`() {
    assertNull(PlayerChromeAutoHide.hideDelay(visible = false, input = playing, touchExploration = false))
    assertNull(PlayerChromeAutoHide.hideDelay(visible = true, input = playing.copy(isPlaying = false), touchExploration = false))
    assertNull(PlayerChromeAutoHide.hideDelay(visible = true, input = playing.copy(hasOpenPanel = true), touchExploration = false))
    assertNull(PlayerChromeAutoHide.hideDelay(visible = true, input = playing.copy(isScrubbing = true), touchExploration = false))
    // wcag 2.2.1: with talkback on, nothing hides by itself.
    assertNull(PlayerChromeAutoHide.hideDelay(visible = true, input = playing, touchExploration = true))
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
  fun `chapter frames take a quarter of the drawer within bounds`() {
    assertEquals(56.0, PlayerDrawerMetrics.chapterThumbnailWidth(180.0))
    assertEquals(77.0, PlayerDrawerMetrics.chapterThumbnailWidth(308.0))
    assertEquals(96.0, PlayerDrawerMetrics.chapterThumbnailWidth(420.0))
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
