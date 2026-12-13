package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.NavigatorTheme

/**
 * The fill behind a floating page header (title and stream pages), ported
 * from `HeaderSurface.swift`. It is solid behind the status bar and the
 * controls, then fades out over [fade], so content scrolls softly under the
 * header instead of meeting a hard edge.
 *
 * Android has no system scroll edge effect, so this is always the solid
 * path. Mobile DESIGN.md asks for a static fill on Android detail pages: the
 * header never samples or blurs the scroll surface. Drive [progress] (0 to
 * 1) from the scroll offset; the collapsed header is a solid theme fill.
 *
 * The solid part takes taps once the header is mostly shown, so taps meant
 * for the header do not reach the buttons scrolled under it. The fade never
 * takes taps. Give it a height that covers the status bar, the controls and
 * [fade]: the solid part fills all but the last [fade].
 */
@Composable
fun HeaderSurface(
  progress: Float,
  modifier: Modifier = Modifier,
  color: Color = NavigatorTheme.palette.background,
  fade: Dp = 24.dp,
) {
  Column(
    modifier
      .graphicsLayer { alpha = progress.coerceIn(0f, 1f) }
      .clearAndSetSemantics { },
  ) {
    Box(
      Modifier
        .fillMaxWidth()
        .weight(1f)
        .background(color)
        .then(
          // swallow taps under the solid part once it is mostly shown.
          if (progress > 0.5f) Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } } else Modifier,
        ),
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

@Preview
@Composable
private fun HeaderSurfacePreview() {
  NavigatorTheme(darkTheme = false) {
    Box(Modifier.size(width = 320.dp, height = 160.dp).background(NavigatorTheme.palette.muted)) {
      HeaderSurface(progress = 1f, modifier = Modifier.width(320.dp).height(104.dp))
    }
  }
}
