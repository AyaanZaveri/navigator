package app.navigator.ui.downloads

import android.content.res.Resources
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.downloadAccount
import app.navigator.core.DownloadArtwork
import app.navigator.core.DownloadError
import app.navigator.core.DownloadProgressSync
import app.navigator.core.DownloadRecord
import app.navigator.core.DownloadResolutionError
import app.navigator.core.HapticFeedback
import app.navigator.core.JellyfinService
import app.navigator.core.Lucide
import app.navigator.core.runCatchingCancellable
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.AccountPill
import app.navigator.ui.components.HeaderSurface
import app.navigator.ui.components.PosterGridMath
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.TabRootHeader
import app.navigator.ui.components.TabRootTitle
import app.navigator.ui.components.HeaderEdge
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.navigation.AppTab
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.navigation.LocalTabBarClearance
import app.navigator.ui.signin.SignInSheet
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlinx.coroutines.launch

// parity: downloads.screen
/**
 * The Downloads tab, ported from `DownloadsScreen.swift`: a shelf of
 * poster cards, one per movie or show, with the most recently added first.
 * A card opens the title's offline page, which plays the files and manages
 * them. Storage and the Wi-Fi rule live in Settings, so the shelf holds
 * nothing but the titles.
 */
@Composable
fun DownloadsScreen() {
  val inspection = LocalInspectionMode.current
  val manager = rememberDownloadManager()
  val container = if (inspection) null else LocalAppContainer.current
  val service = container?.appModel?.service?.collectAsStateWithLifecycle()?.value
  val records = manager.collectVisibleRecords(service?.downloadAccount)
  val router = LocalAppRouter.current
  val haptics = LocalHaptics.current
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var showsSignIn by remember { mutableStateOf(false) }
  var errorMessage by remember { mutableStateOf<String?>(null) }
  var removal by remember { mutableStateOf<DownloadTitle?>(null) }

  // swift flushes offline progress when the app becomes active; the tab is where it is read.
  LaunchedEffect(service, manager) { if (manager != null) DownloadProgressSync.shared.flush(service, manager) }
  LaunchedEffect(service) { if (service != null) showsSignIn = false }
  DownloadFinishHaptic(records)

  DownloadsContent(
    titles = remember(records) { DownloadTitle.titles(records) },
    signedIn = service != null || inspection,
    artwork = { id, kind -> manager?.artworkURL(id, kind) },
    canResume = { manager?.canResume(it) ?: false },
    onOpen = { title ->
      haptics.play(HapticFeedback.selection)
      router.open(app.navigator.core.Route.DownloadedTitle(title.id), zoomSourceID = "download-${title.id}")
    },
    onPlay = { record ->
      val reason = DownloadPlayback.unavailableMessage(record, manager)
      if (reason != null || manager == null) {
        errorMessage = context.getString(reason ?: R.string.downloads_sample_no_file)
      } else {
        haptics.play(HapticFeedback.impact)
        router.open(DownloadPlayback.route(record, manager))
      }
    },
    onPause = { title ->
      haptics.play(HapticFeedback.selection)
      title.pending.filter { DownloadRingAction.of(it, manager?.canResume(it.id) ?: false) == DownloadRingAction.pause }
        .forEach { manager?.pause(it.id) }
    },
    onResume = { title ->
      haptics.play(HapticFeedback.selection)
      val stopped = title.pending.filter { DownloadRingAction.of(it, manager?.canResume(it.id) ?: false) == DownloadRingAction.resume }
      scope.launch {
        for (record in stopped) {
          val failure = runCatchingCancellable { manager?.resume(context, record, service) }.exceptionOrNull()
          if (failure != null) {
            errorMessage = downloadErrorMessage(failure, context.resources)
            break
          }
        }
      }
    },
    onRemove = { removal = it },
    onSignIn = {
      haptics.play(HapticFeedback.selection)
      showsSignIn = true
    },
    onBrowse = { router.select(AppTab.home) },
  )

  removal?.let { title ->
    DownloadRemovalDialog(
      title = title,
      onConfirm = {
        removal = null
        title.records.forEach { manager?.remove(it.id) }
        if (manager?.records?.value?.any { record -> title.records.any { it.id == record.id } } == true) {
          errorMessage = context.getString(R.string.downloads_remove_failed)
        }
      },
      onDismiss = { removal = null },
    )
  }
  errorMessage?.let { message -> DownloadErrorDialog(message) { errorMessage = null } }
  if (!inspection) SignInSheet(visible = showsSignIn && service == null, onDismiss = { showsSignIn = false })
}

/** The shelf from plain values, so previews draw it without a manager. */
@Composable
internal fun DownloadsContent(
  titles: List<DownloadTitle>,
  signedIn: Boolean,
  artwork: (String, DownloadArtwork) -> String?,
  canResume: (String) -> Boolean,
  onOpen: (DownloadTitle) -> Unit,
  onPlay: (DownloadRecord) -> Unit,
  onPause: (DownloadTitle) -> Unit,
  onResume: (DownloadTitle) -> Unit,
  onRemove: (DownloadTitle) -> Unit,
  onSignIn: () -> Unit,
  onBrowse: () -> Unit,
) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  val clearance = LocalTabBarClearance.current
  val fontScale = LocalDensity.current.fontScale
  // the shelf runs under a pinned bar and blurs there as it scrolls, as library's bar does and the ios bar's
  // scroll edge does. before, the title scrolled away with the posters and only the clock had a blur.
  val headerBlur = rememberBlurTarget()
  val density = LocalDensity.current
  val gridState = rememberLazyGridState()
  // the bar's measured height; the first frame uses its size at the default text size, so the shelf starts in place.
  var barHeight by remember { mutableStateOf(statusBarTop + TabRootHeader.top + ControlMetrics.minHeight) }
  val scrolled = remember(gridState) {
    { if (gridState.firstVisibleItemIndex > 0) 1f else (gridState.firstVisibleItemScrollOffset / with(density) { Spacing.l.toPx() }).coerceIn(0f, 1f) }
  }
  val collapsed by remember(gridState) { derivedStateOf { gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0 } }
  BoxWithConstraints(
    Modifier
      .fillMaxSize()
      .background(palette.background)
      .testTag("downloads-screen"),
  ) {
    val layout = ShelfLayout(maxWidth, textScale = if (fontScale >= 1.3f) 1.5f else 1f)
    LazyVerticalGrid(
      columns = GridCells.Fixed(layout.columns),
      state = gridState,
      modifier = Modifier.fillMaxSize().blurTarget(headerBlur),
      // the bar's height plus the gap the title row used to leave above the first posters.
      contentPadding = PaddingValues(start = layout.gutter, end = layout.gutter, top = barHeight + Spacing.xxl, bottom = clearance + Spacing.xxl),
      horizontalArrangement = Arrangement.spacedBy(layout.gap),
      verticalArrangement = Arrangement.spacedBy(Spacing.xxl),
    ) {
      if (titles.isEmpty()) {
        item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
          DownloadsEmpty(signedIn, onSignIn, onBrowse, Modifier.padding(top = Spacing.huge * 2))
        }
      }
      items(titles, key = { it.id }, contentType = { "title-card" }) { title ->
        DownloadShelfCard(
          title = title,
          width = layout.cardWidth,
          artwork = artwork,
          canResume = canResume,
          onOpen = { onOpen(title) },
          onPlay = onPlay,
          onPause = { onPause(title) },
          onResume = { onResume(title) },
          onRemove = { onRemove(title) },
          // the card fades out and the shelf closes the gap in one move, not a jump cut.
          modifier = Modifier.animateItem(
            fadeInSpec = tween(200),
            placementSpec = if (reduceMotion) null else Motion.removal(),
            fadeOutSpec = tween(200),
          ),
        )
      }
    }
    // the hard edge, as on library: an even blur with 16dp of room under the pill and a hairline at its foot.
    HeaderSurface(
      modifier = Modifier.fillMaxWidth().height(barHeight + Spacing.l),
      progress = scrolled,
      fade = Spacing.l,
      target = headerBlur,
      edge = HeaderEdge.hard,
    )
    // the account button ends the title row on this root screen only, never on a pushed page.
    Row(
      Modifier
        // measured outside the paddings, so the height takes in the status bar.
        .onSizeChanged { size ->
          val height = with(density) { size.height.toDp() }
          if (height > 0.dp && height != barHeight) barHeight = height
        }
        .fillMaxWidth()
        .statusBarsPadding()
        .padding(start = layout.gutter, end = layout.gutter - Spacing.xs, top = TabRootHeader.top)
        // the bar draws over the shelf, so talkback is told to read it first.
        .semantics {
          isTraversalGroup = true
          traversalIndex = -1f
        },
      horizontalArrangement = Arrangement.SpaceBetween,
      // the pill keeps the row's top line at any text size, so it sits where home and library put it.
      verticalAlignment = Alignment.Top,
    ) {
      TabRootTitle(stringResource(R.string.downloads_title), collapsed, Modifier.weight(1f, fill = false))
      AccountPill()
    }
  }
}

/** The empty shelf: what Downloads is for, and the one step that fills it. */
@Composable
private fun DownloadsEmpty(signedIn: Boolean, onSignIn: () -> Unit, onBrowse: () -> Unit, modifier: Modifier = Modifier) {
  val palette = NavigatorTheme.palette
  Column(
    modifier.fillMaxWidth(),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(Spacing.s),
  ) {
    LucideIcon(Lucide.download, size = 40.dp, strokeWidth = 1.75f, tint = palette.mutedForeground)
    Spacer(Modifier.height(Spacing.xs))
    Text(
      stringResource(R.string.downloads_empty_title),
      modifier = Modifier.semantics { heading() },
      style = TypeRole.headline.style,
      color = palette.foreground,
      textAlign = TextAlign.Center,
    )
    Text(
      stringResource(if (signedIn) R.string.downloads_empty_signed_in else R.string.downloads_empty_signed_out),
      modifier = Modifier.widthIn(max = 320.dp),
      style = TypeRole.body.style,
      color = palette.mutedForeground,
      textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(Spacing.s))
    PillButton(
      onClick = if (signedIn) onBrowse else onSignIn,
      kind = PillKind.secondary,
      modifier = Modifier.testTag("downloads-empty-action"),
    ) {
      Text(stringResource(if (signedIn) R.string.downloads_browse_home else R.string.downloads_sign_in), maxLines = 1)
    }
  }
}

/**
 * The poster grid: the Search grid's columns, so a card is the size it is
 * everywhere else. Three columns on a phone.
 */
internal class ShelfLayout(val width: Dp, val textScale: Float) {
  private val grid = PosterGridMath(width, textScale)
  val gutter: Dp get() = grid.gutter
  val gap: Dp get() = grid.gap
  val columns: Int get() = grid.columns
  val cardWidth: Dp get() = grid.cardWidth
}

/**
 * The words for removing a title's files, shared by the shelf and the
 * offline title page (`DownloadRemoval`). Nothing saved yet means removing
 * cancels the transfer.
 */
object DownloadRemoval {
  fun cancels(title: DownloadTitle): Boolean = title.ready.isEmpty()

  fun title(title: DownloadTitle): DownloadText = when {
    cancels(title) -> DownloadText.Res(if (title.records.size == 1) R.string.downloads_cancel_title_one else R.string.downloads_cancel_title_many)
    else -> DownloadText.Res(R.string.downloads_remove_title, listOf(title.name))
  }

  fun action(title: DownloadTitle): DownloadText {
    val count = title.records.size
    if (cancels(title)) {
      return if (count == 1) DownloadText.Res(R.string.downloads_cancel_download) else DownloadText.Res(R.string.downloads_cancel_count, listOf(DownloadDisplay.episodes(count)))
    }
    return if (title.isSeries) DownloadText.Res(R.string.downloads_remove_count, listOf(DownloadDisplay.episodes(count))) else DownloadText.Res(R.string.downloads_remove_download)
  }

  fun keep(title: DownloadTitle): DownloadText = when {
    cancels(title) -> DownloadText.Res(R.string.downloads_keep_downloading)
    title.records.size == 1 -> DownloadText.Res(R.string.downloads_keep_download)
    else -> DownloadText.Res(R.string.downloads_keep_downloads)
  }

  fun message(title: DownloadTitle): DownloadText {
    val count = title.records.size
    if (cancels(title)) {
      return if (count == 1) {
        DownloadText.Res(R.string.downloads_cancel_message_one, listOf(title.lead.item.name))
      } else {
        DownloadText.Res(R.string.downloads_cancel_message_many, listOf(DownloadDisplay.episodes(count), title.name))
      }
    }
    return if (title.isSeries) DownloadText.Res(R.string.downloads_remove_message_many, listOf(DownloadDisplay.episodes(count))) else DownloadText.Res(R.string.downloads_remove_message_one)
  }

  /** One file: "Remove download?" or "Cancel download?" and its words. */
  fun single(record: DownloadRecord): SingleRemoval = SingleRemoval(record)
}

/** The removal words for one file, from an episode card or the Download pill. */
data class SingleRemoval(val record: DownloadRecord) {
  private val ready get() = record.state == app.navigator.core.DownloadState.ready
  val title: DownloadText get() = DownloadText.Res(if (ready) R.string.downloads_remove_one_title else R.string.downloads_cancel_title_one)
  val action: DownloadText get() = DownloadText.Res(if (ready) R.string.downloads_remove_download else R.string.downloads_cancel_download)
  val keep: DownloadText get() = DownloadText.Res(if (ready) R.string.downloads_keep_download else R.string.downloads_keep_downloading)
  val message: DownloadText
    get() = DownloadText.Res(if (ready) R.string.downloads_remove_one_message else R.string.downloads_cancel_message_one, listOf(record.item.name))
  val cancels: Boolean get() = !ready
}

/** The confirmation before a title's files go. The destructive action is red and on the confirm side. */
@Composable
internal fun DownloadRemovalDialog(title: DownloadTitle, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  ConfirmDialog(
    title = DownloadRemoval.title(title).resolve(),
    message = DownloadRemoval.message(title).resolve(),
    confirm = DownloadRemoval.action(title).resolve(),
    dismiss = DownloadRemoval.keep(title).resolve(),
    onConfirm = onConfirm,
    onDismiss = onDismiss,
  )
}

@Composable
internal fun ConfirmDialog(title: String, message: String, confirm: String, dismiss: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  val haptics = LocalHaptics.current
  AlertDialog(
    onDismissRequest = onDismiss,
    confirmButton = {
      // every confirm here deletes or cancels files, so it plays the removal.
      TextButton(
        onClick = {
          haptics.play(HapticFeedback.remove)
          onConfirm()
        },
        modifier = Modifier.testTag("download-removal-confirm"),
      ) {
        Text(confirm, color = NavigatorTheme.palette.destructive)
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
    title = { Text(title) },
    text = { Text(message) },
  )
}

@Composable
internal fun DownloadErrorDialog(message: String, onDismiss: () -> Unit) {
  val haptics = LocalHaptics.current
  // once as the alert appears, for every download action that failed.
  LaunchedEffect(message) { haptics.play(HapticFeedback.failure) }
  AlertDialog(
    onDismissRequest = onDismiss,
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.downloads_ok)) } },
    title = { Text(stringResource(R.string.downloads_title)) },
    text = { Text(message) },
  )
}

/**
 * The words for a failed download action. Only `:core` download errors
 * carry person-facing text, as `localizedDescription` does in Swift; any
 * other failure is a network or server problem.
 */
fun downloadErrorMessage(error: Throwable, resources: Resources): String = when (error) {
  is DownloadError, is DownloadResolutionError, is DownloadResumeError, is JellyfinService.ServiceError -> error.message
  else -> null
} ?: resources.getString(R.string.downloads_error_generic)

@Preview(widthDp = 390, heightDp = 760)
@Composable
private fun DownloadsScreenPreview() {
  NavigatorTheme(darkTheme = false) {
    DownloadsContent(
      titles = DownloadSamples.titles(),
      signedIn = true,
      artwork = { _, _ -> null },
      canResume = { true },
      onOpen = {}, onPlay = {}, onPause = {}, onResume = {}, onRemove = {}, onSignIn = {}, onBrowse = {},
    )
  }
}

@Preview(widthDp = 390, heightDp = 760)
@Composable
private fun DownloadsEmptyPreview() {
  NavigatorTheme(darkTheme = true) {
    DownloadsContent(
      titles = emptyList(),
      signedIn = false,
      artwork = { _, _ -> null },
      canResume = { true },
      onOpen = {}, onPlay = {}, onPause = {}, onResume = {}, onRemove = {}, onSignIn = {}, onBrowse = {},
    )
  }
}
