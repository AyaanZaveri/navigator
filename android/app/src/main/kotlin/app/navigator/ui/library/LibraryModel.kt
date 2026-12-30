package app.navigator.ui.library

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.navigator.AppContainer
import app.navigator.BuildConfig
import app.navigator.core.JellyfinLibraryBrowseSource
import app.navigator.core.JellyfinService
import app.navigator.core.LibraryBrowseSource
import app.navigator.core.LibraryContent
import app.navigator.core.LibraryFilterOptions
import app.navigator.core.LibraryFilters
import app.navigator.core.LibraryLayout
import app.navigator.core.LibraryLetterIndex
import app.navigator.core.LibraryLettersUnavailable
import app.navigator.core.LibraryPageStore
import app.navigator.core.LibraryPreferences
import app.navigator.core.LibraryPreferencesStore
import app.navigator.core.LibraryQuery
import app.navigator.core.LibrarySort
import app.navigator.core.LibrarySortOrder
import app.navigator.core.LibraryView
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The Library tab's state, apart from the screen so it can be tested and
 * so it outlives the tab: choosing another tab and coming back finds the
 * same library, filters and scroll position.
 *
 * - [attach] binds it to a signed-in server, or to the debug sample
 *   library, and loads the libraries from `/UserViews`.
 * - Sort, order, layout and filters save per user and library as they
 *   change ([LibraryPreferencesStore]). A change to what matches starts a
 *   new query in the [store]. Filters wait [filterDelay] first, so a run of
 *   chip taps sends one query.
 * - The A to Z index loads only for the title sort, and only on servers
 *   that count names correctly.
 */
internal class LibraryModel(
  private val scope: CoroutineScope,
  private val preferences: LibraryPreferencesStore,
  /** Starts the store's first query. Lets tests skip the debounce. */
  private val filterDelay: Long = 350,
) {
  sealed interface Libraries {
    data object Idle : Libraries

    data object Loading : Libraries

    data class Loaded(val views: List<LibraryView>) : Libraries

    data class Failed(val message: String) : Libraries
  }

  data class State(
    val libraries: Libraries = Libraries.Idle,
    val selectedID: String? = null,
    val preferences: LibraryPreferences = LibraryPreferences.defaults,
    /** The choices the library offers; null until they load. */
    val options: LibraryFilterOptions? = null,
    val optionsFailed: Boolean = false,
    val letters: LibraryLetterIndex? = null,
    /** True unless the server is known to count names wrongly. The version comes from the last visit, so the first frame knows. */
    val supportsLetters: Boolean = true,
    /** A letter touched on the rail before its counts arrived. The jump runs when they land. */
    val pendingLetter: String? = null,
    /** The counts failed, so the rail leaves rather than stay without letters it can jump to. */
    val lettersFailed: Boolean = false,
    /** The server ignores name bounds or the title sort, as found on an earlier visit or just now. No rail for it. */
    val lettersRefused: Boolean = false,
  ) {
    /** The chip that is chosen, once the libraries are in. */
    val selectedView: LibraryView? get() = (libraries as? Libraries.Loaded)?.views?.firstOrNull { it.id == selectedID }

    /** What the chosen chip lists. A box set page has no chip row, so its one view says. */
    val content: LibraryContent get() = selectedView?.content ?: selectedID?.let(LibraryContent::of) ?: LibraryContent.titles

    val query: LibraryQuery? get() = selectedID?.let { LibraryQuery(it, preferences, content) }

    /**
     * The A to Z rail takes its place from the first frame: the title sort on a server that counts names.
     * The counts only tint its letters when they land, so the grid never reflows for them.
     */
    val expectsLetters: Boolean get() = supportsLetters && !lettersRefused && !lettersFailed && preferences.sort == LibrarySort.title
  }

  private val _state = MutableStateFlow(State())
  val state: StateFlow<State> = _state.asStateFlow()

  private var source: LibraryBrowseSource? = null
  private var userID: String = ""
  private var server: String = ""

  /** True for a box set page: it keeps no tab choice and judges no server, as a few titles say too little. */
  private var pushed = false
  private var attachedTo: Any? = null
  private var attached = false

  /** The server has not named its libraries since the app started. */
  private var needsViews = true
  private var librariesJob: Job? = null
  private var versionJob: Job? = null
  private var applyJob: Job? = null
  private var lettersJob: Job? = null
  private var optionsJob: Job? = null
  private var lettersKey: Pair<String, LibraryFilters>? = null

  /** The first title on screen when scrolling last came to rest, so a rotation keeps it in view. It is -1 while the header is in view. */
  var anchorIndex: Int = -1

  /** The scroll position the grid last took to the top, so a tab switch does not repeat it. */
  var scrolledKey: LibraryQuery? = null

  val store = LibraryPageStore(
    scope,
    saved = LibraryPageStore.Saved(
      read = { query -> source?.savedLibraryPage(query) },
      write = { page, query -> source?.saveLibraryPage(page, query) },
    ),
  ) { query, start, limit ->
    val current = source ?: error("No library source")
    current.libraryPage(query, startIndex = start, limit = limit)
  }

  /** The art URL for a cell, or null while there is no source. */
  fun imageURL(item: app.navigator.core.LibraryGridItem, maxWidth: Int): String? =
    item.image?.let { source?.libraryImageURL(it, maxWidth = maxWidth, quality = 90) }

  /**
   * Binds to [source] for [userID]. [key] says whether this is the source
   * already bound (a service object), so a recomposition does nothing.
   * A null source clears the screen for the signed-out state.
   */
  fun attach(key: Any?, source: LibraryBrowseSource?, userID: String, server: String = userID, only: LibraryView? = null) {
    if (attached && key === attachedTo) return
    attached = true
    attachedTo = key
    librariesJob?.cancel()
    versionJob?.cancel()
    applyJob?.cancel()
    lettersJob?.cancel()
    optionsJob?.cancel()
    lettersKey = null
    needsViews = only == null
    store.clear()
    this.source = source
    this.userID = userID
    this.server = server
    this.pushed = only != null
    // the saved sort and the last server version are known before any request, so the rail can hold its place at once.
    val savedLibrary = if (only == null) this.preferences.selectedLibraryID(userID) else null
    _state.value = State(
      preferences = savedLibrary?.let { this.preferences.preferences(userID, it) } ?: LibraryPreferences.defaults,
      supportsLetters = LibraryLetterIndex.supportsNameBounds(this.preferences.serverVersion(userID)),
      // an earlier check of this server, so a server that cannot count names never reserves the gutter.
      lettersRefused = this.preferences.honorsLetters(server) == false,
    )
    scrolledKey = null
    anchorIndex = -1
    if (source == null) return
    if (only != null) {
      // a box set page: one fixed view, no chips and no library request.
      _state.update { it.copy(libraries = Libraries.Loaded(listOf(only))) }
      select(only.id)
      return
    }
    loadLibraries()
  }

  /** Loads the libraries and opens the saved one. The libraries of the last visit show until the server answers. */
  fun loadLibraries() {
    val source = source ?: return
    val shows = { (_state.value.libraries as? Libraries.Loaded)?.views?.isNotEmpty() == true }
    if (!shows()) _state.update { it.copy(libraries = Libraries.Loading) }
    checkVersion(source)
    librariesJob?.cancel()
    librariesJob = scope.launch {
      // the answer is asked for first, so reading the file adds no wait. a failure here must not cancel the job.
      val answer = async {
        try {
          Result.success(source.libraryViews())
        } catch (cancel: CancellationException) {
          throw cancel
        } catch (error: Exception) {
          Result.failure(error)
        }
      }
      if (!shows()) source.savedLibraryViews()?.takeIf { it.isNotEmpty() }?.let(::show)
      val views = answer.await().getOrElse { error ->
        // the saved libraries stay, and the grid says when its titles do not load.
        if (!shows()) _state.update { it.copy(libraries = Libraries.Failed(error.message ?: error.toString())) }
        return@launch
      }
      needsViews = views.isEmpty()
      show(views)
      source.saveLibraryViews(views)
    }
  }

  private fun show(views: List<LibraryView>) {
    val before = _state.value.query
    _state.update { it.copy(libraries = Libraries.Loaded(views)) }
    if (views.any { it.id == _state.value.selectedID }) {
      // the chosen one stays, unless it is another kind of library by now.
      if (before != _state.value.query) apply(wait = 0)
      return
    }
    _state.update { it.copy(selectedID = null) }
    val saved = preferences.selectedLibraryID(userID)
    // with nothing saved the first real library opens, not a merged chip, as before the chips existed.
    (views.firstOrNull { it.id == saved } ?: views.firstOrNull { !it.isMerged } ?: views.firstOrNull())?.let { select(it.id) }
  }

  // the titles do not wait for this answer: only the letters need it, and the last visit's version
  // already holds or drops their lane.
  private fun checkVersion(source: LibraryBrowseSource) {
    versionJob?.cancel()
    versionJob = scope.launch {
      val version = try {
        source.libraryServerVersion()
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Exception) {
        null
      } ?: return@launch
      preferences.setServerVersion(version, userID)
      val supported = LibraryLetterIndex.supportsNameBounds(version)
      if (supported == _state.value.supportsLetters) return@launch
      lettersJob?.cancel()
      lettersKey = null
      _state.update { it.copy(supportsLetters = supported, letters = null, pendingLetter = null) }
      // the server was updated since the last visit, so its counts are good now.
      _state.value.query?.let(::loadLetters)
    }
  }

  fun select(libraryID: String) {
    if (libraryID == _state.value.selectedID && store.query.value != null) return
    if (!pushed) preferences.setSelectedLibraryID(libraryID, userID)
    val content = _state.value.libraries.let { (it as? Libraries.Loaded)?.views?.firstOrNull { view -> view.id == libraryID }?.content } ?: LibraryContent.of(libraryID)
    var saved = preferences.preferences(userID, libraryID)
    // a saved sort the content has no use for (box sets sort two ways) falls back to the title sort.
    if (saved.sort !in content.sorts) saved = saved.select(LibrarySort.title)
    lettersKey = null
    _state.update { it.copy(selectedID = libraryID, preferences = saved, options = null, optionsFailed = false, letters = null, pendingLetter = null) }
    loadFilterOptions()
    apply(wait = 0)
  }

  /** The filter choices this library offers. Saved choices it no longer offers are dropped. */
  fun loadFilterOptions() {
    val source = source ?: return
    val libraryID = _state.value.selectedID ?: return
    val content = _state.value.content
    // box sets have no filters, so there is nothing to ask for.
    if (!content.offersFilters) return
    optionsJob?.cancel()
    _state.update { it.copy(optionsFailed = false) }
    optionsJob = scope.launch {
      val options = try {
        source.libraryFilterOptions(libraryID, content)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Exception) {
        if (_state.value.selectedID == libraryID) _state.update { it.copy(optionsFailed = true) }
        return@launch
      }
      if (_state.value.selectedID != libraryID) return@launch
      val kept = _state.value.preferences.filters.keeping(options)
      _state.update { it.copy(options = options) }
      if (kept != _state.value.preferences.filters) update { it.copy(filters = kept) }
    }
  }

  fun setSort(sort: LibrarySort) = update { it.select(sort) }

  fun setOrder(order: LibrarySortOrder) = update { it.copy(order = order) }

  fun setLayout(layout: LibraryLayout) = update { it.copy(layout = layout) }

  fun setFilters(filters: LibraryFilters) = update { it.copy(filters = filters) }

  fun clearFilters() = setFilters(LibraryFilters.none)

  /** Saves a change and starts the query it implies, after the filter delay when filters moved. */
  private fun update(change: (LibraryPreferences) -> LibraryPreferences) {
    val libraryID = _state.value.selectedID ?: return
    val before = _state.value.preferences
    val after = change(before)
    if (after == before) return
    preferences.save(after, userID, libraryID)
    _state.update { it.copy(preferences = after) }
    // only the view changed: keep the count and the place, and reload just for other art.
    val viewOnly = after.copy(layout = before.layout) == before
    apply(wait = if (after.filters != before.filters) filterDelay else 0, restyle = viewOnly)
  }

  private fun apply(wait: Long, restyle: Boolean = false) {
    val query = _state.value.query ?: return
    applyJob?.cancel()
    applyJob = scope.launch {
      if (wait > 0) delay(wait)
      loadLetters(query)
      if (restyle) store.restyle(query) else store.reset(query)
    }
  }

  /** Counts each letter once per library and filter set, for the title sort only. */
  private fun loadLetters(query: LibraryQuery, first: String? = null, force: Boolean = false) {
    val state = _state.value
    if (!state.supportsLetters || (state.lettersRefused && !force) || query.sort != LibrarySort.title) return
    val key = query.libraryID to query.filters
    if (key == lettersKey && !force) return
    lettersKey = key
    lettersJob?.cancel()
    _state.update { it.copy(letters = null, lettersFailed = false) }
    val source = source ?: return
    lettersJob = scope.launch {
      val index = try {
        source.libraryLetterIndex(query, first)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: LibraryLettersUnavailable) {
        // the server answers, but not in a way that places a letter. Remember it for an unfiltered check, so the
        // next visit never reserves the gutter; the rail fades out now. A pull to refresh asks again.
        lettersKey = null
        if (query.filters == LibraryFilters.none && !pushed) {
          preferences.setHonorsLetters(false, server)
          _state.update { it.copy(lettersRefused = true, pendingLetter = null) }
        } else {
          _state.update { it.copy(lettersFailed = true, pendingLetter = null) }
        }
        return@launch
      } catch (_: Exception) {
        // no rail rather than a wrong one; the next change of library or filters tries again.
        lettersKey = null
        _state.update { it.copy(lettersFailed = true, pendingLetter = null) }
        return@launch
      }
      if (lettersKey == key) {
        _state.update { it.copy(letters = index) }
        if (!pushed) preferences.setHonorsLetters(true, server)
        _state.update { it.copy(lettersRefused = false) }
      }
    }
  }

  /**
   * A touch on the rail before the counts are in. The jump waits for them, and the counts restart once
   * with this letter's two first, so the wait is three requests, not 27.
   */
  fun requestLetter(letter: String) {
    val state = _state.value
    if (state.letters != null) return
    val firstTouch = state.pendingLetter == null
    _state.update { it.copy(pendingLetter = letter) }
    if (firstTouch) state.query?.let { loadLetters(it, first = letter, force = true) }
  }

  /** The letter waiting for its counts, cleared as it is taken. */
  fun takePendingLetter(): String? {
    val letter = _state.value.pendingLetter ?: return null
    _state.update { it.copy(pendingLetter = null) }
    return letter
  }

  /** Pull to refresh: the pages, the letter counts and the filter choices again. */
  suspend fun refresh() {
    if (_state.value.selectedID == null) {
      loadLibraries()
      return
    }
    lettersKey = null
    // a refused server is asked again on a pull, so a wrong verdict does not last for good.
    _state.value.query?.let { loadLetters(it, force = _state.value.lettersRefused) }
    loadFilterOptions()
    store.reload()
  }

  /** The first page failed: ask again. */
  fun retry() {
    if (_state.value.selectedID == null) {
      loadLibraries()
      return
    }
    scope.launch {
      lettersKey = null
      _state.value.query?.let(::loadLetters)
      store.retry()
    }
    // the chips are still those of the last visit.
    if (needsViews) loadLibraries()
  }
}

/**
 * Keeps one [LibraryModel] for the tab's navigation entry, and its grid
 * position with it.
 */
internal class LibraryViewModel(container: AppContainer) : ViewModel() {
  val model = LibraryModel(viewModelScope, LibraryPreferencesStore(container.settingsStore))
  val gridState = LazyGridState()

  /** Whether the filters sheet is open. Kept here so it survives a rotation. */
  var showsFilters by androidx.compose.runtime.mutableStateOf(false)

  /** The source for [service], or the debug sample library when it is on. */
  fun sourceFor(service: JellyfinService?): Pair<Any?, LibraryBrowseSource?> {
    if (BuildConfig.DEBUG && LibraryDemo.count > 0) return LibraryDemo to LibraryDemo.source()
    return service to service?.let(::JellyfinLibraryBrowseSource)
  }

  fun server(service: JellyfinService?): String =
    if (BuildConfig.DEBUG && LibraryDemo.count > 0) LibraryDemo.USER else service?.session?.server.orEmpty()

  fun userID(service: JellyfinService?): String =
    if (BuildConfig.DEBUG && LibraryDemo.count > 0) LibraryDemo.USER else service?.session?.userID.orEmpty()
}
