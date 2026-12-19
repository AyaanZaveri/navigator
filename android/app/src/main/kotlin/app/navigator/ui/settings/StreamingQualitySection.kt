package app.navigator.ui.settings

import android.content.res.Resources
import androidx.compose.foundation.lazy.LazyListScope
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.PlaybackPreferences
import app.navigator.core.StreamingQuality
import app.navigator.platform.HapticsService
import app.navigator.ui.components.groupedSection

// parity: settings.streaming-quality
/**
 * The maximum streaming bitrate, ported from `StreamingQualitySection.swift`.
 * Original keeps direct play; a cap asks the server to convert when needed.
 */
internal fun LazyListScope.streamingQualitySection(
  resources: Resources,
  menu: SettingsMenuState,
  haptics: HapticsService,
  preferences: PlaybackPreferences,
  values: PlaybackValues,
) {
  groupedSection(key = "streaming-quality", footer = resources.getString(R.string.settings_streaming_quality_footer)) {
    pickerRow(
      key = "streaming-quality",
      label = resources.getString(R.string.settings_streaming_quality),
      options = StreamingQuality.entries,
      selected = values.streamingQuality,
      optionLabel = { it.label(resources) },
      menu = menu,
      onSelect = {
        haptics.play(HapticFeedback.selection)
        preferences.setStreamingQuality(it)
      },
    )
  }
}
