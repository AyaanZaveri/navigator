package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.NavigatorTheme

/**
 * The surface behind a floating page header (title, stream and download
 * pages, and the status bar on tab pages), ported from `HeaderSurface.swift`.
 *
 * - With a [target] on Android 12 and later, it is the Android form of the
 *   iOS scroll edge effect: the content under the header blurs at full
 *   strength behind the status bar and the controls, and the blur eases out
 *   over [fade]. A [color] veil keeps the controls legible over bright art.
 * - Without a target, or below Android 12, it is the solid path: a [color]
 *   fill that fades out over [fade].
 *
 * Mark the scroll content (not the header) with [blurTarget] for the same
 * target. Put the target before `verticalScroll`, so it records the
 * viewport, not the whole scrolled column.
 *
 * [progress] (0 to 1, usually from the scroll offset) fades the surface in.
 * It is read while drawing, so scrolling never recomposes the page. At 0 the
 * blur is not drawn at all, so a header over the top of the artwork costs no
 * GPU time. Once the surface is mostly shown, its upper part takes taps, so
 * taps meant for the header do not reach the content scrolled under it.
 */
@Composable
fun HeaderSurface(
  modifier: Modifier = Modifier,
  progress: () -> Float = { 1f },
  color: Color = NavigatorTheme.palette.background,
  fade: Dp = 24.dp,
  target: BlurTarget? = null,
) {
  val current by rememberUpdatedState(progress)
  val shown by remember { derivedStateOf { current() > 0.001f } }
  val blocking by remember { derivedStateOf { current() > 0.5f } }
  if (!shown) return
  val frosted = target != null && blurAvailable
  BoxWithConstraints(
    modifier
      .graphicsLayer { alpha = current().coerceIn(0f, 1f) }
      .clearAndSetSemantics { },
  ) {
    val height = maxHeight
    val fadeStart = if (height > fade) ((height - fade) / height) else 0f
    if (frosted) {
      val heightPx = with(LocalDensity.current) { height.toPx() }
      Box(
        Modifier
          .fillMaxSize()
          .progressiveHeaderMaterial(
            target!!,
            solidHeightPx = heightPx * fadeStart,
            heightPx = heightPx,
            background = color.copy(alpha = 1f),
          )
          .drawBehind { drawRect(headerVeil(color, fadeStart)) },
      )
    } else {
      Column(Modifier.fillMaxSize()) {
        Box(
          Modifier
            .fillMaxWidth()
            .weight(1f)
            .background(color),
        )
        // eased stops, so the fade has no visible start or end line.
        Box(
          Modifier
            .fillMaxWidth()
            .height(fade)
            .background(
              Brush.verticalGradient(
                0f to color,
                0.3f to color.copy(alpha = 0.86f),
                0.6f to color.copy(alpha = 0.48f),
                0.85f to color.copy(alpha = 0.14f),
                1f to color.copy(alpha = 0f),
              ),
            ),
        )
      }
    }
    if (blocking) {
      // swallow taps under the upper part; the fade never takes taps.
      Box(
        Modifier
          .fillMaxWidth()
          .height((height - fade).coerceAtLeast(0.dp))
          .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
      )
    }
  }
}

/**
 * The veil over the header blur: strong at the top where the status bar
 * icons sit, lighter where the controls sit, gone at the foot. The blur
 * alone left white icons unreadable over bright artwork.
 */
private fun headerVeil(color: Color, fadeStart: Float): Brush {
  val base = color.alpha
  fun at(alpha: Float) = color.copy(alpha = base * alpha)
  return Brush.verticalGradient(
    0f to at(0.78f),
    fadeStart to at(0.56f),
    (fadeStart + (1f - fadeStart) * 0.5f) to at(0.2f),
    1f to at(0f),
  )
}

@Preview
@Composable
private fun HeaderSurfacePreview() {
  NavigatorTheme(darkTheme = false) {
    Box(Modifier.size(width = 320.dp, height = 160.dp).background(NavigatorTheme.palette.muted)) {
      HeaderSurface(modifier = Modifier.width(320.dp).height(104.dp))
    }
  }
}
