package app.navigator.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.navigator.AppContainer
import app.navigator.core.LiveChannel
import app.navigator.core.LiveTVModel
import app.navigator.core.SearchStore
import app.navigator.core.runCatchingCancellable
import app.navigator.core.searchLiveChannels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** What the channel rail in Search depends on. [live] is null where the server has no live TV, and nothing is asked then. */
data class ChannelRequest(val term: String, val live: LiveTVModel?, val hidden: Set<String> = emptySet())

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
  private val discover: suspend SearchStore.() -> Unit,
  /** Finds the channels of a request, and may publish them more than once. Runs after the same 300ms wait. */
  private val findChannels: suspend (ChannelRequest, publish: (List<LiveChannel>) -> Unit) -> Unit = { _, publish -> publish(emptyList()) },
) {
  private val searchRequests = MutableStateFlow<SearchRequest?>(null)
  private val discoveryRequests = MutableStateFlow<DiscoveryRequest?>(null)

  private val channelRequests = MutableStateFlow<ChannelRequest?>(null)

  private val _channels = MutableStateFlow<List<LiveChannel>>(emptyList())

  /** The live channels that match, empty without live TV. The last ones stay while a new term is typed. */
  val channels: StateFlow<List<LiveChannel>> = _channels.asStateFlow()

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
        if (_lastSearch.value == request) return@collectLatest
        store.search(request)
        currentCoroutineContext().ensureActive()
        _lastSearch.value = request
      }
    }
    // its own requests: channels must not wait for the catalogs.
    scope.launch {
      channelRequests.filterNotNull().collectLatest { request ->
        if (request.term.isEmpty() || request.live == null) {
          _channels.value = emptyList()
          return@collectLatest
        }
        delay(300)
        findChannels(request) { _channels.value = it }
      }
    }
    scope.launch {
      discoveryRequests.filterNotNull().collectLatest { request ->
        if (_finishedDiscovery.value == request) return@collectLatest
        val loaded = runCatchingCancellable { store.discover() }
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

  /** Asks for the channels of [request]. An equal request is not sent again. */
  fun searchChannels(request: ChannelRequest) {
    channelRequests.value = request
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
    discover = { loadDiscovery(metadata = container.metadataSettings.client) },
    findChannels = { request, publish ->
      val service = container.appModel.service.value
      val live = request.live
      if (service == null || live == null) {
        publish(emptyList())
      } else {
        val found = runCatchingCancellable { service.searchLiveChannels(request.term, hiding = request.hidden) }.getOrDefault(emptyList())
        publish(found)
        // the names show first; what is on fills in under them.
        if (found.isNotEmpty()) publish(live.withCurrentPrograms(found))
      }
    },
  )
}
