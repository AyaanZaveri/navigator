package app.navigator.platform.downloads

import app.navigator.core.DownloadAccount
import app.navigator.core.DownloadRecord
import app.navigator.core.DownloadState
import kotlin.math.max
import kotlin.math.min

// pure rules the driver and the foreground service share, kept apart from android types
// so the jvm tests can check them.

/**
 * Which records have live work. A transfer, a queued file and a file
 * waiting with a task (for the network, or a retry) are live. A file left
 * waiting by an interrupted launch has no task: [canResume] is true for
 * it, and it needs a fresh request before it can move again.
 */
object DownloadWork {
  fun isLive(record: DownloadRecord, canResume: (String) -> Boolean): Boolean = when (record.state) {
    DownloadState.transferring, DownloadState.queued -> true
    DownloadState.waiting -> !canResume(record.id)
    DownloadState.paused, DownloadState.failed, DownloadState.ready -> false
  }

  fun live(records: List<DownloadRecord>, canResume: (String) -> Boolean): List<DownloadRecord> =
    records.filter { isLive(it, canResume) }
}

/**
 * The downloads that start again on their own: files a closed app or a
 * killed process left waiting, and files the system paused when the
 * foreground service ran out of time ([systemPaused]). A file you paused
 * stays paused. Each file gets one try per network or account change
 * ([attempted]), so a server that is down is not asked in a loop.
 */
object DownloadAutoResume {
  fun candidates(
    records: List<DownloadRecord>,
    account: DownloadAccount?,
    canResume: (String) -> Boolean,
    attempted: Set<String>,
    systemPaused: Set<String>,
  ): List<DownloadRecord> {
    account ?: return emptyList()
    return records.filter { record ->
      record.account == account && record.id !in attempted && canResume(record.id) &&
        (record.state == DownloadState.waiting || (record.state == DownloadState.paused && record.id in systemPaused))
    }.sortedBy { it.createdAt }
  }
}

/**
 * What the ongoing notification says, from the live records alone.
 * [percent] is null while no file has a known length.
 */
data class DownloadNotificationContent(
  val count: Int,
  /** The one file's record, when there is one. */
  val single: DownloadRecord?,
  val status: Status,
  val percent: Int?,
  val receivedBytes: Long,
  val expectedBytes: Long,
) {
  enum class Status { transferring, queued, waitingForNetwork }

  companion object {
    /** Null when nothing is live, which ends the service. */
    fun of(records: List<DownloadRecord>, canResume: (String) -> Boolean): DownloadNotificationContent? {
      val live = DownloadWork.live(records, canResume)
      if (live.isEmpty()) return null
      val status = when {
        live.any { it.state == DownloadState.transferring } -> Status.transferring
        live.any { it.state == DownloadState.waiting } -> Status.waitingForNetwork
        else -> Status.queued
      }
      val expected = live.sumOf { max(0L, it.expectedBytes ?: 0L) }
      val received = live.sumOf { record -> min(max(0L, record.receivedBytes), record.expectedBytes ?: record.receivedBytes) }
      // held at 99 until the file is ready, like the rings in the app.
      val percent = if (expected > 0) min(99, (received * 100 / expected).toInt()) else null
      return DownloadNotificationContent(
        count = live.size,
        single = live.singleOrNull(),
        status = status,
        percent = percent,
        receivedBytes = received,
        expectedBytes = expected,
      )
    }
  }
}
