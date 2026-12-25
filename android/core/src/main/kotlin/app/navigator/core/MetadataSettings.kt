package app.navigator.core

import java.io.IOException
import java.io.InterruptedIOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

@Serializable
public enum class MetadataProvider(public val rawValue: String) {
  /**
   * The signed-in library's own details and artwork. Titles outside the
   * library use a connected Seerr, then Cinemeta, and every title while
   * signed out uses Cinemeta.
   */
  @SerialName("jellyfin")
  jellyfin("jellyfin"),

  @SerialName("tmdb")
  tmdb("tmdb"),

  @SerialName("cinemeta")
  cinemeta("cinemeta"),
  ;

  public companion object {
    public fun fromRawValue(raw: String): MetadataProvider? = entries.firstOrNull { it.rawValue == raw }
  }
}

/**
 * Build one with `MetadataPreferences(provider, tmdbToken, mdbListKey)`: blank
 * credentials become null, and TMDB without a token falls back to Cinemeta.
 */
@Serializable
public data class MetadataPreferences private constructor(
  val provider: MetadataProvider,
  val tmdbToken: String? = null,
  val mdbListKey: String? = null,
) {
  /**
   * Each title page and card reads one source. Library titles use the
   * server's details and artwork, never a mix of server and provider.
   */
  val usesLibraryMetadata: Boolean get() = provider == MetadataProvider.jellyfin

  public companion object {
    // the swift init normalizes; a data class constructor cannot, so callers go through invoke.
    public operator fun invoke(
      provider: MetadataProvider = MetadataProvider.jellyfin,
      tmdbToken: String? = null,
      mdbListKey: String? = null,
    ): MetadataPreferences {
      val token = tmdbToken?.nonBlank
      val key = mdbListKey?.nonBlank
      val chosen = if (provider == MetadataProvider.tmdb && token == null) MetadataProvider.cinemeta else provider
      return MetadataPreferences(chosen, token, key)
    }
  }
}

public class MetadataSettings(
  private val service: String = "app.navigator.apple.metadata",
  session: OkHttpClient = NavigatorHttp.default,
  /** The secret store that stands in for the Keychain. */
  private val store: SecureStore = SecureStore.default,
  /** The title cache clients read; null uses `StartupCache.shared`, as the Swift class does. */
  private val cache: StartupCache? = null,
) {
  public enum class Status { loading, ready, unavailable }

  private val _status = MutableStateFlow(Status.loading)
  public val status: StateFlow<Status> = _status.asStateFlow()

  private val _preferences = MutableStateFlow(MetadataPreferences())
  public val preferences: StateFlow<MetadataPreferences> = _preferences.asStateFlow()

  private val _titleRevision = MutableStateFlow(0)
  public val titleRevision: StateFlow<Int> = _titleRevision.asStateFlow()

  private val _tmdbRevision = MutableStateFlow(0)
  public val tmdbRevision: StateFlow<Int> = _tmdbRevision.asStateFlow()

  private val _ratingsRevision = MutableStateFlow(0)
  public val ratingsRevision: StateFlow<Int> = _ratingsRevision.asStateFlow()

  private val _isSaving = MutableStateFlow(false)
  public val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

  /**
   * Called after a save changes which titles the provider returns, so
   * screens that cache titles can load them again.
   */
  public var onTitleRevisionChange: (() -> Unit)? = null

  private val _seerr = MutableStateFlow<SeerrSession?>(null)

  /**
   * The connected Seerr server, which supplies titles outside the library
   * while the source is Jellyfin.
   */
  public val seerr: StateFlow<SeerrSession?> = _seerr.asStateFlow()

  /** The server the saved titles came from, or null for Cinemeta. */
  private var seerrServer: String? = null

  private val session: OkHttpClient = session

  public val client: MetadataClient
    get() = MetadataClient(
      preferences = _preferences.value,
      session = session,
      cache = cache ?: StartupCache.shared,
      titleRevision = _titleRevision.value,
      seerr = _seerr.value,
    )

  /**
   * Follows the Seerr connection. A different server, or none, starts new
   * title caches, so a page does not keep the old source's text and artwork.
   */
  public fun useSeerr(connected: SeerrSession?) {
    _seerr.value = connected
    if (_status.value == Status.ready && matchSeerrServer()) onTitleRevisionChange?.invoke()
  }

  /** True when the change replaces titles that are on screen. */
  private fun matchSeerrServer(): Boolean {
    val server = _seerr.value?.server
    if (seerrServer == server) return false
    val replaces = _preferences.value.usesLibraryMetadata
    val saved = Record(
      version = Record.currentVersion,
      preferences = _preferences.value,
      titleRevision = _titleRevision.value + if (replaces) 1 else 0,
      tmdbRevision = _tmdbRevision.value,
      ratingsRevision = _ratingsRevision.value,
      seerrServer = server,
    )
    // when secure storage fails, this launch still uses the new source and the next one tries again
    runCatching { write(saved) }
    apply(saved)
    return replaces
  }

  public fun restore() {
    if (_isSaving.value) return
    val text = try {
      store.string(storeKey)
    } catch (error: Exception) {
      _status.value = Status.unavailable
      return
    }
    if (text == null) {
      apply(Record(version = Record.currentVersion, preferences = MetadataPreferences(), titleRevision = 0, tmdbRevision = 0, ratingsRevision = 0))
      matchSeerrServer()
      return
    }
    val saved = runCatching { recordJson.decodeFromString(Record.serializer(), text) }.getOrNull()
    if (saved == null) {
      _status.value = Status.unavailable
      return
    }
    apply(saved)
    // seerr connects before this storage opens, and the app has not drawn a title yet
    matchSeerrServer()
  }

  public suspend fun save(updated: MetadataPreferences) {
    if (_status.value != Status.ready || _isSaving.value) throw SettingsError.Busy
    _isSaving.value = true
    try {
      val current = _preferences.value
      val next = MetadataPreferences(provider = updated.provider, tmdbToken = updated.tmdbToken, mdbListKey = updated.mdbListKey)
      val validation = MetadataClient(preferences = next, session = session)
      // both checks run at once; the TMDB result is awaited first, as `try await (tmdb, ratings)` does.
      coroutineScope {
        val tmdb = async {
          runCatchingCancellable {
            if (next.tmdbToken != current.tmdbToken) {
              CredentialError.naming(CredentialError.Provider.tmdb) { validation.validateTMDBToken() }
            }
          }
        }
        val ratings = async {
          runCatchingCancellable {
            if (next.mdbListKey != current.mdbListKey) {
              CredentialError.naming(CredentialError.Provider.mdbList) { validation.validateMDBListKey() }
            }
          }
        }
        tmdb.await().getOrThrow()
        ratings.await().getOrThrow()
      }
      currentCoroutineContext().ensureActive()

      val titleRevision = _titleRevision.value
      val saved = Record(
        version = Record.currentVersion,
        preferences = next,
        titleRevision = titleRevision +
          if (next.provider != current.provider || (next.provider == MetadataProvider.tmdb && next.tmdbToken != current.tmdbToken)) 1 else 0,
        tmdbRevision = _tmdbRevision.value + if (next.tmdbToken != current.tmdbToken) 1 else 0,
        ratingsRevision = _ratingsRevision.value + if (next.mdbListKey != current.mdbListKey) 1 else 0,
        seerrServer = seerrServer,
      )
      val titlesChanged = saved.titleRevision != titleRevision
      write(saved)
      apply(saved)
      if (titlesChanged) onTitleRevisionChange?.invoke()
    } finally {
      _isSaving.value = false
    }
  }

  /**
   * A failed credential check in mobile's words (`mobile/lib/metadata-api.ts`),
   * naming the provider.
   */
  public class CredentialError internal constructor(provider: Provider, error: Throwable) :
    Exception(describe(provider, error)) {
    public enum class Provider(public val rawValue: String) {
      tmdb("TMDB"),
      mdbList("MDBList"),
    }

    public val errorDescription: String? get() = message

    override fun equals(other: Any?): Boolean = other is CredentialError && other.message == message

    override fun hashCode(): Int = message.hashCode()

    internal companion object {
      fun describe(provider: Provider, error: Throwable): String {
        val name = provider.rawValue
        return when (error) {
          is CatalogError.InvalidCredential ->
            if (provider == Provider.tmdb) "Enter your TMDB read access token." else "Enter your MDBList API key."
          is CatalogError.RejectedCredential ->
            if (provider == Provider.tmdb) "TMDB did not accept this read access token." else "MDBList did not accept this API key."
          // URLError.timedOut: socket and call timeouts both arrive as InterruptedIOException.
          is InterruptedIOException -> "$name request timed out. Try again."
          is IOException -> "Could not reach $name. Check your connection and try again."
          else -> "$name could not complete this request. Try again."
        }
      }

      suspend fun naming(provider: Provider, check: suspend () -> Unit) {
        try {
          check()
        } catch (cancel: CancellationException) {
          throw cancel
        } catch (error: Throwable) {
          throw CredentialError(provider, error)
        }
      }
    }
  }

  public sealed class SettingsError(message: String) : Exception(message) {
    public data object Busy : SettingsError("Metadata settings are busy. Try again.")

    public data object SecureStorage : SettingsError("Could not save metadata settings securely.")
  }

  @Serializable
  private data class Record(
    val version: Int? = null,
    val preferences: MetadataPreferences,
    val titleRevision: Int,
    val tmdbRevision: Int,
    val ratingsRevision: Int,
    /** Absent in records from before Seerr supplied titles. */
    val seerrServer: String? = null,
  ) {
    companion object {
      /**
       * 2 added the Jellyfin source. Older records chose Cinemeta only
       * because it was the default, so they move to Jellyfin.
       */
      const val currentVersion = 2
    }
  }

  // the keychain item is service plus the "providers" account; one store key carries both,
  // as KeychainStore does. the store decides how the secret is protected on the device.
  private val storeKey: String get() = "$service/providers"

  private fun apply(record: Record) {
    val migrates = (record.version ?: 1) < 2 && record.preferences.provider == MetadataProvider.cinemeta
    _preferences.value = MetadataPreferences(
      provider = if (migrates) MetadataProvider.jellyfin else record.preferences.provider,
      tmdbToken = record.preferences.tmdbToken,
      mdbListKey = record.preferences.mdbListKey,
    )
    // A moved source must not reuse caches saved for the old one.
    _titleRevision.value = maxOf(0, record.titleRevision) + if (migrates) 1 else 0
    _tmdbRevision.value = maxOf(0, record.tmdbRevision)
    _ratingsRevision.value = maxOf(0, record.ratingsRevision)
    seerrServer = record.seerrServer
    _status.value = Status.ready
  }

  private fun write(record: Record) {
    val text = recordJson.encodeToString(Record.serializer(), record)
    try {
      store.setString(text, storeKey)
    } catch (error: Exception) {
      throw SettingsError.SecureStorage
    }
  }

  private companion object {
    // JSONEncoder and JSONDecoder: unknown keys are skipped, nil values are left out.
    val recordJson: Json = Json {
      ignoreUnknownKeys = true
      explicitNulls = false
    }
  }
}
