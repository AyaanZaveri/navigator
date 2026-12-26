package app.navigator.ui.downloads

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.ui.components.FittingText
import app.navigator.ui.components.glassRim
import app.navigator.ui.components.FloatingSheet
import app.navigator.core.DownloadManager
import app.navigator.core.DownloadRecord
import app.navigator.core.DownloadState
import app.navigator.core.EpisodeCoordinates
import app.navigator.core.EpisodeDownloadScope
import app.navigator.core.HapticFeedback
import app.navigator.core.JellyfinMediaSource
import app.navigator.core.JellyfinService
import app.navigator.core.Lucide
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.MetadataClient
import app.navigator.core.SeriesEpisode
import app.navigator.core.StreamSelection
import app.navigator.core.downloadAccount
import app.navigator.platform.HapticsService
import app.navigator.platform.LocalHaptics
import app.navigator.platform.downloads.rememberNotificationPermissionRequest
import app.navigator.player.PlaybackPrefetch
import app.navigator.ui.components.AnchoredMenu
import app.navigator.ui.components.MenuDivider
import app.navigator.ui.components.MenuDrag
import app.navigator.ui.components.menuDragOnHold
import app.navigator.ui.navigation.AppTab
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.title.CatalogAccess
import app.navigator.ui.title.TitleState
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// MARK: state

/** The versions of a title with several files, for the version sheet. */
data class DownloadVersionChoice(
  val item: MediaItem,
  val selection: StreamSelection,
  val heading: String? = null,
  val note: String? = null,
  /** True when the choice belongs to an episode batch. */
  val forBatch: Boolean = false,
)

/**
 * Download state that belongs to one title page, ported from
 * `TitleDownloadState`: which items are being prepared, the versions to
 * choose from, and the last error. The saved records live in
 * `DownloadManager`. The title page and its episode cards share one, by
 * the title's ID ([key]).
 */
class TitleDownloadState(private val context: Context) : ViewModel() {
  private val _preparing = MutableStateFlow<Set<String>>(emptySet())
  val preparing: StateFlow<Set<String>> = _preparing.asStateFlow()

  /** Items whose versions are still loading. The pill says "Finding versions" then. */
  private val _findingVersions = MutableStateFlow<Set<String>>(emptySet())
  val findingVersions: StateFlow<Set<String>> = _findingVersions.asStateFlow()

  private val _versionChoice = MutableStateFlow<DownloadVersionChoice?>(null)
  val versionChoice: StateFlow<DownloadVersionChoice?> = _versionChoice.asStateFlow()

  private val _errorMessage = MutableStateFlow<String?>(null)
  val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

  /** True on a library title while signed in. Catalog pages and signed-out pages offer no downloads. */
  private val _enabled = MutableStateFlow(false)
  val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

  /** Saves several episodes as one release. */
  val episodes = EpisodeBatchDownload(viewModelScope, this, context)

  fun setEnabled(value: Boolean) {
    _enabled.value = value
  }

  /** The phase a control for [itemID] shows. */
  fun phase(itemID: String, records: List<DownloadRecord>, preparing: Set<String>): DownloadPhase =
    DownloadPhase.of(DownloadRecords.forItem(records, itemID), preparing = itemID in preparing)

  /** Starts a download. One version starts at once; several open the version sheet. */
  fun download(
    item: MediaItem,
    service: JellyfinService,
    manager: DownloadManager,
    haptics: HapticsService,
    metadata: MetadataClient? = null,
  ) {
    if (item.id in _preparing.value) return
    // set with preparing, so the pill never shows "Starting" first.
    _preparing.update { it + item.id }
    _findingVersions.update { it + item.id }
    haptics.play(HapticFeedback.impact)
    viewModelScope.launch {
      try {
        // ready already when the title page prefetched it.
        val selection = PlaybackPrefetch.versions(item, service)
        _findingVersions.update { it - item.id }
        if (selection.sources.size > 1) {
          _versionChoice.value = DownloadVersionChoice(item = item, selection = selection)
          return@launch
        }
        manager.start(context, item, selection.sources.firstOrNull()?.id, service, metadata = metadata)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Exception) {
        report(downloadErrorMessage(error, context.resources))
      } finally {
        _preparing.update { it - item.id }
        _findingVersions.update { it - item.id }
      }
    }
  }

  /** Starts the version chosen in the sheet. */
  fun download(
    item: MediaItem,
    source: JellyfinMediaSource,
    service: JellyfinService,
    manager: DownloadManager,
    haptics: HapticsService,
    metadata: MetadataClient? = null,
  ) {
    if (item.id in _preparing.value) return
    _preparing.update { it + item.id }
    haptics.play(HapticFeedback.impact)
    viewModelScope.launch {
      try {
        manager.start(context, item, source.id, service, metadata = metadata)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Exception) {
        report(downloadErrorMessage(error, context.resources))
      } finally {
        _preparing.update { it - item.id }
      }
    }
  }

  /** Resumes or retries one file with a fresh request. */
  fun resume(record: DownloadRecord, service: JellyfinService?, manager: DownloadManager) {
    if (record.item.id in _preparing.value) return
    _preparing.update { it + record.item.id }
    viewModelScope.launch {
      try {
        manager.resume(context, record, service)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Exception) {
        report(downloadErrorMessage(error, context.resources))
      } finally {
        _preparing.update { it - record.item.id }
      }
    }
  }

  fun offerVersions(choice: DownloadVersionChoice) {
    _versionChoice.value = choice
  }

  /**
   * Hands the pending choice to the title page, which opens the Streams
   * page in download mode for it, as swift does. A batch keeps waiting for
   * the page's choice; closing the page cancels it there.
   */
  fun takeVersionChoice(): DownloadVersionChoice? {
    val choice = _versionChoice.value ?: return null
    _versionChoice.value = null
    return choice
  }

  /** The sheet closed. A batch stops, keeping what is already queued. */
  fun dismissVersions() {
    val choice = _versionChoice.value ?: return
    _versionChoice.value = null
    if (choice.forBatch && episodes.awaiting == choice.item.id) episodes.cancelChoice()
  }

  /** The viewer picked [source] in the sheet. */
  fun choose(source: JellyfinMediaSource, service: JellyfinService, manager: DownloadManager, haptics: HapticsService) {
    val choice = _versionChoice.value ?: return
    _versionChoice.value = null
    if (choice.forBatch) episodes.choose(source, choice.item) else download(choice.item, source, service, manager, haptics)
  }

  /** Shows the version lookup on the pill for [itemID]. */
  fun beginPreparing(itemID: String) {
    _preparing.update { it + itemID }
    _findingVersions.update { it + itemID }
  }

  fun endPreparing(itemID: String) {
    _preparing.update { it - itemID }
    _findingVersions.update { it - itemID }
  }

  fun report(message: String) {
    _errorMessage.value = message
  }

  fun clearError() {
    _errorMessage.value = null
  }

  companion object {
    fun key(titleID: String): String = "title-downloads-$titleID"
  }
}

/** The page's shared download state, or null in previews. */
@Composable
internal fun rememberTitleDownloadState(titleID: String): TitleDownloadState? {
  if (LocalInspectionMode.current) return null
  return viewModel(key = TitleDownloadState.key(titleID)) {
    TitleDownloadState(checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]).applicationContext)
  }
}

/** The episodes a show's Download pill offers on touch and hold. */
data class TitleBatchOptions(
  /** The episode on the Play button, where "next 3" starts. */
  val next: EpisodeCoordinates?,
  /** The selected season. */
  val season: Int,
  /** Its name from the season menu ("Season 1", "Specials"). */
  val seasonName: String?,
)

// MARK: title page slot

/**
 * The Download pill for the row under Play on a library title page, or
 * null when the page has none: on catalog pages, while signed out, and in
 * previews. While [settling], a pill that ignores taps keeps its place, so
 * the row does not change when the page knows what Play starts. It also hosts the
 * version sheet and the error alert the pill leads to, so call it on every
 * composition. As `downloadAction` in `TitleScreen.swift`.
 */
@Composable
internal fun titleDownloadAction(state: TitleState, access: CatalogAccess?, settling: Boolean = false): (@Composable (Modifier) -> Unit)? {
  if (LocalInspectionMode.current) return null
  val container = LocalAppContainer.current
  val service by container.appModel.service.collectAsStateWithLifecycle()
  val downloads = rememberTitleDownloadState(state.summary.id) ?: return null
  val enabled = access == null && service != null
  SideEffect { downloads.setEnabled(enabled) }
  val target = state.playTarget
  val current = service
  val manager = rememberDownloadManager()
  // the title page chooses versions on the Streams page, not in the sheet.
  if (manager != null) DownloadStateHost(downloads, manager, current, showsVersionSheet = false)
  // the pill has its place before the page knows what Play starts.
  if (settling && manager != null) return { modifier -> TitleDownloadPlaceholder(isEpisode = state.isSeries, modifier = modifier) }
  if (!enabled || target == null || current == null || manager == null) return null
  val batch = if (state.isSeries && target.kind == MediaKind.episode) {
    TitleBatchOptions(next = state.playEpisode?.coordinates, season = state.season, seasonName = state.seasonName())
  } else {
    null
  }
  return { modifier ->
    TitleDownloadButton(item = target, state = downloads, manager = manager, service = current, seriesID = state.summary.id, batch = batch, modifier = modifier)
  }
}

/**
 * The version sheet and the error alert for one page's [TitleDownloadState].
 * A page that opens the Streams page for versions turns the sheet off.
 */
@Composable
internal fun DownloadStateHost(state: TitleDownloadState, manager: DownloadManager, service: JellyfinService?, showsVersionSheet: Boolean = true) {
  val haptics = LocalHaptics.current
  val choice by state.versionChoice.collectAsStateWithLifecycle()
  val error by state.errorMessage.collectAsStateWithLifecycle()
  choice?.takeIf { showsVersionSheet }?.let { shown ->
    DownloadVersionSheet(
      choice = shown,
      onChoose = { source -> service?.let { state.choose(source, it, manager, haptics) } },
      onDismiss = state::dismissVersions,
    )
  }
  error?.let { message -> DownloadErrorDialog(message, onDismiss = state::clearError) }
}

// MARK: Download pill

/**
 * The Download pill under Play, ported from `TitleDownloadButton`. The
 * pill you press becomes the progress: its ring fills and the label counts
 * up, then it closes into a check. Once a file exists, a tap opens a menu
 * to play, pause, resume or remove it. On a show, touch and hold offers
 * more episodes to download.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TitleDownloadButton(
  item: MediaItem,
  state: TitleDownloadState,
  manager: DownloadManager,
  service: JellyfinService?,
  seriesID: String,
  batch: TitleBatchOptions?,
  modifier: Modifier = Modifier,
) {
  val container = if (LocalInspectionMode.current) null else LocalAppContainer.current
  val context = LocalContext.current
  val haptics = LocalHaptics.current
  val router = LocalAppRouter.current
  val askNotifications = rememberNotificationPermissionRequest()
  val records = manager.collectVisibleRecords(service?.downloadAccount)
  val preparing by state.preparing.collectAsStateWithLifecycle()
  val finding by state.findingVersions.collectAsStateWithLifecycle()
  val record = DownloadRecords.forItem(records, item.id)
  val phase = state.phase(item.id, records, preparing)
  val findingVersions = phase == DownloadPhase.Preparing && item.id in finding
  var menuOpen by remember { mutableStateOf(false) }
  val drag = remember { MenuDrag() }
  var removal by remember { mutableStateOf<DownloadRecord?>(null) }

  // the downloaded title page shows the pill signed out too; it can only manage the saved file then.
  fun start() {
    val service = service ?: return
    askNotifications()
    state.download(item, service, manager, haptics, metadata = container?.metadataSettings?.client)
  }

  fun startBatch(scope: EpisodeDownloadScope) {
    val service = service ?: return
    menuOpen = false
    askNotifications()
    state.episodes.start(
      scope,
      seriesID,
      service.downloadAccount,
      anchor = item.id,
      service = service,
      manager = manager,
      haptics = haptics,
      metadata = container?.metadataSettings?.client,
    )
  }

  val downloadTitle = stringResource(if (item.kind == MediaKind.episode) R.string.downloads_download_episode else R.string.downloads_phase_none)
  val status = if (findingVersions) stringResource(R.string.downloads_finding_versions) else stringResource(phase.label)
  val moreLabel = stringResource(R.string.downloads_more_episodes)
  val hint = stringResource(
    when {
      record != null -> R.string.downloads_pill_hint_options
      batch != null -> R.string.downloads_pill_hint_episode
      else -> R.string.downloads_pill_hint_title
    },
  )
  val percentState = phase.percent?.let { stringResource(R.string.downloads_percent_spoken, it) }

  Box(modifier) {
    DownloadPill(
      enabled = phase != DownloadPhase.Preparing || record != null,
      onClick = {
        if (record != null) {
          // the anchored menu plays its own selection haptic as it opens.
          menuOpen = true
        } else {
          start()
        }
      },
      onLongClick = if (record == null && batch != null) ({ menuOpen = true }) else null,
      onLongClickLabel = moreLabel,
      modifier = Modifier
        .menuDragOnHold(drag, enabled = record != null || (batch != null && phase != DownloadPhase.Preparing)) { menuOpen = true }
        .fillMaxWidth()
        .testTag("title-download")
        .semantics {
          // the spoken name starts with the visible text.
          contentDescription = if (phase == DownloadPhase.None) downloadTitle else status
          percentState?.let { stateDescription = it }
          if (record == null && batch != null) customActions = listOf(CustomAccessibilityAction(moreLabel) { menuOpen = true; true })
        },
      onClickLabel = hint,
    ) {
      PillLabel(phase, downloadTitle, findingVersions)
    }
    // the shared anchored menu under the pill (mobile anchored-menu.tsx).
    AnchoredMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, title = if (record != null) status else moreLabel, drag = drag) {
      if (record != null) {
        val action = DownloadRingAction.of(record, manager.canResume(record.id))
        val label = stringResource(action.title(record))
        when (action) {
          DownloadRingAction.play -> MenuItem(label, Lucide.play) {
            menuOpen = false
            val reason = DownloadPlayback.unavailableMessage(record, manager)
            if (reason != null) state.report(context.getString(reason)) else router.open(DownloadPlayback.route(record, manager))
          }
          DownloadRingAction.pause -> MenuItem(label, Lucide.pause) {
            menuOpen = false
            manager.pause(record.id)
          }
          DownloadRingAction.resume -> MenuItem(label, if (record.state == DownloadState.failed) Lucide.rotateCcw else Lucide.circleArrowDown) {
            menuOpen = false
            state.resume(record, service, manager)
          }
        }
        MenuItem(stringResource(R.string.downloads_show_in_downloads), Lucide.download) {
          menuOpen = false
          // show the shelf even if the downloads tab still has a title open.
          router.popToRoot(AppTab.downloads)
          router.select(AppTab.downloads)
        }
        DestructiveMenuItem(DownloadRemoval.single(record).action.resolve(), cancels = record.state != DownloadState.ready) {
          menuOpen = false
          removal = record
        }
        if (batch != null) MenuDivider()
      } else if (batch != null) {
        MenuItem(stringResource(R.string.downloads_download_episode), Lucide.circleArrowDown) {
          menuOpen = false
          start()
        }
      }
      if (batch != null) BatchMenuItems(batch, ::startBatch)
    }
  }

  removal?.let { shown ->
    val words = DownloadRemoval.single(shown)
    ConfirmDialog(
      title = words.title.resolve(),
      message = words.message.resolve(),
      confirm = words.action.resolve(),
      dismiss = words.keep.resolve(),
      onConfirm = {
        removal = null
        manager.remove(shown.id)
      },
      onDismiss = { removal = null },
    )
  }
}

/** The Download pill's place while the page finds out what Play starts. */
@Composable
private fun TitleDownloadPlaceholder(isEpisode: Boolean, modifier: Modifier = Modifier) {
  val title = stringResource(if (isEpisode) R.string.downloads_download_episode else R.string.downloads_phase_none)
  val loading = stringResource(R.string.title_loading)
  Box(modifier) {
    DownloadPill(
      enabled = true,
      onClick = {},
      onLongClick = null,
      onLongClickLabel = null,
      onClickLabel = null,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("title-download")
        .semantics {
          contentDescription = title
          stateDescription = loading
        },
    ) {
      PillLabel(DownloadPhase.None, title, findingVersions = false)
    }
  }
}

@Composable
private fun BatchMenuItems(batch: TitleBatchOptions, start: (EpisodeDownloadScope) -> Unit) {
  batch.next?.let { next ->
    MenuItem(stringResource(R.string.downloads_batch_next), Lucide.listEnd) { start(EpisodeDownloadScope.Upcoming(next, 3)) }
  }
  // the season keeps its name from the season menu, so "Season 1" reads the same in both places.
  val season = batch.seasonName ?: if (batch.season == 0) stringResource(R.string.downloads_specials) else stringResource(R.string.downloads_season_number, batch.season)
  MenuItem(stringResource(R.string.downloads_batch_season, season), Lucide.layers) { start(EpisodeDownloadScope.Season(batch.season)) }
  MenuItem(stringResource(R.string.downloads_batch_unwatched), Lucide.eyeOff) { start(EpisodeDownloadScope.Unwatched) }
  MenuItem(stringResource(R.string.downloads_batch_all), Lucide.arrowDownToLine) { start(EpisodeDownloadScope.All) }
}

/**
 * The secondary pill (`PillButton(kind = secondary)`) with a long press:
 * 48dp, fully rounded, a bounded ripple and no scale, as mobile DESIGN.md
 * asks for action buttons.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadPill(
  enabled: Boolean,
  onClick: () -> Unit,
  onLongClick: (() -> Unit)?,
  onLongClickLabel: String?,
  onClickLabel: String?,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit,
) {
  val palette = NavigatorTheme.palette
  Box(
    modifier
      .defaultMinSize(minHeight = ControlMetrics.minHeight)
      .clip(CircleShape)
      .background(palette.secondary, CircleShape)
      .glassRim(CircleShape)
      .clickable(
        interactionSource = null,
        indication = ripple(bounded = true, color = palette.foreground),
        enabled = enabled,
        role = Role.Button,
        onClickLabel = onClickLabel,
        onClick = onClick,
      )
      .semantics {
        if (enabled && onLongClick != null) {
          onLongClick(onLongClickLabel) {
            onLongClick()
            true
          }
        }
      }
      .padding(horizontal = ControlMetrics.pillPadding),
    contentAlignment = Alignment.Center,
  ) {
    androidx.compose.material3.ProvideTextStyle(TypeRole.action.style) {
      CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides palette.foreground) { content() }
    }
  }
}

/**
 * The ring and the status. A cancel or remove swaps the whole label as one
 * piece with a fade, so "Downloading 50%" and "Download" never overlap at
 * different widths. Other changes happen in place; finishing narrows the
 * label on the removal spring so the ring slides with it.
 */
@Composable
private fun PillLabel(phase: DownloadPhase, downloadTitle: String, findingVersions: Boolean) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val palette = NavigatorTheme.palette
  AnimatedContent(
    targetState = phase == DownloadPhase.None,
    transitionSpec = { ContentTransform(fadeIn(Motion.easeOut(200)), fadeOut(Motion.easeOut(150))) },
    contentAlignment = Alignment.Center,
    label = "download pill",
  ) { none ->
    Row(
      Modifier
        .clearAndSetSemantics { }
        .then(if (reduceMotion) Modifier else Modifier.animateContentSize(Motion.removal())),
      horizontalArrangement = Arrangement.spacedBy(Spacing.s),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      val ringSize = ControlMetrics.iconSize + 2.dp
      Box(Modifier.size(ringSize), contentAlignment = Alignment.Center) {
        // a wait of unknown length takes the system spinner; the ring appears once there is progress.
        if (!none && phase.shimmers) {
          CircularProgressIndicator(Modifier.size(16.dp), color = palette.mutedForeground, strokeWidth = 2.dp)
        } else {
          DownloadRing(if (none) DownloadPhase.None else phase, diameter = ringSize)
        }
      }
      // beside shuffle the pill is narrow, so a long label falls back to a shorter one, as swift's ViewThatFits.
      val options = when {
        none -> listOf(downloadTitle, stringResource(R.string.downloads_phase_none))
        findingVersions -> listOf(stringResource(R.string.downloads_finding_versions), stringResource(R.string.downloads_finding_versions_short))
        phase is DownloadPhase.Transferring && phase.percent != null -> listOf(stringResource(R.string.downloads_pill_downloading, phase.percent!!))
        phase is DownloadPhase.Paused -> listOf(phase.percent?.let { stringResource(R.string.downloads_pill_paused, it) } ?: stringResource(R.string.downloads_phase_paused))
        else -> listOf(stringResource(phase.label))
      }
      val shimmers = !none && phase.shimmers
      FittingText(
        options = options,
        style = TypeRole.action.style.copy(fontFeatureSettings = "tnum"),
        color = if (shimmers) palette.mutedForeground else palette.foreground,
        shimmer = shimmers,
        highlightColor = palette.foreground,
        // DownloadPill owns the combined button contentDescription and stateDescription.
        announcePolite = false,
      )
    }
  }
}

// MARK: version sheet

/**
 * The versions of one title, to choose which file to save. The title page
 * opens the Streams page in download mode instead, as swift does; this
 * sheet serves pages that have no Streams page. Rows keep Jellyfin's order.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadVersionSheet(choice: DownloadVersionChoice, onChoose: (JellyfinMediaSource) -> Unit, onDismiss: () -> Unit) {
  val palette = NavigatorTheme.palette
  // the shared floating sheet: detached, elastic and over a blurred page, as the mobile drawers are.
  FloatingSheet(onDismissRequest = onDismiss, paneTitle = choice.heading ?: stringResource(R.string.downloads_choose_version)) {
    LazyColumn(
      Modifier
        .fillMaxWidth()
        // the list scrolls inside the sheet instead of pushing it past the status bar.
        .weight(1f, fill = false)
        .testTag("download-versions"),
      contentPadding = PaddingValues(bottom = Spacing.l),
    ) {
      item(key = "heading") {
        Column(Modifier.padding(horizontal = Spacing.xl, vertical = Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
          Text(
            choice.heading ?: stringResource(R.string.downloads_choose_version),
            modifier = Modifier.semantics { heading() },
            style = TypeRole.sheetHeading.style,
            color = palette.foreground,
          )
          Text(
            choice.note ?: choice.item.name,
            style = TypeRole.footnote.style,
            // the frosted sheet needs the glass shade to keep 4.5:1 over bright artwork.
            color = palette.glassMutedForeground,
          )
        }
      }
      items(choice.selection.sources, key = { it.id }) { source ->
        VersionRow(source, onClick = { onChoose(source) })
      }
    }
  }
}

@Composable
private fun VersionRow(source: JellyfinMediaSource, onClick: () -> Unit) {
  val palette = NavigatorTheme.palette
  val title = source.versionTitle ?: source.resolution ?: source.name ?: source.technicalLine ?: stringResource(R.string.downloads_version_fallback)
  val detail = listOfNotNull(source.technicalLine?.takeIf { it != title }, source.sizeLabel).joinToString(" · ")
  Row(
    Modifier
      .fillMaxWidth()
      .heightIn(min = ControlMetrics.minHeight + Spacing.s)
      .clickable(role = Role.Button, onClickLabel = stringResource(R.string.downloads_version_hint), onClick = onClick)
      .padding(horizontal = Spacing.xl, vertical = Spacing.s),
    horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
      Text(title, style = TypeRole.row.style, color = palette.foreground, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (detail.isNotEmpty()) {
        Text(detail, style = TypeRole.rowDetail.style.copy(fontFeatureSettings = "tnum"), color = palette.glassMutedForeground, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
    }
    DownloadRing(DownloadPhase.None, diameter = ControlMetrics.iconSize + 2.dp, tint = palette.glassMutedForeground)
  }
}

// MARK: episode cards

/** What an episode card needs to offer downloads: its show and the season it is in. */
data class EpisodeDownloadContext(
  val seriesID: String,
  val season: Int,
  val seasonName: String?,
  val seasonEpisodes: List<SeriesEpisode>,
)

/** Set by the title page's episode rail; null where cards offer no downloads. */
val LocalEpisodeDownloadContext = staticCompositionLocalOf<EpisodeDownloadContext?> { null }

/**
 * "Download episode", and "Download Season 1" while another episode of
 * the season is missing, for an episode card's menu (`EpisodeRail.swift`).
 * Nothing on catalog pages, while signed out or in previews.
 */
@Composable
internal fun EpisodeDownloadMenuItems(episode: SeriesEpisode) {
  val context = LocalEpisodeDownloadContext.current ?: return
  if (LocalInspectionMode.current || !episode.isPlayable) return
  val state = rememberTitleDownloadState(context.seriesID) ?: return
  val enabled by state.enabled.collectAsStateWithLifecycle()
  val container = LocalAppContainer.current
  val service = container.appModel.service.collectAsStateWithLifecycle().value
  val manager = rememberDownloadManager()
  if (!enabled || service == null || manager == null) return
  val haptics = LocalHaptics.current
  val askNotifications = rememberNotificationPermissionRequest()
  val records = manager.collectVisibleRecords(service.downloadAccount)
  val preparing by state.preparing.collectAsStateWithLifecycle()
  if (state.phase(episode.item.id, records, preparing) == DownloadPhase.None) {
    MenuItem(stringResource(R.string.downloads_download_episode), Lucide.circleArrowDown) {
      askNotifications()
      state.download(episode.item, service, manager, haptics, metadata = container.metadataSettings.client)
    }
  }
  // the whole season is offered while another episode of it is missing from the device.
  val missing = context.seasonEpisodes.filter { it.isPlayable && state.phase(it.item.id, records, preparing) == DownloadPhase.None }
  if (missing.any { it.id != episode.id }) {
    val name = context.seasonName ?: if (context.season == 0) stringResource(R.string.downloads_specials) else stringResource(R.string.downloads_season_number, context.season)
    MenuItem(stringResource(R.string.downloads_batch_season, name), Lucide.layers) {
      askNotifications()
      state.episodes.start(
        EpisodeDownloadScope.Season(context.season),
        context.seriesID,
        service.downloadAccount,
        anchor = null,
        service = service,
        manager = manager,
        haptics = haptics,
        metadata = container.metadataSettings.client,
      )
    }
  }
}

/** An episode's file on a title page card: its phase and record, or null without one. */
class EpisodeDownload(val phase: DownloadPhase, val record: DownloadRecord?)

/**
 * The episode's download for its card's facts line, as on the downloads
 * page (`EpisodeRail.swift`): a small ring starts the line, and the
 * transfer takes the date's place until the file is saved. Null on
 * catalog pages, while signed out, in previews and without a file.
 */
@Composable
internal fun episodeDownload(episode: SeriesEpisode): EpisodeDownload? {
  val context = LocalEpisodeDownloadContext.current ?: return null
  if (LocalInspectionMode.current || !episode.isPlayable) return null
  val state = rememberTitleDownloadState(context.seriesID) ?: return null
  val enabled by state.enabled.collectAsStateWithLifecycle()
  val manager = rememberDownloadManager() ?: return null
  val service by LocalAppContainer.current.appModel.service.collectAsStateWithLifecycle()
  val records = manager.collectVisibleRecords(service?.downloadAccount)
  val preparing by state.preparing.collectAsStateWithLifecycle()
  val phase = state.phase(episode.item.id, records, preparing)
  if (!enabled || phase == DownloadPhase.None) return null
  return EpisodeDownload(phase, DownloadRecords.forItem(records, episode.item.id))
}

@Preview(widthDp = 390)
@Composable
private fun DownloadPillPreview() {
  NavigatorTheme(darkTheme = false) {
    Column(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
      listOf(DownloadPhase.None, DownloadPhase.Preparing, DownloadPhase.Transferring(0.46), DownloadPhase.Paused(0.3), DownloadPhase.Ready).forEach { phase ->
        DownloadPill(enabled = true, onClick = {}, onLongClick = null, onLongClickLabel = null, onClickLabel = null, modifier = Modifier.fillMaxWidth()) {
          PillLabel(phase, downloadTitle = "Download", findingVersions = phase == DownloadPhase.Preparing)
        }
      }
    }
  }
}
