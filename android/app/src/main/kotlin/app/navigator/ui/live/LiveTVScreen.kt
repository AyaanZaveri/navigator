package app.navigator.ui.live

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.LiveChannelGroup
import app.navigator.core.LiveGroupIcon
import app.navigator.core.LiveGuideStore
import app.navigator.core.LiveTVModel
import app.navigator.core.Lucide
import app.navigator.core.runCatchingCancellable
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.AccountPill
import app.navigator.ui.components.FilterChip
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.NavigatorFieldStyle
import app.navigator.ui.components.NavigatorTextField
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.PosterGridMath
import app.navigator.ui.components.TabRootHeader
import app.navigator.ui.components.TabRootTitle
import app.navigator.ui.components.cardButton
import app.navigator.ui.components.controlGlass
import app.navigator.ui.components.filterChipRow
import app.navigator.ui.components.indicationFrom
import app.navigator.ui.library.LibraryMessage
import app.navigator.ui.library.centerItem
import app.navigator.ui.navigation.AppTab
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.navigation.LocalTabBarClearance
import app.navigator.ui.search.SearchQuery
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// parity: browse.live-tv, browse.live-tv-search
/**
 * The Live TV tab: the server's channels as a guide, one group at a time.
 * Port of `LiveTVScreen.swift`. The tab shows only when the server has live
 * TV.
 */
@Composable
fun LiveTVScreen() {
  val live by LocalAppContainer.current.appModel.liveTV.collectAsStateWithLifecycle()
  Box(Modifier.fillMaxSize().background(NavigatorTheme.palette.background).testTag("live-tv")) {
    live?.let { model -> key(model) { LiveTVBrowser(model) } }
  }
}

@Composable
private fun LiveTVBrowser(live: LiveTVModel) {
  val metrics = rememberLayoutMetrics()
  val density = LocalDensity.current
  val actions = rememberLiveChannelActions()
  val guide by live.guide.collectAsStateWithLifecycle()
  val selected by live.selected.collectAsStateWithLifecycle()
  val groups by live.groups.collectAsStateWithLifecycle()
  val hidden by live.hiddenGroups.collectAsStateWithLifecycle()
  val choices = remember(live, groups, hidden) { live.choices }
  var showsGroups by remember { mutableStateOf(false) }
  var info by remember { mutableStateOf<LiveProgramInfo?>(null) }
  LaunchedEffect(live) { live.start() }

  val router = LocalAppRouter.current
  val tab by router.tab.collectAsStateWithLifecycle()
  val haptics = LocalHaptics.current
  val scope = rememberCoroutineScope()
  val focusManager = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  // the field is in the place of the groups.
  var isSearching by rememberSaveable { mutableStateOf(false) }
  val query = rememberTextFieldState()
  val term = if (isSearching) query.text.trim().toString() else ""
  val found by live.found.collectAsStateWithLifecycle()
  LaunchedEffect(live, term) { live.filterGuide(term) }
  val endSearch = {
    focusManager.clearFocus()
    isSearching = false
    query.clearText()
  }
  // a group chosen from the list is a wish for that guide.
  var chosen by remember { mutableStateOf(selected) }
  LaunchedEffect(selected) {
    if (selected == chosen) return@LaunchedEffect
    chosen = selected
    if (isSearching) endSearch()
  }
  LaunchedEffect(tab) {
    if (tab != AppTab.liveTV) {
      focusManager.clearFocus()
      keyboard?.hide()
    }
  }
  val backState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
  NavigationBackHandler(state = backState, isBackEnabled = isSearching && tab == AppTab.liveTV, onBackCompleted = { endSearch() })
  // a scroll through what was found closes the keyboard, as in search.
  val dismissKeyboard = remember(focusManager) {
    object : NestedScrollConnection {
      override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput) focusManager.clearFocus()
        return Offset.Zero
      }
    }
  }

  BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
    // the other tab roots' gutter, so the title and the guide share an edge.
    val gutter = remember(maxWidth) { PosterGridMath(maxWidth) }.gutter
    val textLines = with(density) { TypeRole.cardTitle.style.lineHeight.toDp() + TypeRole.cardSubtitle.style.lineHeight.toDp() } + Spacing.xxs
    val layout = remember(metrics, gutter, textLines) { LiveGuideLayout.of(metrics, gutter, textLines) }
    // the title, groups and times stay put, so the hours and the way to another group are there on any of
    // thousands of rows. the guide runs under them. its height is measured; the first frame uses its size at the
    // default text size, so the rows start in place.
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var headerHeight by remember {
      mutableStateOf(statusTop + TabRootHeader.top + ControlMetrics.minHeight + Spacing.m + ControlMetrics.filterHeight + Spacing.s)
    }
    GuideContent(
      live,
      guide,
      // a guide of what was found takes over at once: it answers each letter.
      found.takeIf { term.isNotEmpty() },
      hidden.isNotEmpty(),
      layout,
      actions,
      headerHeight,
      onEditGroups = { showsGroups = true },
      onShowInfo = { info = it },
      onShowLater = {
        haptics.play(HapticFeedback.selection)
        focusManager.clearFocus()
        // search lists later programs with their times.
        router.searchLive(term)
      },
      modifier = if (isSearching) Modifier.nestedScroll(dismissKeyboard) else Modifier,
    )
    Column(
      Modifier
        .fillMaxWidth()
        // measured outside the paddings, so the height takes in the status bar.
        .onSizeChanged { size ->
          val height = with(density) { size.height.toDp() }
          if (height > 0.dp && height != headerHeight) headerHeight = height
        }
        .statusBarsPadding()
        .padding(bottom = Spacing.s)
        // the header draws over the guide, so talkback is told to read it first.
        .semantics {
          isTraversalGroup = true
          traversalIndex = -1f
        },
    ) {
      Row(
        Modifier
          .fillMaxWidth()
          .padding(start = gutter, end = gutter - Spacing.xs, top = TabRootHeader.top),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
      ) {
        TabRootTitle(stringResource(R.string.tab_live_tv), Modifier.weight(1f, fill = false))
        Row(verticalAlignment = Alignment.CenterVertically) {
          HeaderButton(Lucide.search, stringResource(R.string.live_search_open), "live-open-search") {
            haptics.play(HapticFeedback.selection)
            // ready before the first letter.
            scope.launch { runCatchingCancellable { live.prepareSearch(opened = true) } }
            isSearching = true
          }
          // a long row of chips is slow to search, so a provider with many groups gets a list too. it stays while
          // a group is hidden, since it is the way to get one back.
          val listed = choices.size > 8 || hidden.isNotEmpty()
          // the server's groups can arrive after the page, and nothing may pop in.
          val arrival = remember { Animatable(if (listed) 1f else 0f) }
          LaunchedEffect(listed) { if (listed) arrival.animateTo(1f, Motion.revealTile()) else arrival.snapTo(0f) }
          if (listed) Box(Modifier.graphicsLayer { alpha = arrival.value }) { GroupListButton(selected) { showsGroups = true } }
          AccountPill()
        }
      }
      Box(Modifier.padding(top = Spacing.m)) {
        // the chips stay under the field, so the guide does not move and they keep their place.
        GroupChips(
          choices,
          selected,
          gutter,
          live::select,
          if (isSearching) Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics { } else Modifier,
        )
        androidx.compose.animation.AnimatedVisibility(
          visible = isSearching,
          modifier = Modifier.matchParentSize(),
          enter = fadeIn(Motion.layerDissolve()),
          exit = fadeOut(Motion.layerDissolve()),
        ) {
          SearchRow(query, gutter, onClose = {
            haptics.play(HapticFeedback.selection)
            endSearch()
          })
        }
      }
    }
  }

  if (showsGroups) LiveGroupSheet(live) { showsGroups = false }
  info?.let { LiveProgramSheet(it, actions) { info = null } }
  LiveChannelActionsHost(actions)
}

/** The list of every group. */
@Composable
private fun GroupListButton(selected: LiveChannelGroup, onClick: () -> Unit) {
  val haptics = LocalHaptics.current
  HeaderButton(Lucide.list, stringResource(R.string.live_groups), "live-open-groups", state = selected.label) {
    haptics.play(HapticFeedback.selection)
    onClick()
  }
}

/** A round button in the material of the account button beside it. */
@Composable
private fun HeaderButton(icon: Lucide, label: String, tag: String, state: String? = null, onClick: () -> Unit) {
  val palette = NavigatorTheme.palette
  val interaction = remember { MutableInteractionSource() }
  Box(
    Modifier
      .size(ControlMetrics.minHeight)
      .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
      .semantics {
        contentDescription = label
        if (state != null) stateDescription = state
      }
      .testTag(tag),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(ControlMetrics.compactHeight)
        .controlGlass(CircleShape, null, palette.secondary, glass = null)
        .indicationFrom(interaction, palette.foreground),
      contentAlignment = Alignment.Center,
    ) {
      LucideIcon(icon, size = 20.dp, tint = palette.foreground)
    }
  }
}

/** The search field and its close button, over the group chips. */
@Composable
private fun SearchRow(query: TextFieldState, gutter: Dp, onClose: () -> Unit) {
  val palette = NavigatorTheme.palette
  val focus = remember { FocusRequester() }
  val focusManager = LocalFocusManager.current
  val prompt = stringResource(R.string.live_search_field)
  // the field has to be there before it can take the keyboard. it also appears when the viewer comes back to
  // this tab, to see what was found.
  LaunchedEffect(Unit) { if (query.text.isEmpty()) focus.requestFocus() }
  Row(
    Modifier
      .fillMaxSize()
      // a tap beside the field must not reach the chips under it.
      .pointerInput(Unit) { detectTapGestures { } }
      .padding(start = gutter, end = gutter - Spacing.xs),
    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    NavigatorTextField(
      state = query,
      modifier = Modifier
        .weight(1f, fill = false)
        .widthIn(max = 560.dp)
        .fillMaxWidth()
        .height(ControlMetrics.minHeight)
        .focusRequester(focus)
        .testTag("live-search-input"),
      placeholder = prompt,
      style = NavigatorFieldStyle.capsule,
      fill = palette.muted,
      contentPadding = PaddingValues(start = Spacing.l, end = if (query.text.isEmpty()) Spacing.l else 0.dp),
      keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
      onKeyboardAction = KeyboardActionHandler { focusManager.clearFocus() },
      inputTransformation = InputTransformation { if (length > SearchQuery.limit) replace(SearchQuery.limit, length, "") },
      leading = { LucideIcon(Lucide.search, size = ControlMetrics.iconSize, tint = palette.mutedForeground) },
      trailing = if (query.text.isEmpty()) {
        null
      } else {
        {
          val clear = stringResource(R.string.search_clear)
          Box(
            Modifier
              .size(ControlMetrics.minHeight)
              .cardButton(onClick = { query.clearText() }, haptic = HapticFeedback.selection)
              .semantics { contentDescription = clear }
              .testTag("live-search-clear"),
            contentAlignment = Alignment.Center,
          ) {
            LucideIcon(Lucide.x, size = 22.dp, tint = palette.mutedForeground)
          }
        }
      },
    )
    HeaderButton(Lucide.x, stringResource(R.string.live_search_close), "live-search-close", onClick = onClose)
  }
}

@Composable
private fun GroupChips(
  choices: List<LiveChannelGroup>,
  selected: LiveChannelGroup,
  gutter: Dp,
  onSelect: (LiveChannelGroup) -> Unit,
  modifier: Modifier = Modifier,
) {
  val state = rememberLazyListState()
  val reduceMotion = NavigatorTheme.reduceMotion
  val label = stringResource(R.string.live_groups)
  var shown by remember { mutableStateOf(false) }
  LaunchedEffect(selected, choices) {
    val index = choices.indexOf(selected)
    if (index < 0) return@LaunchedEffect
    // the first frame has no items yet to measure.
    snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > index }
    // the saved group appears centered with no motion; a change glides there.
    state.centerItem(index, animate = shown && !reduceMotion)
    shown = true
  }
  LazyRow(
    state = state,
    modifier = modifier.filterChipRow().semantics { contentDescription = label }.selectableGroup().testTag("live-groups"),
    contentPadding = PaddingValues(horizontal = gutter),
    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
  ) {
    items(choices, key = { it.id }) { group ->
      FilterChip(
        selected = group == selected,
        onToggle = { onSelect(group) },
        compact = true,
        mark = { ink -> LiveGroupMark(LiveGroupIcon.of(group), ink, size = 18.sp) },
        // the server's groups come after the first two, and nothing may pop in.
        modifier = Modifier.animateItem(fadeInSpec = Motion.revealTile(), placementSpec = null, fadeOutSpec = null).testTag("live-group-${group.id}"),
      ) { ink ->
        Text(group.label, style = TypeRole.control.face(NavigatorFace.semibold).style, color = ink, maxLines = 1, softWrap = false)
      }
    }
  }
}

/** A guide on screen, and how many were there before it. */
private class GuideTurn(val guide: LiveGuideStore, val number: Int)

/** How long the last group's guide waits for the next one. */
private const val HOLD_MILLIS = 1_200L

/**
 * The chosen group's guide. That of the last group stays for the moment the
 * new one needs for its channels, which then comes in over it, so the page is
 * never empty between them.
 */
@Composable
private fun GuideContent(
  live: LiveTVModel,
  guide: LiveGuideStore,
  /** What a search left of the guide, in its place. */
  found: LiveGuideStore?,
  hidesGroups: Boolean,
  layout: LiveGuideLayout,
  actions: LiveChannelActions,
  /** The room the title and groups take over the guide. */
  headerHeight: Dp,
  onEditGroups: () -> Unit,
  onShowInfo: (LiveProgramInfo) -> Unit,
  onShowLater: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val background = NavigatorTheme.palette.background
  val reduceMotion = NavigatorTheme.reduceMotion
  var shown by remember { mutableStateOf(GuideTurn(guide, 0)) }
  LaunchedEffect(guide) {
    if (guide === shown.guide) return@LaunchedEffect
    // most servers answer within a second, and loading rows for that long are only a flash.
    withTimeoutOrNull(HOLD_MILLIS) { guide.phase.first { it != LiveGuideStore.Phase.loading } }
    shown = GuideTurn(guide, shown.number + 1)
  }
  if (found != null) {
    // each letter swaps the rows at once: a fade on every key would never end.
    key(found.id) {
      Box(modifier.fillMaxSize().background(background)) {
        GuidePage(live, found, false, hidesGroups, layout, actions, headerHeight, onEditGroups, onShowInfo, onShowLater)
      }
    }
    return
  }
  AnimatedContent(
    targetState = shown,
    transitionSpec = {
      ContentTransform(
        targetContentEnter = if (reduceMotion) EnterTransition.None else fadeIn(Motion.revealTile()),
        initialContentExit = ExitTransition.KeepUntilTransitionsFinished,
        targetContentZIndex = targetState.number.toFloat(),
        sizeTransform = null,
      )
    },
    modifier = modifier.fillMaxSize(),
    // another group starts at its top and at now.
    contentKey = { it.guide },
    label = "guide",
  ) { turn ->
    Box(Modifier.fillMaxSize().background(background)) {
      GuidePage(live, turn.guide, turn.guide !== guide, hidesGroups, layout, actions, headerHeight, onEditGroups, onShowInfo, onShowLater)
    }
  }
}

/** A group's channels, or why there are none. */
@Composable
private fun GuidePage(
  live: LiveTVModel,
  guide: LiveGuideStore,
  isLeaving: Boolean,
  hidesGroups: Boolean,
  layout: LiveGuideLayout,
  actions: LiveChannelActions,
  headerHeight: Dp,
  onEditGroups: () -> Unit,
  onShowInfo: (LiveProgramInfo) -> Unit,
  onShowLater: () -> Unit,
) {
  val phase by guide.phase.collectAsStateWithLifecycle()
  val total by guide.total.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  when {
    phase == LiveGuideStore.Phase.failed -> GuideMessage(live, layout, headerHeight, R.string.live_failed_title, R.string.live_failed_hint) {
      MessageButton(R.string.live_try_again, "live-retry") {
        haptics.play(HapticFeedback.selection)
        scope.launch { live.refresh() }
      }
    }
    total != 0 || phase == LiveGuideStore.Phase.loading -> LiveGuide(
      store = guide,
      layout = layout,
      actions = actions,
      topPadding = headerHeight,
      bottomPadding = LocalTabBarClearance.current + Spacing.xxl,
      isLeaving = isLeaving,
      onRefresh = { if (guide.isSearch) guide.reload() else live.refresh() },
      onShowInfo = onShowInfo,
      onShowLater = onShowLater,
    )
    guide.isSearch -> GuideMessage(live, layout, headerHeight, R.string.live_search_nothing_title, R.string.live_search_nothing_hint, Lucide.search) { }
    guide.group == LiveChannelGroup.Favorites -> GuideMessage(live, layout, headerHeight, R.string.live_no_favorites_title, R.string.live_no_favorites_hint) {
      MessageButton(R.string.live_show_all, "live-show-all") {
        haptics.play(HapticFeedback.selection)
        live.select(LiveChannelGroup.All)
      }
    }
    guide.group == LiveChannelGroup.All && hidesGroups -> GuideMessage(live, layout, headerHeight, R.string.live_all_hidden_title, R.string.live_all_hidden_hint) {
      MessageButton(R.string.live_groups_edit_label, "live-show-groups") {
        haptics.play(HapticFeedback.selection)
        onEditGroups()
      }
    }
    else -> GuideMessage(live, layout, headerHeight, R.string.live_no_channels_title, R.string.live_no_channels_hint) { }
  }
}

@Composable
private fun MessageButton(label: Int, tag: String, onClick: () -> Unit) {
  PillButton(onClick = onClick, kind = PillKind.secondary, modifier = Modifier.testTag(tag)) { Text(stringResource(label), maxLines = 1) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuideMessage(
  live: LiveTVModel,
  layout: LiveGuideLayout,
  headerHeight: Dp,
  title: Int,
  hint: Int,
  icon: Lucide = Lucide.tv,
  actions: @Composable () -> Unit,
) {
  val scope = rememberCoroutineScope()
  var refreshing by remember { mutableStateOf(false) }
  PullToRefreshBox(
    isRefreshing = refreshing,
    onRefresh = {
      scope.launch {
        refreshing = true
        try {
          live.refresh()
        } finally {
          refreshing = false
        }
      }
    },
    modifier = Modifier.fillMaxSize(),
  ) {
    Column(
      Modifier
        .fillMaxSize()
        .verticalScroll(rememberScrollState())
        .padding(top = headerHeight)
        .padding(horizontal = layout.gutter)
        .padding(bottom = LocalTabBarClearance.current),
    ) {
      LibraryMessage(stringResource(title), stringResource(hint), icon = icon, tag = "live-message", actions = actions)
    }
  }
}
