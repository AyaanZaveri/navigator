package app.navigator.core

import java.text.Normalizer
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public enum class SearchFilter(public val rawValue: String) {
  @SerialName("all")
  all("all"),

  @SerialName("movie")
  movie("movie"),

  @SerialName("series")
  series("series"),
  ;

  public companion object {
    public fun fromRawValue(raw: String): SearchFilter? = entries.firstOrNull { it.rawValue == raw }
  }
}

/**
 * Search results, movies and shows interleaved, with exact title matches
 * first. A class rather than a data class because `all` is computed from
 * the constructor's lists, as in Swift's custom init.
 */
public class SearchResults(
  public val term: String,
  movies: List<CatalogEntry> = emptyList(),
  series: List<CatalogEntry> = emptyList(),
) {
  public val all: List<CatalogEntry>

  init {
    val target = normalized(term)
    val mixed = interleave(movies, series)
    all = if (target.isEmpty()) {
      mixed
    } else {
      mixed.filter { normalized(it.title.name) == target } + mixed.filter { normalized(it.title.name) != target }
    }
  }

  public val movieCount: Int get() = all.count { it.title.kind == CatalogKind.movie }
  public val seriesCount: Int get() = all.count { it.title.kind == CatalogKind.series }

  public fun items(filter: SearchFilter): List<CatalogEntry> =
    when (filter) {
      SearchFilter.all -> all
      SearchFilter.movie -> all.filter { it.title.kind == CatalogKind.movie }
      SearchFilter.series -> all.filter { it.title.kind == CatalogKind.series }
    }

  override fun equals(other: Any?): Boolean = other is SearchResults && other.term == term && other.all == all

  override fun hashCode(): Int = 31 * term.hashCode() + all.hashCode()

  override fun toString(): String = "SearchResults(term=$term, all=$all)"

  private companion object {
    // precomposedStringWithCompatibilityMapping is Unicode NFKC.
    fun normalized(text: String): String = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC).lowercase()
  }
}

public suspend fun MetadataClient.searchTitles(
  query: String,
  library: JellyfinService? = null,
  index: JellyfinLibraryIndex? = null,
  onResults: (suspend (CatalogKind, List<CatalogEntry>) -> Unit)? = null,
): SearchResults {
  val term = query.nonBlank ?: return SearchResults(term = "")
  val (movieTitles, seriesTitles, fetchedIndex) = coroutineScope {
    val movies = async { runCatchingCancellable { searchKind(CatalogKind.movie, term, index, onResults) }.getOrNull() }
    val series = async { runCatchingCancellable { searchKind(CatalogKind.series, term, index, onResults) }.getOrNull() }
    val libraryIndex = async {
      if (index == null) runCatchingCancellable { library?.loadLibraryIndex() }.getOrNull() else null
    }
    Triple(movies.await(), series.await(), libraryIndex.await())
  }
  currentCoroutineContext().ensureActive()
  if (movieTitles == null && seriesTitles == null) throw CatalogError.Unavailable
  val known = index ?: fetchedIndex
  return SearchResults(
    term = term,
    movies = mapToLibrary(movieTitles ?: emptyList(), index = known),
    series = mapToLibrary(seriesTitles ?: emptyList(), index = known),
  )
}

private suspend fun MetadataClient.searchKind(
  kind: CatalogKind,
  term: String,
  index: JellyfinLibraryIndex?,
  onResults: (suspend (CatalogKind, List<CatalogEntry>) -> Unit)?,
): List<CatalogEntry> {
  val titles = search(kind, term) { titles ->
    if (!currentCoroutineContext().isActive || onResults == null) return@search
    onResults(kind, titles.map { index?.entry(it) ?: CatalogEntry(title = it) })
  }
  val entries = titles.map { index?.entry(it) ?: CatalogEntry(title = it) }
  currentCoroutineContext().ensureActive()
  if (entries.isNotEmpty() && onResults != null) onResults(kind, entries)
  return entries
}

/**
 * Search's state: the debounced query, partial results as each kind
 * arrives, the filter and the discovery row shown before a query.
 *
 * Swift runs it on the main actor; callers keep it on one thread (the main
 * dispatcher) the same way. `search` debounces inside the call, so the
 * caller cancels the previous call (for example with a collectLatest or a
 * keyed LaunchedEffect) as SwiftUI's `.task(id:)` does.
 */
public class SearchStore {
  public enum class Phase {
    idle,
    loading,
    results,
    empty,
    filteredEmpty,
    failed,
  }

  private val _results = MutableStateFlow(SearchResults(term = ""))
  public val results: StateFlow<SearchResults> = _results.asStateFlow()

  private val _filter = MutableStateFlow(SearchFilter.all)
  public val filter: StateFlow<SearchFilter> = _filter.asStateFlow()

  private val _phase = MutableStateFlow(Phase.idle)
  public val phase: StateFlow<Phase> = _phase.asStateFlow()

  private val _error = MutableStateFlow<String?>(null)
  public val error: StateFlow<String?> = _error.asStateFlow()

  private val _discovery = MutableStateFlow<CatalogSection?>(null)
  public val discovery: StateFlow<CatalogSection?> = _discovery.asStateFlow()

  public val items: List<CatalogEntry>
    get() = if (_phase.value == Phase.idle) _discovery.value?.items ?: emptyList() else _results.value.items(_filter.value)

  private var generation = 0
  private var partial: Map<CatalogKind, List<CatalogEntry>> = emptyMap()

  private val _isSearching = MutableStateFlow(false)
  public val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

  public suspend fun loadDiscovery(metadata: MetadataClient = MetadataClient(), index: JellyfinLibraryIndex? = null) {
    val section = metadata.searchDiscovery(index = index)
    currentCoroutineContext().ensureActive()
    _discovery.value = section
  }

  public fun selectFilter(filter: SearchFilter) {
    _filter.value = filter
    if (_isSearching.value) {
      _phase.value = if (_results.value.items(filter).isEmpty()) Phase.loading else Phase.results
    } else {
      when (_phase.value) {
        Phase.empty, Phase.filteredEmpty, Phase.results -> updateResultPhase()
        else -> Unit
      }
    }
  }

  public suspend fun search(
    query: String,
    metadata: MetadataClient = MetadataClient(),
    library: JellyfinService? = null,
    index: JellyfinLibraryIndex? = null,
  ) {
    generation += 1
    val request = generation
    _filter.value = SearchFilter.all
    _error.value = null
    partial = emptyMap()
    val term = query.nonBlank ?: ""
    _results.value = SearchResults(term = term)
    _isSearching.value = term.isNotEmpty()
    _phase.value = if (term.isEmpty()) Phase.idle else Phase.loading
    if (term.isEmpty()) return
    try {
      delay(300)
      if (request != generation) return
      val response = metadata.searchTitles(query = term, library = library, index = index) { kind, entries ->
        publishPartial(kind, entries, term, request)
      }
      if (request != generation) return
      _results.value = response
      updateResultPhase()
    } catch (cancel: CancellationException) {
      // the debounce or the search was cancelled: back to idle, then let
      // the cancellation through.
      if (request == generation) _phase.value = Phase.idle
      throw cancel
    } catch (error: Throwable) {
      if (request != generation) return
      if (!currentCoroutineContext().isActive) {
        _phase.value = Phase.idle
      } else {
        _error.value = error.message ?: error.toString()
        _phase.value = Phase.failed
      }
    } finally {
      if (request == generation) _isSearching.value = false
    }
  }

  private fun publishPartial(kind: CatalogKind, entries: List<CatalogEntry>, term: String, request: Int) {
    if (request != generation) return
    partial = partial + (kind to entries)
    _results.value = SearchResults(term = term, movies = partial[CatalogKind.movie] ?: emptyList(), series = partial[CatalogKind.series] ?: emptyList())
    _phase.value = if (_results.value.items(_filter.value).isEmpty()) Phase.loading else Phase.results
  }

  private fun updateResultPhase() {
    _phase.value = when {
      _results.value.all.isEmpty() -> Phase.empty
      _results.value.items(_filter.value).isEmpty() -> Phase.filteredEmpty
      else -> Phase.results
    }
  }
}
