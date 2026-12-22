package app.navigator.ui.settings

import android.content.res.Resources
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.core.PlaybackPreferenceValues
import app.navigator.core.PlaybackPreferences
import app.navigator.core.SkipInterval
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
  val onlineSourceOrder: List<SkipSegment.Source>,
  val prefetchPlayback: Boolean,
  val preferTrickplay: Boolean,
  val autoChapters: Boolean,
  val skipBackward: SkipInterval,
  val skipForward: SkipInterval,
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
  val order by preferences.onlineSourceOrder.collectAsStateWithLifecycle()
  val prefetch by preferences.prefetchPlayback.collectAsStateWithLifecycle()
  val preferTrickplay by preferences.preferTrickplay.collectAsStateWithLifecycle()
  val autoChapters by preferences.autoChapters.collectAsStateWithLifecycle()
  val skipBackward by preferences.skipBackward.collectAsStateWithLifecycle()
  val skipForward by preferences.skipForward.collectAsStateWithLifecycle()
  return PlaybackValues(
    stillWatching, quality, actions, online, sources, order, prefetch, preferTrickplay, autoChapters, skipBackward, skipForward,
  )
}

/**
 * Playback settings, ported from `PlaybackSettingsSection.swift`: the
 * server's next-episode autoplay, the still watching check, streaming
 * quality, audio and subtitles, subtitle appearance, seek intervals, skip
 * actions, online skip timings and prefetch, in the Swift order.
 */
internal fun LazyListScope.playbackSettingsSections(
  resources: Resources,
  menu: SettingsMenuState,
  haptics: HapticsService,
  signedIn: Boolean,
  preferences: PlaybackPreferences,
  values: PlaybackValues,
  providerReorder: ProviderReorder,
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
  skipIntervalsSection(resources, menu, haptics, preferences, values)
  skipActionsSection(resources, menu, haptics, preferences, values)
  onlineSkipTimingsSection(resources, haptics, preferences, values, providerReorder)
  prefetchSection(resources, preferences, values)
  groupedSection(key = "autoChapters", footer = resources.getString(R.string.settings_auto_chapters_footer)) {
    toggleRow(
      key = "autoChapters",
      label = resources.getString(R.string.settings_auto_chapters),
      checked = values.autoChapters,
      onChange = preferences::setAutoChapters,
    )
  }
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

// parity: player.skip-intervals
/** How far the player's skip buttons, double taps and the system media controls jump. */
private fun LazyListScope.skipIntervalsSection(
  resources: Resources,
  menu: SettingsMenuState,
  haptics: HapticsService,
  preferences: PlaybackPreferences,
  values: PlaybackValues,
) {
  groupedSection(
    key = "seek-intervals",
    header = resources.getString(R.string.settings_seek_intervals_header),
    footer = resources.getString(R.string.settings_seek_intervals_footer),
  ) {
    pickerRow(
      key = "skip-backward",
      label = resources.getString(R.string.settings_skip_backward),
      options = SkipInterval.entries,
      selected = values.skipBackward,
      optionLabel = { resources.getString(R.string.settings_skip_interval_seconds, it.rawValue) },
      menu = menu,
      onSelect = {
        haptics.play(HapticFeedback.selection)
        preferences.setSkipBackward(it)
      },
    )
    pickerRow(
      key = "skip-forward",
      label = resources.getString(R.string.settings_skip_forward),
      options = SkipInterval.entries,
      selected = values.skipForward,
      optionLabel = { resources.getString(R.string.settings_skip_interval_seconds, it.rawValue) },
      menu = menu,
      onSelect = {
        haptics.play(HapticFeedback.selection)
        preferences.setSkipForward(it)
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
 * Each source has a drag grip and the same provider logo as the licenses screen.
 */
// parity: settings.skip-timing-order
private fun LazyListScope.onlineSkipTimingsSection(
  resources: Resources,
  haptics: HapticsService,
  preferences: PlaybackPreferences,
  values: PlaybackValues,
  reorder: ProviderReorder,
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
      // the viewer's priority decides the row order, as on ios.
      val order = values.onlineSourceOrder
      val moveUp = resources.getString(R.string.settings_online_skips_move_up)
      val moveDown = resources.getString(R.string.settings_online_skips_move_down)
      for ((index, source) in order.withIndex()) {
        val credit = BundledLicense.all.firstOrNull { it.id == source.creditID }
        val logo = credit?.logo ?: CreditLogo.Symbol(Lucide.clapperboard)
        toggleRow(
          key = "online-${source.creditID}",
          label = credit?.name ?: source.rawValue,
          checked = source in values.enabledOnlineSources,
          // releasing a long press without moving would otherwise flip the switch.
          onChange = { if (!reorder.blocksToggle()) preferences.setEnabled(it, source) },
          leading = {
            ProviderDragIndicator()
            CreditLogoView(logo, size = ProviderLogoSize, modifier = Modifier.width(LicenseLogoSize))
          },
          rowModifier = {
            Modifier
              .providerDrag(source, reorder, preferences, haptics)
              // talkback cannot long-press and drag, so it gets move actions for the valid directions.
              .semantics {
                customActions = buildList {
                  if (index > 0) add(CustomAccessibilityAction(moveUp) { preferences.moveOnlineSource(source, -1); true })
                  if (index < order.lastIndex) {
                    add(CustomAccessibilityAction(moveDown) { preferences.moveOnlineSource(source, 1); true })
                  }
                }
              }
          },
          itemModifier = {
            if (reorder.active == source) {
              // the held row follows the finger; the others settle with the placement animation.
              Modifier
                .zIndex(1f)
                .onSizeChanged { reorder.rowHeight = it.height.toFloat() }
                .graphicsLayer { translationY = reorder.offset }
            } else {
              Modifier.onSizeChanged { reorder.rowHeight = it.height.toFloat() }.animateItem()
            }
          },
        )
      }
    }
  }
}

/**
 * The drag in progress for the provider rows. One list drags one row at a
 * time, so the state lives with the list.
 */
@Stable
internal class ProviderReorder {
  /** The row held by a finger, or null. */
  var active: SkipSegment.Source? by mutableStateOf(null)

  /** How far the held row sits from where its slot is, in pixels. */
  var offset: Float by mutableFloatStateOf(0f)

  /** The height of one row, to know when the held row crosses its neighbor. */
  var rowHeight: Float = 0f
  private var endedAt = 0L

  fun begin(source: SkipSegment.Source) {
    active = source
    offset = 0f
  }

  fun end() {
    active = null
    offset = 0f
    endedAt = SystemClock.uptimeMillis()
  }

  /** True while a drag runs and just after, so the release does not toggle the switch. */
  fun blocksToggle(): Boolean = active != null || SystemClock.uptimeMillis() - endedAt < 300
}

/**
 * Touch and hold, then drag vertically. Each time the row passes half a
 * row height it swaps with its neighbor and the order is saved, so the
 * rows settle as the finger moves.
 */
private fun Modifier.providerDrag(
  source: SkipSegment.Source,
  reorder: ProviderReorder,
  preferences: PlaybackPreferences,
  haptics: HapticsService,
): Modifier = pointerInput(source) {
  detectDragGesturesAfterLongPress(
    onDragStart = {
      reorder.begin(source)
      haptics.play(HapticFeedback.selection)
    },
    onDragEnd = reorder::end,
    onDragCancel = reorder::end,
    onDrag = { change, amount ->
      change.consume()
      val height = reorder.rowHeight
      if (height <= 0f) return@detectDragGesturesAfterLongPress
      // read the saved order, not the screen's copy, which lags a frame behind a swap.
      val order = preferences.onlineSourceOrder.value
      val index = order.indexOf(source)
      if (index < 0) return@detectDragGesturesAfterLongPress
      var offset = (reorder.offset + amount.y).coerceIn(-index * height, (order.lastIndex - index) * height)
      if (offset > height / 2 && index < order.lastIndex) {
        preferences.moveOnlineSource(source, 1)
        offset -= height
        haptics.play(HapticFeedback.selection)
      } else if (offset < -height / 2 && index > 0) {
        preferences.moveOnlineSource(source, -1)
        offset += height
        haptics.play(HapticFeedback.selection)
      }
      reorder.offset = offset
    },
  )
}

/** The Material drag indicator is decorative. The row owns dragging and TalkBack actions. */
@Composable
private fun ProviderDragIndicator() {
  val tint = NavigatorTheme.palette.mutedForeground
  Canvas(Modifier.size(20.dp)) {
    val unit = size.minDimension / 24f
    for (y in 6..18 step 6) {
      drawCircle(tint, 2 * unit, Offset(9 * unit, y * unit))
      drawCircle(tint, 2 * unit, Offset(15 * unit, y * unit))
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
