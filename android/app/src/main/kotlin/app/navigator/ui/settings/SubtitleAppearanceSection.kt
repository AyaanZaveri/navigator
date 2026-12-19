package app.navigator.ui.settings

import android.content.res.Resources
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.SubtitleColor
import app.navigator.core.SubtitleOutline
import app.navigator.core.SubtitleSize
import app.navigator.platform.HapticsService
import app.navigator.ui.components.groupedSection
import app.navigator.ui.player.components.PlayerSubtitleText
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius

// parity: settings.subtitle-appearance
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
 * Two lines over the web and Swift preview's photograph (a bright sky over
 * mountains), drawn the way the player draws text subtitles, so the
 * preview shows what each outline does.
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
    Image(
      painterResource(R.drawable.subtitle_preview),
      contentDescription = null,
      modifier = Modifier.fillMaxSize(),
      contentScale = ContentScale.Crop,
    )
    val scale by animateFloatAsState(values.size.scale.toFloat(), Motion.easeOut(150), label = "subtitle size")
    Box(
      Modifier
        .fillMaxSize()
        // the web's default position: 10% up from the bottom.
        .padding(start = 16.dp, end = 16.dp, bottom = maxHeight * 0.1f),
      contentAlignment = Alignment.BottomCenter,
    ) {
      PlayerSubtitleText(
        text = stringResource(R.string.settings_subtitle_preview_text),
        fontSize = 20.dp * scale,
        color = values.color,
        outline = values.outline,
      )
    }
  }
}

@Preview(widthDp = 360)
@Composable
private fun SubtitlePreviewPreview() {
  NavigatorTheme(darkTheme = false) {
    SubtitlePreview(SubtitleAppearanceValues(SubtitleSize.large, SubtitleColor.yellow, SubtitleOutline.strong))
  }
}
