package app.navigator.ui.signin

import app.navigator.core.AppModel
import app.navigator.core.JellyfinService
import app.navigator.core.MetadataSettings
import app.navigator.core.QuickConnectCode
import app.navigator.core.QuickConnectError
import app.navigator.core.ResolvedServer
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The sign-in calls the form makes. [AppModel] does the real work through
 * [AppModelSignInBackend]; tests and previews pass a fake.
 */
interface SignInBackend {
  /** Password sign-in. Saves the session to the secure store on success. */
  suspend fun signIn(address: String, username: String, password: String)

  /** The Jellyfin server behind what the person typed. */
  suspend fun resolveServer(address: String): ResolvedServer

  // parity: account.quick-connect
  /** True when the server offers Quick Connect. */
  suspend fun isQuickConnectEnabled(server: ResolvedServer): Boolean

  /** A new Quick Connect code to show. */
  suspend fun initiateQuickConnect(server: ResolvedServer): QuickConnectCode

  /** Waits for approval of [code], then signs in and saves the session. */
  suspend fun signIn(code: QuickConnectCode, server: ResolvedServer)
}

/** [SignInBackend] on the app's [AppModel]. Credentials go only to its secure store. */
class AppModelSignInBackend(private val model: AppModel) : SignInBackend {
  override suspend fun signIn(address: String, username: String, password: String) =
    model.signIn(address = address, username = username, password = password)

  override suspend fun resolveServer(address: String): ResolvedServer = model.resolveServer(address)

  override suspend fun isQuickConnectEnabled(server: ResolvedServer): Boolean = model.isQuickConnectEnabled(server)

  override suspend fun initiateQuickConnect(server: ResolvedServer): QuickConnectCode = model.initiateQuickConnect(server)

  override suspend fun signIn(code: QuickConnectCode, server: ResolvedServer) = model.signIn(code, server)
}

/**
 * A failure to show. [message] is the core module's person-facing text;
 * null means the UI shows its generic "try again" line, because the error
 * came from somewhere that has no words a person can act on.
 */
data class SignInError(val message: String?)

/**
 * The message a person can act on for [error], or null for errors whose
 * text is technical (raw HTTP or SDK failures). Only `:core` error types
 * carry person-facing text, as `localizedDescription` does in Swift.
 */
fun personFacingMessage(error: Throwable): String? = when (error) {
  is JellyfinService.ServiceError,
  is QuickConnectError,
  is MetadataSettings.CredentialError,
  is MetadataSettings.SettingsError,
  -> error.message
  else -> null
}

/**
 * The state behind `SignInForm` and its Quick Connect panel, ported from
 * the `@State` in `SignInView.swift`. The text itself stays in the
 * composable's `TextFieldState`s (so it survives recreation and never
 * lands in a log); this class gets the values when it needs them.
 *
 * Runs its work in [scope], which the composable owns, so closing the
 * sheet cancels discovery, sign-in and Quick Connect polling.
 */
class SignInController(
  private val backend: SignInBackend,
  private val scope: CoroutineScope,
  private val discoveryDelay: Duration = 600.milliseconds,
  private val onSignedIn: () -> Unit = {},
) {
  enum class Field { address, username, password }

  data class State(
    val working: Boolean = false,
    val error: SignInError? = null,
    /** The required field that was empty on the last press of Sign in. */
    val missing: Field? = null,
    /** Goes up on each missing-field press, so the field shakes again. */
    val shakes: Int = 0,
    /** The server behind the typed address, when it offers Quick Connect. */
    val quickConnectServer: ResolvedServer? = null,
    /** True while the Quick Connect code shows in place of the fields. */
    val usingQuickConnect: Boolean = false,
  )

  /** The Quick Connect panel: the issued code, or the error that ended it. */
  data class QuickConnectStatus(
    val code: QuickConnectCode? = null,
    val error: SignInError? = null,
  )

  private val _state = MutableStateFlow(State())
  val state: StateFlow<State> = _state.asStateFlow()

  private val _quickConnect = MutableStateFlow(QuickConnectStatus())
  val quickConnect: StateFlow<QuickConnectStatus> = _quickConnect.asStateFlow()

  private var discovery: Job? = null
  private var quickConnectJob: Job? = null

  /**
   * Looks up the server a moment after the address stops changing, and
   * offers Quick Connect when it is turned on there. A new address cancels
   * the lookup. Failures stay quiet: password sign-in reports an
   * unreachable server itself.
   */
  fun addressChanged(address: String) {
    discovery?.cancel()
    _state.update { it.copy(quickConnectServer = null) }
    if (address.isBlank()) return
    discovery = scope.launch {
      try {
        delay(discoveryDelay)
        val server = backend.resolveServer(address)
        if (!backend.isQuickConnectEnabled(server)) return@launch
        ensureActive()
        _state.update { it.copy(quickConnectServer = server) }
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Throwable) {
        // password sign-in reports an unreachable server itself.
      }
    }
  }

  /** The person typed in [field]: clear the stale error and the red tint. */
  fun edited(field: Field) {
    _state.update { it.copy(error = null, missing = if (it.missing == field) null else it.missing) }
  }

  /**
   * Signs in with a password. Returns the empty required field to focus
   * instead, or null when the request started (or one is already running).
   */
  fun submit(address: String, username: String, password: String): Field? {
    if (_state.value.working) return null
    val missing = when {
      address.isBlank() -> Field.address
      username.isBlank() -> Field.username
      else -> null
    }
    if (missing != null) {
      _state.update { it.copy(error = null, missing = missing, shakes = it.shakes + 1) }
      return missing
    }
    _state.update { it.copy(working = true, error = null, missing = null) }
    scope.launch {
      try {
        backend.signIn(address = address, username = username, password = password)
        _state.update { it.copy(working = false) }
        onSignedIn()
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Throwable) {
        _state.update { it.copy(working = false, error = SignInError(personFacingMessage(error))) }
      }
    }
    return null
  }

  /** Shows the Quick Connect code in place of the fields and starts polling. */
  fun showQuickConnect() {
    val current = _state.value
    if (current.quickConnectServer == null || current.working) return
    _state.update { it.copy(error = null, missing = null, usingQuickConnect = true) }
    startQuickConnect()
  }

  /** Back to the password form. Stops polling. */
  fun showPasswordForm() {
    quickConnectJob?.cancel()
    quickConnectJob = null
    _state.update { it.copy(usingQuickConnect = false) }
  }

  /** "Get a new code": starts Quick Connect again after an error. */
  fun retryQuickConnect() {
    if (_state.value.usingQuickConnect) startQuickConnect()
  }

  private fun startQuickConnect() {
    val server = _state.value.quickConnectServer ?: return
    quickConnectJob?.cancel()
    _quickConnect.value = QuickConnectStatus()
    quickConnectJob = scope.launch {
      try {
        val issued = backend.initiateQuickConnect(server)
        _quickConnect.value = QuickConnectStatus(code = issued)
        backend.signIn(issued, server)
        onSignedIn()
      } catch (cancel: CancellationException) {
        // back, or the sheet closing, stopped polling.
        throw cancel
      } catch (error: Throwable) {
        _quickConnect.value = QuickConnectStatus(error = SignInError(personFacingMessage(error)))
      }
    }
  }
}
