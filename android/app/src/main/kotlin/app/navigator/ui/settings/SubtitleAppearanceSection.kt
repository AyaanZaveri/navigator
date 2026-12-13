package app.navigator.ui.settings

import android.content.res.Resources
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.SubtitleColor
import app.navigator.core.SubtitleOutline
import app.navigator.core.SubtitleSize
import app.navigator.platform.HapticsService
import app.navigator.ui.components.groupedSection
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.TypeRole

/** The subtitle look Settings shows, collected from `AppSettings`. */
internal data class SubtitleAppearanceValues(
  val size: SubtitleSize,
  val color: SubtitleColor,
  val outline: SubtitleOutline,
) {
  val isDefault: Boolean
    get() = size == SubtitleSize.standard && color == SubtitleColor.white && outline == SubtitleOutline.thin
}

/** The `AppSettings` setters the section calls. */
internal data class SubtitleAppearanceActions(
  val setSize: (SubtitleSize) -> Unit,
  val setColor: (SubtitleColor) -> Unit,
  val setOutline: (SubtitleOutline) -> Unit,
  val reset: () -> Unit,
)

/**
 * Text size, color and outline for text subtitles, with a live preview,
 * ported from `SubtitleAppearanceSection.swift`. Saved on this device.
 */
internal fun LazyListScope.subtitleAppearanceSection(
  resources: Resources,
  menu: SettingsMenuState,
  haptics: HapticsService,
  values: SubtitleAppearanceValues,
  actions: SubtitleAppearanceActions,
) {
  groupedSection(
    key = "subtitle-appearance",
    header = resources.getString(R.string.settings_subtitle_appearance_header),
    footer = resources.getString(R.string.settings_subtitle_appearance_footer),
  ) {
    row(key = "preview") { SubtitlePreview(values, Modifier.weight(1f)) }
    pickerRow(
      key = "subtitle-size",
      label = resources.getString(R.string.settings_subtitle_size),
      options = SubtitleSize.entries,
      selected = values.size,
      optionLabel = { resources.getString(it.labelRes()) },
      menu = menu,
      onSelect = {
        haptics.play(HapticFeedback.selection)
        actions.setSize(it)
      },
    )
    pickerRow(
      key = "subtitle-color",
      label = resources.getString(R.string.settings_subtitle_color),
      options = SubtitleColor.entries,
      selected = values.color,
      optionLabel = { resources.getString(it.labelRes()) },
      menu = menu,
      onSelect = {
        haptics.play(HapticFeedback.selection)
        actions.setColor(it)
      },
    )
    pickerRow(
      key = "subtitle-outline",
      label = resources.getString(R.string.settings_subtitle_outline),
      options = SubtitleOutline.entries,
      selected = values.outline,
      optionLabel = { resources.getString(it.labelRes()) },
      menu = menu,
      onSelect = {
        haptics.play(HapticFeedback.selection)
        actions.setOutline(it)
      },
    )
    buttonRow(
      key = "subtitle-reset",
      label = resources.getString(R.string.settings_subtitle_reset),
      enabled = !values.isDefault,
      centered = false,
      onClick = {
        haptics.play(HapticFeedback.selection)
        actions.reset()
      },
    )
  }
}

/**
 * Two lines over a bright sky, drawn the way the player draws text
 * subtitles, so the preview shows what each outline does. The Swift app
 * uses a photograph here; Android draws the scene so it needs no bundled
 * image.
 */
@Composable
private fun SubtitlePreview(values: SubtitleAppearanceValues, modifier: Modifier = Modifier) {
  val description = stringResource(
    R.string.settings_subtitle_preview_description,
    stringResource(values.size.labelRes()),
    stringResource(values.color.labelRes()),
    stringResource(values.outline.labelRes()).lowercase(),
  )
  // 16:9 like a video frame.
  BoxWithConstraints(
    modifier
      .fillMaxWidth()
      .aspectRatio(16f / 9f)
      // close to concentric with the 12dp row card around its 12dp inset.
      .clip(RoundedCornerShape(Radius.small))
      .clearAndSetSemantics { contentDescription = description },
  ) {
    PreviewScene(Modifier.fillMaxSize())
    val scale by animateFloatAsState(values.size.scale.toFloat(), Motion.easeOut(150), label = "subtitle size")
    Box(
      Modifier
        .fillMaxSize()
        // the web's default position: 10% up from the bottom.
        .padding(start = 16.dp, end = 16.dp, bottom = maxHeight * 0.1f),
      contentAlignment = Alignment.BottomCenter,
    ) {
      SubtitleText(
        text = stringResource(R.string.settings_subtitle_preview_text),
        fontSizeSp = PreviewFontSize * scale,
        color = values.color,
        outline = values.outline,
      )
    }
  }
}

/**
 * Subtitle text with a black outline under the fill, as the player's
 * subtitle view draws it. The stroke straddles the glyph edge, so it is
 * drawn twice as wide to show the full outline width outside the letters.
 */
@Composable
internal fun SubtitleText(text: String, fontSizeSp: Float, color: SubtitleColor, outline: SubtitleOutline, modifier: Modifier = Modifier) {
  val base = TypeRole.body.face(NavigatorFace.semibold).style.copy(
    fontSize = fontSizeSp.sp,
    lineHeight = (fontSizeSp * 1.25f).sp,
    textAlign = TextAlign.Center,
  )
  val strokePx = with(LocalDensity.current) { (outline.strokeWidth * 2).dp.toPx() }
  Box(modifier, contentAlignment = Alignment.Center) {
    if (outline != SubtitleOutline.none) {
      Text(text, style = base.copy(color = Color.Black, drawStyle = Stroke(width = strokePx, join = StrokeJoin.Round)))
    }
    Text(
      text,
      style = base.copy(
        color = Color(0xFF000000 or color.rgb.toLong()),
        // none also drops the soft shadow, as on the web.
        shadow = if (outline == SubtitleOutline.none) null else Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 1f), blurRadius = 4f),
      ),
    )
  }
}

private const val PreviewFontSize = 20f

/** A bright evening sky over two mountain ridges: light enough to test every outline. */
@Composable
private fun PreviewScene(modifier: Modifier) {
  Canvas(modifier) {
    drawRect(Brush.verticalGradient(listOf(Color(0xFF8EC5E8), Color(0xFFF3D9B1), Color(0xFFF6B98A))))
    val far = Path().apply {
      moveTo(0f, size.height * 0.62f)
      lineTo(size.width * 0.18f, size.height * 0.48f)
      lineTo(size.width * 0.34f, size.height * 0.58f)
      lineTo(size.width * 0.55f, size.height * 0.42f)
      lineTo(size.width * 0.78f, size.height * 0.56f)
      lineTo(size.width, size.height * 0.46f)
      lineTo(size.width, size.height)
      lineTo(0f, size.height)
      close()
    }
    drawPath(far, Color(0xFF6E7F99))
    val near = Path().apply {
      moveTo(0f, size.height * 0.8f)
      lineTo(size.width * 0.25f, size.height * 0.66f)
      lineTo(size.width * 0.5f, size.height * 0.78f)
      lineTo(size.width * 0.72f, size.height * 0.64f)
      lineTo(size.width, size.height * 0.76f)
      lineTo(size.width, size.height)
      lineTo(0f, size.height)
      close()
    }
    drawPath(near, Color(0xFF2E3747))
  }
}

@Preview(widthDp = 360)
@Composable
private fun SubtitlePreviewPreview() {
  NavigatorTheme(darkTheme = false) {
    SubtitlePreview(SubtitleAppearanceValues(SubtitleSize.large, SubtitleColor.yellow, SubtitleOutline.strong))
  }
}
