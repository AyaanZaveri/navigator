package app.navigator.core

import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// ranges here follow Swift's half open `Range<Int>`: `0 until 20` is twenty items.
private val IntRange.lowerBound: Int get() = first
private val IntRange.upperBound: Int get() = last + 1
private val IntRange.length: Int get() = maxOf(0, upperBound - lowerBound)

private fun IntRange.overlaps(other: IntRange): Boolean =
  length > 0 && other.length > 0 && lowerBound < other.upperBound && other.lowerBound < upperBound

/** Page maths for a sparse, index-addressed library. */
public object LibraryPaging {
  /** The page that holds [index]. */
  public fun page(of: Int, pageSize: Int): Int = maxOf(0, of) / maxOf(1, pageSize)

  /** The pages that cover [range], clamped to [total], in order. */
  public fun pages(covering: IntRange, total: Int, pageSize: Int): List<Int> {
    val lower = maxOf(0, covering.lowerBound)
    val upper = minOf(total, covering.upperBound)
    if (upper <= lower) return emptyList()
    return (page(of = lower, pageSize = pageSize)..page(of = upper - 1, pageSize = pageSize)).toList()
  }

  /** [visible] grown by [lead] items on each side, clamped to the library. */
  public fun window(around: IntRange, lead: Int, total: Int): IntRange {
    val lower = maxOf(0, minOf(total, around.lowerBound - lead))
    val upper = maxOf(lower, minOf(total, around.upperBound + lead))
    return lower until upper
  }

  /**
   * [pages] nearest the center of [visible] first, so the screen fills
   * from the middle out.
   */
  public fun nearestFirst(pages: List<Int>, visible: IntRange, pageSize: Int): List<Int> {
    val center = (visible.lowerBound + visible.upperBound) / 2
    return pages.sortedWith { first, second ->
      val a = abs(first * pageSize + pageSize / 2 - center)
      val b = abs(second * pageSize + pageSize / 2 - center)
      if (a == b) first.compareTo(second) else a.compareTo(b)
    }
  }
}

/**
 * The library grid's data: a sparse store of pages loaded around what is
 * on screen, not the whole library. A 10,000-title library loads its first
 * page for the total, then only the pages near the visible rows.
 *
 * - [show] loads pages about 1.5 screens either side of the visible items
 *   and cancels pages that have fallen far behind.
 * - [land] asks for the pages where a fling will stop before it stops, so
 *   they are there when it settles.
 * - [reset] starts a new query. Every load carries the query's generation,
 *   and a result from an older generation is dropped.
 * - With [saved], the first page a query had the last time shows until the
 *   server's one takes its place.
 *
 * Loaded pages stay in memory, which is about 3 MB for 10,000 titles.
 *
 * Swift keeps this on the main actor. Here every call comes from one
 * thread, and loads run in [scope], which must use that thread's dispatcher.
 */
public class LibraryPageStore(
  private val scope: CoroutineScope,
  public val pageSize: Int = LibraryQuery.pageSize,
  /** Pages loading at once. More would queue behind the visible ones. */
  public val maxConcurrentPages: Int = 4,
  private val saved: Saved? = null,
  private val fetch: suspend (query: LibraryQuery, startIndex: Int, limit: Int) -> LibraryPage,
) {
  public sealed interface Phase {
    public data object Idle : Phase

    public data object Loading : Phase

    public data object Loaded : Phase

    public data class Failed(val message: String) : Phase
  }

  /** Where first pages are kept between visits. */
  public class Saved(
    internal val read: suspend (query: LibraryQuery) -> LibraryPage?,
    internal val write: suspend (page: LibraryPage, query: LibraryQuery) -> Unit,
  )

  private val _query = MutableStateFlow<LibraryQuery?>(null)
  public val query: StateFlow<LibraryQuery?> = _query.asStateFlow()

  private val _phase = MutableStateFlow<Phase>(Phase.Idle)
  public val phase: StateFlow<Phase> = _phase.asStateFlow()

  private val _total = MutableStateFlow<Int?>(null)

  /** The match count, from the first page. */
  public val total: StateFlow<Int?> = _total.asStateFlow()

  private val _generation = MutableStateFlow(0)

  /** Goes up with each new query. */
  public val generation: StateFlow<Int> = _generation.asStateFlow()

  private val _pages = MutableStateFlow<Map<Int, List<LibraryGridItem>>>(emptyMap())
  public val pages: StateFlow<Map<Int, List<LibraryGridItem>>> = _pages.asStateFlow()

  private val tasks = mutableMapOf<Int, Loading>()
  private var nextLoadingID = 0
  private val failures = mutableMapOf<Int, Int>()
  private var wanted = mutableListOf<Int>()
  private var keep: IntRange = 0 until 0
  private var visible: IntRange = 0 until 0
  private var firstPage: Job? = null

  /** The item at [index], or null while its page loads. */
  public fun item(at: Int): LibraryGridItem? {
    if (at < 0) return null
    val page = _pages.value[LibraryPaging.page(of = at, pageSize = pageSize)] ?: return null
    val offset = at % pageSize
    return if (offset < page.size) page[offset] else null
  }

  /** True once [page] has arrived for the current query. */
  public fun isLoaded(page: Int): Boolean = _pages.value[page] != null

  /**
   * Starts [query] from nothing: drops every page, cancels every load,
   * and loads the first page for the total. Waits for that page.
   */
  public suspend fun reset(query: LibraryQuery) {
    cancelAll()
    _generation.value += 1
    _query.value = query
    _pages.value = emptyMap()
    _total.value = null
    _phase.value = Phase.Loading
    keep = 0 until 0
    visible = 0 until 0
    loadFirstPage()
  }

  /** Drops everything, for another account. A page still on its way is dropped too, so it is never saved under the new one. */
  public fun clear() {
    cancelAll()
    _generation.value += 1
    _query.value = null
    _pages.value = emptyMap()
    _total.value = null
    _phase.value = Phase.Idle
    keep = 0 until 0
    visible = 0 until 0
  }

  /**
   * The same titles in another view. The count and place stay, so the
   * grid keeps its scroll position. Pages load again only when the new
   * view asks for other art (landscape uses thumbs); posters and list
   * share the poster and keep what is loaded.
   */
  public suspend fun restyle(query: LibraryQuery) {
    val current = _query.value
    if (current == null || current.resultKey != query.resultKey || _total.value == null) {
      reset(query)
      return
    }
    _query.value = query
    if (current.layout.imageTypes == query.layout.imageTypes) return
    cancelAll()
    _generation.value += 1
    _pages.value = emptyMap()
    // the grid reports its new visible rows next; load around the old ones meanwhile.
    if (!visible.isEmpty()) show(visible)
  }

  /**
   * Loads the current query again, keeping the rows on screen until the
   * new first page arrives (pull to refresh).
   */
  public suspend fun reload() {
    val query = _query.value ?: return
    cancelAll()
    _generation.value += 1
    val generation = _generation.value
    try {
      val page = fetch(query, 0, pageSize)
      if (generation != _generation.value) return
      _pages.value = mapOf(0 to page.items)
      _total.value = page.total
      _phase.value = Phase.Loaded
      schedule()
      remember(page, query)
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Throwable) {
      if (generation != _generation.value) return
      _phase.value = Phase.Failed(error.message ?: error.toString())
    }
  }

  /** Tries the first page again after a failure. */
  public suspend fun retry() {
    val query = _query.value ?: return
    reset(query)
  }

  /**
   * The items on screen changed. Loads pages within about 1.5 screens of
   * them and cancels loads far outside.
   */
  public fun show(visible: IntRange) {
    val total = _total.value ?: return
    if (total <= 0) return
    this.visible = visible
    val lead = maxOf(pageSize / 2, visible.length * 3 / 2)
    val window = LibraryPaging.window(around = visible, lead = lead, total = total)
    // keep a wider band than we load, so a small scroll back does not cancel.
    keep = LibraryPaging.window(around = visible, lead = lead * 2 + pageSize, total = total)
    val loaded = _pages.value
    val needed = LibraryPaging.pages(covering = window, total = total, pageSize = pageSize).filter { loaded[it] == null }
    wanted = LibraryPaging.nearestFirst(needed, visible = visible, pageSize = pageSize).toMutableList()
    cancelFar()
    schedule()
  }

  /**
   * A fling will stop with [range] on screen. Its pages go to the front
   * of the queue, ahead of the pages the scroll passes on the way.
   */
  public fun land(on: IntRange) {
    val total = _total.value ?: return
    if (total <= 0) return
    val window = LibraryPaging.window(around = on, lead = on.length / 2, total = total)
    val loaded = _pages.value
    val landing = LibraryPaging.pages(covering = window, total = total, pageSize = pageSize).filter { loaded[it] == null }
    val landingSet = landing.toSet()
    wanted = (LibraryPaging.nearestFirst(landing, visible = on, pageSize = pageSize) + wanted.filter { it !in landingSet }).toMutableList()
    // the landing pages may sit outside the band kept for the old position.
    val lower = minOf(keep.lowerBound, window.lowerBound)
    val upper = maxOf(keep.upperBound, window.upperBound)
    keep = lower until upper
    // free slots for the landing pages: loads the fling has already passed are no use.
    val near = LibraryPaging.window(around = on, lead = on.length * 2, total = total)
    for ((page, loading) in tasks.entries.toList()) {
      if (page !in landingSet && !near.overlaps(page * pageSize until (page + 1) * pageSize)) {
        loading.job.cancel()
        tasks.remove(page)
      }
    }
    schedule()
  }

  /** Pages loading now, for tests. */
  public val loadingPages: Set<Int> get() = tasks.keys.toSet()

  // MARK: Loading

  private suspend fun loadFirstPage() {
    val query = _query.value ?: return
    val generation = _generation.value
    val job = scope.launch {
      try {
        val page = fetch(query, 0, pageSize)
        if (generation != _generation.value) return@launch
        _pages.value = _pages.value + (0 to page.items)
        _total.value = page.total
        _phase.value = Phase.Loaded
        schedule()
        remember(page, query)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Throwable) {
        if (generation != _generation.value || !isActive) return@launch
        _phase.value = Phase.Failed(error.message ?: error.toString())
      }
    }
    firstPage = job
    showSaved(query)
    job.join()
  }

  /** Shows what the query had the last time, while the server's page is on its way. */
  private suspend fun showSaved(query: LibraryQuery) {
    val generation = _generation.value
    val page = saved?.read(query)?.takeIf { it.items.isNotEmpty() } ?: return
    // the server was faster, or its answer was an error: then the saved titles are still better than none.
    if (generation != _generation.value || _total.value != null) return
    _pages.value = _pages.value + (0 to page.items)
    _total.value = page.total
    if (_phase.value == Phase.Loading) _phase.value = Phase.Loaded
    schedule()
  }

  private fun remember(page: LibraryPage, query: LibraryQuery) {
    val saved = saved ?: return
    scope.launch { saved.write(page, query) }
  }

  private class Loading(val id: Int, val job: Job)

  private fun schedule() {
    val query = _query.value ?: return
    val total = _total.value ?: return
    while (tasks.size < maxConcurrentPages && wanted.isNotEmpty()) {
      val page = wanted.removeAt(0)
      if (_pages.value[page] != null || tasks[page] != null || page * pageSize >= total ||
        (failures[page] ?: 0) >= attempts
      ) {
        continue
      }
      val generation = _generation.value
      val start = page * pageSize
      nextLoadingID += 1
      val id = nextLoadingID
      // started lazily, so the slot is recorded before the load can finish.
      val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val result = runCatchingCancellable { fetch(query, start, pageSize) }.getOrNull()
        // a result for an older query must never land in this one, and
        // a cancelled load leaves the slot to whoever replaced it.
        if (generation != _generation.value || tasks[page]?.id != id) return@launch
        tasks.remove(page)
        if (!isActive) return@launch
        if (result != null) {
          _pages.value = _pages.value + (page to result.items)
          if (result.total != _total.value) _total.value = result.total
        } else {
          failures[page] = (failures[page] ?: 0) + 1
          // a failed page goes to the back of the queue to try again.
          if (keep.overlaps(start until start + pageSize)) wanted.add(page)
        }
        schedule()
      }
      tasks[page] = Loading(id, job)
      job.start()
    }
  }

  private fun cancelFar() {
    for ((page, loading) in tasks.entries.toList()) {
      if (!keep.overlaps(page * pageSize until (page + 1) * pageSize)) {
        loading.job.cancel()
        tasks.remove(page)
      }
    }
  }

  private fun cancelAll() {
    firstPage?.cancel()
    firstPage = null
    for (loading in tasks.values) loading.job.cancel()
    tasks.clear()
    wanted = mutableListOf()
    failures.clear()
  }

  private companion object {
    /**
     * A page that fails this many times stays a skeleton until the next
     * query or refresh, instead of retrying in a loop.
     */
    const val attempts = 3
  }
}
