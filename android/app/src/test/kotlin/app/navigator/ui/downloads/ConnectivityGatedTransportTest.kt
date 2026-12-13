package app.navigator.ui.downloads

import app.navigator.core.DownloadResponse
import app.navigator.core.DownloadTask
import app.navigator.core.DownloadTaskState
import app.navigator.core.DownloadTransport
import app.navigator.core.DownloadTransportConfiguration
import app.navigator.core.DownloadTransportDelegate
import app.navigator.core.DownloadTransportError
import app.navigator.platform.downloads.ConnectivityGatedTransport
import app.navigator.platform.downloads.FixedNetworkGate
import app.navigator.platform.downloads.NetworkSnapshot
import java.io.File
import org.junit.jupiter.api.AfterEach
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.Request
import org.junit.jupiter.api.Test

class ConnectivityGatedTransportTest {
  // unconfined runs the gate's collector and posted delegate calls at once, on the test thread.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val request = Request.Builder().url("https://jellyfin.invalid/Items/1/Download").build()
  private val cellular = NetworkSnapshot(connected = true, cellular = true, metered = true)

  @AfterEach
  fun tearDown() {
    scope.cancel()
  }

  private fun make(network: NetworkSnapshot = NetworkSnapshot.wifi): Triple<ConnectivityGatedTransport, FakeTransport, FixedNetworkGate> {
    val inner = FakeTransport(DownloadTransportConfiguration.background("downloads"))
    val gate = FixedNetworkGate(network)
    val transport = ConnectivityGatedTransport(inner, gate, scope)
    return Triple(transport, inner, gate)
  }

  @Test
  fun onWiFiTheTaskStartsAtOnce() {
    val (transport, inner, _) = make()
    val events = RecordingDelegate().also { transport.delegate = it }
    val task = transport.downloadTask(request)
    task.resume()
    assertEquals(1, inner.tasks.size)
    assertTrue(inner.tasks[0].resumed)
    assertEquals(DownloadTaskState.running, task.state)
    assertEquals(emptyList(), events.waiting)
  }

  @Test
  fun onMobileDataTheTaskWaitsUntilWiFiReturns() {
    val (transport, inner, gate) = make(cellular)
    val events = RecordingDelegate().also { transport.delegate = it }
    val task = transport.downloadTask(request)
    task.resume()
    assertEquals(listOf<DownloadTask>(task), events.waiting)
    assertTrue(!inner.tasks[0].resumed)

    gate.set(NetworkSnapshot.wifi)
    assertTrue(inner.tasks[0].resumed)
  }

  @Test
  fun losingWiFiParksTheTransferAndContinuesFromItsData() {
    val (transport, inner, gate) = make()
    val events = RecordingDelegate().also { transport.delegate = it }
    val task = transport.downloadTask(request)
    task.resume()
    val first = inner.tasks[0]
    first.write(400)

    gate.set(cellular)
    assertTrue(first.cancelledWithData)
    assertEquals(listOf<DownloadTask>(task), events.waiting)
    // the parked task's own cancellation is not the manager's business.
    first.finishCancel(resumeData = byteArrayOf(1, 2, 3))
    assertEquals(emptyList(), events.completed)
    assertEquals(400, task.countOfBytesReceived)

    gate.set(NetworkSnapshot.wifi)
    assertEquals(2, inner.tasks.size)
    val second = inner.tasks[1]
    assertContentEquals(byteArrayOf(1, 2, 3), second.resumeData)
    assertTrue(second.resumed)

    second.finish()
    assertEquals(1, events.completed.size)
    assertSame(task, events.completed[0].first)
    assertNull(events.completed[0].second)
    assertEquals(DownloadTaskState.completed, task.state)
  }

  @Test
  fun aServerThatCannotResumeStartsOverFromTheRequest() {
    val (transport, inner, gate) = make()
    transport.delegate = RecordingDelegate()
    transport.downloadTask(request).resume()
    gate.set(NetworkSnapshot.offline)
    inner.tasks[0].finishCancel(resumeData = null)
    gate.set(NetworkSnapshot.wifi)
    assertEquals(request, inner.tasks[1].originalRequest)
    assertNull(inner.tasks[1].resumeData)
  }

  @Test
  fun cancellingWhileParkedHandsBackTheParkedData() {
    val (transport, inner, gate) = make()
    val events = RecordingDelegate().also { transport.delegate = it }
    val task = transport.downloadTask(request)
    task.resume()
    gate.set(cellular)
    inner.tasks[0].finishCancel(resumeData = byteArrayOf(9))

    var handed: ByteArray? = null
    task.cancel { handed = it }
    assertContentEquals(byteArrayOf(9), handed)
    val error = assertIs<DownloadTransportError>(events.completed.single().second)
    assertEquals(DownloadTransportError.Code.cancelled, error.code)
    assertContentEquals(byteArrayOf(9), error.resumeData)
  }

  @Test
  fun aCancelDuringParkingWaitsForTheInnerTask() {
    val (transport, inner, gate) = make()
    val events = RecordingDelegate().also { transport.delegate = it }
    val task = transport.downloadTask(request)
    task.resume()
    gate.set(cellular)
    task.cancel()
    assertEquals(emptyList(), events.completed)
    inner.tasks[0].finishCancel(resumeData = byteArrayOf(5))
    // the data's inner task deletes the partial file as it is cancelled, then reports once.
    val cleanup = inner.tasks[1]
    assertTrue(cleanup.cancelled)
    cleanup.finishCancel(resumeData = null)
    assertEquals(1, events.completed.size)
    assertSame(task, events.completed[0].first)
  }

  @Test
  fun aBodyThatArrivedBeforeTheParkingWins() {
    val (transport, inner, gate) = make()
    val events = RecordingDelegate().also { transport.delegate = it }
    val task = transport.downloadTask(request)
    task.resume()
    gate.set(cellular)
    val first = inner.tasks[0]
    first.finishBody()
    first.finish()
    assertEquals(listOf<DownloadTask>(task), events.finished)
    assertEquals(1, events.completed.size)
    assertNull(events.completed[0].second)
  }

  // MARK: fakes

  private class FakeTransport(override val configuration: DownloadTransportConfiguration) : DownloadTransport {
    override var delegate: DownloadTransportDelegate? = null
    val tasks = mutableListOf<FakeTask>()

    override fun downloadTask(request: Request): DownloadTask = FakeTask(this, tasks.size + 1, request, null).also { tasks += it }

    override fun downloadTask(resumeData: ByteArray): DownloadTask = FakeTask(this, tasks.size + 1, null, resumeData).also { tasks += it }

    override fun getAllTasks(completionHandler: (List<DownloadTask>) -> Unit) = completionHandler(tasks)
  }

  private class FakeTask(
    private val transport: FakeTransport,
    override val taskIdentifier: Int,
    override val originalRequest: Request?,
    val resumeData: ByteArray?,
  ) : DownloadTask {
    override var taskDescription: String? = null
    override val response: DownloadResponse? = null
    override var countOfBytesReceived: Long = 0
    override var countOfBytesClientExpectsToReceive: Long = -1
    override var state: DownloadTaskState = DownloadTaskState.suspended
    var resumed = false
    var cancelled = false
    var cancelledWithData = false
    private var dataHandler: ((ByteArray?) -> Unit)? = null

    override fun resume() {
      resumed = true
      state = DownloadTaskState.running
    }

    override fun cancel() {
      cancelled = true
      state = DownloadTaskState.canceling
    }

    // the handler runs later, as OkHttp's does, from finishCancel.
    override fun cancel(byProducingResumeData: (ByteArray?) -> Unit) {
      cancelledWithData = true
      dataHandler = byProducingResumeData
      state = DownloadTaskState.canceling
    }

    fun write(total: Long) {
      countOfBytesReceived = total
      transport.delegate?.didWriteData(this, total, total, 1_000)
    }

    fun finishCancel(resumeData: ByteArray?) {
      dataHandler?.invoke(resumeData)
      state = DownloadTaskState.completed
      transport.delegate?.didCompleteWithError(this, DownloadTransportError(DownloadTransportError.Code.cancelled, resumeData = resumeData))
    }

    fun finishBody() {
      transport.delegate?.didFinishDownloadingTo(this, File("body"))
    }

    fun finish() {
      state = DownloadTaskState.completed
      transport.delegate?.didCompleteWithError(this, null)
    }
  }

  private class RecordingDelegate : DownloadTransportDelegate {
    val waiting = mutableListOf<DownloadTask>()
    val finished = mutableListOf<DownloadTask>()
    val completed = mutableListOf<Pair<DownloadTask, Throwable?>>()

    override fun didWriteData(task: DownloadTask, bytesWritten: Long, totalBytesWritten: Long, totalBytesExpectedToWrite: Long) = Unit

    override fun taskIsWaitingForConnectivity(task: DownloadTask) {
      waiting += task
    }

    override fun didFinishDownloadingTo(task: DownloadTask, location: File) {
      finished += task
    }

    override fun didCompleteWithError(task: DownloadTask, error: Throwable?) {
      completed += task to error
    }

    override fun didFinishEventsForBackgroundSession() = Unit

    override fun willPerformHTTPRedirection(task: DownloadTask, response: DownloadResponse, newRequest: Request): Request? = newRequest
  }
}
