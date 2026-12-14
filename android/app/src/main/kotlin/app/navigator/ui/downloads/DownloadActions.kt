package app.navigator.ui.downloads

import android.content.Context
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.R
import app.navigator.core.DownloadAccount
import app.navigator.core.DownloadArtwork
import app.navigator.core.DownloadManager
import app.navigator.core.DownloadRecord
import app.navigator.core.DownloadState
import app.navigator.core.HapticFeedback
import app.navigator.core.JellyfinService
import app.navigator.core.MediaItem
import app.navigator.core.MetadataClient
import app.navigator.core.PlayerArtwork
import app.navigator.core.Route
import app.navigator.core.downloadPlan
import app.navigator.core.downloadRequest
import app.navigator.platform.LocalHaptics
import app.navigator.platform.downloads.DownloadDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/** The app's manager, or null in previews, where no process installed it. */
fun downloadManagerOrNull(): DownloadManager? = runCatching { DownloadManager.shared }.getOrNull()

/** The app's manager for composables: null in previews. */
@Composable
fun rememberDownloadManager(): DownloadManager? {
  val inspection = LocalInspectionMode.current
  return remember(inspection) { if (inspection) null else downloadManagerOrNull() }
}

/**
 * The records [account] can see, as Swift's `records(for:)`: another
 * account's files stay on the device but out of sight, and nothing shows
 * while signed out unless the preview library is on.
 */
@Composable
fun DownloadManager?.collectVisibleRecords(account: DownloadAccount?): List<DownloadRecord> {
  this ?: return emptyList()
  val all by records.collectAsStateWithLifecycle()
  val previewing by isPreviewing.collectAsStateWithLifecycle()
  return remember(all, previewing, account) { DownloadRecords.visible(all, account, previewing) }
}

/** The records the signed-in account can see, or every sample while the preview library is on. */
fun DownloadManager.records(account: DownloadAccount?): List<DownloadRecord> = DownloadRecords.visible(records.value, account, isPreviewing.value)

object DownloadRecords {
  fun visible(records: List<DownloadRecord>, account: DownloadAccount?, previewing: Boolean): List<DownloadRecord> {
    if (previewing) return records
    account ?: return emptyList()
    return records.filter { it.account == account }
  }

  /**
   * The record a title's controls show. When several versions of one
   * title are saved, the one that needs attention wins: an active
   * transfer, then a paused or failed one, then a ready file.
   */
  fun forItem(records: List<DownloadRecord>, itemID: String): DownloadRecord? =
    records.filter { it.item.id == itemID }.minByOrNull { it.state.displayOrder }
}

/** Swift's `DownloadResumeError.signedOut`. */
class DownloadResumeError : Exception("Sign in to Jellyfin to resume this download.")

/**
 * Resolves the authorized file and adds it to the queue. A null source
 * takes the server's default version. Starts the foreground service too,
 * from the screen that asked, where Android allows it.
 */
suspend fun DownloadManager.start(
  context: Context,
  item: MediaItem,
  sourceID: String?,
  service: JellyfinService,
  metadata: MetadataClient? = null,
) {
  val plan = service.downloadPlan(item, sourceID, metadata = metadata)
  // enqueue writes the manifest and prepares a folder before it returns.
  withContext(Dispatchers.IO) { enqueue(plan) }
  DownloadDriver.ensureRunning(context)
}

/** Resumes or retries with a freshly signed request. A sample in the preview library needs no server. */
suspend fun DownloadManager.resume(context: Context, record: DownloadRecord, service: JellyfinService?) {
  if (isPreviewing.value) return resume(record.id, Request.Builder().url(record.account.server).build())
  service ?: throw DownloadResumeError()
  val request = service.downloadRequest(record)
  withContext(Dispatchers.IO) { resume(record.id, request) }
  DownloadDriver.ensureRunning(context)
}

/** Why a file cannot play, or null when it can (`DownloadPlayback`). */
object DownloadPlayback {
  fun unavailableMessage(record: DownloadRecord, manager: DownloadManager?): Int? {
    if (manager == null || manager.isPreviewing.value) return R.string.downloads_sample_no_file
    if (manager.localURL(record.id) != null) return null
    return R.string.downloads_file_missing
  }

  /**
   * The player route for a verified local file, with the saved backdrop
   * and logo the title page shows. The player finds the file again in
   * `DownloadManager.shared` by the item and version
   * (`localPlaybackSession`), so playback needs no server.
   */
  fun route(record: DownloadRecord, manager: DownloadManager): Route.Player {
    val backdrop = manager.artworkURL(record.id, DownloadArtwork.backdrop)
      ?: manager.artworkURL(record.id, DownloadArtwork.still)
      ?: manager.artworkURL(record.id)
    val logo = manager.artworkURL(record.id, DownloadArtwork.logo)
    return Route.Player(record.item, mediaSourceID = record.mediaSourceID, artwork = backdrop?.let { PlayerArtwork(backdrop = it, logo = logo) })
  }

  /** The record for a player route, when the route plays a ready download. */
  fun record(route: Route.Player, manager: DownloadManager): DownloadRecord? =
    manager.records.value.firstOrNull {
      it.item.id == route.item.id && it.mediaSourceID == route.mediaSourceID && it.state == DownloadState.ready && manager.localURL(it.id) != null
    }
}

/**
 * Plays one success haptic, and tells TalkBack, when a download finishes
 * while the app is open, and one failure haptic when a file fails. Rings on screen show the visual side. It reads
 * only the set of unfinished files, so progress does not recompose it.
 */
@Composable
fun DownloadFinishHaptic(records: List<DownloadRecord>) {
  val haptics = LocalHaptics.current
  val view: View = LocalView.current
  val resources = LocalContext.current.resources
  val pending = records.filter { it.state != DownloadState.ready }.map { it.id }.toSet()
  var previous by remember { mutableStateOf(pending) }
  val failed = records.filter { it.state == DownloadState.failed }.map { it.id }.toSet()
  var previousFailed by remember { mutableStateOf(failed) }
  LaunchedEffect(failed) {
    // a file that just stopped with an error; ones that had already failed stay quiet.
    val newlyFailed = failed - previousFailed
    previousFailed = failed
    if (newlyFailed.isNotEmpty()) haptics.play(HapticFeedback.failure)
  }
  LaunchedEffect(pending) {
    val finished = previous - pending
    previous = pending
    val ready = records.filter { it.id in finished && it.state == DownloadState.ready }
    val first = ready.firstOrNull() ?: return@LaunchedEffect
    haptics.play(HapticFeedback.success)
    val message = if (ready.size == 1) {
      resources.getString(R.string.downloads_finished_one, first.item.name)
    } else {
      resources.getQuantityString(R.plurals.downloads_finished_many, ready.size, ready.size)
    }
    @Suppress("DEPRECATION")
    view.announceForAccessibility(message)
  }
}
