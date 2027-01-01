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
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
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
import app.navigator.core.LiveGuideStore
import app.navigator.core.LiveLeagueGames
import app.navigator.core.LiveSearchHit
import app.navigator.core.LiveSports
import app.navigator.core.Lucide
import app.navigator.core.MetadataProvider
import app.navigator.core.SearchFilter
import app.navigator.core.SearchResults
import app.navigator.core.SearchStore
import app.navigator.core.SportsLeague
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.AccountPill
import app.navigator.ui.components.AnchoredMenu
import app.navigator.ui.components.AnchoredMenuVariant
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.FilterChip
import app.navigator.ui.components.FlowLayout
import app.navigator.ui.components.HeaderAction
import app.navigator.ui.components.HeaderEdge
import app.navigator.ui.components.HeaderSurface
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.MenuChoice
import app.navigator.ui.components.MediaCard
import app.navigator.ui.components.NavigatorButton
import app.navigator.ui.components.NavigatorButtonStyle
import app.navigator.ui.components.NavigatorFieldStyle
import app.navigator.ui.components.NavigatorTextField
import app.navigator.ui.components.PosterCardSkeleton
import app.navigator.ui.components.PrefetchCardArtwork
import app.navigator.ui.components.Segment
import app.navigator.ui.components.SegmentMenu
import app.navigator.ui.components.SegmentedControl
import app.navigator.ui.components.SegmentedControlMetrics
import app.navigator.ui.components.SectionHeader
import app.navigator.ui.components.TabRootHeader
import app.navigator.ui.components.TabRootTitle
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.cardButton
import app.navigator.ui.components.filterChipRow
import app.navigator.ui.components.mediaSummary
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.library.centerItem
import app.navigator.ui.live.LiveChannelActionsHost
import app.navigator.ui.live.LiveProgramInfo
import app.navigator.ui.live.LiveProgramSheet
import app.navigator.ui.live.LiveSearchRow
import app.navigator.ui.live.LiveSearchRowSkeleton
import app.navigator.ui.live.rememberLiveChannelActions
import app.navigator.ui.live.rememberMinute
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// parity: search.titles, search.live-tv, search.leagues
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
  val isSearching by store.isSearching.collectAsStateWithLifecycle()
  val storedDiscovery by store.discovery.collectAsStateWithLifecycle()

  // parity: search.live-tv
  val liveModel by container.appModel.liveTV.collectAsStateWithLifecycle()
  val hasLiveTV = liveModel?.let { it.isAvailable.collectAsStateWithLifecycle().value } == true
  val live = liveModel.takeIf { hasLiveTV }
  val hiddenGroups = live?.let { it.hiddenGroups.collectAsStateWithLifecycle().value }.orEmpty()
  // parity: search.sports, search.saved-mode
  var savedMode by remember(service) { mutableStateOf(container.appSettings.searchMode(service?.session)) }
  var linkedLiveResults by rememberSaveable(service) { mutableStateOf(false) }
  val displayedMode = savedMode.displayed(hasLiveTV, linked = linkedLiveResults)
  val filter = displayedMode.filter
  val discoveryRequest = DiscoveryRequest(revision = titleRevision, attempt = discoveryAttempt, kind = filter.discoveryKind)
  LaunchedEffect(discoveryRequest) { model.loadDiscovery(discoveryRequest) }
  val discovery = discoveryRequest.visibleSection(storedDiscovery)
  val trending = preferences.provider == MetadataProvider.tmdb
  val showsSports = filter == SearchFilter.live && displayedMode.prefersSports
  LaunchedEffect(store, filter) { store.selectFilter(filter) }
  // Keep the field intact. An empty request cancels any outstanding title work without sending a search.
  val request = SearchRequest(term = if (showsSports) "" else term, discoveryRevision = titleRevision, service = service, attempt = searchAttempt)
  LaunchedEffect(request) { model.search(request) }

  // its own request: live tv must not wait for the catalogs, and a server without it is never asked.
  val showsLeagues by container.appSettings.showsLeagueGames.collectAsStateWithLifecycle()
  val liveRequest = if (showsSports) LiveSearchRequest("", null) else LiveSearchRequest(term, live, hiddenGroups, showsLeagues)
  LaunchedEffect(liveRequest) { model.searchLive(liveRequest) }
  val liveShown = if (showsSports && live != null) {
    // A change of account or hidden groups must discard even the last displayed snapshot.
    key(live, hiddenGroups) {
      val schedule by remember { live.searchSports() }.collectAsStateWithLifecycle(initialValue = null)
      LiveShown(sports = SportsShown(schedule))
    }
  } else live?.finder?.let { finder ->
    val found by finder.results.collectAsStateWithLifecycle()
    // read so that the skeleton goes when the first answer is empty.
    val waiting by finder.isWaiting.collectAsStateWithLifecycle()
    val late by finder.isLate.collectAsStateWithLifecycle()
    val games by finder.games.collectAsStateWithLifecycle()
    remember(found, waiting, late, games, term, displayedMode.prefersSports) {
      LiveShown(found, isWaiting = finder.isWaiting(forTerm = term), isLate = late, games = games, prefersSports = displayedMode.prefersSports)
    }
  }
  val channelActions = rememberLiveChannelActions()
  var programInfo by remember { mutableStateOf<LiveProgramInfo?>(null) }
  // a search that came for its later programs.
  var laterFirst by rememberSaveable { mutableStateOf<String?>(null) }
  // Keep the selected competition first as more guide rows arrive.
  var leagueFirst by rememberSaveable(term) { mutableStateOf<String?>(null) }
  val handed by router.liveSearch.collectAsStateWithLifecycle()
  LaunchedEffect(handed) {
    val search = handed ?: return@LaunchedEffect
    linkedLiveResults = true
    query.setTextAndPlaceCursorAtEnd(search)
    laterFirst = search
    leagueFirst = null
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

  fun selectFilter(selected: SearchFilter, league: String? = null, sports: Boolean = false, linked: Boolean = false) {
    linkedLiveResults = linked
    if (!linked) {
      savedMode = savedMode.copy(filter = selected, prefersSports = if (selected == SearchFilter.live) sports else savedMode.prefersSports)
      container.appSettings.setSearchMode(savedMode, service?.session)
    }
    if (selected != filter || showsSports != sports || linked) {
      laterFirst = null
      leagueFirst = league
    }
    scope.launch { gridState.scrollToItem(0) }
  }

  SearchContent(
    query = query,
    term = term,
    shownPhase = shownPhase,
    storePhase = storePhase,
    results = results,
    filter = filter,
    isSearching = isSearching,
    discovery = discovery,
    discoveryTitle = discovery?.name ?: stringResource(when {
      discoveryRequest.kind == CatalogKind.series -> if (trending) R.string.search_discovery_series_trending else R.string.search_discovery_series_popular
      trending -> R.string.search_discovery_trending
      else -> R.string.search_discovery_popular
    }),
    discoveryReady = discoveryRequest.isReady(finishedDiscovery),
    discoveryFailed = discoveryFailed && finishedDiscovery == discoveryRequest,
    gridState = gridState,
    onFilter = { selectFilter(it) },
    onSports = { selectFilter(SearchFilter.live, sports = true) },
    onGuide = {
      focusManager.clearFocus()
      router.select(AppTab.liveTV)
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
    channels = if (live != null && !showsSports && filter == SearchFilter.live && term.isEmpty()) {
      remember(live, hiddenGroups) { live.channelsForSearch() }
    } else null,
    hasHidden = hiddenGroups.isNotEmpty(),
    laterFirst = laterFirst == term,
    leagueFirst = leagueFirst,
    onShowLeague = { selectFilter(SearchFilter.live, it, linked = true) },
    liveRow = { hit, names, lineup, section ->
      LiveSearchRow(
        hit,
        isNameShared = hit.channel.name in names,
        section = section,
        lineup = lineup,
        actions = channelActions,
        showInfo = { programInfo = it },
        onOpen = { focusManager.clearFocus() },
      )
    },
  )
}

/** A live TV result: the hit, the names that several channels have, and the channels beside it and the optional section. */
internal typealias LiveRowContent = @Composable (LiveSearchHit, Set<String>, List<LiveChannel>, SportsLeague?) -> Unit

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
  channels: LiveGuideStore? = null,
  hasHidden: Boolean = false,
  onSports: () -> Unit = {},
  onGuide: () -> Unit = {},
  laterFirst: Boolean = false,
  leagueFirst: String? = null,
  onShowLeague: (String?) -> Unit = { onFilter(SearchFilter.live) },
  liveRow: LiveRowContent = { _, _, _, _ -> },
) {
  val palette = NavigatorTheme.palette
  val sports = live?.sports
  val channelScope = rememberCoroutineScope()
  if (channels != null) {
    LaunchedEffect(channels) { channels.start() }
    DisposableEffect(channels) { onDispose { channels.browse(null) } }
  }
  val showsLiveOnly = live?.isAlone(term, filter) == true
  val livePlace = live?.place(term, filter, results, storePhase) ?: LivePlace.none
  val games = live?.gamesBesideTitles(term, filter)
  // the grid holds its first visible item in place, so live tv rows that
  // came after the titles landed above the top, where nobody saw them. the
  // same for a part, such as Later, that a new answer puts before the others.
  val top: Any = if (showsLiveOnly) {
    Triple(live.results, live.games, laterFirst)
  } else {
    (livePlace == LivePlace.first) to games?.sections?.firstOrNull()?.id
  }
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
  val channelPhase = channels?.phase?.collectAsStateWithLifecycle()?.value
  val channelCount = channels?.total?.collectAsStateWithLifecycle()?.value ?: 0
  val channelRevision = channels?.revision?.collectAsStateWithLifecycle()?.value
  val channelClock = if (channels != null) rememberMinute() else null
  // the shown grid looks up its composed posters as they arrive and warms
  // their images, so cards further down draw poster and logo on their first frame.
  val cardTitles = remember(term.isEmpty(), results, discovery) {
    (if (term.isEmpty()) discovery?.items.orEmpty() else results.all).map { it.title }
  }
  if (sports == null && channels == null) PrefetchCardArtwork(cardTitles, cardWidth = layout.cardWidth, memory = SEARCH_WARM_MEMORY)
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
  val titlesSlot = SearchQuery.filterSlot(term, results.term, storePhase, shownPhase, hasLiveTV = live != null)
  // live tv has its answer before the titles do.
  val slot = if (sports == null && showsLiveOnly && titlesSlot == FilterSlot.loading) FilterSlot.filter else titlesSlot
  var sportID by rememberSaveable(term, sports != null) { mutableStateOf<String?>(null) }
  var day by rememberSaveable(term, sports != null) { mutableStateOf(LiveSports.Day.all) }
  var expanded by rememberSaveable(term, sports != null, sportID, day) { mutableStateOf(listOf<String>()) }
  val schedule = sports?.schedule
  val selectedSport = schedule?.sports?.firstOrNull { it.id == sportID }
  val sections = remember(schedule, term, selectedSport, day) { schedule?.sections(term, selectedSport, day).orEmpty() }

  // the grid runs under the pinned title, field and filter and blurs there as it scrolls, as on library and
  // downloads. before, it stopped at a hard line under the field.
  val headerBlur = rememberBlurTarget()
  val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  // the header's measured height; the first frame uses its size at the default text size, so the grid starts in place.
  var headerHeight by remember {
    mutableStateOf(statusTop + TabRootHeader.top + ControlMetrics.minHeight + Spacing.m + SEARCH_FIELD_HEIGHT + Spacing.s)
  }
  // The pinned header supplies 8dp of the gap between controls.
  val headerGap = if (sports != null) Spacing.m - Spacing.s else Spacing.l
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
        // The 48dp Browse sports action already centers the Channels label with space above it.
        top = if (channels != null) headerHeight else headerHeight + headerGap,
        bottom = max(clearance, keyboardInset),
      ),
      horizontalArrangement = Arrangement.spacedBy(layout.gap),
    ) {
      if (sports != null) {
        if (schedule == null) {
          liveSkeletons(layout, R.string.search_loading_sports, "search-loading-sports")
          return@LazyVerticalGrid
        }
        val browsing = term.isEmpty()
        if (!browsing || schedule.sports.isNotEmpty()) fullRow("sports-filters-$browsing") {
          SportsFilters(
            schedule.sports, browsing, selectedSport, day, layout.gutter,
            onSport = { sportID = it?.id }, onDay = { day = it },
          )
        }
        if (sections.isEmpty()) fullRow("empty-state") {
          SearchEmptyStateView(
            SearchEmptyState.sports(browsing),
            onBrowse = if (browsing) onGuide else { { query.clearText() } },
            action = if (browsing) R.string.search_sports_guide else R.string.search_clear,
            tag = if (browsing) "search-sports-guide" else "search-sports-clear",
          )
        }
        leagueGames(sections, metrics, layout, liveRow, expanded) { id ->
          expanded = if (id in expanded) expanded - id else expanded + id
        }
        return@LazyVerticalGrid
      }
      if (channels != null && channelClock != null) {
        fullRow("channel-heading") { ChannelHeading(metrics, onSports) }
        when {
          channelPhase == LiveGuideStore.Phase.loading -> liveSkeletons(layout, R.string.live_loading, "search-loading-channels")
          channelPhase == LiveGuideStore.Phase.failed || channelCount == 0 -> fullRow("channels-empty") {
            SearchEmptyStateView(
              SearchEmptyState.channels(channelPhase == LiveGuideStore.Phase.failed, hasHidden),
              onRetry = { channelScope.launch { channels.start() } },
              onBrowse = onGuide,
              action = R.string.search_sports_guide,
              tag = "search-channels-guide",
            )
          }
          else -> {
            val columns = layout.liveColumns
            items(
              count = (channelCount + columns - 1) / columns,
              key = { "channels-${channels.id}-$it" },
              span = { GridItemSpan(maxLineSpan) },
              contentType = { "channel-line" },
            ) { line ->
              val start = line * columns
              val indexes = start until minOf(start + columns, channelCount)
              LaunchedEffect(channels, start, channelClock) { channels.browse(start, channelClock) }
              val lineup = remember(channels, start, channelRevision, channelClock) { channels.lineup(start, reach = 20, now = channelClock) }
              LiveLine(indexes.toList(), layout, Modifier.padding(bottom = Spacing.m)) { index ->
                val hit = remember(channels, index, channelRevision, channelClock) { channels.searchHit(index, channelClock) }
                if (hit == null) {
                  LiveSearchRowSkeleton()
                } else key(hit.id) {
                  val shared = lineup.any { it.name == hit.channel.name && it.identity != hit.channel.identity }
                  liveRow(hit, if (shared) setOf(hit.channel.name) else emptySet(), lineup, null)
                }
              }
            }
          }
        }
        return@LazyVerticalGrid
      }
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
        onShowLeague(null)
      }
      if (games != null) leagueGames(games.sections, metrics, layout, liveRow) { league ->
        focusManager.clearFocus()
        onShowLeague(league)
      }
      if (live != null && livePlace == LivePlace.first) liveRows(live, metrics, layout, liveRow, showsAllLive)
      if (games != null || livePlace == LivePlace.first) {
        if (results.term != term || storePhase == SearchStore.Phase.results || storePhase == SearchStore.Phase.loading) {
          fullRow("titles-heading") { SectionHeader(stringResource(R.string.search_live_titles), metrics, Modifier.padding(bottom = Spacing.m)) }
        }
      }
      if (live != null && showsLiveOnly) {
        liveResults(live, laterFirst, leagueFirst, metrics, layout, liveRow, onShowAll = { onFilter(SearchFilter.all) }, onRetry, onBrowse)
      } else {
        when (shownPhase) {
          SearchStore.Phase.idle -> {
            val items = discovery?.items.orEmpty()
            val series = filter.discoveryKind == CatalogKind.series
            when {
              !discoveryReady -> skeletons(layout, if (series) R.string.search_loading_discovery_series else R.string.search_loading_discovery, "search-loading-discovery")
              items.isNotEmpty() -> {
                cards(items, layout, onOpen)
                if (discoveryFailed) discoveryRetry(
                  if (series) R.string.search_discovery_series_refresh_failed else R.string.search_discovery_refresh_failed, onRetryDiscovery,
                )
              }
              discoveryFailed -> discoveryRetry(
                if (series) R.string.search_discovery_series_unavailable else R.string.search_discovery_unavailable, onRetryDiscovery,
              )
              else -> fullRow("discovery-empty") {
                Text(
                  stringResource(if (series) R.string.search_discovery_series_empty else R.string.search_discovery_empty),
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
            if (shownPhase != SearchStore.Phase.empty || (livePlace == LivePlace.none && games == null)) fullRow("empty-state") {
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
      modifier = Modifier.fillMaxWidth().height(headerHeight + headerGap),
      progress = scrolled,
      fade = headerGap,
      target = headerBlur,
      edge = HeaderEdge.pinned,
    )
    SearchHeader(
      layout = layout,
      bottomPadding = if (channels != null) Spacing.xs else Spacing.s,
      placeholder = stringResource(when {
        sports != null -> R.string.search_field_placeholder_sports
        live != null -> R.string.search_field_placeholder_live
        else -> R.string.search_field_placeholder
      }),
      query = query,
      slot = slot,
      results = results,
      live = live,
      filter = filter,
      onFilter = onFilter,
      onSports = onSports,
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
  bottomPadding: Dp,
  placeholder: String,
  query: TextFieldState,
  slot: FilterSlot,
  results: SearchResults,
  live: LiveShown?,
  filter: SearchFilter,
  onFilter: (SearchFilter) -> Unit,
  onSports: () -> Unit,
  onSubmit: () -> Unit,
  onFocusChanged: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(modifier.fillMaxWidth().statusBarsPadding().padding(bottom = bottomPadding)) {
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
        TypeFilter(slot, results, live, filter, onFilter, onSports, Modifier.width(layout.filterWidth), height = ControlMetrics.fieldHeight)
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
        onSports,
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
  onSports: () -> Unit,
  modifier: Modifier = Modifier,
  height: Dp = ControlMetrics.railHeight,
) {
  if (slot == FilterSlot.none) return
  val menu = remember(selected, live != null) { SegmentMenu() }
  val sports = live?.sports != null
  val menuTitle = stringResource(R.string.search_live_scope)
  val segments = FilterLabel.all(results, live).map { label ->
    val text = stringResource(label.label)
    val plural = if (label.filter == SearchFilter.live) R.plurals.search_filter_live_spoken else R.plurals.search_filter_spoken
    val sportsLabel = label.filter == SearchFilter.live && live?.prefersSports == true
    val counted = if (sports || sportsLabel || slot == FilterSlot.loading) text else pluralStringResource(plural, label.count, text, label.count)
    val opensMenu = label.filter == SearchFilter.live && selected == label.filter
    Segment(
      id = label.filter,
      label = text,
      // the counts are the last search's until this one has an answer.
      spoken = if (opensMenu) "$counted. $menuTitle" else counted,
      tag = "search-filter-${label.filter.rawValue}",
      picker = menu.takeIf { label.filter == SearchFilter.live },
      menu = if (label.filter != SearchFilter.live) null else {
        {
          AnchoredMenu(
            expanded = menu.expanded, onDismissRequest = menu::dismiss, title = menuTitle,
            variant = AnchoredMenuVariant.Wide, drag = menu.drag,
          ) {
            menu.FinishPendingSlide()
            MenuChoice(
              stringResource(R.string.search_filter_live), selected = !sportsLabel, icon = Lucide.tv, highlightSelection = true,
              modifier = Modifier.testTag("search-scope-live"), onClick = { onSelect(SearchFilter.live) },
            )
            MenuChoice(
              stringResource(R.string.search_filter_sports), selected = sportsLabel, icon = Lucide.trophy, highlightSelection = true,
              modifier = Modifier.testTag("search-scope-sports"), onClick = { if (!sports) onSports() },
            )
          }
        }
      },
    )
  }
  val measurer = rememberTextMeasurer()
  val style = TypeRole.control.face(NavigatorFace.semibold).style
  val minSegment = with(LocalDensity.current) {
    segments.maxOf {
      val width = measurer.measure(it.label, style, maxLines = 1).size.width.toDp()
      val extra = if (it.menu == null) 0.dp else SegmentedControlMetrics.chevron + Spacing.xxs
      width + extra + SegmentedControlMetrics.labelInset(live != null) * 2
    }
  }
  SegmentedControl(
    segments = segments,
    selected = selected,
    onSelect = {
      when {
        it == SearchFilter.live && it == selected -> menu.expanded = true
        it == SearchFilter.live && live?.prefersSports == true -> onSports()
        else -> onSelect(it)
      }
    },
    accessibilityLabel = stringResource(R.string.search_filters_label),
    modifier = modifier,
    tag = "search-filters",
    minSegment = minSegment,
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
private fun SearchEmptyStateView(
  state: SearchEmptyState,
  onRetry: () -> Unit = {},
  onShowAll: () -> Unit = {},
  onBrowse: () -> Unit,
  action: Int = R.string.search_browse,
  tag: String = "search-browse",
) {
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
      NavigatorButton(onClick = onBrowse, variant = NavigatorButtonStyle.Variant.secondary, modifier = Modifier.testTag(tag)) {
        Text(stringResource(action))
      }
    }
  }
}

// MARK: Live TV

// parity: search.live-tv
@Composable
private fun ChannelHeading(metrics: LayoutMetrics, onSports: () -> Unit) {
  val haptics = LocalHaptics.current
  val label = stringResource(R.string.search_browse_sports)
  Row(
    Modifier.fillMaxWidth().padding(bottom = Spacing.m),
    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    SectionHeader(stringResource(R.string.search_live_channels), metrics, Modifier.weight(1f).testTag("search-channel-heading"))
    HeaderAction(
      onClick = {
        haptics.play(HapticFeedback.selection)
        onSports()
      },
      label = label,
      modifier = Modifier.testTag("search-browse-sports"),
    ) { ink ->
      Text(label, style = TypeRole.control.style, color = ink)
    }
  }
}

/** The place of each row of the full list that has not arrived. */
private const val LIVE_SKELETONS = 12

// parity: search.sports
@Composable
private fun SportsFilters(
  sports: List<SportsLeague>,
  browsing: Boolean,
  selected: SportsLeague?,
  day: LiveSports.Day,
  gutter: Dp,
  onSport: (SportsLeague?) -> Unit,
  onDay: (LiveSports.Day) -> Unit,
) {
  val title = stringResource(if (browsing) R.string.search_sports_sport else R.string.search_sports_time)
  val state = rememberLazyListState()
  val reduceMotion = NavigatorTheme.reduceMotion
  var shown by remember { mutableStateOf(false) }
  // All occupies the first slot before the guide's sports.
  val index = if (browsing) sports.indexOfFirst { it == selected } + 1 else day.ordinal
  LaunchedEffect(index, sports) {
    snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > index }
    state.centerItem(index, animate = shown && !reduceMotion)
    shown = true
  }
  LazyRow(
    state = state,
    modifier = Modifier.padding(bottom = Spacing.l)
      // As in Library, the rail spans the grid gutters and only its content is inset.
      .layout { measurable, constraints ->
        val inset = gutter.roundToPx()
        val width = constraints.maxWidth + 2 * inset
        val rail = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        layout(constraints.maxWidth, rail.height) { rail.placeRelative(-inset, 0) }
      }
      .filterChipRow().selectableGroup().semantics { contentDescription = title },
    contentPadding = PaddingValues(horizontal = gutter),
    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
  ) {
    if (browsing) {
      item(key = "sport-all") {
        SportsChip(stringResource(R.string.search_filter_all), "sport-all", selected == null) { onSport(null) }
      }
      items(sports, key = { it.id }) { sport ->
        SportsChip(sport.name, "sport-${sport.id}", sport == selected, sport.sportIcon) { onSport(sport) }
      }
    } else {
      items(LiveSports.Day.entries, key = { it.name }) { choice ->
        val label = when (choice) {
          LiveSports.Day.all -> R.string.search_filter_all
          LiveSports.Day.live -> R.string.search_sports_live
          LiveSports.Day.today -> R.string.live_today
          LiveSports.Day.tomorrow -> R.string.live_tomorrow
        }
        SportsChip(stringResource(label), "day-$choice", day == choice) { onDay(choice) }
      }
    }
  }
}

@Composable
private fun SportsChip(label: String, id: String, selected: Boolean, icon: Lucide? = null, onClick: () -> Unit) {
  FilterChip(
    selected = selected, onToggle = onClick, compact = true, checks = false,
    modifier = Modifier.testTag("search-sports-$id"),
    mark = if (icon == null) null else { { ink -> LucideIcon(icon, size = 18.dp, tint = ink) } },
  ) { ink -> Text(label, style = TypeRole.control.style, color = ink, maxLines = 1) }
}

// parity: search.leagues
/** A preview beside titles opens Live TV. In Sports, expand only the chosen competition. */
private fun LazyGridScope.leagueGames(
  sections: List<LiveLeagueGames.Section>,
  metrics: LayoutMetrics,
  layout: SearchLayout,
  row: LiveRowContent,
  expanded: List<String>? = null,
  onShowAll: (String) -> Unit,
) {
  val sports = expanded != null
  val limit = when {
    sections.size > 1 -> layout.liveRows
    sports -> Int.MAX_VALUE
    else -> layout.gameRows
  }
  sections.forEachIndexed { index, section ->
    val count = section.hits.size
    val open = expanded?.contains(section.id) == true
    val hits = if (open || count <= limit) section.hits else section.hits.take(limit)
    val lineup = liveLineup(hits)
    fullRow("league-games-${section.id}") {
      val suffix = if (index == 0) "" else "-${section.id}"
      val tag = if (sports) "search-sports-section-${section.id}" else "search-league$suffix"
      Row(
        Modifier.fillMaxWidth().padding(bottom = Spacing.m).testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        LeagueHeader(section.league, metrics, Modifier.weight(1f))
        if (count > limit) {
          val label = if (open) stringResource(R.string.search_sports_less_label, section.league.name)
            else stringResource(R.string.search_league_all_label, count, section.league.name)
          val action = if (sports) "search-sports-all-${section.id}" else "search-league-all$suffix"
          ShowAllLive(count, label, action, open) { onShowAll(section.id) }
        }
      }
    }
    hits.chunked(layout.liveColumns).forEachIndexed { at, line ->
      fullRow("league-games-${section.id}-$at") {
        val bottom = if ((at + 1) * layout.liveColumns >= hits.size) Spacing.xxl else Spacing.m
        LiveLine(line, layout, Modifier.padding(bottom = bottom)) { row(it, emptySet(), lineup, section.league) }
      }
    }
  }
}

// parity: search.leagues
/** A sport's outline icon or a league's logo beside the section name. */
@Composable
private fun LeagueHeader(league: SportsLeague, metrics: LayoutMetrics, modifier: Modifier = Modifier) {
  val titleSize = with(LocalDensity.current) { metrics.sectionTitleRole.style.fontSize.toDp() }
  val icon = if (NavigatorTheme.palette.isDark) league.darkIcon else league.icon
  var isMissing by remember(icon) { mutableStateOf(false) }
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
      if (icon != null) {
        val size = icon.size(tallest = titleSize.value * 1.2)
        // Keep the image mounted for retries. Only its visible mark takes up space.
        val tint = if (icon.monochrome) ColorFilter.tint(NavigatorTheme.palette.foreground) else null
        ArtworkImage(
          sources = remember(icon) { listOf(icon.url) },
          modifier = Modifier.size(size.width.dp, size.height.dp).requiredSize(size.side.dp)
            .then(if (tint == null) Modifier else Modifier.graphicsLayer { colorFilter = tint }),
          contentScale = ContentScale.Fit,
          placeholder = Color.Transparent,
          symbol = false,
          outline = false,
          onDisplay = { isMissing = it == null },
        )
      }
      if (icon == null || isMissing) {
        LucideIcon(league.fallbackIcon, size = titleSize * 1.15f, tint = NavigatorTheme.palette.foreground)
      }
    }
    SectionHeader(league.name, metrics)
  }
}

/** Opens Live TV, or expands and collapses one league in Sports. */
@Composable
private fun ShowAllLive(count: Int, label: String, tag: String, expanded: Boolean = false, onShowAll: () -> Unit) {
  val haptics = LocalHaptics.current
  HeaderAction(
    onClick = {
      haptics.play(HapticFeedback.selection)
      onShowAll()
    },
    label = label,
    // a full touch target in a header that is only as high as its text.
    modifier = Modifier.overflowHeight().testTag(tag),
  ) { ink ->
    val text = if (expanded) stringResource(R.string.search_sports_less) else stringResource(R.string.search_live_all, count)
    Text(text, style = TypeRole.control.style.copy(fontFeatureSettings = "tnum"), color = ink, maxLines = 1)
    LucideIcon(Lucide.chevronRight, Modifier.rotate(if (expanded) -90f else 0f), size = 16.dp, strokeWidth = 2f, tint = ink)
  }
}

/** The best of live TV beside the titles: a few rows, however many match, so the titles stay on the first screen. */
private fun LazyGridScope.liveRows(live: LiveShown, metrics: LayoutMetrics, layout: SearchLayout, row: LiveRowContent, onShowAll: () -> Unit) {
  fullRow("live-rows") {
    val hits = remember(live.results, live.games, layout.liveRows) { live.results.best(layout.liveRows, besides = live.games?.league) }
    val lineup = remember(hits) { liveLineup(hits) }
    val names = remember(live.results) { live.results.sharedNames }
    val count = live.results.count
    Column(
      Modifier.padding(bottom = Spacing.xxl).testTag(if (live.isWaiting) "search-live-loading" else "search-live"),
      verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        SectionHeader(stringResource(R.string.search_live_rows), metrics)
        if (!live.isWaiting && count > hits.size) ShowAllLive(count, stringResource(R.string.search_live_all_label, count), "search-live-all", onShowAll = onShowAll)
      }
      if (live.isWaiting) {
        (0 until layout.liveRows).chunked(layout.liveColumns).forEach { line -> LiveLine(line, layout) { LiveSearchRowSkeleton() } }
      } else {
        hits.chunked(layout.liveColumns).forEach { line -> LiveLine(line, layout) { row(it, names, lineup, null) } }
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

private fun LazyGridScope.liveSkeletons(layout: SearchLayout, label: Int, tag: String) {
  fullRow("skeleton-label") { StatusLabel(stringResource(label), tag) }
  (0 until LIVE_SKELETONS).chunked(layout.liveColumns).forEach { line ->
    fullRow("live-skeletons-${line.first()}") { LiveLine(line, layout, Modifier.padding(bottom = Spacing.m)) { LiveSearchRowSkeleton() } }
  }
}

/** Everything live TV has for the search, in the parts a viewer thinks in. */
private fun LazyGridScope.liveResults(
  live: LiveShown,
  laterFirst: Boolean,
  leagueFirst: String?,
  metrics: LayoutMetrics,
  layout: SearchLayout,
  row: LiveRowContent,
  onShowAll: () -> Unit,
  onRetry: () -> Unit,
  onBrowse: () -> Unit,
) {
  val results = live.results
  when {
    live.isWaiting -> liveSkeletons(layout, R.string.search_loading_live, "search-loading-live")
    // the last answer stays until the next one is here, so typing on does not flash this.
    results.isEmpty && live.games == null -> fullRow("empty-state") {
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
      fun heading(index: Int) = Modifier
        .padding(top = if (index == 0) 0.dp else Spacing.xxl - Spacing.m, bottom = Spacing.m)
        .then(if (index == 0) Modifier.testTag("search-live-results") else Modifier)

      val sections = live.games?.sections.orEmpty()
      val ordered = if (leagueFirst == null) sections else sections.sortedByDescending { it.id == leagueFirst }
      ordered.forEachIndexed { index, section ->
        fullRow("live-heading-league-${section.id}") { LeagueHeader(section.league, metrics, heading(index)) }
        val lineup = liveLineup(section.hits)
        section.hits.chunked(layout.liveColumns).forEach { line ->
          fullRow("live-league-${section.id}-${line.first().id}") {
            LiveLine(line, layout, Modifier.padding(bottom = Spacing.m)) { row(it, emptySet(), lineup, section.league) }
          }
        }
      }
      parts.forEachIndexed { part, (title, hits) ->
        fullRow("live-heading-$title") {
          SectionHeader(stringResource(title), metrics, heading(sections.size + part))
        }
        val lineup = liveLineup(hits)
        hits.chunked(layout.liveColumns).forEach { line ->
          fullRow("live-$title-${line.first().id}") {
            LiveLine(line, layout, Modifier.padding(bottom = Spacing.m)) { row(it, names, lineup, null) }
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
