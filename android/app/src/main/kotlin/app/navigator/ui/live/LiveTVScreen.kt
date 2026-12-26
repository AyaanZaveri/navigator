package app.navigator.ui.live

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.LiveChannelGroup
import app.navigator.core.LiveGroupIcon
import app.navigator.core.LiveGuideStore
import app.navigator.core.LiveTVModel
import app.navigator.core.Lucide
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.AccountPill
import app.navigator.ui.components.FilterChip
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.PosterGridMath
import app.navigator.ui.components.TabRootHeader
import app.navigator.ui.components.TabRootTitle
import app.navigator.ui.components.controlGlass
import app.navigator.ui.components.filterChipRow
import app.navigator.ui.components.indicationFrom
import app.navigator.ui.library.LibraryMessage
import app.navigator.ui.library.centerItem
import app.navigator.ui.navigation.LocalTabBarClearance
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

// parity: browse.live-tv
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
    GuideContent(live, guide, hidden.isNotEmpty(), layout, actions, headerHeight, onEditGroups = { showsGroups = true }, onShowInfo = { info = it })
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
      GroupChips(choices, selected, gutter, live::select, Modifier.padding(top = Spacing.m))
    }
  }

  if (showsGroups) LiveGroupSheet(live) { showsGroups = false }
  info?.let { LiveProgramSheet(it, actions) { info = null } }
  LiveChannelActionsHost(actions)
}

/** The list of every group, in the material of the account button beside it. */
@Composable
private fun GroupListButton(selected: LiveChannelGroup, onClick: () -> Unit) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val label = stringResource(R.string.live_groups)
  Box(
    Modifier
      .size(ControlMetrics.minHeight)
      .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
        haptics.play(HapticFeedback.selection)
        onClick()
      }
      .semantics {
        contentDescription = label
        stateDescription = selected.label
      }
      .testTag("live-open-groups"),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(ControlMetrics.compactHeight)
        .controlGlass(CircleShape, null, palette.secondary, glass = null)
        .indicationFrom(interaction, palette.foreground),
      contentAlignment = Alignment.Center,
    ) {
      LucideIcon(Lucide.list, size = 20.dp, tint = palette.foreground)
    }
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
  hidesGroups: Boolean,
  layout: LiveGuideLayout,
  actions: LiveChannelActions,
  /** The room the title and groups take over the guide. */
  headerHeight: Dp,
  onEditGroups: () -> Unit,
  onShowInfo: (LiveProgramInfo) -> Unit,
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
    modifier = Modifier.fillMaxSize(),
    // another group starts at its top and at now.
    contentKey = { it.guide },
    label = "guide",
  ) { turn ->
    Box(Modifier.fillMaxSize().background(background)) {
      GuidePage(live, turn.guide, turn.guide !== guide, hidesGroups, layout, actions, headerHeight, onEditGroups, onShowInfo)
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
      onRefresh = live::refresh,
      onShowInfo = onShowInfo,
    )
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
private fun GuideMessage(live: LiveTVModel, layout: LiveGuideLayout, headerHeight: Dp, title: Int, hint: Int, actions: @Composable () -> Unit) {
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
      LibraryMessage(stringResource(title), stringResource(hint), icon = Lucide.tv, tag = "live-message", actions = actions)
    }
  }
}
