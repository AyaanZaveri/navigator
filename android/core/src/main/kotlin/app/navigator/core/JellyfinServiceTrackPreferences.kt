package app.navigator.core

import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.api.client.extensions.userApi
import org.jellyfin.sdk.model.api.SubtitlePlaybackMode
import org.jellyfin.sdk.model.api.UserConfiguration

/**
 * Serialize read-modify-write operations so two settings rows cannot
 * overwrite each other's changes on the server.
 */
internal class UserConfigurationWriter {
  private val mutex = Mutex()
  private var pending: Deferred<Unit>? = null

  // swift chains unstructured Tasks, so a queued write still runs when its caller goes away.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  suspend fun update(operation: suspend () -> Unit) {
    val task = mutex.withLock {
      val previous = pending
      val next = scope.async {
        // waits for the previous write whatever its outcome, like `try? await previous?.value`.
        previous?.join()
        operation()
      }
      pending = next
      next
    }
    task.await()
  }
}

/**
 * The account's track preferences, read once and shared by the page that
 * reads them early and the player that needs them.
 */
internal class TrackPreferenceMemory {
  private class Entry(val number: Int, val created: Instant, val load: Deferred<TrackPreferences?>)

  private var number = 0
  private var entry: Entry? = null

  // the read outlives the page that started it, as swift's unstructured task does.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** The read in flight or done in the last five minutes, or a new one. */
  @Synchronized
  fun load(now: Instant = Instant.now(), fetch: suspend () -> TrackPreferences): Deferred<TrackPreferences?> {
    entry?.let { if (PlaybackPrefetchPolicy.isFresh(it.created, now)) return it.load }
    number += 1
    val own = number
    val load = scope.async {
      try {
        fetch()
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Exception) {
        // a failed read must not stand in for a new one.
        drop(own)
        null
      }
    }
    entry = Entry(own, now, load)
    return load
  }

  /** The preferences may have changed, so the next [load] asks the server. */
  @Synchronized
  fun clear() {
    entry = null
  }

  @Synchronized
  private fun drop(number: Int) {
    if (entry?.number == number) entry = null
  }
}

public sealed interface TrackPreferenceChange {
  public data class AudioLanguage(val language: String?) : TrackPreferenceChange

  public data class SubtitleLanguage(val language: String?) : TrackPreferenceChange

  public data class SubtitleMode(val mode: app.navigator.core.SubtitleMode) : TrackPreferenceChange

  public data class Remember(val enabled: Boolean) : TrackPreferenceChange

  public fun applying(preferences: TrackPreferences): TrackPreferences = when (this) {
    is AudioLanguage -> preferences.copy(audioLanguage = language, playDefaultAudio = language == null)
    is SubtitleLanguage -> preferences.copy(subtitleLanguage = language)
    is SubtitleMode -> preferences.copy(subtitleMode = mode)
    is Remember -> preferences.copy(rememberAudio = enabled, rememberSubtitles = enabled)
  }
}

/** The preferences on the server now, for the settings page. */
public suspend fun JellyfinService.trackPreferences(): TrackPreferences {
  // another app may have changed them, so an earlier read is dropped too.
  trackPreferenceMemory.clear()
  return fetchTrackPreferences()
}

// parity: player.prefetch
/**
 * Starts reading the preferences, or joins a read from the last five
 * minutes. A title page calls this early, so Play does not wait for it.
 */
public fun JellyfinService.sharedTrackPreferences(): Deferred<TrackPreferences?> =
  trackPreferenceMemory.load { fetchTrackPreferences() }

/**
 * The preferences for a playback that is ready to start. Null means use the
 * copy in [store]: the server failed, or it took longer than [limit]. A late
 * answer still goes to [store], in [scope], for the next playback.
 */
public suspend fun JellyfinService.playbackTrackPreferences(
  store: TrackPreferenceStore,
  scope: CoroutineScope,
  limit: Duration = PlaybackPrefetchPolicy.trackPreferenceLimit,
): TrackPreferences? {
  val load = sharedTrackPreferences()
  // nothing saved yet: starting without the server's answer would pick the wrong language.
  if (!store.hasSavedPreferences) return load.await()
  val answered = withTimeoutOrNull(limit) {
    load.join()
    true
  } ?: false
  if (answered) return load.await()
  scope.launch {
    // asks again rather than reading load: settings may have changed them since.
    sharedTrackPreferences().await()?.let(store::cache)
  }
  return null
}

private suspend fun JellyfinService.fetchTrackPreferences(): TrackPreferences {
  val user = client.userApi.getCurrentUser().content
  // stands in for URLError(.cannotParseResponse).
  val configuration = user.configuration ?: throw IOException("The server sent no user configuration.")
  return JellyfinService.trackPreferences(configuration)
}

internal fun JellyfinService.Companion.trackPreferences(configuration: UserConfiguration): TrackPreferences =
  // the kotlin sdk types these flags and the mode as required, so swift's fallbacks for a
  // missing value (true, true, true and Default) are not needed here.
  TrackPreferences(
    audioLanguage = configuration.audioLanguagePreference,
    playDefaultAudio = configuration.playDefaultAudioTrack,
    subtitleLanguage = configuration.subtitleLanguagePreference,
    subtitleMode = SubtitleMode.fromRawValue(configuration.subtitleMode.serialName) ?: SubtitleMode.default,
    rememberAudio = configuration.rememberAudioSelections,
    rememberSubtitles = configuration.rememberSubtitleSelections,
  )

public suspend fun JellyfinService.setTrackPreference(change: TrackPreferenceChange) {
  updateUserConfiguration { configuration ->
    // change only the field(s) represented by the edited row.
    when (change) {
      is TrackPreferenceChange.AudioLanguage -> configuration.copy(
        audioLanguagePreference = TrackLanguage.serverCode(change.language) ?: "",
        playDefaultAudioTrack = change.language == null,
      )
      is TrackPreferenceChange.SubtitleLanguage -> configuration.copy(
        subtitleLanguagePreference = TrackLanguage.serverCode(change.language) ?: "",
      )
      is TrackPreferenceChange.SubtitleMode -> configuration.copy(
        // swift leaves the mode nil when the server has no such value; the kotlin sdk
        // requires one, so an unknown mode keeps the current setting.
        subtitleMode = SubtitlePlaybackMode.fromNameOrNull(change.mode.rawValue) ?: configuration.subtitleMode,
      )
      is TrackPreferenceChange.Remember -> configuration.copy(
        rememberAudioSelections = change.enabled,
        rememberSubtitleSelections = change.enabled,
      )
    }
  }
}

internal suspend fun JellyfinService.updateUserConfiguration(change: (UserConfiguration) -> UserConfiguration) {
  try {
    userConfigurationWriter.update {
      val user = client.userApi.getCurrentUser().content
      // stands in for URLError(.cannotParseResponse).
      val configuration = user.configuration ?: throw IOException("The server sent no user configuration.")
      client.userApi.updateUserConfiguration(userId = session.userID.jellyfinUUID(), data = change(configuration))
    }
  } finally {
    // a read that overlaps the write may hold the old values.
    trackPreferenceMemory.clear()
  }
}
