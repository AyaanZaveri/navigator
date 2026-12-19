package app.navigator.ask

import android.util.Log
import app.navigator.ask.engine.MlKitAskEngine
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.prompt.GenerativeModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

private const val LOG_TAG = "AskEngines"

/**
 * Finds the system model Ask Navigator runs on. `AppContainer.askEngines`
 * holds the one instance.
 *
 * Ask Navigator runs only on Gemini Nano through ML Kit, when the system
 * model calls functions. Like iOS, which needs Apple Intelligence, phones
 * without it do not show Ask Navigator. The app ships no model of its own.
 */
class AskEngines(
  /** Lives as long as the app; checks and Nano's download watch run here. */
  private val scope: CoroutineScope,
) {
  private val _availability = MutableStateFlow<AskAvailability>(AskAvailability.Checking)

  /** What Ask Navigator can do on this device right now. */
  val availability: StateFlow<AskAvailability> = _availability.asStateFlow()

  // guarded by lock: the ui calls in on the main thread, the eval from others
  private val lock = Any()
  private var mlKit: MlKitAskEngine? = null
  private var refreshJob: Job? = null
  private var nanoDownloadJob: Job? = null
  private var nanoDownloadFailed = false

  /**
   * Checks AICore again and updates [availability]. The app calls it at
   * launch and each time Ask Navigator opens. Returns at once; the check
   * runs on [scope].
   */
  fun refresh() {
    synchronized(lock) {
      if (refreshJob?.isActive == true) return
      refreshJob = scope.launch { check() }
    }
  }

  private suspend fun check() {
    val status = MlKitAskEngine.check()
    val now =
      synchronized(lock) {
        when (status) {
          is MlKitAskEngine.Status.Usable -> {
            // keep the first engine: open sessions hold its client
            if (mlKit == null) mlKit = status.engine else runCatching { status.engine.close() }
            AskAvailability.Available
          }
          is MlKitAskEngine.Status.Preparing -> {
            if (nanoDownloadFailed) {
              runCatching { status.model.close() }
              AskAvailability.Unsupported
            } else {
              watchNanoDownload(status.model)
              AskAvailability.Preparing
            }
          }
          // a kept engine is not closed: a session may still hold its client
          MlKitAskEngine.Status.NotUsable -> AskAvailability.Unsupported
        }
      }
    _availability.value = now
  }

  /** Follows AICore's Gemini Nano download and checks again when it ends. Caller holds [lock]. */
  private fun watchNanoDownload(model: GenerativeModel) {
    if (nanoDownloadJob?.isActive == true) {
      runCatching { model.close() }
      return
    }
    nanoDownloadJob =
      scope.launch {
        var failed = false
        try {
          model.download()
            .takeWhile { status ->
              if (status is DownloadStatus.DownloadFailed) {
                failed = true
                Log.w(LOG_TAG, "gemini nano download failed: ${status.e.message}")
              }
              status !is DownloadStatus.DownloadCompleted && status !is DownloadStatus.DownloadFailed
            }
            .collect {}
        } catch (cancel: CancellationException) {
          throw cancel
        } catch (error: Exception) {
          failed = true
          Log.w(LOG_TAG, "gemini nano download failed: ${error.message}")
        } finally {
          runCatching { model.close() }
        }
        synchronized(lock) {
          // a failed download would otherwise restart at every check
          if (failed) nanoDownloadFailed = true
        }
        refresh()
      }
  }

  /** The engine to answer with now, or null when [availability] is not [AskAvailability.Available]. */
  fun engine(): AskEngine? {
    if (availability.value != AskAvailability.Available) return null
    return synchronized(lock) { mlKit }
  }
}
