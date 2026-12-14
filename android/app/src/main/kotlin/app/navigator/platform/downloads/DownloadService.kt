package app.navigator.platform.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.navigator.R
import app.navigator.core.DownloadManager
import app.navigator.core.DownloadRecord
import app.navigator.core.MediaKind
import app.navigator.core.TitleFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// parity: downloads.background
/**
 * Keeps the process in the foreground while downloads move, the part iOS
 * gives a background URLSession for free. The bytes still travel through
 * `DownloadManager.shared` and its in-process transport; this service only
 * keeps that process alive and shows the ongoing notification with
 * progress, Pause and Cancel.
 *
 * It is a `dataSync` foreground service, the type Android 14 and later
 * require for user-started transfers. It ends itself when no file has live
 * work. When Android 15's daily `dataSync` limit runs out, it pauses the
 * transfers, remembers them, and the driver resumes them at the next launch.
 *
 * Not sticky: a restarted process has no transfers to keep alive, and the
 * driver resumes interrupted files when the app opens.
 */
class DownloadService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var started = false

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    isRunning = true
    createChannel(this)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    // the system wants startForeground within seconds of every start, even for an action.
    if (!promote()) return START_NOT_STICKY
    val manager = manager() ?: return stop()
    when (intent?.action) {
      ACTION_PAUSE -> live(manager).forEach { manager.pause(it.id) }
      ACTION_CANCEL -> live(manager).forEach { manager.remove(it.id) }
    }
    if (!started) {
      started = true
      scope.launch {
        manager.records.collect { records ->
          val content = DownloadNotificationContent.of(records, manager::canResume)
          if (content == null) {
            stop()
          } else {
            notificationManager()?.notify(NOTIFICATION_ID, notification(this@DownloadService, content))
            // the notification shade throttles fast updates; one a second reads as smooth.
            delay(1_000)
          }
        }
      }
    }
    return START_NOT_STICKY
  }

  /** Android 15 and later: the daily `dataSync` time is used up. */
  override fun onTimeout(startId: Int, fgsType: Int) {
    val manager = manager()
    if (manager != null) {
      val paused = live(manager)
      paused.forEach { manager.pause(it.id) }
      DownloadDriver.rememberSystemPaused(this, paused.map { it.id })
    }
    stop()
  }

  override fun onDestroy() {
    isRunning = false
    scope.cancel()
    super.onDestroy()
  }

  private fun promote(): Boolean {
    val manager = manager()
    val content = manager?.let { DownloadNotificationContent.of(it.records.value, it::canResume) }
      ?: DownloadNotificationContent(0, null, DownloadNotificationContent.Status.queued, null, 0, 0)
    return try {
      ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(this, content), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
      true
    } catch (_: RuntimeException) {
      // started from the background where android 12+ forbids it; transfers go on in-process.
      stopSelf()
      false
    }
  }

  private fun stop(): Int {
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    stopSelf()
    return START_NOT_STICKY
  }

  private fun live(manager: DownloadManager): List<DownloadRecord> =
    DownloadWork.live(manager.records.value, manager::canResume)

  private fun notificationManager(): NotificationManager? = getSystemService(NotificationManager::class.java)

  companion object {
    const val CHANNEL_ID = "downloads"
    const val NOTIFICATION_ID = 4101
    const val ACTION_PAUSE = "app.navigator.downloads.PAUSE"
    const val ACTION_CANCEL = "app.navigator.downloads.CANCEL"

    /** True between create and destroy. The driver reads it before starting another. */
    @Volatile
    var isRunning: Boolean = false
      private set

    /** Starts the service. Returns false when Android does not allow it now. */
    fun start(context: Context): Boolean = try {
      ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
      true
    } catch (_: RuntimeException) {
      // ForegroundServiceStartNotAllowedException: the app is in the background.
      false
    }

    private fun manager(): DownloadManager? = runCatching { DownloadManager.shared }.getOrNull()

    private fun createChannel(context: Context) {
      val channel = NotificationChannel(
        CHANNEL_ID,
        context.getString(R.string.downloads_notification_channel),
        // low: progress updates make no sound and do not peek over the app.
        NotificationManager.IMPORTANCE_LOW,
      ).apply { description = context.getString(R.string.downloads_notification_channel_description) }
      context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    internal fun notification(context: Context, content: DownloadNotificationContent): Notification {
      val title = content.single?.let { title(context, it) }
        ?: context.resources.getQuantityString(R.plurals.downloads_notification_items, content.count, content.count)
      val text = when (content.status) {
        DownloadNotificationContent.Status.waitingForNetwork -> context.getString(R.string.downloads_notification_waiting)
        DownloadNotificationContent.Status.queued -> context.getString(R.string.downloads_phase_queued)
        DownloadNotificationContent.Status.transferring -> content.percent?.let {
          context.getString(
            R.string.downloads_notification_progress,
            it,
            Formatter.formatShortFileSize(context, content.receivedBytes),
            Formatter.formatShortFileSize(context, content.expectedBytes),
          )
        } ?: context.getString(R.string.downloads_phase_transferring)
      }
      val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
        PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      }
      val transferring = content.status == DownloadNotificationContent.Status.transferring
      return NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(if (transferring) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_download_done)
        .setContentTitle(title)
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setProgress(100, content.percent ?: 0, transferring && content.percent == null)
        .setContentIntent(open)
        .addAction(0, context.getString(R.string.downloads_action_pause), action(context, ACTION_PAUSE, 1))
        .addAction(0, context.getString(R.string.downloads_action_cancel), action(context, ACTION_CANCEL, 2))
        .build()
    }

    private fun title(context: Context, record: DownloadRecord): String {
      val item = record.item
      val season = item.seasonNumber
      val episode = item.episodeNumber
      if (item.kind == MediaKind.episode && season != null && episode != null) {
        return context.getString(R.string.downloads_notification_episode, item.seriesName ?: item.name, TitleFormat.episodeCode(season, episode))
      }
      return item.name
    }

    private fun action(context: Context, action: String, code: Int): PendingIntent {
      val intent = Intent(context, DownloadService::class.java).setAction(action)
      // a service intent, so pause and cancel work without opening the app.
      return PendingIntent.getForegroundService(context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
  }
}
