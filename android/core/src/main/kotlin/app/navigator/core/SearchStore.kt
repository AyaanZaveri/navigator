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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

  /** Channels and programs. They are in `LiveSearchStore`, and no title is one. */
  @SerialName("live")
  live("live"),
  ;

  /** All keeps the default movie suggestions. TV shows has its own feed. */
  public val discoveryKind: CatalogKind get() = if (this == series) CatalogKind.series else CatalogKind.movie

  public companion object {
    public fun fromRawValue(raw: String): SearchFilter? = entries.firstOrNull { it.rawValue == raw }
  }
}

/** Keep the last Live TV menu choice when the viewer switches to a title filter. */
@Serializable
public data class SearchMode(
  val filter: SearchFilter = SearchFilter.all,
  val prefersSports: Boolean = false,
) {
  /** A guide link or unavailable source can change the screen without changing the preference. */
  public fun displayed(hasLiveTV: Boolean, linked: Boolean): SearchMode = when {
    linked && hasLiveTV -> SearchMode(SearchFilter.live)
    filter == SearchFilter.live && !hasLiveTV -> copy(filter = SearchFilter.all)
    else -> this
  }
}

/**
 * Search results, movies and shows interleaved, with library titles first
 * and exact title matches first within each group. A class rather than a data class because `all` is computed from
 * the constructor's lists, as in Swift's custom init.
 */
public class SearchResults(
  public val term: String,
  movies: List<CatalogEntry> = emptyList(),
  series: List<CatalogEntry> = emptyList(),
) {
  public val all: List<CatalogEntry>

  /** A title is called what the viewer typed. One without a poster is mostly an obscure entry and does not count. */
  public val hasNamesake: Boolean

  init {
    val target = normalized(term)
    val mixed = interleave(movies, series)
    val query = LiveQuery(term)
    val fits = mixed.map { query?.fit(it.title.name) }
    hasNamesake = mixed.indices.any { fits[it] == LiveQuery.Fit.exact && mixed[it].title.hasPoster && mixed[it].title.year != null }
    // a catalog also answers with names that are one letter off: "lakers" finds Takers. they go behind the titles that
    // have the word. a search with no such title can be a typing mistake, so there the catalog's order stays.
    val hasWord = fits.any { it != null }
    val typed = LiveQuery.words(term).filter { it.size >= 5 }
    fun isLookalike(entry: CatalogEntry): Boolean = hasWord && query?.fit(entry.title.name) == null &&
      LiveQuery.words(entry.title.name).any { word -> typed.any { LiveQuery.isOneLetterOff(it, word) } }
    // "spurs" also finds Zodiac, since its German name has "Spur" in it. several words are mostly a whole name in another
    // language, "la casa de papel" is Money Heist, so there the catalog knows better.
    val isOneWord = LiveQuery.words(term).size == 1
    fun points(entry: CatalogEntry): Int {
      val name = entry.title.name
      val isOwn = entry.libraryItemID != null
      val isExact = target.isNotEmpty() && normalized(name) == target
      var points = 0
      // own titles lead: on a jellyfin client, search is mostly for finding them.
      if (isOwn) points += 100
      if (isExact) points += 50
      // a catalog title with no poster is mostly an obscure entry.
      if (!isOwn && !isExact && !entry.title.hasPoster) points -= 300
      if (isLookalike(entry)) points -= if (isOwn) 90 else 400
      if (isOneWord && !isExact && query != null && query.fit(name) == null && !query.hasSingular(name)) points -= 150
      return points
    }
    all = mixed.map { it to points(it) }.sortedByDescending { it.second }.map { it.first }
  }

  public val movieCount: Int get() = all.count { it.title.kind == CatalogKind.movie }
  public val seriesCount: Int get() = all.count { it.title.kind == CatalogKind.series }

  public fun items(filter: SearchFilter): List<CatalogEntry> =
    when (filter) {
      SearchFilter.all -> all
      SearchFilter.movie -> all.filter { it.title.kind == CatalogKind.movie }
      SearchFilter.series -> all.filter { it.title.kind == CatalogKind.series }
      SearchFilter.live -> emptyList()
    }

  override fun equals(other: Any?): Boolean = other is SearchResults && other.term == term && other.all == all

  override fun hashCode(): Int = 31 * term.hashCode() + all.hashCode()

  override fun toString(): String = "SearchResults(term=$term, all=$all)"

  public companion object {
    // precomposedStringWithCompatibilityMapping is Unicode NFKC.
    private fun normalized(text: String): String = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC).lowercase()
  }
}

private val CatalogTitle.hasPoster: Boolean get() = poster != null || textlessPoster != null

/**
 * One kind's Search list: the library's matches first, then the
 * catalog's other titles. A title on both lists keeps its library item.
 * It keeps the catalog's card unless Jellyfin is the metadata source,
 * so its art matches the other cards.
 */
internal fun SearchResults.Companion.merged(
  library: List<CatalogEntry>,
  catalog: List<CatalogEntry>,
  preferLibrary: Boolean,
): List<CatalogEntry> {
  val catalogByID = mutableMapOf<String, CatalogEntry>()
  for (entry in catalog) catalogByID.putIfAbsent(entry.id, entry)
  val front = library.map { hit ->
    val match = if (preferLibrary) null else catalogByID[hit.id]
    match?.copy(libraryItemID = hit.libraryItemID) ?: hit
  }
  val shown = front.map { it.id }.toSet()
  return unique(front + catalog.filter { it.id !in shown }) { it.id }
}

/**
 * The Search results so far from the catalog and the library. Each answer
 * publishes the merged list for its kind, so neither side waits on the other.
 */
private class SearchMerge(
  private val preferLibrary: Boolean,
  private val onResults: (suspend (CatalogKind, List<CatalogEntry>) -> Unit)?,
) {
  // swift's actor serializes these calls; a mutex does the same here.
  private val mutex = Mutex()
  private var library: List<CatalogEntry> = emptyList()
  private val catalog = mutableMapOf<CatalogKind, List<CatalogEntry>>()

  suspend fun setLibrary(hits: List<CatalogEntry>) = mutex.withLock {
    library = hits
    for (kind in CatalogKind.entries) publish(kind)
  }

  suspend fun setCatalog(kind: CatalogKind, entries: List<CatalogEntry>) = mutex.withLock {
    catalog[kind] = entries
    publish(kind)
  }

  private suspend fun publish(kind: CatalogKind) {
    val report = onResults
    if (report == null || !currentCoroutineContext().isActive) return
    val merged = SearchResults.merged(
      library = library.filter { it.title.kind == kind },
      catalog = catalog[kind] ?: emptyList(),
      preferLibrary = preferLibrary,
    )
    if (merged.isEmpty()) return
    report(kind, merged)
  }
}

/**
 * Searches the catalog and, when signed in, the Jellyfin library. The
 * library's matches come first. Search still answers from the library
 * when the catalog cannot be reached.
 */
public suspend fun MetadataClient.searchTitles(
  query: String,
  library: JellyfinService? = null,
  index: JellyfinLibraryIndex? = null,
  onResults: (suspend (CatalogKind, List<CatalogEntry>) -> Unit)? = null,
): SearchResults {
  val term = query.nonBlank ?: return SearchResults(term = "")
  val preferLibrary = usesLibraryMetadata
  val merge = SearchMerge(preferLibrary = preferLibrary, onResults = onResults)
  val (movieTitles, seriesTitles, hits, fetchedIndex) = coroutineScope {
    val movies = async { runCatchingCancellable { searchKind(CatalogKind.movie, term, index, merge) }.getOrNull() }
    val series = async { runCatchingCancellable { searchKind(CatalogKind.series, term, index, merge) }.getOrNull() }
    val libraryHits = async {
      val found = library?.let { runCatchingCancellable { it.searchLibrary(term = term, libraryArtwork = preferLibrary) }.getOrNull() }
      if (found != null) merge.setLibrary(found)
      found
    }
    val libraryIndex = async {
      if (index == null) runCatchingCancellable { library?.loadLibraryIndex() }.getOrNull() else null
    }
    SearchParts(movies.await(), series.await(), libraryHits.await(), libraryIndex.await())
  }
  currentCoroutineContext().ensureActive()
  val found = hits ?: emptyList()
  if (movieTitles == null && seriesTitles == null && found.isEmpty()) throw CatalogError.Unavailable
  val known = index ?: fetchedIndex
  fun list(kind: CatalogKind, catalog: List<CatalogEntry>?): List<CatalogEntry> =
    SearchResults.merged(
      library = found.filter { it.title.kind == kind },
      catalog = mapToLibrary(catalog ?: emptyList(), index = known),
      preferLibrary = preferLibrary,
    )
  return SearchResults(term = term, movies = list(CatalogKind.movie, movieTitles), series = list(CatalogKind.series, seriesTitles))
}

private data class SearchParts(
  val movies: List<CatalogEntry>?,
  val series: List<CatalogEntry>?,
  val library: List<CatalogEntry>?,
  val index: JellyfinLibraryIndex?,
)

private suspend fun MetadataClient.searchKind(
  kind: CatalogKind,
  term: String,
  index: JellyfinLibraryIndex?,
  merge: SearchMerge,
): List<CatalogEntry> {
  val titles = search(kind, term) { titles ->
    if (!currentCoroutineContext().isActive) return@search
    merge.setCatalog(kind, titles.map { index?.entry(it) ?: CatalogEntry(title = it) })
  }
  val entries = titles.map { index?.entry(it) ?: CatalogEntry(title = it) }
  currentCoroutineContext().ensureActive()
  if (entries.isNotEmpty()) merge.setCatalog(kind, entries)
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

  /** A request for the next filter can still be in flight or have failed. */
  public val matchingDiscovery: CatalogSection?
    get() = _discovery.value?.takeIf { it.items.firstOrNull()?.title?.kind == _filter.value.discoveryKind }

  public val items: List<CatalogEntry>
    get() = if (_phase.value == Phase.idle) matchingDiscovery?.items ?: emptyList() else _results.value.items(_filter.value)

  private var generation = 0
  private var partial: Map<CatalogKind, List<CatalogEntry>> = emptyMap()

  private val _isSearching = MutableStateFlow(false)
  public val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

  public suspend fun loadDiscovery(
    metadata: MetadataClient = MetadataClient(),
    kind: CatalogKind = CatalogKind.movie,
    index: JellyfinLibraryIndex? = null,
  ) {
    val section = metadata.searchDiscovery(kind = kind, index = index)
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
