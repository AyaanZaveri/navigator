package app.navigator.core.player

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Ported from `PlayerLayoutTests` and the subtitle style half of
 * `PlayerSubtitleTests` in `PlayerPresentationTests.swift`.
 */
class PlayerLayoutMetricsTests {
  private fun metrics(
    width: Double,
    height: Double,
    top: Double = 0.0,
    bottom: Double = 0.0,
    left: Double = 0.0,
    right: Double = 0.0,
    scale: Double = 1.0,
    iPhone: Boolean = false,
    housing: SensorHousingSide? = null,
  ): PlayerLayoutMetrics = PlayerLayoutMetrics(
    width = width,
    height = height,
    insets = PlayerInsets(top = top, leading = left, bottom = bottom, trailing = right),
    fontScale = scale,
    iPhone = iPhone,
    sensorHousing = housing,
  )

  @Test
  fun `compact portrait phone`() {
    val portrait = metrics(393.0, 852.0, top = 59.0, bottom = 34.0)
    assertFalse(portrait.landscape)
    assertFalse(portrait.tablet)
    assertFalse(portrait.inlineSideTimes)
    assertEquals(16.0, portrait.gutter)
    // the title stays beside the utility circles, just above the bar.
    assertFalse(portrait.stackTitleAndTools)
    assertTrue(metrics(320.0, 568.0, top = 20.0).stackTitleAndTools)
    assertTrue(metrics(393.0, 852.0, top = 59.0, bottom = 34.0, scale = 1.5).stackTitleAndTools)
    assertEquals(46.0, portrait.bottomPadding)
    assertEquals(338.0, portrait.drawerWidth)
    val transport = portrait.seekButtonSize * 2 + portrait.playButtonSize + portrait.transportGap * 2
    assertTrue(transport <= 393 - portrait.horizontalInset * 2)
  }

  @Test
  fun `landscape phone`() {
    val landscape = metrics(852.0, 393.0, bottom = 21.0, left = 59.0, right = 59.0)
    assertTrue(landscape.landscape)
    assertTrue(landscape.inlineSideTimes)
    assertEquals(32.0, landscape.gutter)
    assertEquals(59.0, landscape.horizontalInset)
    assertFalse(landscape.stackTitleAndTools)
    assertTrue(landscape.seekButtonSize < landscape.playButtonSize)
    assertTrue(landscape.chromeButtonSize <= 36)
    assertEquals(29.0, landscape.bottomPadding)
    assertFalse(metrics(852.0, 393.0, bottom = 21.0, left = 59.0, right = 59.0, scale = 1.5).inlineSideTimes)
  }

  @Test
  fun `one sided cutout keeps the timeline centered`() {
    val cutout = metrics(1000.0, 449.0, bottom = 24.0, left = 67.0)
    assertEquals(67.0, cutout.horizontalInset)
    assertEquals(8.0, cutout.drawerTopInset)
    assertEquals(24.0, cutout.drawerBottomInset)
    assertEquals(8.0, cutout.drawerTrailingInset)
    assertEquals(24.0, cutout.drawerTrailingRadius)
    assertEquals(400.0, cutout.drawerWidth)
    assertEquals(32.0, cutout.bottomPadding)
    val reversed = metrics(1000.0, 449.0, bottom = 24.0, right = 67.0)
    assertEquals(cutout.horizontalInset, reversed.horizontalInset)
    assertEquals(67.0, reversed.drawerTrailingInset)
    assertEquals(cutout.drawerWidth, reversed.drawerWidth)
  }

  @Test
  fun `iPhone drawer follows the sensor housing and display corner`() {
    val islandLeft = metrics(852.0, 393.0, bottom = 21.0, left = 59.0, right = 59.0, iPhone = true, housing = SensorHousingSide.leading)
    assertEquals(8.0, islandLeft.drawerTopInset)
    assertEquals(8.0, islandLeft.drawerBottomInset)
    assertEquals(8.0, islandLeft.drawerTrailingInset)
    // the 55-point display corner minus the 8-point margin.
    assertEquals(47.0, islandLeft.drawerTrailingRadius)
    assertEquals(59.0, islandLeft.horizontalInset)
    // forced landscape puts the island on the leading side.
    assertEquals(8.0, metrics(852.0, 393.0, bottom = 21.0, left = 59.0, right = 59.0, iPhone = true).drawerTrailingInset)
    val islandRight = metrics(852.0, 393.0, bottom = 21.0, left = 59.0, right = 59.0, iPhone = true, housing = SensorHousingSide.trailing)
    assertEquals(59.0, islandRight.drawerTrailingInset)
    assertEquals(24.0, islandRight.drawerTrailingRadius)
    assertEquals(54.0, metrics(956.0, 440.0, bottom = 21.0, left = 62.0, right = 62.0, iPhone = true).drawerTrailingRadius)
    // 46% of the safe width between the sensor housing insets.
    assertEquals(338.0, islandLeft.drawerWidth)
    assertEquals(islandLeft.drawerWidth, islandRight.drawerWidth)
    assertEquals(383.0, metrics(956.0, 440.0, bottom = 21.0, left = 62.0, right = 62.0, iPhone = true).drawerWidth)
    val portrait = metrics(393.0, 852.0, top = 59.0, bottom = 34.0, iPhone = true)
    assertEquals(8.0, portrait.drawerTrailingInset)
    assertEquals(24.0, portrait.drawerTrailingRadius)
  }

  @Test
  fun tablet() {
    val tablet = metrics(1194.0, 834.0, top = 24.0, bottom = 20.0)
    assertTrue(tablet.tablet)
    assertEquals(40.0, tablet.gutter)
    assertEquals(26.0, tablet.titleFontSize)
    assertEquals(32.0, tablet.titleLineHeight)
    assertTrue(tablet.inlineSideTimes)
    assertEquals(32.0, tablet.bottomPadding)
    assertEquals(32.0, tablet.chromeBottomPadding)
    assertEquals(20.0, tablet.drawerBottomInset)
    assertEquals(460.0, tablet.drawerWidth)
    assertEquals(460.0, metrics(834.0, 1194.0, top = 24.0, bottom = 20.0).drawerWidth)
  }

  @Test
  fun `tablet chrome uses the phone top floors and a 40 point gutter`() {
    val tablet = metrics(1376.0, 1032.0, bottom = 20.0)
    assertEquals(20.0, tablet.topPadding)
    assertEquals(40.0, tablet.horizontalInset)
    assertEquals(32.0, tablet.chromeBottomPadding)
    // a portrait top inset is cleared by 6 points.
    assertEquals(38.0, metrics(834.0, 1194.0, top = 32.0, bottom = 20.0).topPadding)
  }

  @Test
  fun `landscape phone timeline sits on its margin`() {
    val landscape = metrics(852.0, 393.0, bottom = 21.0, left = 59.0, right = 59.0)
    assertTrue(landscape.inlineSideTimes)
    // the 44-point touch row sits on the bottom padding, as on expo android.
    assertEquals(29.0, landscape.chromeBottomPadding)
    // stacked times have no slack below them.
    val portrait = metrics(393.0, 852.0, top = 59.0, bottom = 34.0)
    assertEquals(portrait.bottomPadding, portrait.chromeBottomPadding)
  }

  @Test
  fun `tiny window still fits`() {
    val compact = metrics(280.0, 640.0)
    assertTrue(compact.seekButtonSize * 2 + compact.playButtonSize + compact.transportGap * 2 <= 280 - compact.horizontalInset * 2)
    assertEquals(260.0, compact.drawerWidth)
    assertEquals(230.0, metrics(280.0, 640.0, left = 30.0, right = 20.0).drawerWidth)
    assertEquals(24.0, compact.bottomPadding)
  }

  @Test
  fun `loading wordmark slot`() {
    val portrait = PlayerLayoutMetrics.loadingWordmarkSlot(393.0, 852.0)
    assertEquals(393 * 0.8, portrait.width)
    assertEquals(140.0, portrait.height)
    assertEquals(560.0, PlayerLayoutMetrics.loadingWordmarkSlot(2000.0, 1000.0).width)
  }

  @Test
  fun `style matches the web default`() {
    assertEquals(18.0, PlayerSubtitleStyle.fontSize(393.0))
    assertEquals(1194 * 0.021, PlayerSubtitleStyle.fontSize(1194.0))
    assertEquals(30.0, PlayerSubtitleStyle.fontSize(3000.0))
    assertEquals(51.0, PlayerSubtitleStyle.baseBottom(852.0, 34.0))
    assertEquals(50.0, PlayerSubtitleStyle.baseBottom(834.0, 20.0))
    assertEquals(46.0, PlayerSubtitleStyle.baseBottom(300.0, 34.0))
    assertEquals(8, PlayerSubtitleStyle.outlineOffsets.size)
    for (offset in PlayerSubtitleStyle.outlineOffsets) {
      assertTrue(abs(sqrt(offset.x * offset.x + offset.y * offset.y) - 0.75) < 0.0001)
    }
  }

  @Test
  fun `lift clears the visible chrome only`() {
    // before the chrome is measured, use the fixed estimate.
    assertEquals(158.0, PlayerSubtitleStyle.raisedBottom(emptyList(), 158.0))
    // the higher of the title top and the circle top, plus the gap.
    assertEquals(132.0, PlayerSubtitleStyle.raisedBottom(listOf(120.0, 112.0), 158.0))
    // an unlaid-out view reports zero and is ignored.
    assertEquals(108.0, PlayerSubtitleStyle.raisedBottom(listOf(0.0, 96.0), 158.0))
  }
}
