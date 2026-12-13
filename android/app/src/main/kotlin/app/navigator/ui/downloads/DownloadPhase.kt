package app.navigator.ui.downloads

import android.content.Context
import android.content.res.Resources
import android.text.format.Formatter
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalContext
import app.navigator.R
import app.navigator.core.DownloadRecord
import app.navigator.core.DownloadState
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Where one title's download stands, ported from `DownloadPhase` in
 * `DownloadRing.swift`. The ring, button labels and TalkBack all read
 * this, so every surface names a state the same way.
 */
sealed interface DownloadPhase {
  /** Not saved: the ring shows an arrow. */
  data object None : DownloadPhase

  /** Between the tap and the first byte, while the app checks permission and resolves the file. */
  data object Preparing : DownloadPhase

  data object Queued : DownloadPhase

  data object Waiting : DownloadPhase

  /** The fraction is null while the server has not reported a length. */
  data class Transferring(val progress: Double?) : DownloadPhase

  data class Paused(val progress: Double?) : DownloadPhase

  data object Failed : DownloadPhase

  data object Ready : DownloadPhase

  /** The filled part of the ring. Null means the wait has no known length, so the ring spins. */
  val fraction: Double?
    get() = when (this) {
      None, Failed -> 0.0
      Preparing, Queued, Waiting -> null
      is Transferring -> progress
      is Paused -> progress ?: 0.0
      Ready -> 1.0
    }

  /**
   * Whole percent, rounded down and held at 99 until the file is ready,
   * so the ring never reads 100 before the check appears.
   */
  val percent: Int?
    get() {
      val value = when (this) {
        is Transferring -> progress
        is Paused -> progress
        else -> null
      } ?: return null
      return min(99, floor(value * 100).toInt())
    }

  /** The short status, in sentence case. */
  @get:StringRes
  val label: Int
    get() = when (this) {
      None -> R.string.downloads_phase_none
      Preparing -> R.string.downloads_phase_preparing
      Queued -> R.string.downloads_phase_queued
      Waiting -> R.string.downloads_phase_waiting
      is Transferring -> R.string.downloads_phase_transferring
      is Paused -> R.string.downloads_phase_paused
      Failed -> R.string.downloads_phase_failed
      Ready -> R.string.downloads_phase_ready
    }

  /** A wait whose length is unknown. The ring spins until there is real progress. */
  val shimmers: Boolean
    get() = this == Preparing || this == Queued || this == Waiting || (this is Transferring && progress == null)

  val isActive: Boolean
    get() = this == Preparing || this == Queued || this == Waiting || this is Transferring

  companion object {
    fun of(record: DownloadRecord?, preparing: Boolean = false): DownloadPhase {
      record ?: return if (preparing) Preparing else None
      val fraction = DownloadDisplay.fraction(record)
      return when (record.state) {
        DownloadState.queued -> Queued
        DownloadState.waiting -> Waiting
        DownloadState.transferring -> Transferring(fraction)
        DownloadState.paused -> Paused(fraction)
        DownloadState.failed -> Failed
        DownloadState.ready -> Ready
      }
    }
  }
}

/** The status TalkBack reads, with the percent when there is one. */
fun DownloadPhase.spokenValue(resources: Resources): String {
  val label = resources.getString(label)
  return percent?.let { resources.getString(R.string.downloads_phase_spoken_percent, label, it) } ?: label
}

@Composable
@ReadOnlyComposable
fun DownloadPhase.spokenValue(): String = spokenValue(LocalContext.current.resources)

/** What tapping a ring does for a record in its current state (`DownloadRingAction`). */
enum class DownloadRingAction {
  pause,
  resume,
  play,
  ;

  @StringRes
  fun title(record: DownloadRecord): Int = when (this) {
    pause -> R.string.downloads_pause_download
    resume -> if (record.state == DownloadState.failed) R.string.downloads_retry_download else R.string.downloads_resume_download
    play -> if (record.isPlayed || record.positionSeconds == 0.0) R.string.downloads_play_offline else R.string.downloads_resume_offline
  }

  companion object {
    fun of(record: DownloadRecord, canResume: Boolean): DownloadRingAction = when (record.state) {
      DownloadState.ready -> play
      DownloadState.transferring, DownloadState.queued -> pause
      DownloadState.waiting -> if (canResume) resume else pause
      DownloadState.paused, DownloadState.failed -> resume
    }
  }
}

/** Sort order for the record a title shows: the one that needs attention first. */
val DownloadState.displayOrder: Int
  get() = when (this) {
    DownloadState.transferring -> 0
    DownloadState.queued -> 1
    DownloadState.waiting -> 2
    DownloadState.paused -> 3
    DownloadState.failed -> 4
    DownloadState.ready -> 5
  }

/**
 * A string resource and its arguments, resolved where the text is shown.
 * Arguments can be other [DownloadText]s, so "Cancel 3 episodes" keeps the
 * plural rules of "3 episodes".
 */
sealed interface DownloadText {
  data class Res(@StringRes val id: Int, val args: List<Any> = emptyList()) : DownloadText

  data class Plural(@PluralsRes val id: Int, val count: Int) : DownloadText

  fun resolve(resources: Resources): String = when (this) {
    is Res -> resources.getString(id, *args.map { if (it is DownloadText) it.resolve(resources) else it }.toTypedArray())
    is Plural -> resources.getQuantityString(id, count, count)
  }
}

@Composable
@ReadOnlyComposable
fun DownloadText.resolve(): String = resolve(LocalContext.current.resources)

/** Numbers and sizes for download labels (`DownloadDisplay`). */
object DownloadDisplay {
  fun fraction(record: DownloadRecord): Double? {
    val expected = record.expectedBytes ?: return null
    if (expected <= 0) return null
    return min(1.0, max(0.0, record.receivedBytes.toDouble() / expected.toDouble()))
  }

  /** "1 episode" or "3 episodes". */
  fun episodes(count: Int): DownloadText = DownloadText.Plural(R.plurals.downloads_episodes, count)

  /** "88 MB", in the file units the system uses. */
  fun bytes(context: Context, value: Long): String = Formatter.formatShortFileSize(context, max(0L, value))

  /** "88 MB of 210 MB", or the received amount alone. */
  fun amount(context: Context, record: DownloadRecord): String {
    val received = bytes(context, record.receivedBytes)
    val expected = record.expectedBytes?.takeIf { it > 0 } ?: return received
    return context.getString(R.string.downloads_amount, received, bytes(context, expected))
  }

  /** "25.6 MB/s" while bytes arrive, otherwise null. */
  fun speed(context: Context, record: DownloadRecord?): String? {
    val speed = speedBytes(record) ?: return null
    return context.getString(R.string.downloads_speed, bytes(context, speed))
  }

  /** The speed in bytes per second while bytes arrive, otherwise null. */
  fun speedBytes(record: DownloadRecord?): Long? {
    if (record == null || record.state != DownloadState.transferring) return null
    val speed = record.bytesPerSecond
    if (!speed.isFinite() || speed <= 0 || speed >= Long.MAX_VALUE.toDouble()) return null
    return speed.toLong()
  }

  /** The bytes saved, without overflowing. */
  fun receivedBytes(records: List<DownloadRecord>): Long = records.fold(0L) { total, record ->
    val sum = total + max(0L, record.receivedBytes)
    if (sum < total) Long.MAX_VALUE else sum
  }
}
