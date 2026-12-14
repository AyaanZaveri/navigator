package app.navigator.ask

import app.navigator.core.AskTitleFacts
import app.navigator.core.CatalogEntry
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.Route
import app.navigator.ui.navigation.TitleArtwork
import java.util.UUID

// Ask Navigator's app-side models, ported from `AskNavigatorActions.swift`
// and `AskNavigatorConversation.swift`. The shared tools, instructions and
// matchers live in :core (AskNavigator.kt, AskNavigatorTools.kt).

/**
 * What the screen under Ask Navigator shows. "Play this" and "who is in
 * it?" mean this title.
 */
data class AskContext(
  /** The provider's title, for facts. */
  val title: app.navigator.core.CatalogTitle? = null,
  /**
   * The library item, for playback. Null when the title is not in the
   * library or nobody is signed in.
   */
  val libraryItem: MediaItem? = null,
) {
  val name: String? get() = title?.name ?: libraryItem?.name

  /** "Severance (2022 show)", for the model's instructions. */
  val label: String?
    get() {
      title?.let { return AskTitleFacts.choiceLabel(it) }
      val item = libraryItem ?: return null
      val kind = if (item.kind == MediaKind.movie) "movie" else "show"
      return item.year?.let { "${item.name} ($it $kind)" } ?: "${item.name} ($kind)"
    }

  companion object {
    val none: AskContext = AskContext()
  }
}

/**
 * Where a finished request takes the person. The overlay closes first, then
 * the app goes there with `router.open(route, artwork = artwork)`. A
 * `Route.Player` starts playback.
 */
data class AskDestination(val route: Route, val artwork: TitleArtwork? = null)

/** One line of the transcript. */
data class AskMessage(
  val role: Role,
  val text: String,
  /**
   * The titles the reply used, shown under it as result rows. A tap
   * opens the title's page.
   */
  val results: List<CatalogEntry> = emptyList(),
  val id: String = UUID.randomUUID().toString(),
) {
  enum class Role {
    person,
    navigator,
  }
}

/** Which model answers. */
enum class AskEngineKind {
  /** Gemini Nano through ML Kit and the AICore system service. Nothing to download in the app. */
  geminiNano,

  /** A small open model that the app downloads and runs with LiteRT-LM. */
  openModel,
}

/**
 * Whether Ask Navigator can run here, and with which model. The Swift app
 * has four states for Apple's model; Android adds the open model the app
 * can download when the system has no usable Gemini Nano.
 */
sealed interface AskAvailability {
  /** Still checking AICore and the model files. Treat as not ready; keep the launcher hidden. */
  data object Checking : AskAvailability

  /** Ready to answer. */
  data class Available(val engine: AskEngineKind) : AskAvailability

  /** The system's Gemini Nano is downloading or getting ready. */
  data object Preparing : AskAvailability

  /**
   * No usable system model, but this device can run the open model, which
   * is not on the device yet. The person chooses to download it. [error]
   * is set after a failed download.
   */
  data class ModelNeeded(val modelName: String, val bytes: Long, val error: String? = null) : AskAvailability

  /** The open model is downloading. */
  data class ModelDownloading(val modelName: String, val downloadedBytes: Long, val totalBytes: Long) : AskAvailability

  /** Neither model can run on this device. The launcher and the setting stay hidden. */
  data object Unsupported : AskAvailability

  /** False only while nothing can ever run here (or the check is still going). */
  val showsLauncher: Boolean get() = this !is Unsupported && this !is Checking
}
