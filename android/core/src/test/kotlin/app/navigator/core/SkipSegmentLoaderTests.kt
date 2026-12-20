package app.navigator.core

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

private class CallLog {
  private val calls = CopyOnWriteArrayList<SkipSegment.Source>()

  fun record(source: SkipSegment.Source) {
    calls += source
  }

  val all: List<SkipSegment.Source> get() = calls.toList()
}

private class FakeProvider(
  override val source: SkipSegment.Source,
  val delay: Duration = Duration.ZERO,
  val blocking: Boolean = false,
  val segments: List<SkipSegment> = emptyList(),
  val fails: Boolean = false,
  val log: CallLog,
) : SkipTimingLookup {
  override suspend fun segments(query: SkipTimingQuery): List<SkipSegment> {
    log.record(source)
    if (blocking) {
      // Ignores cancellation, like a provider stuck in a slow parser.
      // suspendCoroutine cannot be cancelled, and a real thread resumes it after 1.5 s.
      suspendCoroutine { continuation ->
        Thread {
          Thread.sleep(1500)
          continuation.resume(Unit)
        }.apply { isDaemon = true }.start()
      }
    } else if (delay > Duration.ZERO) {
      delay(delay)
    }
    if (fails) throw SocketTimeoutException("timed out")
    return segments
  }
}

class SkipSegmentLoaderTests {
  private val duration = 1342.1
  private val query = SkipTimingQuery(
    kind = SkipTimingQuery.Kind.episode, imdbID = "tt1442437", season = 8, episode = 16, durationSeconds = 1342.1,
  )
  private val online = PlaybackPreferenceValues(onlineSkipTimingsEnabled = true)

  private suspend fun collect(stream: Flow<List<SkipSegment>>): List<List<SkipSegment>> = stream.toList()

  @Test
  fun `jellyfin covering every wanted kind skips online lookups`() = runTest {
    val log = CallLog()
    val server = listOf(
      SkipSegment(kind = SkipSegment.Kind.intro, start = 30.0, end = 90.0, source = SkipSegment.Source.jellyfin),
      SkipSegment(kind = SkipSegment.Kind.recap, start = 0.0, end = 20.0, source = SkipSegment.Source.jellyfin),
      SkipSegment(kind = SkipSegment.Kind.credits, start = 1263.0, end = 1342.1, source = SkipSegment.Source.jellyfin),
    )
    val values = collect(
      SkipSegmentLoader.segments(
        durationSeconds = duration, preferences = online,
        providers = listOf(FakeProvider(source = SkipSegment.Source.skipDB, log = log)),
        jellyfin = { server }, query = { log.record(SkipSegment.Source.jellyfin); query },
      ),
    )
    assertEquals(listOf(server.sortedBy { it.start }), values)
    assertTrue(log.all.isEmpty(), "Neither the query nor a provider runs")
  }

  @Test
  fun `online timings fill missing intros by default`() = runTest {
    val log = CallLog()
    val intro = SkipSegment(kind = SkipSegment.Kind.intro, start = 65.7, end = 78.0, source = SkipSegment.Source.skipDB)
    val values = collect(
      SkipSegmentLoader.segments(
        durationSeconds = duration, preferences = PlaybackPreferenceValues(),
        providers = listOf(FakeProvider(source = SkipSegment.Source.skipDB, segments = listOf(intro), log = log)),
        jellyfin = { emptyList() }, query = { query },
      ),
    )
    assertEquals(listOf(intro), values.lastOrNull())
    assertEquals(listOf(SkipSegment.Source.skipDB), log.all)
  }

  @Test
  fun `disabling online timings keeps jellyfin segments`() = runTest {
    val log = CallLog()
    val recap = SkipSegment(kind = SkipSegment.Kind.recap, start = 0.0, end = 20.0, source = SkipSegment.Source.jellyfin)
    val values = collect(
      SkipSegmentLoader.segments(
        durationSeconds = duration, preferences = PlaybackPreferenceValues(onlineSkipTimingsEnabled = false),
        providers = listOf(FakeProvider(source = SkipSegment.Source.skipDB, log = log)),
        jellyfin = { listOf(recap) }, query = { log.record(SkipSegment.Source.jellyfin); query },
      ),
    )
    assertEquals(listOf(listOf(recap)), values)
    assertTrue(log.all.isEmpty(), "Neither the query nor a provider runs")
  }

  @Test
  fun `remerges as each provider answers`() = runTest {
    val log = CallLog()
    val server = listOf(SkipSegment(kind = SkipSegment.Kind.intro, start = 30.0, end = 90.0, source = SkipSegment.Source.jellyfin))
    val providers: List<SkipTimingLookup> = listOf(
      FakeProvider(
        source = SkipSegment.Source.skipDB, delay = 150.milliseconds,
        segments = listOf(
          SkipSegment(kind = SkipSegment.Kind.intro, start = 65.7, end = 78.0, source = SkipSegment.Source.skipDB),
          SkipSegment(kind = SkipSegment.Kind.credits, start = 1263.0, end = 1342.1, source = SkipSegment.Source.skipDB, confidence = 0.9),
        ),
        log = log,
      ),
      FakeProvider(
        source = SkipSegment.Source.theIntroDB,
        segments = listOf(
          SkipSegment(
            kind = SkipSegment.Kind.credits, start = 1270.0, end = Double.POSITIVE_INFINITY,
            source = SkipSegment.Source.theIntroDB, trust = SkipSegment.Trust.verified,
          ),
        ),
        log = log,
      ),
      FakeProvider(source = SkipSegment.Source.introDB, fails = true, log = log),
    )
    val values = collect(
      SkipSegmentLoader.segments(
        durationSeconds = duration, preferences = online, providers = providers,
        jellyfin = { server }, query = { query },
      ),
    )
    assertEquals(server, values.firstOrNull(), "Jellyfin answers first")
    assertEquals(3, values.size)
    assertEquals(SkipSegment.Source.theIntroDB, values[1].lastOrNull()?.source, "A fast provider does not wait for a slow one")
    assertEquals(
      listOf(SkipSegment.Source.jellyfin, SkipSegment.Source.skipDB),
      values.lastOrNull()?.map { it.source },
      "Late SkipDB replaces lower sources; Jellyfin keeps the intro",
    )
    assertEquals(setOf(SkipSegment.Source.skipDB, SkipSegment.Source.theIntroDB, SkipSegment.Source.introDB), log.all.toSet())
  }

  @Test
  fun `follows the viewers provider order`() = runTest {
    val log = CallLog()
    val skipDB = SkipSegment(kind = SkipSegment.Kind.intro, start = 65.7, end = 78.0, source = SkipSegment.Source.skipDB)
    val introDB = SkipSegment(kind = SkipSegment.Kind.intro, start = 66.0, end = 79.0, source = SkipSegment.Source.introDB)
    val values = collect(
      SkipSegmentLoader.segments(
        durationSeconds = duration,
        preferences = PlaybackPreferenceValues(
          onlineSourceOrder = listOf(SkipSegment.Source.introDB, SkipSegment.Source.skipDB, SkipSegment.Source.theIntroDB),
        ),
        providers = listOf(
          FakeProvider(source = SkipSegment.Source.skipDB, segments = listOf(skipDB), log = log),
          FakeProvider(source = SkipSegment.Source.introDB, segments = listOf(introDB), log = log),
        ),
        jellyfin = { emptyList() }, query = { query },
      ),
    )
    assertEquals(listOf(introDB), values.lastOrNull())
  }

  @Test
  fun `respects provider switches and skips jellyfin without segments`() = runTest {
    val log = CallLog()
    val preferences = online.copy(enabledOnlineSources = setOf(SkipSegment.Source.introDB))
    val values = collect(
      SkipSegmentLoader.segments(
        durationSeconds = duration, preferences = preferences,
        providers = listOf(
          FakeProvider(source = SkipSegment.Source.skipDB, log = log),
          FakeProvider(
            source = SkipSegment.Source.introDB,
            segments = listOf(
              SkipSegment(
                kind = SkipSegment.Kind.intro, start = 74.0, end = 87.0, source = SkipSegment.Source.introDB,
                trust = SkipSegment.Trust.verified,
              ),
            ),
            log = log,
          ),
        ),
        jellyfin = null, query = { query },
      ),
    )
    assertEquals(listOf(SkipSegment.Source.introDB), log.all)
    assertEquals(listOf(SkipSegment.Source.introDB), values.lastOrNull()?.map { it.source })
  }

  @Test
  fun `caps each provider at the timeout`() = runTest {
    val log = CallLog()
    // wall clock, like ContinuousClock: the blocking provider sleeps 1.5 s on a real thread.
    val started = TimeSource.Monotonic.markNow()
    val values = collect(
      SkipSegmentLoader.segments(
        durationSeconds = duration, preferences = online,
        providers = listOf(
          FakeProvider(
            source = SkipSegment.Source.skipDB, blocking = true,
            segments = listOf(SkipSegment(kind = SkipSegment.Kind.intro, start = 65.7, end = 78.0, source = SkipSegment.Source.skipDB)),
            log = log,
          ),
        ),
        timeout = 100.milliseconds,
        jellyfin = { throw IOException("not connected to the internet") }, query = { query },
      ),
    )
    assertTrue(started.elapsedNow() < 1.seconds)
    assertEquals(listOf(emptyList<SkipSegment>()), values, "A failed Jellyfin request and a timed out provider count as no answer")
  }

  @Test
  fun `no query means no lookups`() = runTest {
    val log = CallLog()
    val values = collect(
      SkipSegmentLoader.segments(
        durationSeconds = duration, preferences = online,
        providers = listOf(FakeProvider(source = SkipSegment.Source.skipDB, log = log)),
        jellyfin = { emptyList() }, query = { null },
      ),
    )
    assertEquals(listOf(emptyList<SkipSegment>()), values)
    assertTrue(log.all.isEmpty())
  }
}
