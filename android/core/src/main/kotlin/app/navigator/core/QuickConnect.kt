package app.navigator.core

import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.FileSystemException
import kotlin.math.max
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.exception.InvalidContentException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.SecureConnectionException
import org.jellyfin.sdk.api.client.exception.TimeoutException

/**
 * Jellyfin Quick Connect rules that do not touch the network: code
 * formatting, the polling schedule and how server answers turn into errors.
 * `JellyfinServiceQuickConnect.kt` makes the calls.
 */
public object QuickConnect {
  /** Jellyfin codes are six digits. */
  public const val codeLength: Int = 6

  /**
   * The digits of what the user typed, at most six. Spaces, dashes and
   * other characters drop out, so a pasted "123 456" still works.
   */
  public fun normalizedCode(input: String): String =
    input.filter { it in '0'..'9' }.take(codeLength)

  /** True when the input holds a whole code. */
  public fun isComplete(input: String): Boolean = normalizedCode(input).length == codeLength

  /**
   * The code with a space between digits, so TalkBack reads "1 2 3"
   * instead of "one hundred twenty-three".
   */
  public fun spokenCode(code: String): String = code.toList().joinToString(" ")
}

/** A code the server issued to this device, with the secret that tracks it. */
public data class QuickConnectCode(
  /** The six digits the user enters on a signed-in device. */
  val code: String,
  /** The private value this device polls with. Never shown. */
  val secret: String,
)

/** Where a waiting Quick Connect request stands. */
public enum class QuickConnectState {
  /** No signed-in device has approved the code yet. */
  waiting,

  /** A signed-in device approved the code. Authenticate next. */
  approved,
  ;

  public companion object {
    /** The state from the server's `Authenticated` flag. */
    public operator fun invoke(authenticated: Boolean?): QuickConnectState =
      if (authenticated == true) approved else waiting
  }
}

/** What can go wrong with Quick Connect, in words a person can act on. */
public sealed class QuickConnectError(message: String) : Exception(message) {
  /** The server has Quick Connect turned off. */
  public data object Disabled : QuickConnectError("Quick Connect is turned off on this server.")

  /** The server no longer knows the code: it expired or was used. */
  public data object Expired : QuickConnectError("This code expired. Get a new code to try again.")

  /** No device is waiting with that code (when you authorize a device). */
  public data object UnknownCode : QuickConnectError("No device is waiting with that code. Check the code and try again.")

  /** The signed-in account may not authorize that request. */
  public data object NotAllowed :
    QuickConnectError("Your account cannot authorize that device. Ask a server administrator for access.")

  /** The code is not six digits. */
  public data object IncompleteCode : QuickConnectError("Enter the 6-digit code.")

  /** The server answered in a way Navigator did not expect. */
  public data object Rejected : QuickConnectError("The server did not accept the request. Try again.")

  /** The server could not be reached. */
  public data object Unreachable :
    QuickConnectError("Navigator could not reach the server. Check your connection and try again.")

  /**
   * The step a server answer belongs to. The same status means different
   * things at each step.
   */
  public enum class Step {
    initiate,
    poll,
    authenticate,
    authorize,
  }

  public companion object {
    /** The error for an HTTP status the server returned at a step. */
    public fun forStatus(status: Int, step: Step): QuickConnectError = when {
      // Initiate answers 401 when Quick Connect is off.
      step == Step.initiate && (status == 401 || status == 403) -> Disabled
      // The secret is unknown: the request expired or was already used.
      (step == Step.poll || step == Step.authenticate) && status == 404 -> Expired
      step == Step.poll && (status == 401 || status == 403) -> Disabled
      // Authenticate answers 400 or 401 when the request is not approved
      // or no longer valid.
      step == Step.authenticate && (status == 400 || status == 401 || status == 403) -> Expired
      step == Step.authorize && status == 404 -> UnknownCode
      step == Step.authorize && status == 401 -> Disabled
      step == Step.authorize && status == 403 -> NotAllowed
      status >= 500 -> Unreachable
      else -> Rejected
    }

    /** The error for a transport failure, such as no network or a timeout. */
    // swift checks for URLError. the kotlin sdk wraps okhttp's IOExceptions in its own
    // exceptions, so those count as transport failures too. bad statuses and bodies do not.
    // file errors are IOExceptions on the jvm but are not URLErrors in swift, so they stay nil.
    public fun forTransport(error: Throwable): QuickConnectError? = when (error) {
      is FileNotFoundException, is FileSystemException -> null
      is IOException -> Unreachable
      is TimeoutException, is SecureConnectionException -> Unreachable
      is InvalidStatusException, is InvalidContentException -> null
      is ApiClientException -> if (error.cause is IOException) Unreachable else null
      else -> null
    }
  }
}

/** How often and how long to poll for approval. */
public data class QuickConnectPolling(
  /** The wait between two state checks. */
  val interval: Duration,
  /** Network failures in a row before polling gives up. */
  val maxConsecutiveFailures: Int,
  /** How long a code lives. Jellyfin drops a request after 10 minutes. */
  val lifetime: Duration,
) {
  /** The number of checks that fit in the lifetime, at least one. */
  val maxAttempts: Int
    get() = max(1, (lifetime / interval).toInt())

  /**
   * Checks the state until a device approves the code. Waits `interval`
   * before each check. A network failure is retried until
   * `maxConsecutiveFailures` happen in a row; any other error ends the
   * wait at once. Throws `CancellationException` when the coroutine is
   * cancelled (the screen went away or the user cancelled), and `Expired`
   * when the lifetime runs out.
   */
  public suspend fun waitForApproval(
    sleep: suspend (Duration) -> Unit = { delay(it) },
    check: suspend () -> QuickConnectState,
  ) {
    var failures = 0
    repeat(maxAttempts) {
      sleep(interval)
      currentCoroutineContext().ensureActive()
      try {
        if (check() == QuickConnectState.approved) return
        failures = 0
      } catch (error: QuickConnectError.Unreachable) {
        failures += 1
        if (failures >= maxConsecutiveFailures) throw error
      }
    }
    throw QuickConnectError.Expired
  }

  public companion object {
    /**
     * A check every 1.5 seconds, so approval lands within about the time
     * the drawer takes to close. Each check is one small request. Eight
     * failures in a row (about 12 seconds) ride out a brief network drop.
     */
    public val standard: QuickConnectPolling =
      QuickConnectPolling(interval = 1500.milliseconds, maxConsecutiveFailures = 8, lifetime = 600.seconds)
  }
}
