package app.navigator.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How far the player's skip backward / skip forward controls jump, in seconds. */
public enum class SkipInterval(public val rawValue: Int) {
  five(5),
  ten(10),
  fifteen(15),
  thirty(30),
  fortyFive(45),
  sixty(60);

  public val seconds: Double get() = rawValue.toDouble()
  public val title: String get() = "$rawValue seconds"

  public companion object {
    public val default: SkipInterval = ten

    public fun fromRawValue(rawValue: Int): SkipInterval? = entries.firstOrNull { it.rawValue == rawValue }
  }
}

/**
 * A copy of the playback preferences that can cross threads, for the
 * segment loader and the player.
 */
public data class PlaybackPreferenceValues(
  val actions: Map<SkipSegment.Kind, SkipSegmentAction> = defaultActions,
  val stillWatching: StillWatchingPreset = StillWatchingPreset.default,
  /** The master switch for online skip timings. On by default. */
  val onlineSkipTimingsEnabled: Boolean = true,
  /** Providers left on. Used only when the master switch is on. */
  val enabledOnlineSources: Set<SkipSegment.Source> = onlineSources.toSet(),
  /**
   * Online providers from first to last choice. When two providers have
   * timings of the same quality for a kind, the earlier one wins.
   */
  val onlineSourceOrder: List<SkipSegment.Source> = defaultOnlineSourceOrder,
  // MARK: Streaming quality
  val streamingQuality: StreamingQuality = StreamingQuality.original,
  /** Use server trickplay tiles for seek previews when available. On by default. */
  val preferTrickplay: Boolean = true,
  val autoChapters: Boolean = true,
  val skipBackward: SkipInterval = SkipInterval.default,
  val skipForward: SkipInterval = SkipInterval.default,
) {
  // swift normalizes the order in init; a data class val cannot be reassigned,
  // so PlaybackPreferences saves a normalized list and merge normalizes again.
  public fun action(kind: SkipSegment.Kind): SkipSegmentAction =
    actions[kind] ?: defaultActions[kind] ?: SkipSegmentAction.off

  /** Kinds the viewer has not turned off. */
  val wantedKinds: Set<SkipSegment.Kind>
    get() = SkipSegment.Kind.entries.filter { action(it) != SkipSegmentAction.off }.toSet()

  /** The online sources to ask: none when the master switch is off. */
  val activeOnlineSources: Set<SkipSegment.Source>
    get() = if (onlineSkipTimingsEnabled) enabledOnlineSources.intersect(onlineSources.toSet()) else emptySet()

  public companion object {
    /** Intro, recap and credits ask. Previews and commercials are off. */
    public val defaultActions: Map<SkipSegment.Kind, SkipSegmentAction> = mapOf(
      SkipSegment.Kind.intro to SkipSegmentAction.ask,
      SkipSegment.Kind.recap to SkipSegmentAction.ask,
      SkipSegment.Kind.credits to SkipSegmentAction.ask,
      SkipSegment.Kind.preview to SkipSegmentAction.off,
      SkipSegment.Kind.commercial to SkipSegmentAction.off,
    )

    /** Online providers available in settings. */
    public val onlineSources: List<SkipSegment.Source> =
      listOf(SkipSegment.Source.theIntroDB, SkipSegment.Source.skipDB, SkipSegment.Source.introDB)

    /**
     * The priority of online providers before the viewer changes it.
     * SkipDB matches the release, so it leads.
     */
    public val defaultOnlineSourceOrder: List<SkipSegment.Source> =
      listOf(SkipSegment.Source.skipDB, SkipSegment.Source.theIntroDB, SkipSegment.Source.introDB)

    /**
     * Keeps known online providers once each, in the given order, then adds
     * any missing ones in the default order.
     */
    public fun normalizedOrder(order: List<SkipSegment.Source>): List<SkipSegment.Source> =
      (order + defaultOnlineSourceOrder).filter { it in onlineSources }.distinct()
  }
}

/**
 * Playback preferences, saved in a `SettingsStore`: what to do with each
 * kind of segment, the still watching check and online skip timings. The
 * server's autoplay setting lives on the server; see
 * `JellyfinService.nextEpisodeAutoplay()`.
 */
public class PlaybackPreferences(private val defaults: SettingsStore) {
  public object Key {
    public fun action(kind: SkipSegment.Kind): String = "navigator.playback.skip.${kind.rawValue}"

    public const val stillWatching: String = "navigator.playback.stillWatching"
    public const val onlineSkipTimingsEnabled: String = "navigator.playback.onlineSkipTimings.enabled"
    public const val onlineSkipTimingSources: String = "navigator.playback.onlineSkipTimings.sources"
    public const val onlineSkipTimingOrder: String = "navigator.playback.onlineSkipTimings.order"
    public const val streamingQuality: String = "navigator.playback.streamingQuality"
    public const val prefetchPlayback: String = "navigator.playback.prefetch"
    public const val autoChapters: String = "navigator.playback.autoChapters"
    public const val preferTrickplay: String = "navigator.playback.preferTrickplay"
    public const val skipBackward: String = "navigator.playback.skipBackward"
    public const val skipForward: String = "navigator.playback.skipForward"
  }

  // MARK: Streaming quality
  private val _streamingQuality = MutableStateFlow(
    // UserDefaults.integer(forKey:) reads a missing key as 0, which is original.
    StreamingQuality.fromRawValue(defaults.getInt(Key.streamingQuality) ?: 0) ?: StreamingQuality.original,
  )
  public val streamingQuality: StateFlow<StreamingQuality> = _streamingQuality.asStateFlow()

  public fun setStreamingQuality(value: StreamingQuality) {
    _streamingQuality.value = value
    defaults.setInt(Key.streamingQuality, value.rawValue)
  }

  private val _actions = MutableStateFlow(
    PlaybackPreferenceValues.defaultActions.toMutableMap().also { actions ->
      for (kind in SkipSegment.Kind.entries) {
        val saved = defaults.getString(Key.action(kind))?.let { SkipSegmentAction.fromRawValue(it) }
        if (saved != null) actions[kind] = saved
      }
    }.toMap(),
  )

  /** The action for each kind. Set one with `setAction(action, kind)`. */
  public val actions: StateFlow<Map<SkipSegment.Kind, SkipSegmentAction>> = _actions.asStateFlow()

  private val _stillWatching = MutableStateFlow(
    defaults.getString(Key.stillWatching)?.let { StillWatchingPreset.fromRawValue(it) } ?: StillWatchingPreset.default,
  )

  /** After how many episodes the player asks "Still watching?". */
  public val stillWatching: StateFlow<StillWatchingPreset> = _stillWatching.asStateFlow()

  public fun setStillWatching(value: StillWatchingPreset) {
    _stillWatching.value = value
    defaults.setString(Key.stillWatching, value.rawValue)
  }

  private val _onlineSkipTimingsEnabled = MutableStateFlow(defaults.getBoolean(Key.onlineSkipTimingsEnabled) ?: true)

  /**
   * Online skip timings are on by default. Providers receive public
   * media IDs and, for episodes, season and episode numbers. Some
   * providers also receive the runtime.
   */
  public val onlineSkipTimingsEnabled: StateFlow<Boolean> = _onlineSkipTimingsEnabled.asStateFlow()

  public fun setOnlineSkipTimingsEnabled(value: Boolean) {
    _onlineSkipTimingsEnabled.value = value
    defaults.setBoolean(Key.onlineSkipTimingsEnabled, value)
  }

  // on by default like desktop's playbackPrefetch; the app still skips
  // it in low data mode.
  private val _prefetchPlayback = MutableStateFlow(defaults.getBoolean(Key.prefetchPlayback) ?: true)

  /**
   * Starts a title's playback lookup and its first bytes while its
   * page is open, so Play starts sooner. On by default.
   */
  public val prefetchPlayback: StateFlow<Boolean> = _prefetchPlayback.asStateFlow()

  public fun setPrefetchPlayback(value: Boolean) {
    _prefetchPlayback.value = value
    defaults.setBoolean(Key.prefetchPlayback, value)
  }

  private val _autoChapters = MutableStateFlow(defaults.getBoolean(Key.autoChapters) ?: true)
  public val autoChapters: StateFlow<Boolean> = _autoChapters.asStateFlow()

  public fun setAutoChapters(value: Boolean) {
    _autoChapters.value = value
    defaults.setBoolean(Key.autoChapters, value)
  }

  private val _preferTrickplay = MutableStateFlow(defaults.getBoolean(Key.preferTrickplay) ?: true)

  /** Use the server's trickplay preview tiles when available. On by default. */
  public val preferTrickplay: StateFlow<Boolean> = _preferTrickplay.asStateFlow()

  public fun setPreferTrickplay(value: Boolean) {
    _preferTrickplay.value = value
    defaults.setBoolean(Key.preferTrickplay, value)
  }

  private val _skipBackward = MutableStateFlow(
    defaults.getInt(Key.skipBackward)?.let { SkipInterval.fromRawValue(it) } ?: SkipInterval.default,
  )
  public val skipBackward: StateFlow<SkipInterval> = _skipBackward.asStateFlow()

  public fun setSkipBackward(value: SkipInterval) {
    _skipBackward.value = value
    defaults.setInt(Key.skipBackward, value.rawValue)
  }

  private val _skipForward = MutableStateFlow(
    defaults.getInt(Key.skipForward)?.let { SkipInterval.fromRawValue(it) } ?: SkipInterval.default,
  )
  public val skipForward: StateFlow<SkipInterval> = _skipForward.asStateFlow()

  public fun setSkipForward(value: SkipInterval) {
    _skipForward.value = value
    defaults.setInt(Key.skipForward, value.rawValue)
  }

  private val _enabledOnlineSources = MutableStateFlow(
    defaults.getStringList(Key.onlineSkipTimingSources)?.let { saved ->
      saved.mapNotNull { SkipSegment.Source.fromRawValue(it) }.toSet()
        .intersect(PlaybackPreferenceValues.onlineSources.toSet())
    } ?: PlaybackPreferenceValues.onlineSources.toSet(),
  )

  /**
   * All providers are on by default. The master switch controls
   * whether the loader uses them.
   */
  public val enabledOnlineSources: StateFlow<Set<SkipSegment.Source>> = _enabledOnlineSources.asStateFlow()

  private val _onlineSourceOrder = MutableStateFlow(
    PlaybackPreferenceValues.normalizedOrder(
      (defaults.getStringList(Key.onlineSkipTimingOrder) ?: emptyList()).mapNotNull { SkipSegment.Source.fromRawValue(it) },
    ),
  )

  /** Online providers from first to last choice. Set it with `setOnlineSourceOrder` or `moveOnlineSource`. */
  public val onlineSourceOrder: StateFlow<List<SkipSegment.Source>> = _onlineSourceOrder.asStateFlow()

  /** Saves a new provider priority. Unknown and repeated sources are dropped, and missing ones go last. */
  public fun setOnlineSourceOrder(order: List<SkipSegment.Source>) {
    val next = PlaybackPreferenceValues.normalizedOrder(order)
    _onlineSourceOrder.value = next
    defaults.setStringList(Key.onlineSkipTimingOrder, next.map { it.rawValue })
  }

  /** Moves one provider up or down by [offset] places, for the accessibility actions. */
  public fun moveOnlineSource(source: SkipSegment.Source, offset: Int) {
    val current = _onlineSourceOrder.value
    val index = current.indexOf(source)
    if (index < 0) return
    val target = (index + offset).coerceIn(0, current.size - 1)
    if (target == index) return
    setOnlineSourceOrder(current.toMutableList().also { it.removeAt(index); it.add(target, source) })
  }

  public fun action(kind: SkipSegment.Kind): SkipSegmentAction =
    _actions.value[kind] ?: PlaybackPreferenceValues.defaultActions[kind] ?: SkipSegmentAction.off

  public fun setAction(action: SkipSegmentAction, kind: SkipSegment.Kind) {
    _actions.value = _actions.value + (kind to action)
    defaults.setString(Key.action(kind), action.rawValue)
  }

  public fun isEnabled(source: SkipSegment.Source): Boolean = source in _enabledOnlineSources.value

  /** Turns one online provider on or off. Jellyfin is always on. */
  public fun setEnabled(enabled: Boolean, source: SkipSegment.Source) {
    if (source !in PlaybackPreferenceValues.onlineSources) return
    val next = if (enabled) _enabledOnlineSources.value + source else _enabledOnlineSources.value - source
    _enabledOnlineSources.value = next
    val saved = PlaybackPreferenceValues.onlineSources.filter { it in next }.map { it.rawValue }
    defaults.setStringList(Key.onlineSkipTimingSources, saved)
  }

  /** A copy for the segment loader and the player. */
  public val values: PlaybackPreferenceValues
    get() = PlaybackPreferenceValues(
      actions = _actions.value,
      stillWatching = _stillWatching.value,
      onlineSkipTimingsEnabled = _onlineSkipTimingsEnabled.value,
      enabledOnlineSources = _enabledOnlineSources.value,
      onlineSourceOrder = _onlineSourceOrder.value,
      streamingQuality = _streamingQuality.value,
      preferTrickplay = _preferTrickplay.value,
      autoChapters = _autoChapters.value,
      skipBackward = _skipBackward.value,
      skipForward = _skipForward.value,
    )
}
