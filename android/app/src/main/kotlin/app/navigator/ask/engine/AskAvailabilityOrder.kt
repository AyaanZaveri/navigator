package app.navigator.ask.engine

import app.navigator.ask.AskAvailability
import app.navigator.ask.AskEngineKind

/** What the system's Gemini Nano offers this app. */
enum class AskNanoState {
  /** On the device and calls functions. */
  usable,

  /** Downloading or getting ready; it may or may not call functions after. */
  preparing,

  /** Missing, or a version without function calling. */
  notUsable,
}

/** Where the downloadable open model stands on this device. */
sealed interface AskOpenModelState {
  /** The device cannot run any open model (not arm64, or too little memory). */
  data object Unsupported : AskOpenModelState

  /** The file is not on the device. [error] explains the last failed download. */
  data class NotDownloaded(val spec: AskOpenModelSpec, val error: String? = null) : AskOpenModelState

  data class Downloading(val spec: AskOpenModelSpec, val downloadedBytes: Long, val totalBytes: Long) : AskOpenModelState

  data class Downloaded(val spec: AskOpenModelSpec) : AskOpenModelState
}

/** The one place that orders the two models into an [AskAvailability]. */
object AskAvailabilityOrder {
  /**
   * Gemini Nano when it calls functions, else the open model when its
   * file is here, else whichever state leads to one of them: Nano
   * getting ready, the open model downloading, the open model to
   * download, and last, nothing.
   */
  fun availability(nano: AskNanoState, open: AskOpenModelState): AskAvailability =
    when {
      nano == AskNanoState.usable -> AskAvailability.Available(AskEngineKind.geminiNano)
      open is AskOpenModelState.Downloaded -> AskAvailability.Available(AskEngineKind.openModel)
      nano == AskNanoState.preparing -> AskAvailability.Preparing
      open is AskOpenModelState.Downloading -> AskAvailability.ModelDownloading(open.spec.name, open.downloadedBytes, open.totalBytes)
      open is AskOpenModelState.NotDownloaded -> AskAvailability.ModelNeeded(open.spec.name, open.spec.bytes, open.error)
      else -> AskAvailability.Unsupported
    }
}
