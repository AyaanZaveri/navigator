package app.navigator.ui.settings

import android.content.res.Resources
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.core.PlaybackPreferenceValues
import app.navigator.core.PlaybackPreferences
import app.navigator.core.SkipSegment
import app.navigator.core.SkipSegmentAction
import app.navigator.core.StillWatchingPreset
import app.navigator.platform.HapticsService
import app.navigator.ui.components.CreditLogo
import app.navigator.ui.components.CreditLogoView
import app.navigator.ui.components.groupedSection
import app.navigator.ui.theme.NavigatorTheme

// parity: settings.playback
/** The playback preferences Settings shows, read once per composition from [PlaybackPreferences]. */
internal data class PlaybackValues(
  val stillWatching: StillWatchingPreset,
  val streamingQuality: app.navigator.core.StreamingQuality,
  val actions: Map<SkipSegment.Kind, SkipSegmentAction>,
  val onlineSkipTimingsEnabled: Boolean,
  val enabledOnlineSources: Set<SkipSegment.Source>,
  val prefetchPlayback: Boolean,
  val preferTrickplay: Boolean,
) {
  fun action(kind: SkipSegment.Kind): SkipSegmentAction =
    actions[kind] ?: PlaybackPreferenceValues.defaultActions[kind] ?: SkipSegmentAction.off
}

/** Collects [PlaybackPreferences] so the list redraws when one changes. */
@Composable
internal fun collectPlaybackValues(preferences: PlaybackPreferences): PlaybackValues {
  val stillWatching by preferences.stillWatching.collectAsStateWithLifecycle()
  val quality by preferences.streamingQuality.collectAsStateWithLifecycle()
  val actions by preferences.actions.collectAsStateWithLifecycle()
  val online by preferences.onlineSkipTimingsEnabled.collectAsStateWithLifecycle()
  val sources by preferences.enabledOnlineSources.collectAsStateWithLifecycle()
  val prefetch by preferences.prefetchPlayback.collectAsStateWithLifecycle()
  val preferTrickplay by preferences.preferTrickplay.collectAsStateWithLifecycle()
  return PlaybackValues(stillWatching, quality, actions, online, sources, prefetch, preferTrickplay)
}

/**
 * Playback settings, ported from `PlaybackSettingsSection.swift`: the
 * server's next-episode autoplay, the still watching check, streaming
 * quality, audio and subtitles, subtitle appearance, skip actions, online
 * skip timings and prefetch, in the Swift order.
 */
internal fun LazyListScope.playbackSettingsSections(
  resources: Resources,
  menu: SettingsMenuState,
  haptics: HapticsService,
  signedIn: Boolean,
  preferences: PlaybackPreferences,
  values: PlaybackValues,
  autoplay: ServerSettingsController.AutoplayState,
  tracks: ServerSettingsController.TracksState,
  server: ServerSettingsController?,
  subtitles: SubtitleAppearanceValues,
  onSubtitleAppearance: SubtitleAppearanceActions,
) {
  if (signedIn) autoplaySection(resources, autoplay, server)
  stillWatchingSection(resources, menu, haptics, preferences, values, showsHeader = !signedIn)
  streamingQualitySection(resources, menu, haptics, preferences, values)
  if (signedIn) audioSubtitleSettingsSection(resources, menu, haptics, tracks, server)
  // next to the track languages, so all subtitle choices sit together.
  subtitleAppearanceSection(resources, menu, haptics, subtitles, onSubtitleAppearance)
  skipActionsSection(resources, menu, haptics, preferences, values)
  onlineSkipTimingsSection(resources, preferences, values)
  prefetchSection(resources, preferences, values)
  trickplaySection(resources, preferences, values)
}

/**
 * "Autoplay next episode", saved on the Jellyfin server so it stays in step
 * with jellyfin-web and other apps. A failed save puts the old value back.
 */
private fun LazyListScope.autoplaySection(
  resources: Resources,
  state: ServerSettingsController.AutoplayState,
  server: ServerSettingsController?,
) {
  val label = resources.getString(R.string.settings_autoplay)
  val footer = when (state.failure) {
    ServerSettingsController.Failure.load -> resources.getString(R.string.settings_autoplay_load_failed)
    ServerSettingsController.Failure.save -> resources.getString(R.string.settings_jellyfin_save_failed)
    null -> resources.getString(R.string.settings_autoplay_footer)
  }
  groupedSection(
    key = "autoplay",
    header = resources.getString(R.string.settings_playback_header),
    footer = footer,
    footerIsError = state.failure != null,
  ) {
    when (val load = state.load) {
      ServerSettingsController.Autoplay.Loading -> {
        val loading = resources.getString(R.string.settings_loading)
        row(key = "autoplay") {
          Text(label, Modifier.weight(1f).semantics { stateDescription = loading })
          CircularProgressIndicator(Modifier.size(18.dp), color = NavigatorTheme.palette.mutedForeground, strokeWidth = 2.dp)
        }
      }
      ServerSettingsController.Autoplay.Failed -> buttonRow(
        key = "autoplay",
        label = resources.getString(R.string.settings_try_again),
        onClick = { server?.retryAutoplay() },
      )
      is ServerSettingsController.Autoplay.Loaded -> toggleRow(
        key = "autoplay",
        label = label,
        checked = load.enabled,
        enabled = !state.saving,
        onChange = { server?.setAutoplay(it) },
      )
    }
  }
}

/**
 * After how many episodes in a row with no input the player asks "Still
 * watching?". Carries the Playback header when signed out, because
 * autoplay is then hidden.
 */
private fun LazyListScope.stillWatchingSection(
  resources: Resources,
  menu: SettingsMenuState,
  haptics: HapticsService,
  preferences: PlaybackPreferences,
  values: PlaybackValues,
  showsHeader: Boolean,
) {
  groupedSection(
    key = "still-watching",
    header = if (showsHeader) resources.getString(R.string.settings_playback_header) else null,
    footer = resources.getString(R.string.settings_still_watching_footer),
  ) {
    pickerRow(
      key = "still-watching",
      label = resources.getString(R.string.settings_still_watching),
      options = StillWatchingPreset.entries,
      selected = values.stillWatching,
      optionLabel = { resources.getString(it.labelRes()) },
      menu = menu,
      onSelect = {
        haptics.play(HapticFeedback.selection)
        preferences.setStillWatching(it)
      },
    )
  }
}

/**
 * Ask, Skip automatically or Off for intros, recaps, credits and previews.
 * Commercials keep their default (off): Jellyfin servers rarely mark them.
 */
private fun LazyListScope.skipActionsSection(
  resources: Resources,
  menu: SettingsMenuState,
  haptics: HapticsService,
  preferences: PlaybackPreferences,
  values: PlaybackValues,
) {
  groupedSection(
    key = "skipping",
    header = resources.getString(R.string.settings_skipping_header),
    footer = resources.getString(R.string.settings_skipping_footer),
  ) {
    for (kind in SkipKinds) {
      pickerRow(
        key = "skip-${kind.rawValue}",
        label = resources.getString(kind.labelRes()),
        options = SkipSegmentAction.entries,
        selected = values.action(kind),
        optionLabel = { resources.getString(it.labelRes()) },
        menu = menu,
        onSelect = {
          haptics.play(HapticFeedback.selection)
          preferences.setAction(it, kind)
        },
      )
    }
  }
}

private val SkipKinds = listOf(SkipSegment.Kind.intro, SkipSegment.Kind.recap, SkipSegment.Kind.credits, SkipSegment.Kind.preview)

/**
 * The switch for online skip timings, then one row per provider with its
 * logo. Names and logos come from the licenses list, so both screens show
 * the same credit.
 */
private fun LazyListScope.onlineSkipTimingsSection(
  resources: Resources,
  preferences: PlaybackPreferences,
  values: PlaybackValues,
) {
  groupedSection(
    key = "online-skips",
    footer = resources.getString(R.string.settings_online_skips_footer),
  ) {
    toggleRow(
      key = "online-skips",
      label = resources.getString(R.string.settings_online_skips),
      checked = values.onlineSkipTimingsEnabled,
      onChange = preferences::setOnlineSkipTimingsEnabled,
    )
    if (values.onlineSkipTimingsEnabled) {
      for (source in PlaybackPreferenceValues.onlineSources) {
        val credit = BundledLicense.all.firstOrNull { it.id == source.creditID }
        val logo = credit?.logo ?: CreditLogo.Symbol(Lucide.clapperboard)
        toggleRow(
          key = "online-${source.creditID}",
          label = credit?.name ?: source.rawValue,
          checked = source in values.enabledOnlineSources,
          onChange = { preferences.setEnabled(it, source) },
          leading = { CreditLogoView(logo, size = ProviderLogoSize, modifier = Modifier.width(LicenseLogoSize)) },
        )
      }
    }
  }
}

/** Match the 20dp service icons in the web credits. */
private val ProviderLogoSize = 20.dp

/** The entry's ID in [BundledLicense.all]. */
internal val SkipSegment.Source.creditID: String
  get() = when (this) {
    SkipSegment.Source.jellyfin -> "jellyfin"
    SkipSegment.Source.theIntroDB -> "theintrodb"
    SkipSegment.Source.skipDB -> "skipdb"
    SkipSegment.Source.introDB -> "introdb"
  }

/**
 * "Load before you press Play": the title page and stream list start the
 * lookup and the first bytes early. On by default.
 */
private fun LazyListScope.prefetchSection(
  resources: Resources,
  preferences: PlaybackPreferences,
  values: PlaybackValues,
) {
  // say what it costs: data on wi-fi, a little on cellular, none with data saver.
  groupedSection(key = "prefetch", footer = resources.getString(R.string.settings_prefetch_footer)) {
    toggleRow(
      key = "prefetch",
      label = resources.getString(R.string.settings_prefetch),
      checked = values.prefetchPlayback,
      onChange = preferences::setPrefetchPlayback,
    )
  }
}

/**
 * "Prefer trickplay": use Jellyfin's server-generated tile sheets when present,
 * falling back to video keyframes otherwise. On by default.
 */
private fun LazyListScope.trickplaySection(
  resources: Resources,
  preferences: PlaybackPreferences,
  values: PlaybackValues,
) {
  groupedSection(key = "trickplay", footer = resources.getString(R.string.settings_prefer_trickplay_footer)) {
    toggleRow(
      key = "trickplay",
      label = resources.getString(R.string.settings_prefer_trickplay),
      checked = values.preferTrickplay,
      onChange = preferences::setPreferTrickplay,
    )
  }
}
