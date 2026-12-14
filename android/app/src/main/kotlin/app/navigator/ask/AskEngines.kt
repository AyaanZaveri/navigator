package app.navigator.ask

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient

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

  /**
   * Checks AICore and the model file again and updates [availability].
   * The app calls it at launch and each time Ask Navigator opens. Returns
   * at once; the check runs on [scope].
   */
  fun refresh() {
    // filled in by the engine work
    _availability.value = AskAvailability.Unsupported
  }

  /** The engine to answer with now, or null when [availability] is not [AskAvailability.Available]. */
  fun engine(): AskEngine? = null

  /** Starts downloading the open model, after the person agreed. Progress shows in [availability]. */
  fun downloadModel() {}

  /** Stops a running download and deletes the partial file. */
  fun cancelDownload() {}

  /** Deletes the downloaded open model to free space. */
  fun deleteModel() {}
}

/** The downloadable open model, as Settings and the download prompt show it. */
data class AskOpenModelInfo(
  /** A short display name, such as "Qwen3 0.6B". */
  val name: String,
  /** The download size in bytes. */
  val bytes: Long,
  /** True when the file is on the device. */
  val downloaded: Boolean,
)
