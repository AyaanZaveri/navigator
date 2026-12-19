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

/**
 * Whether Ask Navigator can run here, ported from the Swift app's four
 * states for Apple's model. Android runs on Gemini Nano and has no
 * "turn it on" state: AICore manages Nano.
 */
sealed interface AskAvailability {
  /** Still checking AICore. Treat as not ready; keep the launcher hidden. */
  data object Checking : AskAvailability

  /** Gemini Nano is ready to answer. */
  data object Available : AskAvailability

  /** The system's Gemini Nano is downloading or getting ready. */
  data object Preparing : AskAvailability

  /** No Gemini Nano that calls functions. The launcher and the setting stay hidden. */
  data object Unsupported : AskAvailability

  /** False only while nothing can run here (or the check is still going). */
  val showsLauncher: Boolean get() = this !is Unsupported && this !is Checking
}
