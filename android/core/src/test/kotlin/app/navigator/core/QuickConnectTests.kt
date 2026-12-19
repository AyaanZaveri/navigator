package app.navigator.core

import java.io.FileNotFoundException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class QuickConnectCodeTests {
  @Test
  fun `normalized code keeps six digits`() {
    assertEquals("123456", QuickConnect.normalizedCode(" 123 456 "))
    assertEquals("123456", QuickConnect.normalizedCode("12-34-56-78"))
    assertEquals("", QuickConnect.normalizedCode("abc"))
    // Full-width and other non-ASCII digits drop out.
    assertEquals("3", QuickConnect.normalizedCode("１２3"))
  }

  @Test
  fun `complete only with six digits`() {
    assertTrue(QuickConnect.isComplete("123456"))
    assertTrue(QuickConnect.isComplete("123 456"))
    assertFalse(QuickConnect.isComplete("12345"))
  }

  @Test
  fun `spoken code spaces each digit`() {
    assertEquals("0 4 2 1 9 5", QuickConnect.spokenCode("042195"))
  }

  @Test
  fun `state follows the authenticated flag`() {
    assertEquals(QuickConnectState.approved, QuickConnectState(authenticated = true))
    assertEquals(QuickConnectState.waiting, QuickConnectState(authenticated = false))
    assertEquals(QuickConnectState.waiting, QuickConnectState(authenticated = null))
  }
}

class QuickConnectErrorTests {
  @Test
  fun `status maps per step`() {
    assertEquals(QuickConnectError.Disabled, QuickConnectError.forStatus(401, QuickConnectError.Step.initiate))
    assertEquals(QuickConnectError.Expired, QuickConnectError.forStatus(404, QuickConnectError.Step.poll))
    assertEquals(QuickConnectError.Disabled, QuickConnectError.forStatus(401, QuickConnectError.Step.poll))
    assertEquals(QuickConnectError.Expired, QuickConnectError.forStatus(400, QuickConnectError.Step.authenticate))
    assertEquals(QuickConnectError.Expired, QuickConnectError.forStatus(404, QuickConnectError.Step.authenticate))
    assertEquals(QuickConnectError.UnknownCode, QuickConnectError.forStatus(404, QuickConnectError.Step.authorize))
    assertEquals(QuickConnectError.Disabled, QuickConnectError.forStatus(401, QuickConnectError.Step.authorize))
    assertEquals(QuickConnectError.NotAllowed, QuickConnectError.forStatus(403, QuickConnectError.Step.authorize))
    assertEquals(QuickConnectError.Unreachable, QuickConnectError.forStatus(503, QuickConnectError.Step.poll))
    assertEquals(QuickConnectError.Rejected, QuickConnectError.forStatus(418, QuickConnectError.Step.initiate))
  }

  @Test
  fun `transport failures are unreachable`() {
    // the jvm stand-ins for URLError(.notConnectedToInternet), URLError(.timedOut) and
    // CocoaError(.fileNoSuchFile).
    assertEquals(QuickConnectError.Unreachable, QuickConnectError.forTransport(UnknownHostException("demo.jellyfin.org")))
    assertEquals(QuickConnectError.Unreachable, QuickConnectError.forTransport(SocketTimeoutException("timeout")))
    assertNull(QuickConnectError.forTransport(FileNotFoundException("missing")))
  }

  @Test
  fun `every error has plain copy`() {
    val all: List<QuickConnectError> = listOf(
      QuickConnectError.Disabled,
      QuickConnectError.Expired,
      QuickConnectError.UnknownCode,
      QuickConnectError.NotAllowed,
      QuickConnectError.IncompleteCode,
      QuickConnectError.Rejected,
      QuickConnectError.Unreachable,
    )
    for (error in all) {
      val text = assertNotNull(error.message)
      assertTrue(text.isNotEmpty())
      assertFalse(text.contains("—"))
      assertTrue(text.endsWith("."))
    }
  }
}

/** Counts calls across the polling closures. */
private class Counter {
  private val mutex = Mutex()
  var value = 0
    private set
  val sleeps = mutableListOf<Duration>()

  suspend fun next(): Int = mutex.withLock {
    value += 1
    value
  }

  suspend fun slept(duration: Duration) {
    mutex.withLock { sleeps.add(duration) }
  }
}

class QuickConnectPollingTests {
  private val polling = QuickConnectPolling(interval = 4.seconds, maxConsecutiveFailures = 3, lifetime = 20.seconds)

  @Test
  fun `standard polls every one and a half seconds for ten minutes`() {
    assertEquals(1500.milliseconds, QuickConnectPolling.standard.interval)
    assertEquals(400, QuickConnectPolling.standard.maxAttempts)
    assertEquals(8, QuickConnectPolling.standard.maxConsecutiveFailures)
  }

  @Test
  fun `returns once approved`() = runTest {
    val counter = Counter()
    polling.waitForApproval(sleep = { counter.slept(it) }) {
      if (counter.next() >= 3) QuickConnectState.approved else QuickConnectState.waiting
    }
    assertEquals(3, counter.value)
    assertEquals(listOf(4.seconds, 4.seconds, 4.seconds), counter.sleeps)
  }

  @Test
  fun `expires when the lifetime runs out`() = runTest {
    val counter = Counter()
    val error = assertFailsWith<QuickConnectError> {
      polling.waitForApproval(sleep = { }) {
        counter.next()
        QuickConnectState.waiting
      }
    }
    assertEquals(QuickConnectError.Expired, error)
    assertEquals(5, counter.value)
  }

  @Test
  fun `retries network failures then gives up`() = runTest {
    val counter = Counter()
    val error = assertFailsWith<QuickConnectError> {
      polling.waitForApproval(sleep = { }) {
        counter.next()
        throw QuickConnectError.Unreachable
      }
    }
    assertEquals(QuickConnectError.Unreachable, error)
    assertEquals(3, counter.value)
  }

  @Test
  fun `a success resets the failure count`() = runTest {
    val counter = Counter()
    // Fails, fails, waits, fails, fails, then approves: never three in a row.
    polling.waitForApproval(sleep = { }) {
      when (counter.next()) {
        1, 2, 4 -> throw QuickConnectError.Unreachable
        3 -> QuickConnectState.waiting
        else -> QuickConnectState.approved
      }
    }
    assertEquals(5, counter.value)
  }

  @Test
  fun `expired code stops at once`() = runTest {
    val counter = Counter()
    val error = assertFailsWith<QuickConnectError> {
      polling.waitForApproval(sleep = { }) {
        counter.next()
        throw QuickConnectError.Expired
      }
    }
    assertEquals(QuickConnectError.Expired, error)
    assertEquals(1, counter.value)
  }

  @Test
  fun `cancellation stops polling`() = runTest {
    val counter = Counter()
    val task = async {
      QuickConnectPolling.standard.waitForApproval {
        counter.next()
        QuickConnectState.waiting
      }
    }
    task.cancel()
    assertFailsWith<CancellationException> { task.await() }
    assertEquals(0, counter.value)
  }
}

/**
 * Runs against Jellyfin's public demo server, which has Quick Connect on.
 * Opt in with `NAVIGATOR_LIVE_DEMO=1`. It only asks for a code
 * and checks that it is waiting; nothing approves it.
 */
class DemoQuickConnectTests {
  private val info = JellyfinService.ClientInfo(name = "Navigator", version = "0.1.0", deviceName = "swift test")

  @Test
  fun `initiate returns a waiting code`() = runBlocking {
    assumeTrue(Live.enabled)
    val server = JellyfinService.resolveServer(address = "demo.jellyfin.org/stable", deviceID = "navigator-swift-test-qc", clientInfo = info)
    if (!JellyfinService.isQuickConnectEnabled(server, deviceID = "navigator-swift-test-qc", clientInfo = info)) {
      println("Quick Connect is off on the demo server; skipping.")
      return@runBlocking
    }
    val code = JellyfinService.initiateQuickConnect(server, deviceID = "navigator-swift-test-qc", clientInfo = info)
    assertTrue(QuickConnect.isComplete(code.code))
    val state = JellyfinService.quickConnectState(code, server, deviceID = "navigator-swift-test-qc", clientInfo = info)
    assertEquals(QuickConnectState.waiting, state)

    val unknown = QuickConnectCode(code = "000000", secret = "not-a-secret")
    val error = assertFailsWith<QuickConnectError> {
      JellyfinService.quickConnectState(unknown, server, deviceID = "navigator-swift-test-qc", clientInfo = info)
    }
    assertEquals(QuickConnectError.Expired, error)
  }
}
