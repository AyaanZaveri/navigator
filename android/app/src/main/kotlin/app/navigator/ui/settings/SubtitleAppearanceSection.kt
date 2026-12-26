package app.navigator.ui.settings

import android.content.res.Resources
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import kotlin.math.roundToInt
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
import app.navigator.core.SecondarySubtitleOpacity
import app.navigator.core.SecondarySubtitlePlacement
import app.navigator.core.SubtitleBackground
import app.navigator.core.SubtitleColor
import app.navigator.core.SubtitleOutline
import app.navigator.core.SubtitleSize
import app.navigator.platform.HapticsService
import app.navigator.ui.components.Segment
import app.navigator.ui.components.SegmentedControl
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
  val background: SubtitleBackground = SubtitleBackground.none,
  val secondaryPlacement: SecondarySubtitlePlacement = SecondarySubtitlePlacement.top,
  val secondarySize: SubtitleSize = SubtitleSize.small,
  val secondaryOpacity: Int = SecondarySubtitleOpacity.default,
) {
  val isDefault: Boolean
    get() = size == SubtitleSize.standard && color == SubtitleColor.white && outline == SubtitleOutline.thin &&
      background == SubtitleBackground.none &&
      secondaryPlacement == SecondarySubtitlePlacement.top && secondarySize == SubtitleSize.small &&
      secondaryOpacity == SecondarySubtitleOpacity.default
}

/** The `AppSettings` setters the section calls. */
internal data class SubtitleAppearanceActions(
  val setSize: (SubtitleSize) -> Unit,
  val setColor: (SubtitleColor) -> Unit,
  val setOutline: (SubtitleOutline) -> Unit,
  val setBackground: (SubtitleBackground) -> Unit,
  val setSecondaryPlacement: (SecondarySubtitlePlacement) -> Unit,
  val setSecondarySize: (SubtitleSize) -> Unit,
  val setSecondaryOpacity: (Int) -> Unit,
  val reset: () -> Unit,
)

/**
 * Text size, color, outline and background for text subtitles, with a live preview,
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
    pickerRow(
      key = "subtitle-background",
      label = resources.getString(R.string.settings_subtitle_background),
      options = SubtitleBackground.entries,
      selected = values.background,
      optionLabel = { resources.getString(it.labelRes()) },
      menu = menu,
      onSelect = {
        haptics.play(HapticFeedback.selection)
        actions.setBackground(it)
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
  secondarySubtitlesSection(resources, menu, haptics, values, actions)
}

/**
 * The second subtitle track's placement, size and opacity. The player's
 * Audio & subtitles drawer picks the track; color, outline and
 * background follow the main subtitles.
 */
private fun LazyListScope.secondarySubtitlesSection(
  resources: Resources,
  menu: SettingsMenuState,
  haptics: HapticsService,
  values: SubtitleAppearanceValues,
  actions: SubtitleAppearanceActions,
) {
  groupedSection(
    key = "subtitle-secondary",
    header = resources.getString(R.string.settings_second_subtitles_header),
    footer = resources.getString(R.string.settings_second_subtitles_footer),
  ) {
    val placementLabel = resources.getString(R.string.settings_second_subtitles_placement)
    row(key = "secondary-placement") {
      Text(placementLabel, Modifier.weight(1f))
      SegmentedControl(
        segments = SecondarySubtitlePlacement.entries.map {
          val label = resources.getString(it.labelRes())
          Segment(id = it, label = label, spoken = label, tag = "secondary-placement-${it.rawValue}")
        },
        selected = values.secondaryPlacement,
        onSelect = actions.setSecondaryPlacement,
        accessibilityLabel = placementLabel,
        modifier = Modifier.width(220.dp),
      )
    }
    pickerRow(
      key = "secondary-size",
      label = resources.getString(R.string.settings_second_subtitles_size),
      options = SubtitleSize.entries,
      selected = values.secondarySize,
      optionLabel = { resources.getString(it.labelRes()) },
      menu = menu,
      onSelect = {
        haptics.play(HapticFeedback.selection)
        actions.setSecondarySize(it)
      },
    )
    row(key = "secondary-opacity") {
      SecondaryOpacityRow(
        label = resources.getString(R.string.settings_second_subtitles_opacity),
        percent = values.secondaryOpacity,
        onChange = {
          // the slider reports every step it crosses; tick only when the value changes.
          if (it != values.secondaryOpacity) haptics.play(HapticFeedback.selection)
          actions.setSecondaryOpacity(it)
        },
      )
    }
  }
}

@Composable
private fun RowScope.SecondaryOpacityRow(label: String, percent: Int, onChange: (Int) -> Unit) {
  val palette = NavigatorTheme.palette
  val value = stringResource(R.string.settings_second_subtitles_opacity_value, percent)
  Text(label)
  Slider(
    value = percent.toFloat(),
    onValueChange = { onChange(SecondarySubtitleOpacity.clamp(it.roundToInt())) },
    valueRange = SecondarySubtitleOpacity.min.toFloat()..SecondarySubtitleOpacity.max.toFloat(),
    // 30 through 100 in tens: six stops between the ends.
    steps = (SecondarySubtitleOpacity.max - SecondarySubtitleOpacity.min) / SecondarySubtitleOpacity.step - 1,
    colors = SliderDefaults.colors(
      thumbColor = palette.primary,
      activeTrackColor = palette.primary,
      inactiveTrackColor = palette.muted,
      activeTickColor = Color.Transparent,
      inactiveTickColor = Color.Transparent,
    ),
    modifier = Modifier
      .weight(1f)
      .semantics { stateDescription = value },
  )
  Text(value, color = palette.mutedForeground, modifier = Modifier.widthIn(min = 44.dp), textAlign = TextAlign.End)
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
    stringResource(values.background.labelRes()).lowercase(),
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
    val scale by animateFloatAsState(values.size.scale.toFloat(), Motion.systemEaseOut(150), label = "subtitle size")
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
        background = values.background,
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
