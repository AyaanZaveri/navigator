package app.navigator.ask

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import app.navigator.ask.engine.AskAvailabilityOrder
import app.navigator.ask.engine.AskDeviceProfile
import app.navigator.ask.engine.AskModelDownloadException
import app.navigator.ask.engine.AskModelStore
import app.navigator.ask.engine.AskNanoState
import app.navigator.ask.engine.AskOpenModelSpec
import app.navigator.ask.engine.AskOpenModelState
import app.navigator.ask.engine.AskOpenModels
import app.navigator.ask.engine.LiteRtAskEngine
import app.navigator.ask.engine.MlKitAskEngine
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.prompt.GenerativeModel
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

private const val LOG_TAG = "AskEngines"

/**
 * Picks the model Ask Navigator runs on and owns the open model's file.
 * `AppContainer.askEngines` holds the one instance.
 *
 * The order: Gemini Nano through ML Kit when the system model supports
 * function calling; else the downloaded open model when its file is on the
 * device; else the states that lead to one of them ([AskAvailability]).
 *
 * PUBLIC API CONTRACT: the UI and the conversation use only the members
 * below. The engine work fills in the bodies and may add private members.
 */
class AskEngines(
  private val context: Context,
  private val http: OkHttpClient,
  /** Lives as long as the app; checks and downloads run here. */
  private val scope: CoroutineScope,
) {
  private val _availability = MutableStateFlow<AskAvailability>(AskAvailability.Checking)

  /** What Ask Navigator can do on this device right now. */
  val availability: StateFlow<AskAvailability> = _availability.asStateFlow()

  private val _openModel = MutableStateFlow<AskOpenModelInfo?>(null)

  /** The open model's name, size and whether it is on the device, for Settings. Null when the device cannot run it. */
  val openModel: StateFlow<AskOpenModelInfo?> = _openModel.asStateFlow()

  private val app: Context = context.applicationContext

  /** The open model this device gets, or null when it can run none. */
  private val spec: AskOpenModelSpec? by lazy { AskOpenModels.choose(AskDeviceProfile.current(app)) }
  private val store: AskModelStore by lazy { AskModelStore(AskModelStore.directory(app.filesDir), http) }

  // guarded by lock: the ui calls in on the main thread, the eval and downloads from others
  private val lock = Any()
  private var nano: AskNanoState = AskNanoState.notUsable
  private var open: AskOpenModelState = AskOpenModelState.Unsupported
  private var mlKit: MlKitAskEngine? = null
  private var liteRt: LiteRtAskEngine? = null
  private var refreshJob: Job? = null
  private var nanoDownloadJob: Job? = null
  private var nanoDownloadFailed = false
  private var downloadJob: Job? = null

  init {
    // unload the open model when the app goes to the background or memory runs low; it reloads on the next question
    app.registerComponentCallbacks(
      object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
          if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) synchronized(lock) { liteRt }?.releaseMemory()
        }

        override fun onConfigurationChanged(newConfig: Configuration) {}

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
          synchronized(lock) { liteRt }?.releaseMemory()
        }
      },
    )
  }

  /**
   * Checks AICore and the model file again and updates [availability].
   * The app calls it at launch and each time Ask Navigator opens. Returns
   * at once; the check runs on [scope].
   */
  fun refresh() {
    synchronized(lock) {
      if (refreshJob?.isActive == true) return
      refreshJob = scope.launch { check() }
    }
  }

  private suspend fun check() {
    val status = MlKitAskEngine.check()
    val openNow = withContext(Dispatchers.IO) { fileState() }
    synchronized(lock) {
      nano =
        when (status) {
          is MlKitAskEngine.Status.Usable -> {
            // keep the first engine: open sessions hold its client
            if (mlKit == null) mlKit = status.engine else runCatching { status.engine.close() }
            AskNanoState.usable
          }
          is MlKitAskEngine.Status.Preparing -> {
            if (nanoDownloadFailed) {
              runCatching { status.model.close() }
              AskNanoState.notUsable
            } else {
              watchNanoDownload(status.model)
              AskNanoState.preparing
            }
          }
          // a kept engine is not closed: a session may still hold its client
          MlKitAskEngine.Status.NotUsable -> AskNanoState.notUsable
        }
      // a running download owns the open model's state
      if (downloadJob?.isActive != true) open = openNow
    }
    publish()
  }

  /** The open model's state from the files on disk. */
  private fun fileState(): AskOpenModelState {
    val spec = spec ?: return AskOpenModelState.Unsupported
    val error = (synchronized(lock) { open } as? AskOpenModelState.NotDownloaded)?.error
    return if (store.isDownloaded(spec)) AskOpenModelState.Downloaded(spec) else AskOpenModelState.NotDownloaded(spec, error)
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

  private fun publish() {
    val (nanoNow, openNow) = synchronized(lock) { nano to open }
    _availability.value = AskAvailabilityOrder.availability(nanoNow, openNow)
    _openModel.value = spec?.let { AskOpenModelInfo(name = it.name, bytes = it.bytes, downloaded = openNow is AskOpenModelState.Downloaded) }
  }

  /** The engine to answer with now, or null when [availability] is not [AskAvailability.Available]. */
  fun engine(): AskEngine? {
    val available = availability.value as? AskAvailability.Available ?: return null
    return synchronized(lock) {
      when (available.engine) {
        AskEngineKind.geminiNano -> mlKit
        AskEngineKind.openModel -> {
          val spec = spec ?: return@synchronized null
          liteRt?.takeIf { it.spec == spec }
            ?: LiteRtAskEngine(
              modelFile = store.file(spec),
              spec = spec,
              cacheDir = File(app.cacheDir, "litertlm"),
            ).also { liteRt = it }
        }
      }
    }
  }

  /** Starts downloading the open model, after the person agreed. Progress shows in [availability]. */
  fun downloadModel() {
    val spec = spec ?: return
    synchronized(lock) {
      if (downloadJob?.isActive == true) return
      if (open is AskOpenModelState.Downloaded) return
      open = AskOpenModelState.Downloading(spec, 0, spec.bytes)
      downloadJob =
        scope.launch {
          val result =
            try {
              store.deleteOthers(spec)
              store.download(spec) { downloaded, total ->
                synchronized(lock) { open = AskOpenModelState.Downloading(spec, downloaded, total) }
                publish()
              }
              AskOpenModelState.Downloaded(spec)
            } catch (cancel: CancellationException) {
              withContext(NonCancellable) { store.deletePartial(spec) }
              synchronized(lock) { open = AskOpenModelState.NotDownloaded(spec) }
              publish()
              throw cancel
            } catch (error: AskModelDownloadException) {
              Log.w(LOG_TAG, "model download failed: ${error.message}")
              AskOpenModelState.NotDownloaded(spec, downloadError(error))
            } catch (error: Exception) {
              Log.w(LOG_TAG, "model download failed: ${error.message}")
              AskOpenModelState.NotDownloaded(spec, GENERIC_DOWNLOAD_ERROR)
            }
          synchronized(lock) { open = result }
          publish()
        }
    }
    publish()
  }

  /** Stops a running download and deletes the partial file. */
  fun cancelDownload() {
    synchronized(lock) { downloadJob }?.cancel()
  }

  /** Deletes the downloaded open model to free space. */
  fun deleteModel() {
    val spec = spec ?: return
    val engine =
      synchronized(lock) {
        downloadJob?.cancel()
        liteRt.also { liteRt = null }
      }
    engine?.close()
    scope.launch {
      store.delete(spec)
      synchronized(lock) { open = AskOpenModelState.NotDownloaded(spec) }
      publish()
    }
  }

  private fun downloadError(error: AskModelDownloadException): String =
    when (error.kind) {
      AskModelDownloadException.Kind.noSpace -> "Not enough free space. Free up ${formatBytes(error.neededBytes)} and try again."
      AskModelDownloadException.Kind.corrupt -> "The downloaded file was damaged. Try again."
      AskModelDownloadException.Kind.network -> GENERIC_DOWNLOAD_ERROR
    }

  private fun formatBytes(bytes: Long): String = android.text.format.Formatter.formatShortFileSize(app, bytes)

  private companion object {
    const val GENERIC_DOWNLOAD_ERROR = "The download stopped. Check your connection and try again."
  }
}

/** The downloadable open model, as Settings and the download prompt show it. */
data class AskOpenModelInfo(
  /** A short display name, such as "LFM2.5 350M". */
  val name: String,
  /** The download size in bytes. */
  val bytes: Long,
  /** True when the file is on the device. */
  val downloaded: Boolean,
)
