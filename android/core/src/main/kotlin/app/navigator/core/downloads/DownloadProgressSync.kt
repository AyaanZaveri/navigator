package app.navigator.core

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.userDataApi
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto

/**
 * Reconcile a local play with the live item. A more recent playback on
 * another device wins. Apply absolute fields, not a synthetic playback
 * session or play-count increment.
 */
public suspend fun JellyfinService.syncDownloadProgress(record: DownloadRecord) {
  if (record.account != downloadAccount) throw DownloadResolutionError.WrongAccount
  val playedAt = record.lastPlayedAt ?: return

  val itemID = record.item.id.jellyfinUUID()
  val userID = session.userID.jellyfinUUID()
  val item = client.libraryApi.getItem(itemID, userID).content
  // the kotlin sdk decodes server dates into the device's zone as a LocalDateTime.
  val remote = item.userData?.lastPlayedDate?.jellyfinInstant()
  // either way the title page's saved details now hold an old position.
  if (remote != null && remote.isAfter(playedAt)) return titleItems.clear()
  currentCoroutineContext().ensureActive()

  val update = UpdateUserItemDataDto(
    // An unfinished rewatch must not mark a previously played title
    // unplayed. Only a completed viewing sets the played flag.
    played = if (record.isPlayed) true else null,
    lastPlayedDate = LocalDateTime.ofInstant(playedAt, ZoneId.systemDefault()),
    playbackPositionTicks = if (record.isPlayed) 0L else PlaybackTicks.ticks(record.positionSeconds),
  )
  client.userDataApi.updateItemUserData(itemID, userID, update)
  titleItems.clear()
}

/**
 * Flush pending progress when the app is active, and after a downloaded file
 * closes. Failed uploads stay in the download manifest for a later attempt.
 */
public class DownloadProgressSync(
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
  public companion object {
    public val shared: DownloadProgressSync = DownloadProgressSync()
  }

  // swift confines this class to the main actor; one lock guards the same state here.
  private val lock = Any()
  private var account: DownloadAccount? = null
  private var task: Job? = null
  private var generation = Any()
  private var anotherPass = false

  public fun flush(service: JellyfinService?, manager: DownloadManager) {
    synchronized(lock) { flushLocked(service, manager) }
  }

  private fun flushLocked(service: JellyfinService?, manager: DownloadManager) {
    if (service == null) {
      stop()
      return
    }
    val account = service.downloadAccount
    if (this.account != account) {
      stop()
      this.account = account
    }
    if (task != null) {
      anotherPass = true
      return
    }

    if (manager.pendingProgressRecords.isEmpty()) return
    val generation = generation
    fun isCurrent(): Boolean = synchronized(lock) { this.generation === generation }
    task = scope.launch {
      do {
        synchronized(lock) { anotherPass = false }
        for (record in manager.pendingProgressRecords) {
          val playedAt = record.lastPlayedAt
          if (!isActive || !isCurrent() || record.account != account || playedAt == null) break
          try {
            service.syncDownloadProgress(record)
            if (!isActive || !isCurrent()) break
            manager.markProgressSynced(id = record.id, playedAt = playedAt)
          } catch (cancel: CancellationException) {
            throw cancel
          } catch (error: Exception) {
            // No network, invalid session or a server error.
            // Keep every unacknowledged record for the next flush.
            synchronized(lock) { anotherPass = false }
            break
          }
        }
      } while (synchronized(lock) { anotherPass } && isActive && isCurrent())
      synchronized(lock) { if (this@DownloadProgressSync.generation === generation) task = null }
    }
  }

  public fun stop() {
    synchronized(lock) {
      generation = Any()
      task?.cancel()
      task = null
      account = null
      anotherPass = false
    }
  }
}
