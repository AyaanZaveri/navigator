package app.navigator.ui.live

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.navigator.R
import app.navigator.core.LiveProgram
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.delay

/** How the app writes program times: in the phone's language, on its 12 or 24 hour clock. */
@Stable
class LiveTime(private val context: Context, private val locale: Locale) {
  private val zone = ZoneId.systemDefault()
  private val clock = DateTimeFormatter.ofPattern(
    DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "Hm" else "hm"),
    locale,
  )

  fun clock(time: Instant): String = clock.format(time.atZone(zone))

  /** "9:00 PM", with "Tomorrow" before it after midnight. */
  fun start(program: LiveProgram): String = start(program.start)

  fun start(time: Instant): String = if (date(time) == LocalDate.now(zone)) clock(time) else "${day(time)} ${clock(time)}"

  /** Such as "8:00 – 9:30 PM". */
  // past midnight the system's own form has both dates, and the day is already beside it.
  fun range(program: LiveProgram): String = if (isSameDay(program.start, program.end)) {
    DateUtils.formatDateRange(context, program.start.toEpochMilli(), program.end.toEpochMilli(), DateUtils.FORMAT_SHOW_TIME)
  } else {
    "${clock(program.start)} – ${clock(program.end)}"
  }

  fun isSameDay(first: Instant, second: Instant): Boolean = date(first) == date(second)

  /** "Today", "Tomorrow" or the weekday. */
  fun day(time: Instant): String = day(date(time))

  fun day(date: LocalDate): String {
    val today = LocalDate.now(zone)
    return when (date) {
      today -> context.getString(R.string.live_today)
      today.plusDays(1) -> context.getString(R.string.live_tomorrow)
      else -> date.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
    }
  }

  private fun date(time: Instant): LocalDate = time.atZone(zone).toLocalDate()
}

/** The start of this minute, so a row counts down with the clock on the screen. It stands still while the app is in the background. */
@Composable
internal fun rememberMinute(): Instant {
  var minute by remember { mutableStateOf(Instant.now().truncatedTo(ChronoUnit.MINUTES)) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        minute = Instant.now().truncatedTo(ChronoUnit.MINUTES)
        delay(60_000 - System.currentTimeMillis() % 60_000)
      }
    }
  }
  return minute
}

@Composable
fun rememberLiveTime(): LiveTime {
  val context = LocalContext.current
  // a new language or clock setting comes with a new configuration.
  val configuration = LocalConfiguration.current
  return remember(context, configuration) { LiveTime(context, configuration.locales[0]) }
}
