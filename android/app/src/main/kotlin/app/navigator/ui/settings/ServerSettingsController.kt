package app.navigator.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.navigator.core.AppModel
import app.navigator.core.SeerrAccount
import app.navigator.core.JellyfinService
import app.navigator.core.SettingsStore
import app.navigator.core.TrackPreferenceChange
import app.navigator.core.TrackPreferenceStore
import app.navigator.core.TrackPreferences
import app.navigator.core.isQuickConnectEnabled
import app.navigator.core.nextEpisodeAutoplay
import app.navigator.core.setNextEpisodeAutoplay
import app.navigator.core.setTrackPreference
import app.navigator.core.trackPreferences
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The settings the Jellyfin server keeps for the signed-in user. The real
 * one is [JellyfinServerPreferences]; tests pass a fake.
 */
interface ServerPreferences {
  /** Identifies the session, so a late answer for an old session is dropped. */
  val key: String

  suspend fun nextEpisodeAutoplay(): Boolean

  suspend fun setNextEpisodeAutoplay(enabled: Boolean)

  suspend fun trackPreferences(): TrackPreferences

  suspend fun setTrackPreference(change: TrackPreferenceChange)

  /** Keeps the last known values on this device, for downloads played offline. */
  fun cacheTrackPreferences(preferences: TrackPreferences)

  suspend fun isQuickConnectEnabled(): Boolean
}

/** [ServerPreferences] on a signed-in [JellyfinService]. */
class JellyfinServerPreferences(
  private val service: JellyfinService,
  private val settingsStore: SettingsStore,
) : ServerPreferences {
  override val key: String get() = service.session.accessToken

  override suspend fun nextEpisodeAutoplay(): Boolean = service.nextEpisodeAutoplay()

  override suspend fun setNextEpisodeAutoplay(enabled: Boolean) = service.setNextEpisodeAutoplay(enabled)

  override suspend fun trackPreferences(): TrackPreferences = service.trackPreferences()

  override suspend fun setTrackPreference(change: TrackPreferenceChange) = service.setTrackPreference(change)

  override fun cacheTrackPreferences(preferences: TrackPreferences) =
    TrackPreferenceStore(session = service.session, defaults = settingsStore).cache(preferences)

  override suspend fun isQuickConnectEnabled(): Boolean = service.isQuickConnectEnabled()
}

/**
 * Loads and saves the server-side settings rows: "Autoplay next episode"
 * (`AutoplaySection`), audio and subtitle preferences
 * (`AudioSubtitleSettingsSection`) and whether this account can authorize
 * a device with Quick Connect. A failed save puts the old value back.
 */
class ServerSettingsController(private val scope: CoroutineScope) {
  /** What went wrong, for the section footer. */
  enum class Failure { load, save }

  sealed interface Autoplay {
    data object Loading : Autoplay

    data class Loaded(val enabled: Boolean) : Autoplay

    data object Failed : Autoplay
  }

  data class AutoplayState(
    val load: Autoplay = Autoplay.Loading,
    val saving: Boolean = false,
    val failure: Failure? = null,
  )

  data class TracksState(
    /** Null while loading or after a failed load. */
    val value: TrackPreferences? = null,
    val saving: Boolean = false,
    val failure: Failure? = null,
  )

  private val _autoplay = MutableStateFlow(AutoplayState())
  val autoplay: StateFlow<AutoplayState> = _autoplay.asStateFlow()

  private val _tracks = MutableStateFlow(TracksState())
  val tracks: StateFlow<TracksState> = _tracks.asStateFlow()

  private val _quickConnectEnabled = MutableStateFlow(false)

  /** True when the server has Quick Connect on, so Settings offers "Authorize a device". */
  val quickConnectEnabled: StateFlow<Boolean> = _quickConnectEnabled.asStateFlow()

  private var preferences: ServerPreferences? = null
  private val jobs = mutableListOf<Job>()

  /** Follows the signed-in session: a new one loads everything again, none clears it. */
  fun bind(preferences: ServerPreferences?) {
    if (preferences?.key == this.preferences?.key) return
    jobs.forEach { it.cancel() }
    jobs.clear()
    this.preferences = preferences
    _autoplay.value = AutoplayState()
    _tracks.value = TracksState()
    _quickConnectEnabled.value = false
    if (preferences == null) return
    loadAutoplay(preferences)
    loadTracks(preferences)
    jobs += scope.launch {
      val enabled = runCatching { preferences.isQuickConnectEnabled() }.getOrElse { if (it is CancellationException) throw it else false }
      if (current(preferences)) _quickConnectEnabled.value = enabled
    }
  }

  fun retryAutoplay() {
    preferences?.let { loadAutoplay(it) }
  }

  fun retryTracks() {
    preferences?.let { loadTracks(it) }
  }

  private fun current(preferences: ServerPreferences) = this.preferences?.key == preferences.key

  private fun loadAutoplay(preferences: ServerPreferences) {
    _autoplay.value = AutoplayState()
    jobs += scope.launch {
      try {
        val enabled = preferences.nextEpisodeAutoplay()
        if (current(preferences)) _autoplay.value = AutoplayState(load = Autoplay.Loaded(enabled))
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Throwable) {
        if (current(preferences)) _autoplay.value = AutoplayState(load = Autoplay.Failed, failure = Failure.load)
      }
    }
  }

  /** Saves autoplay on the server; a failure restores the old value and says so. */
  fun setAutoplay(enabled: Boolean) {
    val preferences = preferences ?: return
    val state = _autoplay.value
    val previous = (state.load as? Autoplay.Loaded)?.enabled ?: return
    if (previous == enabled || state.saving) return
    _autoplay.value = AutoplayState(load = Autoplay.Loaded(enabled), saving = true)
    jobs += scope.launch {
      try {
        preferences.setNextEpisodeAutoplay(enabled)
        if (current(preferences)) _autoplay.update { it.copy(saving = false) }
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Throwable) {
        if (current(preferences)) _autoplay.value = AutoplayState(load = Autoplay.Loaded(previous), failure = Failure.save)
      }
    }
  }

  private fun loadTracks(preferences: ServerPreferences) {
    _tracks.value = TracksState()
    jobs += scope.launch {
      try {
        val fetched = preferences.trackPreferences()
        if (!current(preferences)) return@launch
        preferences.cacheTrackPreferences(fetched)
        _tracks.value = TracksState(value = fetched)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Throwable) {
        if (current(preferences)) _tracks.value = TracksState(failure = Failure.load)
      }
    }
  }

  /**
   * Applies one change at once and saves it on the server. Returns true
   * when it changed something, so the caller can play a selection haptic.
   */
  fun applyTrackChange(change: TrackPreferenceChange): Boolean {
    val preferences = preferences ?: return false
    val state = _tracks.value
    val previous = state.value ?: return false
    if (state.saving) return false
    val next = change.applying(previous)
    if (next == previous) return false
    _tracks.value = TracksState(value = next, saving = true)
    jobs += scope.launch {
      try {
        preferences.setTrackPreference(change)
        if (!current(preferences)) return@launch
        preferences.cacheTrackPreferences(next)
        _tracks.update { it.copy(saving = false) }
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Throwable) {
        // a save for a session that has since signed out has nothing left to restore.
        if (current(preferences)) _tracks.value = TracksState(value = previous, failure = Failure.save)
      }
    }
    return true
  }
}

/**
 * Settings state that outlives one composition: the server-side rows and
 * the sign out request.
 */
class SettingsViewModel(
  private val appModel: AppModel,
  settingsStore: SettingsStore,
  private val seerr: SeerrAccount? = null,
) : ViewModel() {
  val server = ServerSettingsController(viewModelScope)

  data class SignOutState(val working: Boolean = false, val failed: Boolean = false)

  private val _signOut = MutableStateFlow(SignOutState())
  val signOut: StateFlow<SignOutState> = _signOut.asStateFlow()

  init {
    viewModelScope.launch {
      appModel.service.collect { service ->
        server.bind(service?.let { JellyfinServerPreferences(it, settingsStore) })
        if (service != null) _signOut.value = SignOutState()
      }
    }
  }

  /** Signs out, or reports that the stored session could not be removed. */
  fun signOut() {
    if (_signOut.value.working) return
    _signOut.value = SignOutState(working = true)
    viewModelScope.launch {
      val failed = try {
        appModel.signOutReportingFailure()
        // the web app ends the Seerr connection with the Navigator session, so the next person on a shared device can't request as this one.
        seerr?.disconnect()
        false
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Throwable) {
        true
      }
      _signOut.value = SignOutState(failed = failed)
    }
  }
}
