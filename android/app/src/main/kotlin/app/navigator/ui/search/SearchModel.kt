package app.navigator.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.navigator.AppContainer
import app.navigator.core.LiveTVModel
import app.navigator.core.SearchStore
import app.navigator.core.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** What the live TV search depends on. [live] is null where the server has no live TV, and nothing is asked then. */
data class LiveSearchRequest(val term: String, val live: LiveTVModel?, val hidden: Set<String> = emptySet(), val leagues: Boolean = false)

/**
 * Runs Search's requests on [store], in place of the two `.task(id:)`
 * modifiers in `SearchView.swift`.
 *
 * A new request cancels the one in flight (`collectLatest`), and
 * `SearchStore.search` waits 300ms before it sends anything, so typing
 * sends one search for the word the person stops on. A request that
 * already finished is not sent again, so returning to the tab keeps the
 * results.
 *
 * [search] and [discover] do the network work; the app passes the store's
 * calls with the current metadata client, tests pass a stubbed one.
 */
class SearchModel(
  scope: CoroutineScope,
  val store: SearchStore = SearchStore(),
  private val search: suspend SearchStore.(SearchRequest) -> Unit,
  private val discover: suspend SearchStore.(DiscoveryRequest) -> Unit,
  /** Searches live TV for a request. Runs until the next one, as what the server finds comes later. */
  private val searchLiveTV: suspend (LiveTVModel, LiveSearchRequest) -> Unit = { _, _ -> },
) {
  private val searchRequests = MutableStateFlow<SearchRequest?>(null)
  private val discoveryRequests = MutableStateFlow<DiscoveryRequest?>(null)

  private val liveRequests = MutableStateFlow<LiveSearchRequest?>(null)

  private val _lastSearch = MutableStateFlow<SearchRequest?>(null)

  /** The last request whose search ran to the end. */
  val lastSearch: StateFlow<SearchRequest?> = _lastSearch.asStateFlow()

  private val _finishedDiscovery = MutableStateFlow<DiscoveryRequest?>(null)

  /** The last discovery request that finished, whether it worked or not. */
  val finishedDiscovery: StateFlow<DiscoveryRequest?> = _finishedDiscovery.asStateFlow()

  private val _discoveryFailed = MutableStateFlow(false)
  val discoveryFailed: StateFlow<Boolean> = _discoveryFailed.asStateFlow()

  private val _searchAttempt = MutableStateFlow(0)

  /** Bumped by Try again, so the same term makes a new request. */
  val searchAttempt: StateFlow<Int> = _searchAttempt.asStateFlow()

  private val _discoveryAttempt = MutableStateFlow(0)
  val discoveryAttempt: StateFlow<Int> = _discoveryAttempt.asStateFlow()

  init {
    scope.launch {
      searchRequests.filterNotNull().collectLatest { request ->
        if (_lastSearch.value == request && store.results.value.term == request.term) return@collectLatest
        // A cancelled debounce can replace the store's results without finishing the request.
        _lastSearch.value = null
        store.search(request)
        currentCoroutineContext().ensureActive()
        _lastSearch.value = request
      }
    }
    // its own requests: live tv must not wait for the catalogs.
    scope.launch {
      liveRequests.filterNotNull().collectLatest { request ->
        request.live?.let { searchLiveTV(it, request) }
      }
    }
    scope.launch {
      discoveryRequests.filterNotNull().collectLatest { request ->
        if (_finishedDiscovery.value == request) return@collectLatest
        val loaded = runCatchingCancellable { store.discover(request) }
        currentCoroutineContext().ensureActive()
        _discoveryFailed.value = loaded.isFailure
        _finishedDiscovery.value = request
      }
    }
  }

  /** Asks for [request]; replaces any search still waiting or in flight. */
  fun search(request: SearchRequest) {
    searchRequests.value = request
  }

  /** Searches live TV for [request]. An equal request is not sent again. */
  fun searchLive(request: LiveSearchRequest) {
    liveRequests.value = request
  }

  fun retrySearch() {
    _searchAttempt.value += 1
  }

  fun retryDiscovery() {
    _discoveryAttempt.value += 1
  }

  /** Asks for the suggestions of [request]. */
  fun loadDiscovery(request: DiscoveryRequest) {
    discoveryRequests.value = request
  }
}

/**
 * Keeps one [SearchModel] for the activity, so the query's results and the
 * suggestions survive switching tabs, as Swift's `@State` store does.
 */
class SearchViewModel(container: AppContainer) : ViewModel() {
  val model = SearchModel(
    scope = viewModelScope,
    search = { request ->
      // reads the client at send time: a provider change bumps the revision in the request.
      search(request.term, metadata = container.metadataSettings.client, library = request.service)
    },
    discover = { loadDiscovery(metadata = container.metadataSettings.client, kind = it.kind) },
    searchLiveTV = { live, request ->
      runCatchingCancellable {
        // before the first letter, so the first letter has an answer.
        live.prepareSearch(opened = true)
        live.search(request.term, leagues = request.leagues)
      }
    },
  )
}
