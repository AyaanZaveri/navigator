package app.navigator.ui.home

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.CatalogSection
import app.navigator.core.ContinueWatchingEntry
import app.navigator.core.HomePart
import app.navigator.core.HomeStore
import app.navigator.core.LibraryHomeContent
import app.navigator.ui.theme.LayoutMetrics

/** Pure rules behind the Home feed, from `HomeFeed` in `HomeView.swift`, kept apart so JVM tests can check them. */
internal object HomeSections {
  /**
   * The rails Home draws, in order. Lazy rows need unique keys, so a
   * section or title that a provider lists twice shows once (SwiftUI only
   * warns about a duplicate id; Compose would crash).
   */
  fun catalogs(sections: List<CatalogSection>): List<CatalogSection> =
    sections
      .distinctBy { it.id }
      .map { section -> section.copy(items = section.items.distinctBy { it.id }) }
      .filter { it.items.isNotEmpty() }

  /** Continue Watching cards: titles in progress, minus the ones whose removal is in flight. */
  fun resumeEntries(content: LibraryHomeContent?, leaving: Set<String>): List<ContinueWatchingEntry> =
    content?.continueWatching
      ?.filter { it.state == ContinueWatchingEntry.State.resume && it.id !in leaving }
      ?.distinctBy { it.id }
      .orEmpty()

  /** True while a first load still waits for this part and nothing has failed: Home draws its loading shape. */
  fun loads(part: HomePart, content: LibraryHomeContent?, error: String?): Boolean =
    error == null && content != null && part in content.pending

  /** The UI test tag of a rail: the two library rows keep the short mobile ids. */
  fun railID(section: CatalogSection): String =
    when (section.id) {
      "jellyfin:recent-movies" -> "movies"
      "jellyfin:recent-shows" -> "shows"
      else -> section.id
    }

  /** With Jellyfin as the source, the library rows show the server's own posters as it draws them. */
  fun showsServerArtwork(section: CatalogSection, usesLibraryMetadata: Boolean): Boolean =
    section.id.startsWith("jellyfin:") && usesLibraryMetadata

  /** Space above the first rail under the hero. */
  fun firstRailGap(metrics: LayoutMetrics): Dp = if (metrics.isRoomy) 16.dp else 8.dp

  /** Space between catalog rails. */
  fun railGap(metrics: LayoutMetrics): Dp = if (metrics.isRoomy) 32.dp else 20.dp

  /**
   * The store to draw. Signing in or out, or a setting that changes the
   * rows, swaps in a new store with nothing to show yet. Home keeps the old
   * rows until the new store has content and its first hero backdrop is
   * ready (or it fails), then crossfades, instead of dropping to the
   * loading skeleton or a blank hero and back.
   */
  fun displayedStore(
    shown: HomeStore?,
    next: HomeStore,
    shownHasContent: Boolean,
    nextHasContent: Boolean,
    nextHasError: Boolean,
    ready: HomeStore?,
  ): HomeStore {
    if (shown == null || shown === next || !shownHasContent || nextHasError) return next
    return if (!nextHasContent || ready !== next) shown else next
  }
}

/** What the hero area shows above the rails. */
internal enum class HomeHeroState {
  carousel,
  error,
  loading,
  empty,
  ;

  companion object {
    fun of(content: LibraryHomeContent?, error: String?): HomeHeroState =
      when {
        content != null && content.featured.isNotEmpty() -> HomeHeroState.carousel
        error != null -> HomeHeroState.error
        content == null || HomePart.recent in content.pending -> HomeHeroState.loading
        else -> HomeHeroState.empty
      }
  }
}
