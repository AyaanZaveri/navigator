package app.navigator.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.appContainer
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogSection
import app.navigator.core.CatalogTitle
import app.navigator.core.HapticFeedback
import app.navigator.core.LiveChannel
import app.navigator.core.LiveSearchHit
import app.navigator.core.Lucide
import app.navigator.core.MetadataProvider
import app.navigator.core.SearchFilter
import app.navigator.core.SearchResults
import app.navigator.core.SearchStore
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.AccountPill
import app.navigator.ui.components.FlowLayout
import app.navigator.ui.components.HeaderAction
import app.navigator.ui.components.HeaderEdge
import app.navigator.ui.components.HeaderSurface
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.MediaCard
import app.navigator.ui.components.NavigatorButton
import app.navigator.ui.components.NavigatorButtonStyle
import app.navigator.ui.components.NavigatorFieldStyle
import app.navigator.ui.components.NavigatorTextField
import app.navigator.ui.components.PosterCardSkeleton
import app.navigator.ui.components.PrefetchCardArtwork
import app.navigator.ui.components.Segment
import app.navigator.ui.components.SegmentedControl
import app.navigator.ui.components.SectionHeader
import app.navigator.ui.components.TabRootHeader
import app.navigator.ui.components.TabRootTitle
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.cardButton
import app.navigator.ui.components.mediaSummary
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.live.LiveChannelActionsHost
import app.navigator.ui.live.LiveProgramInfo
import app.navigator.ui.live.LiveProgramSheet
import app.navigator.ui.live.LiveSearchRow
import app.navigator.ui.live.LiveSearchRowSkeleton
import app.navigator.ui.live.rememberLiveChannelActions
import app.navigator.ui.navigation.AppTab
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.navigation.LocalTabBarClearance
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics
import kotlinx.coroutines.launch

// parity: search.titles, search.live-tv
/**
 * The Search tab root, ported from `SearchView.swift`.
 *
 * - Results follow the field as the person types: [SearchModel] sends one
 *   debounced search for the last term. Movies and shows land as each
 *   request finishes, with skeleton cards holding the rest of the row.
 * - Before a search, the provider's trending or popular movies fill the
 *   grid.
 * - The title row is the other tabs' header, with the account pill across
 *   from the title. The type filter is as wide as the field over it.
 * - Selecting the tab again scrolls to the top. Scrolling the results or
 *   pressing the keyboard's search key closes the keyboard; the tab bar
 *   hides while it is open.
 */
@Composable
fun SearchScreen() {
  val container = LocalAppContainer.current
  val router = LocalAppRouter.current
  val viewModel: SearchViewModel = viewModel { SearchViewModel(appContainer) }
  val model = viewModel.model
  val store = model.store

  val query = rememberTextFieldState()
  val term = SearchQuery.term(query.text)
  val titleRevision by container.metadataSettings.titleRevision.collectAsStateWithLifecycle()
  val preferences by container.metadataSettings.preferences.collectAsStateWithLifecycle()
  val service by container.appModel.service.collectAsStateWithLifecycle()
  val searchAttempt by model.searchAttempt.collectAsStateWithLifecycle()
  val discoveryAttempt by model.discoveryAttempt.collectAsStateWithLifecycle()
  val lastSearch by model.lastSearch.collectAsStateWithLifecycle()
  val finishedDiscovery by model.finishedDiscovery.collectAsStateWithLifecycle()
  val discoveryFailed by model.discoveryFailed.collectAsStateWithLifecycle()
  val results by store.results.collectAsStateWithLifecycle()
  val storePhase by store.phase.collectAsStateWithLifecycle()
  val filter by store.filter.collectAsStateWithLifecycle()
  val isSearching by store.isSearching.collectAsStateWithLifecycle()
  val discovery by store.discovery.collectAsStateWithLifecycle()

  val discoveryRequest = DiscoveryRequest(revision = titleRevision, attempt = discoveryAttempt)
  val request = SearchRequest(term = term, discoveryRevision = titleRevision, service = service, attempt = searchAttempt)
  LaunchedEffect(discoveryRequest) { model.loadDiscovery(discoveryRequest) }
  LaunchedEffect(request) { model.search(request) }

  // parity: search.live-tv
  val liveModel by container.appModel.liveTV.collectAsStateWithLifecycle()
  val hasLiveTV = liveModel?.let { it.isAvailable.collectAsStateWithLifecycle().value } == true
  val live = liveModel.takeIf { hasLiveTV }
  val hiddenGroups = live?.let { it.hiddenGroups.collectAsStateWithLifecycle().value }.orEmpty()
  // its own request: live tv must not wait for the catalogs, and a server without it is never asked.
  val liveRequest = LiveSearchRequest(term = term, live = live, hidden = hiddenGroups)
  LaunchedEffect(liveRequest) { model.searchLive(liveRequest) }
  val liveShown = live?.finder?.let { finder ->
    val found by finder.results.collectAsStateWithLifecycle()
    // read so that the skeleton goes when the first answer is empty.
    val waiting by finder.isWaiting.collectAsStateWithLifecycle()
    val late by finder.isLate.collectAsStateWithLifecycle()
    remember(found, waiting, late, term) { LiveShown(found, isWaiting = finder.isWaiting(forTerm = term), isLate = late) }
  }
  val channelActions = rememberLiveChannelActions()
  var programInfo by remember { mutableStateOf<LiveProgramInfo?>(null) }
  // a search that came for its later programs.
  var laterFirst by rememberSaveable { mutableStateOf<String?>(null) }
  val handed by router.liveSearch.collectAsStateWithLifecycle()
  LaunchedEffect(handed) {
    val search = handed ?: return@LaunchedEffect
    store.selectFilter(SearchFilter.live)
    query.setTextAndPlaceCursorAtEnd(search)
    laterFirst = search
    router.tookLiveSearch()
  }
  programInfo?.let { LiveProgramSheet(it, channelActions) { programInfo = null } }
  LiveChannelActionsHost(channelActions)

  val shownPhase = SearchQuery.phase(request, results.term, lastSearch, storePhase)
  val gridState = rememberLazyGridState()
  val scope = rememberCoroutineScope()
  val focusManager = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current

  // a new term starts at the top; the first composition keeps the restored position.
  var scrolledTerm by rememberSaveable { mutableStateOf(term) }
  LaunchedEffect(term) {
    if (term != scrolledTerm) {
      scrolledTerm = term
      gridState.scrollToItem(0)
    }
  }
  LaunchedEffect(router, gridState) {
    router.reselections.collect { tab -> if (tab == AppTab.search) gridState.animateScrollToItem(0) }
  }
  // the tab leaves composition when another is selected; take the keyboard with it.
  DisposableEffect(Unit) { onDispose { keyboard?.hide() } }

  SearchContent(
    query = query,
    term = term,
    shownPhase = shownPhase,
    storePhase = storePhase,
    results = results,
    filter = filter,
    isSearching = isSearching,
    discovery = discovery,
    discoveryTitle = discovery?.name ?: stringResource(
      if (preferences.provider == MetadataProvider.tmdb) R.string.search_discovery_trending else R.string.search_discovery_popular,
    ),
    discoveryReady = finishedDiscovery?.revision == discoveryRequest.revision,
    discoveryFailed = discoveryFailed,
    gridState = gridState,
    onFilter = { selected ->
      if (selected != filter) laterFirst = null
      store.selectFilter(selected)
      scope.launch { gridState.scrollToItem(0) }
    },
    onSubmit = {
      focusManager.clearFocus()
      // search runs as the person types; the search key retries a failed one.
      if (shownPhase == SearchStore.Phase.failed) model.retrySearch()
    },
    onRetry = model::retrySearch,
    onRetryDiscovery = model::retryDiscovery,
    onBrowse = {
      focusManager.clearFocus()
      router.select(AppTab.home)
    },
    onOpen = { focusManager.clearFocus() },
    live = liveShown,
    laterFirst = laterFirst == term,
    liveRow = { hit, names, lineup ->
      LiveSearchRow(
        hit,
        isNameShared = hit.channel.name in names,
        lineup = lineup,
        actions = channelActions,
        showInfo = { programInfo = it },
        onOpen = { focusManager.clearFocus() },
      )
    },
  )
}

/** A live TV result: the hit, the names that several channels have, and the channels beside it. */
internal typealias LiveRowContent = @Composable (LiveSearchHit, Set<String>, List<LiveChannel>) -> Unit

/**
 * Search's layout, apart from where its state comes from, so previews can
 * draw each phase with fake titles.
 */
@Composable
internal fun SearchContent(
  query: TextFieldState,
  term: String,
  shownPhase: SearchStore.Phase,
  storePhase: SearchStore.Phase,
  results: SearchResults,
  filter: SearchFilter,
  isSearching: Boolean,
  discovery: CatalogSection?,
  discoveryTitle: String,
  discoveryReady: Boolean,
  discoveryFailed: Boolean,
  gridState: LazyGridState,
  onFilter: (SearchFilter) -> Unit,
  onSubmit: () -> Unit,
  onRetry: () -> Unit,
  onRetryDiscovery: () -> Unit,
  onBrowse: () -> Unit,
  onOpen: () -> Unit,
  live: LiveShown? = null,
  laterFirst: Boolean = false,
  liveRow: LiveRowContent = { _, _, _ -> },
) {
  val palette = NavigatorTheme.palette
  val showsLiveOnly = live?.isAlone(term, filter) == true
  val livePlace = live?.place(term, filter, results, storePhase) ?: LivePlace.none
  // the grid holds its first visible item in place, so live tv rows that
  // came after the titles landed above the top, where nobody saw them. the
  // same for a part, such as Later, that a new answer puts before the others.
  val top: Any = if (showsLiveOnly) live.results to laterFirst else livePlace == LivePlace.first
  val shownTop = remember { mutableStateOf(top) }
  SideEffect {
    if (shownTop.value != top) {
      shownTop.value = top
      if (gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0) gridState.requestScrollToItem(0)
    }
  }
  val metrics = rememberLayoutMetrics()
  val density = LocalDensity.current
  val focusManager = LocalFocusManager.current
  val layout = SearchLayout(metrics.width, metrics.height, density.fontScale)
  // the shown grid looks up its composed posters as they arrive and warms
  // their images, so cards further down draw poster and logo on their first frame.
  val cardTitles = remember(term.isEmpty(), results, discovery) {
    (if (term.isEmpty()) discovery?.items.orEmpty() else results.all).map { it.title }
  }
  PrefetchCardArtwork(cardTitles, cardWidth = layout.cardWidth, memory = SEARCH_WARM_MEMORY)
  val clearance = LocalTabBarClearance.current
  val keyboardInset = with(density) { WindowInsets.ime.getBottom(this).toDp() }
  var fieldFocused by remember { mutableStateOf(false) }
  // the results scroll under the keyboard; a drag closes it, as scrollDismissesKeyboard(.immediately).
  val dismissKeyboard = remember(focusManager) {
    object : NestedScrollConnection {
      override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (fieldFocused && source == NestedScrollSource.UserInput && available.y != 0f) focusManager.clearFocus()
        return Offset.Zero
      }
    }
  }
  val titlesSlot = SearchQuery.filterSlot(term, results.term, storePhase, shownPhase)
  // live tv has its answer before the titles do.
  val slot = if (showsLiveOnly && titlesSlot == FilterSlot.loading) FilterSlot.filter else titlesSlot

  // the grid runs under the pinned title, field and filter and blurs there as it scrolls, as on library and
  // downloads. before, it stopped at a hard line under the field.
  val headerBlur = rememberBlurTarget()
  val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  // the header's measured height; the first frame uses its size at the default text size, so the grid starts in place.
  var headerHeight by remember {
    mutableStateOf(statusTop + TabRootHeader.top + ControlMetrics.minHeight + Spacing.m + SEARCH_FIELD_HEIGHT + Spacing.s)
  }
  val scrolled = remember(gridState) {
    { if (gridState.firstVisibleItemIndex > 0) 1f else (gridState.firstVisibleItemScrollOffset / with(density) { Spacing.l.toPx() }).coerceIn(0f, 1f) }
  }

  Box(
    Modifier
      .fillMaxSize()
      .background(palette.background)
      .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
      .testTag("search"),
  ) {
    LazyVerticalGrid(
      columns = GridCells.Fixed(layout.columns),
      state = gridState,
      // poster cards compose ahead of the scroll in idle frames and stay
      // composed a screen behind it, as Home's rails do.
      cacheWindow = SearchCacheWindow,
      modifier = Modifier
        .fillMaxSize()
        .blurTarget(headerBlur)
        .nestedScroll(dismissKeyboard)
        .testTag("search-results"),
      // the last row clears the floating tab bar, or the keyboard while it is open.
      contentPadding = PaddingValues(
        start = layout.gutter,
        end = layout.gutter,
        top = headerHeight + Spacing.l,
        bottom = max(clearance, keyboardInset),
      ),
      horizontalArrangement = Arrangement.spacedBy(layout.gap),
    ) {
      if (term.isEmpty()) {
        fullRow("discovery-heading") {
          Text(
            discoveryTitle,
            modifier = Modifier
              .padding(bottom = Spacing.m)
              .semantics { heading() }
              .testTag("search-discovery-heading"),
            style = TypeRole.sectionTitle.style,
            color = palette.foreground,
          )
        }
      }
      val showsAllLive = {
        focusManager.clearFocus()
        onFilter(SearchFilter.live)
      }
      if (live != null && livePlace == LivePlace.first) {
        liveRows(live, metrics, layout, liveRow, showsAllLive)
        if (results.term != term || storePhase == SearchStore.Phase.results || storePhase == SearchStore.Phase.loading) {
          fullRow("titles-heading") { SectionHeader(stringResource(R.string.search_live_titles), metrics, Modifier.padding(bottom = Spacing.m)) }
        }
      }
      if (live != null && showsLiveOnly) {
        liveResults(live, laterFirst, metrics, layout, liveRow, onShowAll = { onFilter(SearchFilter.all) }, onRetry, onBrowse)
      } else {
        when (shownPhase) {
          SearchStore.Phase.idle -> {
            val items = discovery?.items.orEmpty()
            when {
              !discoveryReady -> skeletons(layout, R.string.search_loading_discovery, "search-loading-discovery")
              items.isNotEmpty() -> {
                cards(items, layout, onOpen)
                if (discoveryFailed) discoveryRetry(R.string.search_discovery_refresh_failed, onRetryDiscovery)
              }
              discoveryFailed -> discoveryRetry(R.string.search_discovery_unavailable, onRetryDiscovery)
              else -> fullRow("discovery-empty") {
                Text(
                  stringResource(R.string.search_discovery_empty),
                  style = TypeRole.caption.style,
                  color = palette.mutedForeground,
                )
              }
            }
          }
          SearchStore.Phase.results -> {
            val entries = results.items(filter)
            cards(entries, layout, onOpen, placeholders = SearchQuery.trailingPlaceholders(entries.size, layout.columns, isSearching))
            if (isSearching) {
              fullRow("loading-more") {
                val label = stringResource(R.string.search_loading_more)
                StatusLabel(label, "search-loading-more")
              }
            }
          }
          SearchStore.Phase.loading -> skeletons(layout, R.string.search_loading, "search-loading")
          SearchStore.Phase.failed, SearchStore.Phase.filteredEmpty, SearchStore.Phase.empty ->
            // live tv above is an answer; "No titles found" under it reads as a failure.
            if (shownPhase != SearchStore.Phase.empty || livePlace == LivePlace.none) fullRow("empty-state") {
              SearchEmptyStateView(
                state = SearchEmptyState.of(shownPhase, hasLiveTV = live != null),
                onRetry = onRetry,
                onShowAll = { onFilter(SearchFilter.all) },
                onBrowse = onBrowse,
              )
            }
        }
        if (live != null && livePlace == LivePlace.last) liveRows(live, metrics, layout, liveRow, showsAllLive)
      }
    }
    // Keep the transition inside the space between the controls and the first result.
    HeaderSurface(
      modifier = Modifier.fillMaxWidth().height(headerHeight + Spacing.l),
      progress = scrolled,
      fade = Spacing.l,
      target = headerBlur,
      edge = HeaderEdge.pinned,
    )
    SearchHeader(
      layout = layout,
      placeholder = stringResource(if (live != null) R.string.search_field_placeholder_live else R.string.search_field_placeholder),
      query = query,
      slot = slot,
      results = results,
      live = live,
      filter = filter,
      onFilter = onFilter,
      onSubmit = onSubmit,
      onFocusChanged = { fieldFocused = it },
      modifier = Modifier
        // measured outside the paddings, so the height takes in the status bar.
        .onSizeChanged { size ->
          val height = with(density) { size.height.toDp() }
          if (height > 0.dp && height != headerHeight) headerHeight = height
        }
        // the header draws over the grid, so talkback is told to read it first.
        .semantics {
          isTraversalGroup = true
          traversalIndex = -1f
        },
    )
  }
}

// MARK: Header

// parity: platform.page-headers
/**
 * The tab root's title row with the account pill, as on Library, Downloads
 * and Live TV, then the field, then the type filter in the place Live TV has
 * its groups. All of it stays put while the results scroll under it.
 */
@Composable
private fun SearchHeader(
  layout: SearchLayout,
  placeholder: String,
  query: TextFieldState,
  slot: FilterSlot,
  results: SearchResults,
  live: LiveShown?,
  filter: SearchFilter,
  onFilter: (SearchFilter) -> Unit,
  onSubmit: () -> Unit,
  onFocusChanged: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(modifier.fillMaxWidth().statusBarsPadding().padding(bottom = Spacing.s)) {
    Row(
      Modifier
        .fillMaxWidth()
        .padding(start = layout.gutter, end = layout.gutter - Spacing.xs, top = TabRootHeader.top),
      horizontalArrangement = Arrangement.SpaceBetween,
      // the pill keeps the row's top line at any text size, so it sits where the other tabs put it.
      verticalAlignment = Alignment.Top,
    ) {
      TabRootTitle(stringResource(R.string.search_title), Modifier.weight(1f, fill = false))
      AccountPill()
    }
    if (layout.horizontalToolbar) {
      Row(
        Modifier.padding(horizontal = layout.gutter).padding(top = Spacing.m),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xl),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        SearchField(query, placeholder, onSubmit, onFocusChanged, Modifier.width(layout.fieldWidth))
        // side by side, two capsules of different heights look like a mistake.
        TypeFilter(slot, results, live, filter, onFilter, Modifier.width(layout.filterWidth), height = ControlMetrics.fieldHeight)
      }
    } else {
      SearchField(
        query,
        placeholder,
        onSubmit,
        onFocusChanged,
        Modifier.padding(horizontal = layout.gutter).padding(top = Spacing.m).width(layout.fieldWidth),
      )
      TypeFilter(
        slot,
        results,
        live,
        filter,
        onFilter,
        Modifier.padding(horizontal = layout.gutter).padding(top = Spacing.m).width(layout.fieldWidth),
      )
    }
  }
}

/**
 * The type filter. One of a few short choices is always on, so it is a
 * [SegmentedControl] and not chips, and it is as wide as the field. It stays
 * while a search runs, so nothing blinks from one letter to the next. When
 * large text does not fit, it scrolls.
 */
@Composable
private fun TypeFilter(
  slot: FilterSlot,
  results: SearchResults,
  live: LiveShown?,
  selected: SearchFilter,
  onSelect: (SearchFilter) -> Unit,
  modifier: Modifier = Modifier,
  height: Dp = ControlMetrics.railHeight,
) {
  if (slot == FilterSlot.none) return
  val segments = FilterLabel.all(results, live?.results).map { label ->
    val text = stringResource(label.label)
    val plural = if (label.filter == SearchFilter.live) R.plurals.search_filter_live_spoken else R.plurals.search_filter_spoken
    Segment(
      id = label.filter,
      label = text,
      // the counts are the last search's until this one has an answer.
      spoken = if (slot == FilterSlot.loading) text else pluralStringResource(plural, label.count, text, label.count),
      tag = "search-filter-${label.filter.rawValue}",
    )
  }
  val measurer = rememberTextMeasurer()
  val style = TypeRole.control.face(NavigatorFace.semibold).style
  val widest = with(LocalDensity.current) { segments.maxOf { measurer.measure(it.label, style, maxLines = 1).size.width }.toDp() }
  SegmentedControl(
    segments = segments,
    selected = selected,
    onSelect = onSelect,
    accessibilityLabel = stringResource(R.string.search_filters_label),
    modifier = modifier,
    tag = "search-filters",
    minSegment = widest + Spacing.s * 2,
    filter = true,
    filterHeight = height,
  )
}

/** Keeps the first 300 characters, as the Swift binding's `prefix(300)`; a long paste is cut, not refused. */
private val searchLimit = InputTransformation {
  if (length > SearchQuery.limit) replace(SearchQuery.limit, length, "")
}

/** The filled capsule field with a search icon and a plain clear button (mobile DESIGN.md, Search). */
@Composable
private fun SearchField(
  query: TextFieldState,
  placeholder: String,
  onSubmit: () -> Unit,
  onFocusChanged: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  val palette = NavigatorTheme.palette
  val empty = query.text.isEmpty()
  val clearLabel = stringResource(R.string.search_clear)
  NavigatorTextField(
    state = query,
    modifier = modifier
      .onFocusChanged { onFocusChanged(it.isFocused) }
      .testTag("search-input"),
    placeholder = placeholder,
    style = NavigatorFieldStyle.capsule,
    fill = palette.muted,
    // 2dp above and below a 48dp clear button keeps the 52dp capsule.
    contentPadding = PaddingValues(start = Spacing.l, end = if (empty) Spacing.l else Spacing.xs, top = 2.dp, bottom = 2.dp),
    keyboardOptions = KeyboardOptions(
      capitalization = KeyboardCapitalization.None,
      autoCorrectEnabled = false,
      keyboardType = KeyboardType.Text,
      imeAction = ImeAction.Search,
    ),
    onKeyboardAction = { onSubmit() },
    inputTransformation = searchLimit,
    leading = { LucideIcon(Lucide.search, size = ControlMetrics.iconSize, tint = palette.mutedForeground) },
    trailing = if (empty) {
      null
    } else {
      {
        Box(
          Modifier
            .size(ControlMetrics.minHeight)
            .cardButton(onClick = { query.clearText() }, haptic = HapticFeedback.selection)
            .semantics { contentDescription = clearLabel }
            .testTag("search-clear"),
          contentAlignment = Alignment.Center,
        ) {
          LucideIcon(Lucide.x, size = 22.dp, tint = palette.mutedForeground)
        }
      }
    },
  )
}

// MARK: Grid

private fun LazyGridScope.fullRow(key: String, content: @Composable () -> Unit) {
  item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }
}

private fun LazyGridScope.cards(entries: List<CatalogEntry>, layout: SearchLayout, onOpen: () -> Unit, placeholders: Int = 0) {
  items(SearchQuery.gridEntries(entries), key = { it.id }, contentType = { "poster" }) { entry ->
    MediaCard(
      item = entry.title.mediaSummary,
      width = layout.cardWidth,
      // the year and type fit on one line from 132dp.
      showType = layout.cardWidth >= 132.dp,
      titleLines = 2,
      catalog = entry,
      onOpen = onOpen,
      artworkTitle = entry.title,
      modifier = Modifier.padding(bottom = Spacing.xxl),
    )
  }
  items(placeholders, key = { "placeholder-$it" }, contentType = { "skeleton" }) {
    PosterCardSkeleton(
      width = layout.cardWidth,
      modifier = Modifier
        .padding(bottom = Spacing.xxl)
        .clearAndSetSemantics { },
    )
  }
}

/**
 * A screen of skeleton cards in the results grid's own columns, so the
 * cards land in place. TalkBack reads one label in their stead.
 */
private fun LazyGridScope.skeletons(layout: SearchLayout, label: Int, tag: String) {
  fullRow("skeleton-label") {
    StatusLabel(stringResource(label), tag)
  }
  cards(emptyList(), layout, onOpen = {}, placeholders = layout.columns * layout.skeletonRows)
}

/**
 * A loading status TalkBack can reach and hears once when it appears.
 * 1dp, not zero: TalkBack skips nodes without bounds.
 */
@Composable
private fun StatusLabel(text: String, tag: String) {
  Spacer(
    Modifier
      .height(1.dp)
      .fillMaxWidth()
      .semantics {
        contentDescription = text
        liveRegion = LiveRegionMode.Polite
      }
      .testTag(tag),
  )
}

private fun LazyGridScope.discoveryRetry(message: Int, onRetry: () -> Unit) {
  fullRow("discovery-retry") {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
      Text(stringResource(message), style = TypeRole.caption.style, color = NavigatorTheme.palette.mutedForeground)
      NavigatorButton(
        onClick = onRetry,
        variant = NavigatorButtonStyle.Variant.secondary,
        modifier = Modifier.testTag("search-discovery-retry"),
      ) {
        Text(stringResource(R.string.search_try_again))
      }
    }
  }
}

/** The failed, empty and filtered-empty message with its next steps. */
@Composable
private fun SearchEmptyStateView(state: SearchEmptyState, onRetry: () -> Unit, onShowAll: () -> Unit, onBrowse: () -> Unit) {
  val palette = NavigatorTheme.palette
  Column(
    Modifier
      .fillMaxWidth()
      .heightIn(min = 260.dp)
      .padding(horizontal = Spacing.s, vertical = Spacing.xxxl)
      .testTag("search-empty-state"),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(Spacing.m, Alignment.CenterVertically),
  ) {
    Box(
      Modifier
        .size(48.dp)
        .background(palette.muted, RoundedCornerShape(Radius.largeButton)),
      contentAlignment = Alignment.Center,
    ) {
      LucideIcon(Lucide.search, size = 24.dp, tint = palette.mutedForeground)
    }
    Text(
      stringResource(state.title),
      modifier = Modifier.semantics { heading() },
      // balanced lines, so a two-line heading does not leave one word alone.
      style = TypeRole.sectionTitle.style.copy(lineBreak = LineBreak.Heading),
      color = palette.foreground,
      textAlign = TextAlign.Center,
    )
    Text(
      stringResource(state.hint),
      modifier = Modifier.widthIn(max = 320.dp),
      style = TypeRole.caption.style.copy(lineBreak = LineBreak.Paragraph),
      color = palette.mutedForeground,
      textAlign = TextAlign.Center,
    )
    FlowLayout(Modifier.padding(top = Spacing.xs), spacing = Spacing.s, alignment = Alignment.CenterHorizontally) {
      if (state.retry) {
        NavigatorButton(onClick = onRetry, variant = NavigatorButtonStyle.Variant.outline, modifier = Modifier.testTag("search-retry")) {
          Text(stringResource(R.string.search_try_again))
        }
      }
      if (state.showAll) {
        NavigatorButton(onClick = onShowAll, variant = NavigatorButtonStyle.Variant.outline, modifier = Modifier.testTag("search-show-all")) {
          Text(stringResource(R.string.search_show_all))
        }
      }
      NavigatorButton(onClick = onBrowse, variant = NavigatorButtonStyle.Variant.secondary, modifier = Modifier.testTag("search-browse")) {
        Text(stringResource(R.string.search_browse))
      }
    }
  }
}

// MARK: Live TV

/** The place of each row of the full list that has not arrived. */
private const val LIVE_SKELETONS = 12

/** The best of live TV beside the titles: a few rows, however many match, so the titles stay on the first screen. */
private fun LazyGridScope.liveRows(live: LiveShown, metrics: LayoutMetrics, layout: SearchLayout, row: LiveRowContent, onShowAll: () -> Unit) {
  fullRow("live-rows") {
    val hits = remember(live.results, layout.liveRows) { live.results.best(layout.liveRows) }
    val lineup = remember(hits) { liveLineup(hits) }
    val names = remember(live.results) { live.results.sharedNames }
    val count = live.results.count
    val haptics = LocalHaptics.current
    Column(
      Modifier.padding(bottom = Spacing.xxl).testTag(if (live.isWaiting) "search-live-loading" else "search-live"),
      verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        SectionHeader(stringResource(R.string.search_live_rows), metrics)
        if (!live.isWaiting && count > hits.size) {
          HeaderAction(
            onClick = {
              haptics.play(HapticFeedback.selection)
              onShowAll()
            },
            label = stringResource(R.string.search_live_all_label, count),
            // a full touch target in a header that is only as high as its text.
            modifier = Modifier.overflowHeight().testTag("search-live-all"),
          ) { ink ->
            Text(stringResource(R.string.search_live_all, count), style = TypeRole.control.style.copy(fontFeatureSettings = "tnum"), color = ink, maxLines = 1)
            LucideIcon(Lucide.chevronRight, size = 16.dp, strokeWidth = 2f, tint = ink)
          }
        }
      }
      if (live.isWaiting) {
        (0 until layout.liveRows).chunked(layout.liveColumns).forEach { line -> LiveLine(line, layout) { LiveSearchRowSkeleton() } }
      } else {
        hits.chunked(layout.liveColumns).forEach { line -> LiveLine(line, layout) { row(it, names, lineup) } }
      }
    }
  }
}

/** Takes no height in its row beyond a line of text, and is centered on it. */
private fun Modifier.overflowHeight(): Modifier = layout { measurable, constraints ->
  val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
  val height = minOf(placeable.height, 24.dp.roundToPx())
  layout(placeable.width, height) { placeable.place(0, (height - placeable.height) / 2) }
}

/** Everything live TV has for the search, in the parts a viewer thinks in. */
private fun LazyGridScope.liveResults(
  live: LiveShown,
  laterFirst: Boolean,
  metrics: LayoutMetrics,
  layout: SearchLayout,
  row: LiveRowContent,
  onShowAll: () -> Unit,
  onRetry: () -> Unit,
  onBrowse: () -> Unit,
) {
  val results = live.results
  when {
    live.isWaiting -> {
      fullRow("skeleton-label") { StatusLabel(stringResource(R.string.search_loading_live), "search-loading-live") }
      (0 until LIVE_SKELETONS).chunked(layout.liveColumns).forEach { line ->
        fullRow("live-skeletons-${line.first()}") { LiveLine(line, layout, Modifier.padding(bottom = Spacing.m)) { LiveSearchRowSkeleton() } }
      }
    }
    // the last answer stays until the next one is here, so typing on does not flash this.
    results.isEmpty -> fullRow("empty-state") {
      SearchEmptyStateView(SearchEmptyState.live, onRetry = onRetry, onShowAll = onShowAll, onBrowse = onBrowse)
    }
    else -> {
      val names = results.sharedNames
      val later = R.string.search_live_later to results.timetable
      val airing = R.string.search_live_airing to results.airing
      val parts = listOfNotNull(
        later.takeIf { laterFirst },
        // the part that leads the rows beside the titles leads here too.
        airing.takeIf { results.startsWithPrograms },
        R.string.search_live_channels to results.channels,
        airing.takeUnless { results.startsWithPrograms },
        later.takeUnless { laterFirst },
      ).filter { it.second.isNotEmpty() }
      parts.forEachIndexed { index, (title, hits) ->
        fullRow("live-heading-$title") {
          SectionHeader(
            stringResource(title),
            metrics,
            Modifier
              .padding(top = if (index == 0) 0.dp else Spacing.xxl - Spacing.m, bottom = Spacing.m)
              .then(if (index == 0) Modifier.testTag("search-live-results") else Modifier),
          )
        }
        val lineup = liveLineup(hits)
        hits.chunked(layout.liveColumns).forEach { line ->
          fullRow("live-$title-${line.first().id}") {
            LiveLine(line, layout, Modifier.padding(bottom = Spacing.m)) { row(it, names, lineup) }
          }
        }
      }
    }
  }
}

/** One line of the live TV list, which has its own columns in the titles' grid. */
@Composable
private fun <Item> LiveLine(items: List<Item>, layout: SearchLayout, modifier: Modifier = Modifier, content: @Composable (Item) -> Unit) {
  Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(layout.gap), verticalAlignment = Alignment.CenterVertically) {
    items.forEach { Box(Modifier.weight(1f)) { content(it) } }
    // the last line keeps the columns of the others.
    repeat(layout.liveColumns - items.size) { Spacer(Modifier.weight(1f)) }
  }
}

// MARK: Previews

private fun previewTitle(id: Int, kind: CatalogKind, name: String, year: Int) =
  CatalogEntry(CatalogTitle(id = "tt${1_000_000 + id}", kind = kind, name = name, year = year, genres = listOf("Drama")))

private val previewEntries = listOf(
  previewTitle(1, CatalogKind.movie, "Dune: Part Two", 2024),
  previewTitle(2, CatalogKind.series, "Dune: Prophecy", 2024),
  previewTitle(3, CatalogKind.movie, "Dune", 2021),
  previewTitle(4, CatalogKind.movie, "Dune", 1984),
  previewTitle(5, CatalogKind.series, "Frank Herbert's Dune", 2000),
)

@Composable
private fun SearchPreview(
  query: String,
  shownPhase: SearchStore.Phase,
  results: SearchResults = SearchResults(term = query),
  filter: SearchFilter = SearchFilter.all,
  isSearching: Boolean = false,
  dark: Boolean = true,
) {
  NavigatorTheme(darkTheme = dark) {
    SearchContent(
      query = rememberTextFieldState(query),
      term = query,
      shownPhase = shownPhase,
      storePhase = shownPhase,
      results = results,
      filter = filter,
      isSearching = isSearching,
      discovery = CatalogSection(id = "cinemeta-movie", name = "Popular movies", items = previewEntries.filter { it.title.kind == CatalogKind.movie }),
      discoveryTitle = "Popular movies",
      discoveryReady = true,
      discoveryFailed = false,
      gridState = rememberLazyGridState(),
      onFilter = {},
      onSubmit = {},
      onRetry = {},
      onRetryDiscovery = {},
      onBrowse = {},
      onOpen = {},
    )
  }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun SearchDiscoveryPreview() = SearchPreview(query = "", shownPhase = SearchStore.Phase.idle, dark = false)

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun SearchResultsPreview() = SearchPreview(
  query = "dune",
  shownPhase = SearchStore.Phase.results,
  results = SearchResults(
    term = "dune",
    movies = previewEntries.filter { it.title.kind == CatalogKind.movie },
    series = previewEntries.filter { it.title.kind == CatalogKind.series },
  ),
  isSearching = true,
)

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun SearchLoadingPreview() = SearchPreview(query = "dune", shownPhase = SearchStore.Phase.loading)

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun SearchFailedPreview() = SearchPreview(query = "dune", shownPhase = SearchStore.Phase.failed, dark = false)

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun SearchFilteredEmptyPreview() = SearchPreview(
  query = "severance",
  shownPhase = SearchStore.Phase.filteredEmpty,
  results = SearchResults(term = "severance", series = previewEntries.filter { it.title.kind == CatalogKind.series }),
  filter = SearchFilter.movie,
)

@Preview(widthDp = 900, heightDp = 700)
@Composable
private fun SearchWidePreview() = SearchPreview(
  query = "dune",
  shownPhase = SearchStore.Phase.results,
  results = SearchResults(
    term = "dune",
    movies = previewEntries.filter { it.title.kind == CatalogKind.movie },
    series = previewEntries.filter { it.title.kind == CatalogKind.series },
  ),
)

private val SearchCacheWindow = LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 1f)

/** The field's capsule at the default text size: a 48dp clear button and 2dp on each side. */
private val SEARCH_FIELD_HEIGHT = 52.dp

/** Search cards decoded ahead: about two phone screens of the grid, as Swift's `memory: 24`. */
private const val SEARCH_WARM_MEMORY = 24
