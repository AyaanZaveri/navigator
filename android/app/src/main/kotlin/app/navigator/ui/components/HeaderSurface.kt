package app.navigator.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOut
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme

/** How a frosted header ends at its foot, after the iOS scroll edge effect styles. */
enum class HeaderEdge {
  /**
   * iOS `.hard`, the title and stream pages: an even blur and dim over the
   * whole header (status bar, controls and the padding under them), then a
   * clean edge with a hairline.
   */
  hard,

  /** Live TV and Search let the light surface soften within the gap below their controls. */
  pinned,
}

// Light artwork keeps its outline under the bar. The time labels need more cover than the title.
internal enum class HeaderFrost(val radius: Dp, val controlsAlpha: Float) {
  dark(24.dp, 0.62f),
  light(8.dp, 0.78f),
  lightPinned(8.dp, 0.95f),
  ;

  companion object {
    fun of(isDark: Boolean, edge: HeaderEdge): HeaderFrost = when {
      isDark -> dark
      edge == HeaderEdge.pinned -> lightPinned
      else -> light
    }
  }
}

// parity: platform.page-headers
/**
 * The surface behind a floating page header (title, stream and download
 * pages, and the status bar on tab pages), ported from `HeaderSurface.swift`.
 *
 * - With a [target] on Android 12 and later, it is the Android form of the
 *   iOS scroll edge effect: the content under the header blurs under a
 *   [color] veil, ending as [edge] says.
 * - Without a target, or below Android 12, it is the solid path: a [color]
 *   fill that fades out over [fade], following [progress].
 *
 * Mark the scroll content (not the header) with [blurTarget] for the same
 * target, so the header samples the page under it and never itself.
 *
 * [progress] (0 to 1, from the scroll offset) is read while drawing, so
 * scrolling never recomposes the page. While it is 0 the blur is not drawn
 * at all, so a header over the top of the artwork costs no GPU time. Once
 * the surface is mostly shown, the part above [fade] takes taps, so taps
 * meant for the header do not reach the content scrolled under it.
 *
 * [overArtwork] is for a page whose artwork sits under the header at rest
 * (title and stream pages). There the hard edge waits for full progress,
 * then fades in over up to 200ms. Everywhere else it follows the scroll.
 */
@Composable
fun HeaderSurface(
  modifier: Modifier = Modifier,
  progress: () -> Float = { 1f },
  color: Color = NavigatorTheme.palette.background,
  fade: Dp = 24.dp,
  target: BlurTarget? = null,
  edge: HeaderEdge = HeaderEdge.hard,
  overArtwork: Boolean = false,
) {
  val current by rememberUpdatedState(progress)
  val frosted = target != null && blurAvailable
  val frost = HeaderFrost.of(NavigatorTheme.palette.isDark, edge)
  val hard = frosted && frost != HeaderFrost.lightPinned
  // over artwork the hard edge switches on whole, so it waits for full progress: the large title has
  // slid under the header and the compact one is coming in. earlier it showed an empty, blurred band
  // over the artwork. other pages have nothing under the header at rest, so there it follows the
  // scroll: a timed fade let a fast fling carry sharp rows under the title before the blur was whole.
  val timed = hard && overArtwork
  val started by remember { derivedStateOf { current() > 0.001f } }
  val shown by remember(timed) { derivedStateOf { if (timed) current() >= 0.999f else current() > 0.001f } }
  val blocking by remember { derivedStateOf { current() > 0.5f } }
  // ios animates its edge effect in and out over 0.2s once content reaches the header.
  val reveal = remember { Animatable(if (shown) 1f else 0f) }
  val startedAt = remember { longArrayOf(0L) }
  LaunchedEffect(started) { if (started) startedAt[0] = System.nanoTime() }
  LaunchedEffect(shown, timed) {
    // no slower than the scroll that brought it: in a fling the buttons and text are under it at once.
    val scrolled = ((System.nanoTime() - startedAt[0]) / 1_000_000).coerceIn(0L, 200L).toInt()
    when {
      !timed || (shown && scrolled < 48) -> reveal.snapTo(if (shown) 1f else 0f)
      else -> reveal.animateTo(if (shown) 1f else 0f, Motion.systemEaseOut(if (shown) scrolled else 200))
    }
  }
  if (!shown && !(timed && reveal.value > 0f)) return
  val separator = NavigatorTheme.palette.border
  BoxWithConstraints(
    modifier
      .graphicsLayer { alpha = if (timed) reveal.value else current().coerceIn(0f, 1f) }
      .clearAndSetSemantics { },
  ) {
    val height = maxHeight
    val fadeStart = if (height > fade) ((height - fade) / height) else 0f
    if (hard) {
      val veil = remember(color, frost) { headerVeil(color, frost, fadeStart = 1f) }
      Box(
        Modifier
          .fillMaxSize()
          .drawWithContent {
            drawContent()
            drawRect(veil)
            // ios draws a dividing line where the hard edge ends.
            val line = HairlineWidth.toPx()
            drawRect(separator, topLeft = Offset(0f, size.height - line), size = Size(size.width, line))
          }
          .headerMaterial(target, background = color.copy(alpha = 1f), radius = frost.radius),
      )
    } else if (frosted) {
      val veil = remember(color, frost, fadeStart) { headerVeil(color, frost, fadeStart) }
      val foot = remember(fadeStart) { headerFoot(fadeStart) }
      Box(
        Modifier
          .fillMaxSize()
          // the mask needs its own layer, so it fades the blur and the veil, not the page.
          .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
          .drawWithContent {
            drawContent()
            drawRect(veil)
            // an even blur that ends outright leaves a line; its foot fades into the page instead.
            drawRect(foot, blendMode = BlendMode.DstIn)
          }
          .headerMaterial(target, background = color.copy(alpha = 1f), radius = frost.radius),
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

/** Keep a light title translucent, then shield the bottom row before the mask starts. */
private fun headerVeil(color: Color, frost: HeaderFrost, fadeStart: Float): Brush {
  val top = color.copy(alpha = color.alpha * 0.74f)
  val controls = color.copy(alpha = color.alpha * frost.controlsAlpha)
  if (frost != HeaderFrost.lightPinned) return Brush.verticalGradient(0f to top, 1f to controls)
  return Brush.verticalGradient(
    0f to top,
    fadeStart * 0.55f to top,
    fadeStart * 0.84f to controls,
    1f to controls,
  )
}

/**
 * The header's opacity: whole over the status bar and the controls, then
 * eased out to none over the fade. Enough stops that the ease never bands.
 */
private fun headerFoot(fadeStart: Float): Brush {
  val steps = 8
  return Brush.verticalGradient(
    colorStops = Array(steps + 2) { i ->
      if (i == 0) {
        0f to Color.Black
      } else {
        val t = (i - 1) / steps.toFloat()
        (fadeStart + (1f - fadeStart) * t) to Color.Black.copy(alpha = 1f - EaseInOut.transform(t))
      }
    },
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
