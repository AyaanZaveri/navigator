package app.navigator.ui.settings

import android.content.res.Resources
import androidx.annotation.StringRes
import app.navigator.R
import app.navigator.core.AppearancePreference
import app.navigator.core.MetadataProvider
import app.navigator.core.SecondarySubtitlePlacement
import app.navigator.core.SkipSegment
import app.navigator.core.SkipSegmentAction
import app.navigator.core.StillWatchingPreset
import app.navigator.core.StreamingQuality
import app.navigator.core.SubtitleBackground
import app.navigator.core.SubtitleColor
import app.navigator.core.SubtitleMode
import app.navigator.core.SubtitleOutline
import app.navigator.core.SubtitleSize
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

// the person-facing names of `:core` choices. core keeps english `title`s for the swift
// parity tests; the app reads these resources instead, so every label can be translated.

@StringRes
internal fun AppearancePreference.labelRes(): Int = when (this) {
  AppearancePreference.system -> R.string.settings_appearance_system
  AppearancePreference.light -> R.string.settings_appearance_light
  AppearancePreference.dark -> R.string.settings_appearance_dark
}

@StringRes
internal fun StillWatchingPreset.labelRes(): Int = when (this) {
  StillWatchingPreset.off -> R.string.settings_off
  StillWatchingPreset.twoEpisodes -> R.string.settings_still_watching_two
  StillWatchingPreset.threeEpisodes -> R.string.settings_still_watching_three
  StillWatchingPreset.fiveEpisodes -> R.string.settings_still_watching_five
}

/** The plural noun for a skip row, as `settingsTitle` in `PlaybackSettingsSection.swift`. */
@StringRes
internal fun SkipSegment.Kind.labelRes(): Int = when (this) {
  SkipSegment.Kind.intro -> R.string.settings_skip_intros
  SkipSegment.Kind.recap -> R.string.settings_skip_recaps
  SkipSegment.Kind.credits -> R.string.settings_skip_credits
  SkipSegment.Kind.preview -> R.string.settings_skip_previews
  SkipSegment.Kind.commercial -> R.string.settings_skip_commercials
}

@StringRes
internal fun SkipSegmentAction.labelRes(): Int = when (this) {
  SkipSegmentAction.ask -> R.string.settings_skip_action_ask
  SkipSegmentAction.skip -> R.string.settings_skip_action_skip
  SkipSegmentAction.off -> R.string.settings_off
}

@StringRes
internal fun SubtitleMode.labelRes(): Int = when (this) {
  SubtitleMode.default -> R.string.settings_subtitle_mode_default
  SubtitleMode.always -> R.string.settings_subtitle_mode_always
  SubtitleMode.onlyForced -> R.string.settings_subtitle_mode_forced
  SubtitleMode.none -> R.string.settings_subtitle_mode_none
  SubtitleMode.smart -> R.string.settings_subtitle_mode_smart
}

@StringRes
internal fun SubtitleSize.labelRes(): Int = when (this) {
  SubtitleSize.small -> R.string.settings_subtitle_size_small
  SubtitleSize.standard -> R.string.settings_subtitle_size_standard
  SubtitleSize.large -> R.string.settings_subtitle_size_large
  SubtitleSize.extraLarge -> R.string.settings_subtitle_size_extra_large
}

@StringRes
internal fun SecondarySubtitlePlacement.labelRes(): Int = when (this) {
  SecondarySubtitlePlacement.top -> R.string.settings_second_subtitles_placement_top
  SecondarySubtitlePlacement.above -> R.string.settings_second_subtitles_placement_above
}

@StringRes
internal fun SubtitleColor.labelRes(): Int = when (this) {
  SubtitleColor.white -> R.string.settings_subtitle_color_white
  SubtitleColor.warmWhite -> R.string.settings_subtitle_color_warm_white
  SubtitleColor.yellow -> R.string.settings_subtitle_color_yellow
  SubtitleColor.lightBlue -> R.string.settings_subtitle_color_light_blue
}

@StringRes
internal fun SubtitleOutline.labelRes(): Int = when (this) {
  SubtitleOutline.thin -> R.string.settings_subtitle_outline_thin
  SubtitleOutline.strong -> R.string.settings_subtitle_outline_strong
  SubtitleOutline.none -> R.string.settings_subtitle_outline_none
}

@StringRes
internal fun SubtitleBackground.labelRes(): Int = when (this) {
  SubtitleBackground.none -> R.string.settings_subtitle_background_none
  SubtitleBackground.translucent -> R.string.settings_subtitle_background_translucent
  SubtitleBackground.solid -> R.string.settings_subtitle_background_solid
}

/** Provider names are brand names, so they stay as written in every language. */
internal val MetadataProvider.displayName: String
  get() = when (this) {
    MetadataProvider.jellyfin -> "Jellyfin"
    MetadataProvider.tmdb -> "TMDB"
    MetadataProvider.cinemeta -> "Cinemeta"
  }

/**
 * The megabits of a capped quality, with up to two decimals in [locale]
 * ("1.5", "0.72"), as `StreamingQuality.title` formats them. Null for
 * Original.
 */
internal fun StreamingQuality.megabits(locale: Locale = Locale.getDefault()): String? {
  val bitrate = maxBitrate ?: return null
  val format = NumberFormat.getNumberInstance(locale).apply {
    minimumFractionDigits = 0
    maximumFractionDigits = 2
    roundingMode = RoundingMode.HALF_EVEN
  }
  return format.format(bitrate.toDouble() / 1_000_000)
}

internal fun StreamingQuality.label(resources: Resources): String =
  megabits(resources.configuration.locales[0])?.let { resources.getString(R.string.settings_streaming_quality_mbps, it) }
    ?: resources.getString(R.string.settings_streaming_quality_original)

/**
 * "0.1.0 (12)" from the version name and code, or just the name when the
 * build number adds nothing, as `AboutSection.version` reads the bundle.
 */
internal fun versionLabel(name: String, code: Long): String {
  val build = code.toString()
  return if (build == name) name else "$name ($build)"
}
