package app.navigator.ui.ask

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import app.navigator.ask.AskContext
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.MediaKind
import app.navigator.ui.title.TitleState
import java.util.UUID

// parity: ask.page-context
/**
 * The titles on screen that Ask Navigator can talk about, newest first,
 * ported from `AskContextTracker` in `AskNavigatorTab.swift`. Each title
 * page reports itself while it is composed, so Navigator knows "play this"
 * means the page under it.
 */
class AskContextTracker {
  private data class Entry(val id: String, val context: AskContext)

  private val entries = mutableListOf<Entry>()

  /** The newest page's title, or [AskContext.none]. */
  val current: AskContext get() = entries.lastOrNull()?.context ?: AskContext.none

  /** Adds the page [id] on top, or updates it in place when it already reported. */
  fun report(context: AskContext, id: String) {
    val index = entries.indexOfFirst { it.id == id }
    if (index >= 0) entries[index] = Entry(id, context) else entries += Entry(id, context)
  }

  fun remove(id: String) {
    entries.removeAll { it.id == id }
  }
}

/** The shell's tracker. Null in previews and outside the shell. */
val LocalAskContextTracker = staticCompositionLocalOf<AskContextTracker?> { null }

/**
 * Tells Ask Navigator which title this screen shows, as the Swift
 * `.askContext(_:)` modifier does. Call it from a page's composition.
 */
@Composable
fun ReportAskContext(context: AskContext) {
  val tracker = LocalAskContextTracker.current ?: return
  val id = remember { UUID.randomUUID().toString() }
  // navigation 3 composes only the visible page, so composed means visible, as swift's onAppear.
  DisposableEffect(tracker, id) { onDispose { tracker.remove(id) } }
  // details load after the page opens; each change updates the page's entry in place.
  SideEffect { tracker.report(context, id) }
}

/**
 * The title page's title, ported from `AskContext(page:)`. A library page
 * can play; a catalog page can only answer questions and open other
 * titles.
 */
fun AskContext.Companion.page(state: TitleState): AskContext {
  val details = state.details
  val libraryItem = if (state.isCatalog) null else state.item
  var title = details?.metadata ?: state.catalog?.title
  if (title == null && details != null) {
    // a library title with no provider match still has facts
    title = CatalogTitle(
      id = details.imdbID ?: details.item.id,
      kind = if (details.item.kind == MediaKind.movie) CatalogKind.movie else CatalogKind.series,
      name = details.item.name,
      year = details.item.year,
      overview = details.overview,
      certification = details.certification,
      runtimeLabel = details.runtimeLabel,
      genres = details.genres,
      imdbRating = details.communityRating,
      people = details.people,
    )
  }
  return AskContext(title = title, libraryItem = libraryItem)
}
