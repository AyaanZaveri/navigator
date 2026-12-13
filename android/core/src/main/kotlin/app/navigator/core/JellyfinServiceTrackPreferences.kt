package app.navigator.core

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

public suspend fun JellyfinService.trackPreferences(): TrackPreferences {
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
  userConfigurationWriter.update {
    val user = client.userApi.getCurrentUser().content
    // stands in for URLError(.cannotParseResponse).
    val configuration = user.configuration ?: throw IOException("The server sent no user configuration.")
    client.userApi.updateUserConfiguration(userId = session.userID.jellyfinUUID(), data = change(configuration))
  }
}
