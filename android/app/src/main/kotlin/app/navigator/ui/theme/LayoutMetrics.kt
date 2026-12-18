package app.navigator.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min

// parity: platform.large-screen
/**
 * Sizes derived from the current window, not the device, ported from
 * `LayoutMetrics.swift`. Read them with [rememberLayoutMetrics], so rotation
 * and split screen re-layout in the same pass as the window resize.
 *
 * Values follow the mobile app (`lib/hero-presentation.ts` `heroLayout`,
 * `components/media/media-section.tsx`, `lib/continue-watching.ts`). Never
 * read the device type or orientation here.
 */
@Immutable
data class LayoutMetrics(val size: DpSize) {
  val width: Dp get() = size.width
  val height: Dp get() = size.height

  /**
   * 16dp on phones, 24 on medium windows, and 40 or 48 on big tablets
   * ([wideGutter]), so content does not crowd the corner.
   */
  val gutter: Dp
    get() = wideGutter ?: when {
      width < 600.dp -> 16.dp
      else -> 24.dp
    }

  /** The shared margin of a big window, or null below 1000dp: 40dp from 1000dp and 48dp from 1280dp. */
  val wideGutter: Dp?
    get() = when {
      width >= 1280.dp -> 48.dp
      width >= 1000.dp -> 40.dp
      else -> null
    }

  val isLandscape: Boolean get() = width > height

  /** Rails, cards and detail columns switch to their roomy sizes at 720dp. */
  val isRoomy: Boolean get() = width >= 720.dp

  /** A roomy window that is also tall: a tablet in either orientation, not a phone turned sideways. */
  val isTablet: Boolean get() = width >= 720.dp && height >= 600.dp

  /** The hero puts its copy on the leading edge from 768dp, or from 720dp in landscape. */
  val isWide: Boolean get() = width >= 768.dp || (isLandscape && width >= 720.dp)

  /** Section heading role for the current width. */
  val sectionTitleRole: TypeRole get() = if (isRoomy) TypeRole.title else TypeRole.sectionTitle

  /**
   * Room under the last row of a page that scrolls under the bottom inset,
   * for pushed pages without the tab bar. Tab screens use
   * `LocalTabBarClearance` instead.
   */
  fun endClearance(bottomInset: Dp): Dp = max(bottomInset, 16.dp) + 8.dp

  // MARK: Hero

  /**
   * About 68% of the height in landscape and a cinematic share in portrait,
   * at most 740dp, so the first rail stays in view. Includes the top inset:
   * the hero runs under the status bar.
   */
  val heroHeight: Dp
    get() = if (isWide) {
      min(min(740.dp, height * 0.72f), max(384.dp, min(width * 0.66f, height * 0.68f)))
    } else {
      min(704.dp, max(480.dp, min(width * 1.34f, height * 0.8f)))
    }

  /** The width the hero copy (wordmark, facts, synopsis) may use. */
  val heroCopyWidth: Dp
    get() = if (isWide) min(460.dp, width * 0.5f) else max(0.dp, width - 32.dp)

  /** The reserved wordmark slot. It stays this size while the logo loads. */
  val logoSize: DpSize
    get() {
      val logoHeight = if (isWide) 136.dp else 112.dp
      val logoWidth = max(0.dp, min(heroCopyWidth * 0.92f, if (isWide) 440.dp else 380.dp))
      return DpSize(logoWidth, logoHeight)
    }

  /** Side padding of the hero copy: 32dp when wide (more on a big tablet), 16 when centered. */
  val heroPadding: Dp get() = if (isWide) wideGutter ?: 32.dp else 16.dp

  /** Space under the dot rail at the bottom of the hero. */
  val heroBottomGap: Dp get() = if (isWide) 20.dp else 16.dp

  /** Gap between the wordmark and the metadata line. */
  val heroIdentityGap: Dp get() = if (isWide) 16.dp else 12.dp

  val homeRailGutter: Dp
    get() = wideGutter ?: if (isRoomy) 24.dp else 16.dp

  // MARK: Rails

  val railSpacing: Dp get() = Spacing.m

  /** 2:3 poster width. Phones fit about 2.7 cards; roomy windows use 144. */
  val posterWidth: Dp
    get() {
      if (isRoomy) return 144.dp
      val fit = ((width.value - 32f - 2.35f * Spacing.m.value) / 2.7f).toInt().toFloat()
      return min(152.dp, max(116.dp, fit.dp))
    }

  /**
   * Continue Watching card width. Roomy windows fit about two full cards and
   * part of a third, at most 360dp.
   */
  val continueWidth: Dp
    get() {
      if (isRoomy) {
        val fit = ((width - homeRailGutter - railSpacing * 2).value / 2.4f).toInt().toFloat()
        return min(360.dp, fit.dp)
      }
      val preferred = min(264.dp, max(216.dp, (width.value * 0.64f).let { kotlin.math.round(it) }.dp))
      return max(1.dp, min(preferred, width - 32.dp))
    }

  /** Grouped lists and detail text keep this column on wide windows. */
  val readableWidth: Dp get() = 680.dp
}

/** Metrics for the current window. Recomputed when the window resizes. */
@Composable
fun rememberLayoutMetrics(): LayoutMetrics {
  val windowSize = LocalWindowInfo.current.containerSize
  val density = LocalDensity.current
  return remember(windowSize, density) {
    with(density) { LayoutMetrics(DpSize(windowSize.width.toDp(), windowSize.height.toDp())) }
  }
}
