package app.navigator.ui.library

import app.navigator.ui.components.controlGlass
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.ui.layout.onSizeChanged
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.HeaderEdge
import app.navigator.ui.components.HeaderSurface
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.rememberBlurTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.navigator.BuildConfig
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.appContainer
import app.navigator.core.HapticFeedback
import app.navigator.core.LibraryContent
import app.navigator.core.LibraryGridItem
import app.navigator.core.LibraryKind
import app.navigator.core.LibraryLetterIndex
import app.navigator.core.LibraryLayout
import app.navigator.core.LibraryPageStore
import app.navigator.core.LibraryPreferences
import app.navigator.core.LibrarySort
import app.navigator.core.LibrarySortOrder
import app.navigator.core.LibraryView
import app.navigator.core.Lucide
import app.navigator.core.Route
import app.navigator.core.catalogEntry
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.AccountPill
import app.navigator.ui.components.AnchoredMenu
import app.navigator.ui.components.BackControl
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.MenuChoice
import app.navigator.ui.components.MenuDivider
import app.navigator.ui.components.MenuDrag
import app.navigator.ui.components.MenuItem
import app.navigator.ui.components.MenuNote
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.TabRootHeader
import app.navigator.ui.components.TabRootTitle
import app.navigator.ui.components.TitleCardTarget
import app.navigator.ui.components.TitlePrefetch
import app.navigator.ui.components.catalogTitleArtwork
import app.navigator.ui.components.filterChipHeight
import app.navigator.ui.components.homeItem
import app.navigator.ui.components.indicationFrom
import app.navigator.ui.components.menuDragOnHold
import app.navigator.ui.components.rememberTitleRequests
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.navigation.LocalTabBarClearance
import app.navigator.ui.signin.SignInSheet
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.rememberLayoutMetrics
import app.navigator.ui.theme.TypeRole
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.text.NumberFormat

/**
 * The trailing room the A to Z strip needs: its 32dp, its 20dp inset from the edge, less the 16dp
 * gutter the grid already has, and 16dp of air, the column gap, so the last poster column keeps a clear
 * lane from the letters. The grid's width and its trailing padding both use it.
 */
private val LetterStripGutter = 52.dp

/** Lets a child measure wider than its slot by [start] and [end], so it spans the padding around it. */
private fun Modifier.bleed(start: Dp, end: Dp): Modifier = layout { measurable, constraints ->
  val startPx = start.roundToPx()
  val width = constraints.maxWidth + startPx + end.roundToPx()
  val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
  layout(constraints.maxWidth, placeable.height) { placeable.place(-startPx, 0) }
}

private val LibraryCacheWindow = LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 1f)

// parity: browse.library-grid
/**
 * The Library tab, ported from `LibraryScreen.swift`: the user's movie and
 * show libraries as a grid they can sort, filter and jump through by
 * letter. Signed out, it offers sign-in.
 *
 * - A chip row picks the library (hidden with one), then the grid, which
 *   ends with the title count. Each cell is a fixed size, so any title's offset is known
 *   before its page arrives. Pages load around what is on screen
 *   ([LibraryPageStore]), and a fling asks for the pages where it will stop.
 * - The view options button holds sort, order, view and filters. A dot on it
 *   means filters are on. Choices save per user and library.
 * - The A to Z strip shows for the title sort on servers that count names.
 * - The account button ends the title row. It belongs to this root screen
 *   only.
 *
 * The model lives in a view model, so the library, filters and scroll
 * position survive a switch to another tab.
 */
@Composable
fun LibraryScreen() {
  val container = LocalAppContainer.current
  val viewModel: LibraryViewModel = viewModel { LibraryViewModel(appContainer) }
  val service by container.appModel.service.collectAsStateWithLifecycle()
  val demo = BuildConfig.DEBUG && LibraryDemo.count > 0
  LaunchedEffect(service, demo) {
    val (key, source) = viewModel.sourceFor(service)
    viewModel.model.attach(key, source, viewModel.userID(service), viewModel.server(service))
  }
  LibraryPage(viewModel, signedOut = service == null && !demo, title = stringResource(R.string.tab_library), onBack = null)
}

// parity: browse.collections
/**
 * A box set opened from a Collections chip: the same grid screen for its movies and shows, with its name in
 * the top bar and a Back button. Sort and filters work as in a library and the A to Z rail follows the same
 * rules. It has no chips, since it is one box set, and no account button, which belongs to root screens.
 * It is a pushed page, so Back is the normal predictive pop.
 */
@Composable
fun CollectionScreen(route: Route.Collection) {
  val container = LocalAppContainer.current
  val router = LocalAppRouter.current
  val viewModel: LibraryViewModel = viewModel(key = "collection-${route.id}") { LibraryViewModel(appContainer) }
  val service by container.appModel.service.collectAsStateWithLifecycle()
  LaunchedEffect(service, route.id) {
    val (key, source) = viewModel.sourceFor(service)
    viewModel.model.attach(key, source, viewModel.userID(service), viewModel.server(service), only = LibraryView(route.id, route.name, LibraryKind.mixed))
  }
  LibraryPage(viewModel, signedOut = service == null, title = route.name, onBack = { router.pop() })
}

/** The page both screens share: a top bar, the grid and the filters sheet. */
@Composable
private fun LibraryPage(viewModel: LibraryViewModel, signedOut: Boolean, title: String, onBack: (() -> Unit)?) {
  val model = viewModel.model
  val state by model.state.collectAsStateWithLifecycle()
  val sheetTotal by model.store.total.collectAsStateWithLifecycle()

  var showsSignIn by remember { mutableStateOf(false) }
  val container = LocalAppContainer.current
  val service by container.appModel.service.collectAsStateWithLifecycle()
  LaunchedEffect(service) { if (service != null) showsSignIn = false }

  BoxWithConstraints(
    Modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.background)
      .testTag(if (onBack == null) "library" else "collection"),
  ) {
    val windowHeight = maxHeight
    val grid = remember(maxWidth) { app.navigator.ui.components.PosterGridMath(maxWidth) }
    val density = LocalDensity.current
    // the grid runs under the bar and blurs there as it scrolls, as the ios bar's scroll edge does. before, the
    // grid stopped at a hard line right under the title, so posters looked cut off with no room above them.
    val headerBlur = rememberBlurTarget()
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // the bar's measured height; the first frame uses its size at the default text size, so the grid starts in place.
    var barHeight by remember { mutableStateOf(statusTop + (if (onBack == null) TabRootHeader.top else Spacing.xs * 2) + ControlMetrics.minHeight) }
    val gridState = viewModel.gridState
    val scrolled = remember(gridState) {
      { if (gridState.firstVisibleItemIndex > 0) 1f else (gridState.firstVisibleItemScrollOffset / with(density) { Spacing.l.toPx() }).coerceIn(0f, 1f) }
    }
    if (signedOut) {
      Column(Modifier.fillMaxSize().padding(top = barHeight)) {
        LibraryMessage(
          title = stringResource(R.string.library_signed_out_title),
          hint = stringResource(R.string.library_signed_out_hint),
          modifier = Modifier.padding(horizontal = grid.gutter),
        ) {
          PillButton(onClick = { showsSignIn = true }, kind = PillKind.secondary, modifier = Modifier.testTag("library-sign-in")) {
            Text(stringResource(R.string.library_sign_in), maxLines = 1)
          }
        }
      }
    } else {
      LibraryBrowser(viewModel, windowHeight, pushed = onBack != null, topInset = barHeight, blur = headerBlur)
    }
    // the hard edge, as on title pages: an even blur with 16dp of room under the buttons and a hairline at its
    // foot. the soft edge faded out right under the buttons, so the posters there looked half blurred and cut off.
    HeaderSurface(
      modifier = Modifier.fillMaxWidth().height(barHeight + Spacing.l),
      progress = scrolled,
      fade = Spacing.l,
      target = headerBlur,
      edge = HeaderEdge.hard,
    )
    LibraryTopBar(
      title = title,
      onBack = onBack,
      gutter = grid.gutter,
      showsOptions = !signedOut && state.selectedID != null,
      preferences = state.preferences,
      content = state.content,
      onSort = model::setSort,
      onOrder = model::setOrder,
      onLayout = model::setLayout,
      onFilters = { viewModel.showsFilters = true },
      onClearFilters = model::clearFilters,
      modifier = Modifier
        .onSizeChanged { size ->
          val height = with(density) { size.height.toDp() }
          if (height > 0.dp && height != barHeight) barHeight = height
        }
        // the bar draws over the grid, so talkback is told to read it first.
        .semantics {
          isTraversalGroup = true
          traversalIndex = -1f
        },
    )
  }
  if (showsSignIn && signedOut) SignInSheet(visible = true, onDismiss = { showsSignIn = false })
  if (viewModel.showsFilters && !signedOut && state.content.offersFilters) {
    LibraryFiltersSheet(
      filters = state.preferences.filters,
      options = state.options,
      optionsFailed = state.optionsFailed,
      total = sheetTotal,
      onChange = model::setFilters,
      onLoadOptions = model::loadFilterOptions,
      onDismiss = { viewModel.showsFilters = false },
      // a drawer on the trailing edge on tablets; phones keep the bottom sheet.
      asDrawer = rememberLayoutMetrics().isTablet,
    )
  }
}

// MARK: Top bar

@Composable
private fun LibraryTopBar(
  title: String,
  onBack: (() -> Unit)?,
  gutter: Dp,
  showsOptions: Boolean,
  preferences: LibraryPreferences,
  content: LibraryContent,
  onSort: (LibrarySort) -> Unit,
  onOrder: (LibrarySortOrder) -> Unit,
  onLayout: (LibraryLayout) -> Unit,
  onFilters: () -> Unit,
  onClearFilters: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val options: @Composable () -> Unit = {
    if (showsOptions) ViewOptions(preferences, content, onSort, onOrder, onLayout, onFilters, onClearFilters)
  }
  if (onBack != null) {
    // a pushed page: Back, the name and the options, as Settings pages lay out their bar.
    Row(
      modifier
        .fillMaxWidth()
        .statusBarsPadding()
        .heightIn(min = ControlMetrics.minHeight)
        .padding(start = gutter - Spacing.xs, end = gutter - Spacing.xs, top = Spacing.xs, bottom = Spacing.xs),
      horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      BackControl(onBack = onBack, collapsed = true)
      Text(
        title,
        Modifier.weight(1f).semantics { heading() },
        style = TypeRole.navigationTitle.style,
        color = NavigatorTheme.palette.foreground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      options()
    }
    return
  }
  Row(
    modifier
      .fillMaxWidth()
      .statusBarsPadding()
      .padding(start = gutter, end = gutter - Spacing.xs, top = TabRootHeader.top),
    horizontalArrangement = Arrangement.SpaceBetween,
    // the buttons keep the row's top line at any text size, so the pill sits where home and downloads put it.
    verticalAlignment = Alignment.Top,
  ) {
    TabRootTitle(title, Modifier.weight(1f, fill = false))
    Row(verticalAlignment = Alignment.CenterVertically) {
      options()
      // the account button belongs to root screens only: this one, Home and Downloads.
      AccountPill()
    }
  }
}

/**
 * The view options button and its menu: sort, order, view and filters. The
 * menu is the shared anchored one, so a press that holds then slides onto a
 * row picks it, as in the season menu. A dot on the button means filters
 * are on.
 */
@Composable
private fun ViewOptions(
  preferences: LibraryPreferences,
  content: LibraryContent,
  onSort: (LibrarySort) -> Unit,
  onOrder: (LibrarySortOrder) -> Unit,
  onLayout: (LibraryLayout) -> Unit,
  onFilters: () -> Unit,
  onClearFilters: () -> Unit,
) {
  val palette = NavigatorTheme.palette
  var expanded by remember { mutableStateOf(false) }
  val drag = remember { MenuDrag() }
  val interaction = remember { MutableInteractionSource() }
  val active = content.offersFilters && preferences.filters.isActive
  val label = stringResource(if (active) R.string.library_view_options_filtered else R.string.library_view_options)
  Box {
    Box(
      Modifier
        .size(ControlMetrics.minHeight)
        .menuDragOnHold(drag) { expanded = true }
        .clickable(interactionSource = interaction, indication = null, role = Role.Button) { expanded = true }
        .semantics { contentDescription = label }
        .testTag("library-view-options"),
      contentAlignment = Alignment.Center,
    ) {
      // the account button's own material and press indication, so the two sit as a pair.
      Box(
        Modifier
          .size(ControlMetrics.compactHeight)
          // on a plain page or the frosted header: the fill, with the glass rim when liquid glass is on.
          .controlGlass(CircleShape, null, palette.secondary, glass = null)
          .indicationFrom(interaction, palette.foreground),
        contentAlignment = Alignment.Center,
      ) {
        LucideIcon(Lucide.slidersHorizontal, size = 20.dp, tint = palette.foreground)
        if (active) {
          Box(
            Modifier
              .align(Alignment.TopEnd)
              .padding(top = 6.dp, end = 6.dp)
              .size(8.dp)
              .background(palette.primary, CircleShape),
          )
        }
      }
    }
    AnchoredMenu(expanded = expanded, onDismissRequest = { expanded = false }, title = stringResource(R.string.library_menu_title), drag = drag) {
      MenuNote(stringResource(R.string.library_menu_sort_by))
      content.sorts.forEach { sort ->
        MenuChoice(sort.label, selected = sort == preferences.sort, onClick = { onSort(sort) }, modifier = Modifier.testTag("library-sort-${sort.rawValue}"))
      }
      MenuDivider()
      MenuNote(stringResource(R.string.library_menu_order))
      preferences.sort.orders.forEach { order ->
        MenuChoice(
          preferences.sort.orderLabel(order),
          selected = order == preferences.order,
          onClick = { onOrder(order) },
          modifier = Modifier.testTag("library-order-${order.rawValue}"),
        )
      }
      MenuDivider()
      MenuNote(stringResource(R.string.library_menu_view))
      LibraryLayout.entries.forEach { layout ->
        MenuChoice(layout.label, selected = layout == preferences.layout, onClick = { onLayout(layout) }, modifier = Modifier.testTag("library-layout-${layout.rawValue}"))
      }
      // box sets have no filters that mean anything, so the menu leaves them out.
      if (content.offersFilters) {
        MenuDivider()
        MenuItem(
          stringResource(R.string.library_menu_filters),
          icon = Lucide.slidersHorizontal,
          onClick = onFilters,
          modifier = Modifier.testTag("library-open-filters"),
        )
      }
      if (active) {
        MenuItem(
          stringResource(R.string.library_menu_clear_filters),
          icon = Lucide.x,
          onClick = onClearFilters,
          modifier = Modifier.testTag("library-clear-filters"),
        )
      }
    }
  }
}

// MARK: Browser

/** How long the grid rests before the title pages of its cells load. */
private const val TitleRest = 200L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryBrowser(viewModel: LibraryViewModel, windowHeight: Dp, pushed: Boolean, topInset: Dp, blur: BlurTarget) {
  val container = LocalAppContainer.current
  val router = LocalAppRouter.current
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val scope = rememberCoroutineScope()
  val model = viewModel.model
  val store = model.store
  val state by model.state.collectAsStateWithLifecycle()
  val phase by store.phase.collectAsStateWithLifecycle()
  val total by store.total.collectAsStateWithLifecycle()
  val storeQuery by store.query.collectAsStateWithLifecycle()
  val pages = store.pages.collectAsStateWithLifecycle()
  val service by container.appModel.service.collectAsStateWithLifecycle()
  val clearance = LocalTabBarClearance.current
  val gridState = viewModel.gridState
  // a jump stops its row below the bar's frosted foot, which reaches 16dp under the buttons, with a little air.
  val landing = -with(density) { (Spacing.l + Spacing.s).roundToPx() }

  androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    val fontScale = density.fontScale
    // a list row's title is larger than a poster's caption, so it reserves its own role's line.
    val titleRole = if (state.preferences.layout == LibraryLayout.list) TypeRole.episodeTitle else TypeRole.cardTitle
    val titleLine = with(density) { titleRole.style.lineHeight.toDp() }
    val detailLine = with(density) { TypeRole.fact.style.lineHeight.toDp() }
    // the A to Z rail takes a gutter of its own on the trailing side, so no letter sits on a poster. It holds its
    // place from the first frame, before the counts arrive, so the grid never reflows for them. It leaves for an
    // empty or failed library, where there is no grid to keep still.
    val showsStrip = state.expectsLetters && total != 0 &&
      (state.libraries as? LibraryModel.Libraries.Loaded)?.views?.isNotEmpty() != false &&
      state.libraries !is LibraryModel.Libraries.Failed
    val stripGutter = if (showsStrip) LetterStripGutter else 0.dp
    // collections have no year, so their grid cells leave out the year line; a collection page's movies and shows
    // keep it, and a list row always has one: the year and runtime, or a collection's title count.
    val showsDetail = state.content != LibraryContent.boxSets || state.preferences.layout == LibraryLayout.list
    val layout = remember(state.preferences.layout, maxWidth, fontScale, titleLine, detailLine, stripGutter, showsDetail) {
      LibraryGridLayout.of(state.preferences.layout, maxWidth - stripGutter, if (fontScale >= 1.3f) 1.5f else 1f, titleLine, detailLine, showsDetail)
    }
    val viewportHeight = maxHeight
    val screenItems = layout.columns * layout.rows(viewportHeight)
    val pitchPx = with(density) { layout.rowPitch.toPx() }

    val imageURL = remember(model, layout, density.density) {
      { item: LibraryGridItem -> model.imageURL(item, layout.artPixelWidth(density.density)) }
    }
    val open = remember(service, router, haptics, container) {
      { item: LibraryGridItem ->
        val current = service
        if (item.isBoxSet) {
          // a box set opens a page of its titles; the page's own model loads them.
          haptics.play(HapticFeedback.selection)
          router.open(Route.Collection(item.id, item.name), zoomSourceID = "library-${item.id}")
        } else if (current != null) {
          haptics.play(HapticFeedback.selection)
          val library = container.metadataSettings.client.usesLibraryMetadata
          val entry = current.catalogEntry(item, libraryArtwork = library)
          router.open(Route.CatalogTitle(entry), zoomSourceID = "library-${item.id}", artwork = catalogTitleArtwork(entry.title))
        }
      }
    }
    // what a held cell offers: the same Go to and Play as a Home or Search poster, or Go to collection.
    val menuTarget = remember(service, container) {
      { item: LibraryGridItem ->
        val current = service
        when {
          item.isBoxSet -> TitleCardTarget.collection
          current != null -> {
            val entry = current.catalogEntry(item, libraryArtwork = container.metadataSettings.client.usesLibraryMetadata)
            TitleCardTarget(entry.homeItem, catalog = entry)
          }
          // the sample library has no server to play from, so its titles only press.
          else -> null
        }
      }
    }

    // a new library, sort or filter set starts at the top; a change of view alone keeps the place.
    val resultKey = storeQuery?.resultKey
    LaunchedEffect(resultKey) {
      if (resultKey != null && model.scrolledKey != resultKey) {
        model.scrolledKey = resultKey
        gridState.scrollToItem(0)
        // scrollToItem does not report a scroll, so the anchor is set here.
        model.anchorIndex = -1
      }
    }
    // rotation and window changes keep the title where scrolling last came to rest.
    val lastColumns = remember { mutableIntStateOf(layout.columns) }
    LaunchedEffect(layout.columns) {
      if (lastColumns.intValue != layout.columns) {
        lastColumns.intValue = layout.columns
        if (model.anchorIndex < 0) gridState.scrollToItem(0) else gridState.scrollToItem(layout.rowStart(model.anchorIndex) + 1, landing)
      }
    }
    LaunchedEffect(gridState) {
      snapshotFlow { gridState.isScrollInProgress }.filter { !it }.collect {
        // -1 means the header is still in view, so a layout change keeps it there.
        model.anchorIndex = gridState.firstVisibleItemIndex - 1
      }
    }
    // the pages around what is on screen. grid item 0 is the header, so titles start at 1.
    LaunchedEffect(gridState, store, total) {
      snapshotFlow {
        val titles = gridState.layoutInfo.visibleItemsInfo.filter { it.key is Int }
        if (titles.isEmpty()) null else (titles.first().index - 1)..(titles.last().index - 1)
      }.distinctUntilChanged().collect { range -> if (range != null) store.show(range.first until range.last + 1) }
    }
    // the art past the cache window, from the pages loaded (LibraryArtWarmer). it restarts once a screen,
    // not once a row, so a scroll never cancels loads that are about to be used.
    LaunchedEffect(gridState, store, total, imageURL, screenItems) {
      val count = total ?: return@LaunchedEffect
      snapshotFlow {
        val first = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.key is Int }?.index?.minus(1)
        if (first == null) null else (first / max(1, screenItems)) * max(1, screenItems) to pages.value
      }.distinctUntilChanged().collectLatest { window ->
        val (first, loaded) = window ?: return@collectLatest
        LibraryArtWarmer.warm(first, screenItems, count, loaded, store.pageSize, imageURL)
      }
    }

    // the title pages of the cells on screen, once the grid rests: long enough that a fling passes by, short
    // enough to beat a tap.
    val titleRequests = rememberTitleRequests()
    val titleRequest = remember(titleRequests) {
      { item: LibraryGridItem ->
        val current = titleRequests.service
        if (current == null || item.isBoxSet) {
          null
        } else {
          titleRequests.of(current.catalogEntry(item, libraryArtwork = titleRequests.metadata.usesLibraryMetadata), extras = false)
        }
      }
    }
    LaunchedEffect(gridState, store, titleRequest) {
      snapshotFlow {
        val titles = gridState.layoutInfo.visibleItemsInfo.filter { it.key is Int }
        if (titles.isEmpty()) null else (titles.first().index - 1)..(titles.last().index - 1) to pages.value
      }.distinctUntilChanged().collectLatest { visible ->
        val (range, loaded) = visible ?: return@collectLatest
        delay(TitleRest)
        TitlePrefetch.shared.showGrid(range.mapNotNull { loaded[it / store.pageSize]?.getOrNull(it % store.pageSize)?.let(titleRequest) })
      }
    }
    val pressTitle = remember(titleRequest) { { item: LibraryGridItem -> titleRequest(item)?.let(TitlePrefetch.shared::pressBegan) ?: Unit } }

    val fling = rememberLandingFling { distance ->
      val count = total ?: return@rememberLandingFling
      // a short fling stays inside the pages already asked for.
      val rows = (distance / pitchPx).roundToInt()
      if (abs(rows) < 3) return@rememberLandingFling
      val first = max(0, gridState.firstVisibleItemIndex - 1)
      val target = min(max(0, count - 1), max(0, first + rows * layout.columns))
      store.land(on = target until min(count, target + screenItems))
    }

    var refreshing by remember { mutableStateOf(false) }
    val refreshState = rememberPullToRefreshState()
    PullToRefreshBox(
      isRefreshing = refreshing,
      onRefresh = {
        scope.launch {
          refreshing = true
          try {
            model.refresh()
          } finally {
            refreshing = false
          }
        }
      },
      modifier = Modifier.fillMaxSize(),
      state = refreshState,
      // the grid starts under the bar, so the spinner comes down from the bar's foot, not from behind it.
      indicator = {
        PullToRefreshDefaults.Indicator(
          state = refreshState,
          isRefreshing = refreshing,
          modifier = Modifier.align(Alignment.TopCenter).padding(top = topInset),
        )
      },
    ) {
      LazyVerticalGrid(
        columns = GridCells.Fixed(layout.columns),
        state = gridState,
        cacheWindow = LibraryCacheWindow,
        flingBehavior = fling,
        modifier = Modifier.fillMaxSize().blurTarget(blur).testTag("library-grid"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
          start = layout.gutter,
          top = topInset,
          end = layout.gutter + stripGutter,
          bottom = clearance + Spacing.xxl,
        ),
        horizontalArrangement = Arrangement.spacedBy(layout.gap),
        verticalArrangement = Arrangement.spacedBy(layout.rowSpacing),
      ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
          // the header reaches over the grid's gutters, so the chips scroll edge to edge, and over the strip's:
          // the strip sits lower, beside the grid.
          Box(Modifier.bleed(start = layout.gutter, end = layout.gutter + stripGutter)) {
            LibraryHeader(state, layout.rowSpacing, layout.gap, layout.gutter, onSelect = model::select)
          }
        }
        libraryContent(
          state = state,
          phase = phase,
          total = total,
          pages = pages,
          pageSize = store.pageSize,
          layout = layout,
          skeletons = screenItems,
          imageURL = imageURL,
          onOpen = open,
          onPress = pressTitle,
          menuTarget = menuTarget,
          onRetry = model::retry,
          onClearFilters = model::clearFilters,
          pushed = pushed,
        )
      }
    }

    CountAnnouncement(total, quiet = viewModel.showsFilters)

    // the A to Z rail: the title sort, on servers that count names. It fades in with its letters in one color,
    // and the counts only tint them when they land.
    val letters = state.letters
    val count = total ?: 0
    val order = state.preferences.order
    // the letter of the last jump. the row it lands on can start with titles of the letter before.
    var picked by remember { mutableStateOf<String?>(null) }
    fun jump(index: LibraryLetterIndex, letter: String) {
      val target = layout.rowStart(index.offset(letter, order))
      picked = letter
      scope.launch { gridState.scrollToItem(target + 1, landing) }
      store.land(on = target until min(count, target + screenItems))
      model.anchorIndex = target
    }
    // a touch before the counts arrived jumps as they land.
    LaunchedEffect(letters) {
      if (letters != null && count > 0) model.takePendingLetter()?.let { jump(letters, it) }
    }
    val reduceMotion = NavigatorTheme.reduceMotion
    AnimatedVisibility(
      visible = showsStrip,
      // a quick fade, no movement or scale: the rail is chrome, so it arrives quietly and leaves faster.
      enter = if (reduceMotion) EnterTransition.None else fadeIn(Motion.easeOut(150)),
      exit = if (reduceMotion) ExitTransition.None else fadeOut(Motion.easeOut(100)),
    ) {
      LetterScrubber(
        // the rail sits beside the grid, below the bar that now floats over it.
        modifier = Modifier.padding(top = topInset),
        index = letters,
        order = order,
        current = {
          letters?.let { index ->
            val top = gridState.firstFullyVisibleTitle()
            // the chosen letter stays lit until the grid moves off its row, so the rail agrees with the finger.
            picked?.takeIf { layout.rowStart(index.offset(it, order)) == top } ?: index.letter(at = top, order = order)
          }
        },
        onJump = { letter ->
          // no counts yet: ask for this letter's first and jump when they land. with counts, the grid follows the
          // finger at once: a pause per letter would hold it still for as long as the finger moves. pages stay
          // cheap, because each landing drops the loads of the letters already passed.
          if (letters == null) model.requestLetter(letter) else jump(letters, letter)
        },
      )
    }
  }
}

/**
 * The first title whose whole top edge is on screen. `firstVisibleItemIndex` counts a row that is
 * only partly in view, so the strip would name the letter of a title the reader cannot see in full.
 */
private fun LazyGridState.firstFullyVisibleTitle(): Int {
  val first = layoutInfo.visibleItemsInfo.firstOrNull { it.key is Int && it.offset.y >= 0 }?.index
  return max(0, (first ?: firstVisibleItemIndex) - 1)
}

/** Reports where a fling will stop, as `scrollViewWillEndDragging` does, without changing it. */
@Composable
private fun rememberLandingFling(onLand: (distance: Float) -> Unit): androidx.compose.foundation.gestures.FlingBehavior {
  val inner = androidx.compose.foundation.gestures.ScrollableDefaults.flingBehavior()
  val decay = androidx.compose.animation.rememberSplineBasedDecay<Float>()
  val land by androidx.compose.runtime.rememberUpdatedState(onLand)
  return remember(inner, decay) {
    object : androidx.compose.foundation.gestures.FlingBehavior {
      override suspend fun androidx.compose.foundation.gestures.ScrollScope.performFling(initialVelocity: Float): Float {
        land(decay.calculateTargetValue(0f, initialVelocity))
        return with(inner) { performFling(initialVelocity) }
      }
    }
  }
}

// MARK: Header

/**
 * The space under the title row, in three steps as on iOS: the chips one [Spacing.m] step under the title,
 * then the grid twice the row gap under the chips ([chipsToGrid]), so the chips read as the grid's control
 * and not as one more row. With no chips, the grid starts a [Spacing.s] step under the title. The grid adds
 * its row spacing after this item, so only the rest is added here; the list view has no row spacing.
 */
@Composable
private fun LibraryHeader(state: LibraryModel.State, rowSpacing: Dp, gap: Dp, gutter: Dp, onSelect: (String) -> Unit) {
  val palette = NavigatorTheme.palette
  val chips = when (val libraries = state.libraries) {
    is LibraryModel.Libraries.Idle, is LibraryModel.Libraries.Loading -> true
    is LibraryModel.Libraries.Loaded -> libraries.views.size > 1
    is LibraryModel.Libraries.Failed -> false
  }
  if (!chips) {
    Spacer(Modifier.height((Spacing.s - rowSpacing).coerceAtLeast(0.dp)))
    return
  }
  Column(Modifier.padding(top = Spacing.m, bottom = (chipsToGrid(gap) - rowSpacing).coerceAtLeast(0.dp))) {
    when (val libraries = state.libraries) {
      is LibraryModel.Libraries.Loaded -> LibraryChips(libraries.views, state.selectedID, gutter, onSelect)
      else -> Row(
        Modifier.padding(horizontal = gutter).clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
      ) {
        repeat(3) { Box(Modifier.size(88.dp, filterChipHeight()).background(palette.skeleton, CircleShape)) }
      }
    }
  }
}

/** The chips to the grid: twice the grid's gap, and never less than [Spacing.xxl] (ios `chipsToGrid`). */
private fun chipsToGrid(gap: Dp): Dp = maxOf(Spacing.xxl, gap * 2)

// MARK: Content

private fun LazyGridScope.fullRow(key: String, content: @Composable () -> Unit) {
  item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }
}

private fun LazyGridScope.libraryContent(
  state: LibraryModel.State,
  phase: LibraryPageStore.Phase,
  total: Int?,
  pages: State<Map<Int, List<LibraryGridItem>>>,
  pageSize: Int,
  layout: LibraryGridLayout,
  skeletons: Int,
  imageURL: (LibraryGridItem) -> String?,
  onOpen: (LibraryGridItem) -> Unit,
  onPress: (LibraryGridItem) -> Unit,
  menuTarget: (LibraryGridItem) -> TitleCardTarget?,
  onRetry: () -> Unit,
  onClearFilters: () -> Unit,
  pushed: Boolean,
) {
  val skeleton = { loadingCells(skeletons, layout) }
  when (val libraries = state.libraries) {
    is LibraryModel.Libraries.Idle, is LibraryModel.Libraries.Loading -> skeleton()
    is LibraryModel.Libraries.Failed -> fullRow("message") {
      LibraryMessage(stringResource(R.string.library_failed_libraries_title), stringResource(R.string.library_failed_hint)) { RetryButton(onRetry) }
    }
    is LibraryModel.Libraries.Loaded -> when {
      libraries.views.isEmpty() -> fullRow("message") {
        LibraryMessage(stringResource(R.string.library_none_title), stringResource(R.string.library_none_hint)) {}
      }
      else -> {
        val count = total ?: 0
        when (phase) {
          is LibraryPageStore.Phase.Idle, is LibraryPageStore.Phase.Loading -> if (count > 0) gridCells(count, pages, pageSize, layout, imageURL, onOpen, onPress, menuTarget) else skeleton()
          is LibraryPageStore.Phase.Failed -> if (count > 0) {
            gridCells(count, pages, pageSize, layout, imageURL, onOpen, onPress, menuTarget)
          } else {
            fullRow("message") {
              LibraryMessage(
                stringResource(if (pushed) R.string.library_failed_collection_title else R.string.library_failed_title),
                phase.message.ifEmpty { stringResource(R.string.library_failed_hint) },
              ) { RetryButton(onRetry) }
            }
          }
          is LibraryPageStore.Phase.Loaded -> when {
            count > 0 -> gridCells(count, pages, pageSize, layout, imageURL, onOpen, onPress, menuTarget)
            state.preferences.filters.isActive -> fullRow("message") {
              LibraryMessage(stringResource(R.string.library_no_matches_title), stringResource(R.string.library_no_matches_hint)) {
                PillButton(onClick = onClearFilters, kind = PillKind.secondary, haptic = HapticFeedback.selection, modifier = Modifier.testTag("library-empty-clear-filters")) {
                  Text(stringResource(R.string.library_menu_clear_filters), maxLines = 1)
                }
              }
            }
            // the words say what is missing: titles in a collection, collections in a collection library, or titles in a library.
            else -> fullRow("message") {
              val (title, hint) = when {
                pushed -> R.string.library_empty_collection_title to R.string.library_empty_collection_hint
                state.content == LibraryContent.boxSets -> R.string.library_empty_collections_title to R.string.library_empty_collections_hint
                else -> R.string.library_empty_title to R.string.library_empty_hint
              }
              LibraryMessage(stringResource(title), stringResource(hint)) {}
            }
          }
        }
      }
    }
  }
}

/** A screen of loading cells in the grid's own sizes, so the real cells land in place. */
private fun LazyGridScope.loadingCells(count: Int, layout: LibraryGridLayout) {
  items(count = count, key = { "skeleton-$it" }, contentType = { "cell" }) {
    LibraryCell(item = null, layout = layout, imageURL = null, onOpen = {}, menuTarget = { null })
  }
}

private fun LazyGridScope.gridCells(
  total: Int,
  pages: State<Map<Int, List<LibraryGridItem>>>,
  pageSize: Int,
  layout: LibraryGridLayout,
  imageURL: (LibraryGridItem) -> String?,
  onOpen: (LibraryGridItem) -> Unit,
  onPress: (LibraryGridItem) -> Unit,
  menuTarget: (LibraryGridItem) -> TitleCardTarget?,
) {
  // keys are the position, which cannot repeat; one content type, so cells recycle freely.
  items(count = total, key = { it }, contentType = { "cell" }) { index ->
    // each cell watches only its own slot, so a page landing redraws the cells it filled.
    val item by remember(index, pages) { derivedStateOf { pages.value[index / pageSize]?.getOrNull(index % pageSize) } }
    val url = remember(item, imageURL) { item?.let(imageURL) }
    LibraryCell(item = item, layout = layout, imageURL = url, onOpen = onOpen, menuTarget = menuTarget, onPress = onPress)
  }
  // the count comes after the last title, so every title keeps its index-based offset.
  fullRow("count") { LibraryCount(total) }
}

/**
 * Says the new count to TalkBack when a filter or a library changes it. The count line at the grid's
 * end is often off screen, and a lazy item that is not composed cannot announce, so this node stays
 * outside the grid. It says nothing for the first count, and nothing while the filters sheet is up,
 * where the sheet's own button says it.
 */
@Composable
private fun CountAnnouncement(total: Int?, quiet: Boolean) {
  val text = total?.let { pluralStringResource(R.plurals.library_count, it, NumberFormat.getInstance().format(it)) }
  var spoken by remember { mutableStateOf<String?>(null) }
  var last by remember { mutableStateOf<Int?>(null) }
  LaunchedEffect(total) {
    val now = total ?: return@LaunchedEffect
    if (last != null && last != now) spoken = text
    last = now
  }
  val line = spoken
  if (line != null && !quiet) {
    // 1dp tall: TalkBack skips nodes without bounds.
    Box(
      Modifier
        .size(1.dp)
        .semantics {
          contentDescription = line
          liveRegion = LiveRegionMode.Polite
        },
    )
  }
}

/** "1,284 titles", once, at the end of the grid. */
@Composable
private fun LibraryCount(total: Int) {
  Text(
    pluralStringResource(R.plurals.library_count, total, NumberFormat.getInstance().format(total)),
    modifier = Modifier.fillMaxWidth().padding(top = Spacing.xl).testTag("library-count"),
    style = TypeRole.footnote.style.copy(fontFeatureSettings = "tnum"),
    color = NavigatorTheme.palette.mutedForeground,
    textAlign = TextAlign.Center,
  )
}

@Composable
private fun RetryButton(onRetry: () -> Unit) {
  PillButton(onClick = onRetry, kind = PillKind.secondary, haptic = HapticFeedback.selection, modifier = Modifier.testTag("library-retry")) {
    Text(stringResource(R.string.library_try_again), maxLines = 1)
  }
}

/** An empty or error state: an icon, a title, a hint and actions. */
@Composable
internal fun LibraryMessage(
  title: String,
  hint: String,
  modifier: Modifier = Modifier,
  icon: Lucide = Lucide.clapperboard,
  tag: String = "library-message",
  actions: @Composable () -> Unit,
) {
  val palette = NavigatorTheme.palette
  Column(
    modifier
      .fillMaxWidth()
      .heightIn(min = 300.dp)
      .padding(vertical = Spacing.xxxl)
      .testTag(tag),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(Spacing.m, Alignment.CenterVertically),
  ) {
    Box(
      Modifier.size(48.dp).background(palette.muted, RoundedCornerShape(Radius.largeButton)),
      contentAlignment = Alignment.Center,
    ) {
      LucideIcon(icon, size = 24.dp, tint = palette.mutedForeground)
    }
    Text(
      title,
      modifier = Modifier.semantics { heading() },
      // balanced lines, so a two-line heading does not leave one word alone.
      style = TypeRole.sectionTitle.style.copy(lineBreak = LineBreak.Heading),
      color = palette.foreground,
      textAlign = TextAlign.Center,
    )
    Text(
      hint,
      modifier = Modifier.widthIn(max = 320.dp),
      style = TypeRole.caption.style.copy(lineBreak = LineBreak.Paragraph),
      color = palette.mutedForeground,
      textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(Spacing.xs))
    actions()
  }
}
