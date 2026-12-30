package app.navigator.ui.search

import androidx.annotation.StringRes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import app.navigator.R
import app.navigator.core.CatalogEntry
import app.navigator.core.JellyfinService
import app.navigator.core.LiveChannel
import app.navigator.core.LiveSearchHit
import app.navigator.core.LiveSearchResults
import app.navigator.core.SearchFilter
import app.navigator.core.SearchResults
import app.navigator.core.SearchStore
import app.navigator.ui.components.PosterGridMath
import app.navigator.ui.theme.Spacing
import kotlin.math.ceil

/**
 * One search the screen asks for, from `SearchRequest` in `SearchView.swift`.
 * A new term, a new provider revision, another server or a retry each make
 * a new request; the same request never runs twice.
 *
 * [service] compares by identity (`JellyfinService` is a plain class), as
 * Swift's `ObjectIdentifier`.
 */
data class SearchRequest(
  val term: String,
  val discoveryRevision: Int,
  val service: JellyfinService?,
  val attempt: Int,
)

/** One load of the suggested movies shown before a search. */
data class DiscoveryRequest(val revision: Int, val attempt: Int)

/** The query rules and the phase the screen shows, kept apart from Compose so the JVM tests reach them. */
object SearchQuery {
  /** The field keeps at most this many characters, as the Swift binding does. */
  const val limit: Int = 300

  /** The query with surrounding spaces removed. An empty term shows suggestions. */
  fun term(query: CharSequence): String = query.trim().toString()

  /**
   * The phase to draw for [request]. The store keeps the last term's
   * results until the next search starts, so a term the store has not
   * reached yet shows as loading, not as stale results.
   */
  fun phase(
    request: SearchRequest,
    resultsTerm: String,
    lastSearch: SearchRequest?,
    storePhase: SearchStore.Phase,
  ): SearchStore.Phase = when {
    request.term.isEmpty() -> SearchStore.Phase.idle
    resultsTerm != request.term -> SearchStore.Phase.loading
    lastSearch != request && storePhase == SearchStore.Phase.idle -> SearchStore.Phase.loading
    else -> storePhase
  }

  /** What sits beside the field: the filter, its skeleton while loading, or nothing. */
  fun filterSlot(
    term: String,
    resultsTerm: String,
    storePhase: SearchStore.Phase,
    shownPhase: SearchStore.Phase,
  ): FilterSlot = when {
    term.isNotEmpty() && resultsTerm == term && storePhase in filterPhases -> FilterSlot.filter
    shownPhase == SearchStore.Phase.loading -> FilterSlot.skeleton
    else -> FilterSlot.none
  }

  private val filterPhases = setOf(SearchStore.Phase.results, SearchStore.Phase.empty, SearchStore.Phase.filteredEmpty)

  /**
   * Skeleton cards after the results while more arrive: enough to finish
   * the last row and add one more, so nothing shifts when cards land.
   */
  fun trailingPlaceholders(count: Int, columns: Int, searching: Boolean): Int {
    if (!searching || columns <= 0) return 0
    return (columns - count % columns) % columns + columns
  }

  /** Grid entries with one card per id: lazy grid keys must be unique. */
  fun gridEntries(entries: List<CatalogEntry>): List<CatalogEntry> = entries.distinctBy { it.id }
}

enum class FilterSlot { filter, skeleton, none }

/** A type chip's label and the count TalkBack reads with it. */
data class FilterLabel(val filter: SearchFilter, @StringRes val label: Int, val count: Int) {
  companion object {
    fun of(filter: SearchFilter, results: SearchResults): FilterLabel = when (filter) {
      SearchFilter.all -> FilterLabel(filter, R.string.search_filter_all, results.all.size)
      SearchFilter.movie -> FilterLabel(filter, R.string.search_filter_movies, results.movieCount)
      SearchFilter.series -> FilterLabel(filter, R.string.search_filter_series, results.seriesCount)
      SearchFilter.live -> FilterLabel(filter, R.string.search_filter_live, 0)
    }

    /** The chips to show. [live] is null on a server without live TV, which has no Live TV chip. */
    fun all(results: SearchResults, live: LiveSearchResults? = null): List<FilterLabel> = SearchFilter.entries.mapNotNull {
      when {
        it != SearchFilter.live -> of(it, results)
        live != null -> FilterLabel(it, R.string.search_filter_live, live.channels.size + live.airing.size + live.later.size)
        else -> null
      }
    }
  }
}

/** The copy and actions of a failed, empty or filtered-empty search. */
data class SearchEmptyState(
  @StringRes val title: Int,
  @StringRes val hint: Int,
  val retry: Boolean,
  val showAll: Boolean,
) {
  companion object {
    /** What the Live TV filter says when it found nothing. */
    val live = SearchEmptyState(R.string.search_live_empty_title, R.string.search_live_empty_hint, retry = false, showAll = true)

    fun of(phase: SearchStore.Phase, hasLiveTV: Boolean = false): SearchEmptyState = when (phase) {
      SearchStore.Phase.failed -> SearchEmptyState(R.string.search_failed_title, R.string.search_failed_hint, retry = true, showAll = false)
      SearchStore.Phase.filteredEmpty -> SearchEmptyState(R.string.search_filtered_title, R.string.search_filtered_hint, retry = false, showAll = true)
      else -> if (hasLiveTV) {
        SearchEmptyState(R.string.search_nothing_title, R.string.search_nothing_hint, retry = false, showAll = false)
      } else {
        SearchEmptyState(R.string.search_empty_title, R.string.search_empty_hint, retry = false, showAll = false)
      }
    }
  }
}

// parity: search.live-tv
/** What Search draws of live TV. Null on a server without it. */
data class LiveShown(
  val results: LiveSearchResults = LiveSearchResults(),
  /** Nothing yet for the term on screen, so a skeleton holds the place. */
  val isWaiting: Boolean = false,
  /** The answer came after the page had settled. */
  val isLate: Boolean = false,
) {
  /** Only channels and programs: the Live TV filter is on. */
  fun isAlone(term: String, filter: SearchFilter): Boolean = term.isNotEmpty() && filter == SearchFilter.live

  /** Whether Live TV has a row over the titles. */
  fun hasRail(term: String, filter: SearchFilter, titles: SearchStore.Phase): Boolean {
    if (term.isEmpty() || filter != SearchFilter.all) return false
    if (isWaiting) return true
    if (results.isEmpty) return false
    // a row that came late would push the titles down, and a word in a description is a weak answer. both wait in
    // the filter, unless there are no titles.
    return (results.hasNames && !isLate) || titles == SearchStore.Phase.empty
  }
}

/** Each channel once: one can have two programs that fit. */
fun liveLineup(hits: List<LiveSearchHit>): List<LiveChannel> = hits.map { it.channel }.distinctBy { it.id }

/**
 * Grid and toolbar sizes for the window, from `SearchLayout` in
 * `SearchView.swift`. [textScale] is the font scale, so bigger text gets
 * wider cards and a stacked toolbar.
 */
data class SearchLayout(val windowWidth: Dp, val windowHeight: Dp, val textScale: Float = 1f) {
  // the column maths are shared with Downloads and the library grid.
  private val grid = PosterGridMath(windowWidth, textScale)

  val gutter: Dp get() = grid.gutter

  val gap: Dp get() = grid.gap

  val width: Dp get() = grid.width

  /** At most three columns on phones; wider windows fit as many as the minimum card allows. */
  val columns: Int get() = grid.columns

  val cardWidth: Dp get() = grid.cardWidth

  // two channel cards side by side on a phone, and more on a wide screen.
  private val liveMinimum = if (windowWidth >= 720.dp) 200f else 140f
  private val liveGrid = PosterGridMath(windowWidth, textScale, liveMinimum, liveMinimum, liveMinimum, phoneColumnLimit = 2)

  val liveColumns: Int get() = liveGrid.columns

  val liveCardWidth: Dp get() = liveGrid.cardWidth

  /** Rows of skeleton cards that fill a screen below the search field. */
  val skeletonRows: Int
    get() {
      // poster (2:3), two title lines and the year, then the row gap.
      val row = cardWidth.value * 1.5f + 48f + Spacing.xxl.value
      return maxOf(3, ceil(windowHeight.value / row).toInt())
    }

  /** The field and filter share a row on wide windows at ordinary text sizes. */
  val horizontalToolbar: Boolean get() = width >= 720.dp && textScale <= 1.3f

  /** Room for the type chips beside the field. */
  private val filterWidth: Dp = 320.dp

  /** The field keeps this width whether or not the filter shows, so it never jumps. */
  val fieldWidth: Dp get() = min(560.dp, if (horizontalToolbar) width - filterWidth - Spacing.xl else width)
}
