package app.navigator.platform.downloads

import android.content.Context
import app.navigator.core.AppModel
import app.navigator.core.DownloadManager
import app.navigator.core.DownloadProgressSync
import app.navigator.core.DownloadRecord
import app.navigator.core.DownloadState
import app.navigator.core.DownloadTransportConfiguration
import app.navigator.core.JellyfinService
import app.navigator.core.OkHttpDownloadTransport
import app.navigator.core.downloadAccount
import app.navigator.core.downloadRequest
import app.navigator.core.runCatchingCancellable
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Fills the `DownloadManager.shared` seam and drives it, as
 * `NavigatorApp` and the background URLSession do in Swift.
 *
 * - [install] makes the manager under `noBackupFilesDir` (downloads are
 *   large and belong to this device, so they never go to a backup), with
 *   the OkHttp transport inside a [ConnectivityGatedTransport] that keeps
 *   transfers on Wi-Fi.
 * - [start] follows the session: it activates the signed-in account, sends
 *   progress watched offline to the server, resumes files an earlier
 *   launch left unfinished, and starts [DownloadService] whenever a file
 *   has live work.
 *
 * Why a foreground service and not WorkManager: DownloadManager already
 * owns the queue, retries, resume data and the per-file state, and its
 * transport streams in-process. WorkManager would add a second scheduler
 * over it, and a long transfer needs a `dataSync` foreground service under
 * WorkManager too. A plain service that only keeps the process alive while
 * the manager has live work is the smaller seam.
 */
object DownloadDriver {
  private const val PREFERENCES = "navigator.downloads"
  private const val SYSTEM_PAUSED = "systemPaused"

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private var gatedTransport: ConnectivityGatedTransport? = null
  private var networkGate: NetworkGate? = null

  // one automatic try per file until the network or account changes.
  private val attempted = mutableSetOf<String>()

  /** Makes the app's manager and assigns `DownloadManager.shared`. Call once, at launch. */
  fun install(context: Context, http: OkHttpClient): DownloadManager {
    val app = context.applicationContext
    val directory = File(app.noBackupFilesDir, "Downloads")
    val configuration = DownloadTransportConfiguration.background(DownloadManager.sessionIdentifier)
    val gate = AndroidNetworkGate(app)
    val transport = ConnectivityGatedTransport(
      inner = OkHttpDownloadTransport(
        session = http,
        // partial files sit beside the library, so publishing one is a rename on the same volume.
        workDirectory = File(directory, "partial"),
        configuration = configuration,
      ),
      gate = gate,
    )
    gatedTransport = transport
    networkGate = gate
    val manager = DownloadManager(directory = directory, transport = transport, http = http)
    DownloadManager.shared = manager
    return manager
  }

  /** Follows the session and the library for the life of the process. */
  fun start(context: Context, appModel: AppModel) {
    val app = context.applicationContext
    val manager = DownloadManager.shared
    scope.launch {
      appModel.service.collect { service ->
        // swift activates and flushes on restore and on every account change.
        manager.activate(service?.downloadAccount)
        DownloadProgressSync.shared.flush(service, manager)
        synchronized(attempted) { attempted.clear() }
      }
    }
    scope.launch {
      combine(appModel.service, manager.records) { service, records -> service to records }
        .collect { (service, records) -> resumeInterrupted(app, manager, service, records) }
    }
    val gate = networkGate
    if (gate != null) {
      scope.launch {
        gate.network
          .map { DownloadNetworkPolicy.allows(it, manager.configurationForGate()) }
          .distinctUntilChanged()
          .collect { allowed ->
            if (!allowed) return@collect
            // a file whose fresh request failed offline gets another try once wi-fi is back.
            synchronized(attempted) { attempted.clear() }
            resumeInterrupted(app, manager, appModel.service.value, manager.records.value)
          }
      }
    }
    scope.launch {
      manager.records
        .combine(appModel.service) { records, _ -> DownloadWork.live(records, manager::canResume).isNotEmpty() }
        .distinctUntilChanged()
        .collect { live -> if (live && !DownloadService.isRunning) DownloadService.start(app) }
    }
  }

  /** Starts the service for work the person just asked for, from the screen that asked. */
  fun ensureRunning(context: Context) {
    if (!DownloadService.isRunning) DownloadService.start(context.applicationContext)
  }

  /** Files the system paused at the foreground service time limit, to resume at the next launch. */
  fun rememberSystemPaused(context: Context, ids: List<String>) {
    if (ids.isEmpty()) return
    val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    val saved = preferences.getStringSet(SYSTEM_PAUSED, emptySet()).orEmpty()
    preferences.edit().putStringSet(SYSTEM_PAUSED, saved + ids).apply()
  }

  private fun systemPaused(context: Context): Set<String> =
    context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getStringSet(SYSTEM_PAUSED, emptySet()).orEmpty()

  private fun forgetSystemPaused(context: Context, ids: Set<String>) {
    if (ids.isEmpty()) return
    val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    val saved = preferences.getStringSet(SYSTEM_PAUSED, emptySet()).orEmpty()
    preferences.edit().putStringSet(SYSTEM_PAUSED, saved - ids).apply()
  }

  private fun resumeInterrupted(context: Context, manager: DownloadManager, service: JellyfinService?, records: List<DownloadRecord>) {
    service ?: return
    if (manager.isPreviewing.value || gatedTransport?.isAllowed == false) return
    val paused = systemPaused(context)
    val candidates = synchronized(attempted) {
      DownloadAutoResume.candidates(records, service.downloadAccount, manager::canResume, attempted, paused)
        .also { list -> attempted += list.map { it.id } }
    }
    // a file you resumed by hand needs no reminder; it would otherwise come back after a later pause.
    forgetSystemPaused(context, records.filter { it.id in paused && it.state != DownloadState.paused }.map { it.id }.toSet())
    if (candidates.isEmpty()) return
    scope.launch {
      for (record in candidates) {
        runCatchingCancellable {
          // a fresh, authorized request: the old one may hold an expired token or signed link.
          val request = service.downloadRequest(record)
          manager.resume(record.id, request)
        }
      }
      forgetSystemPaused(context, candidates.map { it.id }.toSet())
    }
  }

  private fun DownloadManager.configurationForGate(): DownloadTransportConfiguration =
    gatedTransport?.configuration ?: DownloadTransportConfiguration.background(DownloadManager.sessionIdentifier)
}
