package app.navigator.ui.components

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.TypeRole

/**
 * Where a tab root (Home, Library, Downloads) puts its header: one 48dp row
 * [top] under the status bar, with the large title at the gutter and the
 * account pill at the trailing end. Home has no title, so it puts its pill
 * on the same row, and the pill stays still when the tab changes.
 */
object TabRootHeader {
  /**
   * The row's gap under the status bar: the 6dp title pages leave above
   * Back and the pill, so the pill does not jump when a title opens. At 16dp
   * it sat low, 10dp under where every title page puts it.
   */
  val top: Dp = 6.dp
}

/**
 * Centers a tab root's large title on the header row's 48dp line. With large
 * text the title grows downward, so the buttons beside it keep their place.
 */
fun Modifier.tabRootTitleLine(): Modifier = heightIn(min = ControlMetrics.minHeight).wrapContentHeight(Alignment.CenterVertically)

// parity: platform.page-headers
/**
 * A tab root's title in its pinned header row, ported from
 * `TabRootTitle.swift`: large at rest, the navigation title's size once the
 * content has [collapsed] (scrolled away from the top). It shrinks where it
 * stands, at the leading edge: the two sizes cross-fade while each scales
 * toward the other, so it reads as one word getting smaller. With reduced
 * motion the sizes only cross-fade.
 */
@Composable
fun TabRootTitle(title: String, collapsed: Boolean, modifier: Modifier = Modifier) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val inline by animateFloatAsState(if (collapsed) 1f else 0f, Motion.easeOut(200), label = "tab root title")
  // the scale pivots on the leading edge, which is the right side in a right-to-left layout.
  val leading = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else 0f
  val color = NavigatorTheme.palette.foreground
  Box(
    modifier
      .tabRootTitleLine()
      // one heading, whichever size shows.
      .semantics(mergeDescendants = true) { heading() },
    contentAlignment = Alignment.CenterStart,
  ) {
    Text(
      title,
      Modifier
        .then(if (collapsed) Modifier.clearAndSetSemantics {} else Modifier)
        .graphicsLayer {
          alpha = 1f - inline
          if (!reduceMotion) {
            val scale = 1f + (InlineScale - 1f) * inline
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(leading, 0.5f)
            renderEffect = fadeBlur(inline, this)
          }
        },
      style = TypeRole.largeTitle.style,
      color = color,
      maxLines = 1,
    )
    Text(
      title,
      Modifier
        .then(if (collapsed) Modifier else Modifier.clearAndSetSemantics {})
        .graphicsLayer {
          alpha = inline
          if (!reduceMotion) {
            val scale = 1f / InlineScale + (1f - 1f / InlineScale) * inline
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(leading, 0.5f)
            renderEffect = fadeBlur(1f - inline, this)
          }
        },
      style = TypeRole.navigationTitle.style,
      color = color,
      maxLines = 1,
    )
  }
}

/** The inline title's size over the large title's, so each size scales to the other's. */
private val InlineScale = TypeRole.navigationTitle.size / TypeRole.largeTitle.size

/**
 * A little blur on the size going away hides the moment both words show,
 * as on iOS. None at rest, so a still title costs no extra layer.
 */
private fun fadeBlur(away: Float, density: androidx.compose.ui.unit.Density) =
  if (away <= 0f || away >= 1f || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
    null
  } else {
    with(density) { (2.dp.toPx() * away).let { BlurEffect(it, it) } }
  }
