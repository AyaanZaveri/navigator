package app.navigator.ui.settings

import android.content.res.Resources
import androidx.compose.foundation.lazy.LazyListScope
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.SubtitleMode
import app.navigator.core.TrackLanguage
import app.navigator.core.TrackPreferenceChange
import app.navigator.core.TrackPreferences
import app.navigator.platform.HapticsService
import app.navigator.ui.components.groupedSection
import java.text.Collator

// parity: settings.languages
/**
 * Server-synced language preferences, ported from
 * `AudioSubtitleSettingsSection.swift`. The last known values are cached
 * on this device for downloads.
 */
internal fun LazyListScope.audioSubtitleSettingsSection(
  resources: Resources,
  menu: SettingsMenuState,
  haptics: HapticsService,
  state: ServerSettingsController.TracksState,
  server: ServerSettingsController?,
) {
  val value = state.value
  val enabled = value != null && !state.saving
  val apply: (TrackPreferenceChange) -> Unit = { change ->
    if (server?.applyTrackChange(change) == true) haptics.play(HapticFeedback.selection)
  }
  val footer = when {
    state.failure == ServerSettingsController.Failure.load -> resources.getString(R.string.settings_tracks_load_failed)
    state.failure == ServerSettingsController.Failure.save -> resources.getString(R.string.settings_jellyfin_save_failed)
    value == null -> resources.getString(R.string.settings_tracks_loading)
    else -> resources.getString(R.string.settings_tracks_footer)
  }
  groupedSection(
    key = "tracks",
    header = resources.getString(R.string.settings_tracks_header),
    footer = footer,
    footerIsError = state.failure != null,
  ) {
    val languageLabel: (String) -> String = { code ->
      when (code) {
        "" -> resources.getString(R.string.settings_language_default)
        OriginalLanguage -> resources.getString(R.string.settings_language_original)
        else -> TrackLanguage.nativeName(code)
      }
    }
    for (audio in listOf(true, false)) {
      val selected = selectedLanguage(value, audio)
      pickerRow(
        key = if (audio) "audio-language" else "subtitle-language",
        label = resources.getString(if (audio) R.string.settings_audio_language else R.string.settings_subtitle_language),
        options = listOf("") + languageOptions(selected),
        selected = selected,
        optionLabel = languageLabel,
        menu = menu,
        enabled = enabled,
        onSelect = { raw ->
          val language = raw.ifEmpty { null }
          apply(if (audio) TrackPreferenceChange.AudioLanguage(language) else TrackPreferenceChange.SubtitleLanguage(language))
        },
      )
    }
    pickerRow(
      key = "subtitle-mode",
      label = resources.getString(R.string.settings_subtitle_mode),
      options = SubtitleMode.entries,
      selected = value?.subtitleMode ?: SubtitleMode.default,
      optionLabel = { resources.getString(it.labelRes()) },
      menu = menu,
      enabled = enabled,
      onSelect = { apply(TrackPreferenceChange.SubtitleMode(it)) },
    )
    toggleRow(
      key = "remember-tracks",
      label = resources.getString(R.string.settings_remember_tracks),
      checked = value?.let { it.rememberAudio || it.rememberSubtitles } ?: false,
      enabled = enabled,
      onChange = { apply(TrackPreferenceChange.Remember(it)) },
    )
    if (state.failure == ServerSettingsController.Failure.load) {
      buttonRow(key = "tracks-retry", label = resources.getString(R.string.settings_try_again), onClick = { server?.retryTracks() })
    }
  }
}

/** Jellyfin's code for "the title's original language". */
internal const val OriginalLanguage = "OriginalLanguage"

/**
 * The language a picker shows as chosen: "" (Default) while loading, and
 * for audio while the server plays the default track; else the saved code,
 * normalized to ISO 639-1 where it can be.
 */
internal fun selectedLanguage(value: TrackPreferences?, audio: Boolean): String {
  if (value == null) return ""
  if (audio && value.playDefaultAudio) return ""
  val raw = if (audio) value.audioLanguage else value.subtitleLanguage
  return TrackLanguage.normalize(raw) ?: raw ?: ""
}

/**
 * The common languages plus the selected one when it is not common, sorted
 * by their own names, as the Swift picker sorts with `localizedCompare`.
 */
internal fun languageOptions(selected: String): List<String> {
  val codes = (TrackLanguage.commonLanguages + listOfNotNull(selected.ifEmpty { null })).toSet()
  val collator = Collator.getInstance()
  return codes.sortedWith { a, b -> collator.compare(sortName(a), sortName(b)) }
}

private fun sortName(code: String): String = if (code == OriginalLanguage) "Original language" else TrackLanguage.nativeName(code)
