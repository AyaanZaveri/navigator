package app.navigator.platform.downloads

import app.navigator.core.DownloadResponse
import app.navigator.core.DownloadTask
import app.navigator.core.DownloadTaskState
import app.navigator.core.DownloadTransport
import app.navigator.core.DownloadTransportConfiguration
import app.navigator.core.DownloadTransportDelegate
import app.navigator.core.DownloadTransportError
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Request

/**
 * Applies the configuration's network rules around another transport,
 * the part of a background `URLSession` that OkHttp has no switch for.
 *
 * A task resumed while the network is not allowed (mobile data, metered
 * wi-fi, Data Saver, offline) waits and reports
 * `taskIsWaitingForConnectivity`, so its record reads "Waiting for
 * network". When an allowed network goes away mid-transfer, the inner task
 * is cancelled with resume data and the bytes so far stay on disk. When an
 * allowed network returns, a new inner task continues from that data, or
 * starts over when the server cannot resume.
 *
 * DownloadManager sees one task the whole time: the wrapper keeps the task
 * description, identifier and byte count across inner tasks, and only the
 * last inner task's completion reaches it.
 *
 * Delegate calls and resume data handlers run on [scope], never while this
 * transport's lock is held, so the manager's lock and this one never nest
 * in the opposite order.
 */
class ConnectivityGatedTransport(
  private val inner: DownloadTransport,
  private val gate: NetworkGate,
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : DownloadTransport {
  override val configuration: DownloadTransportConfiguration get() = inner.configuration

  @Volatile
  override var delegate: DownloadTransportDelegate? = null

  private val lock = Any()
  private val identifiers = AtomicInteger(0)

  // the tasks that have not completed yet, by wrapper identifier.
  private val live = LinkedHashMap<Int, GatedTask>()

  // which wrapper owns each inner task, by inner identifier.
  private val owners = HashMap<Int, GatedTask>()

  // inner tasks this transport stopped for the network; their cancellation is not the manager's.
  private val parked = HashSet<Int>()
  private var allowed: Boolean = DownloadNetworkPolicy.allows(gate.network.value, inner.configuration)

  init {
    inner.delegate = Relay()
    scope.launch {
      gate.network.collect { snapshot -> networkChanged(DownloadNetworkPolicy.allows(snapshot, configuration)) }
    }
  }

  /** True while the network rules allow transfers. */
  val isAllowed: Boolean get() = synchronized(lock) { allowed }

  override fun downloadTask(request: Request): DownloadTask = register(inner.downloadTask(request))

  override fun downloadTask(resumeData: ByteArray): DownloadTask = register(inner.downloadTask(resumeData))

  override fun getAllTasks(completionHandler: (List<DownloadTask>) -> Unit) {
    val snapshot = synchronized(lock) { live.values.toList() }
    scope.launch { completionHandler(snapshot) }
  }

  private fun register(first: DownloadTask): GatedTask {
    val task = GatedTask(identifiers.incrementAndGet(), first)
    synchronized(lock) {
      live[task.taskIdentifier] = task
      owners[first.taskIdentifier] = task
    }
    return task
  }

  /** Runs [effects] in order on the scope, after the caller released the lock. */
  private fun post(effects: List<() -> Unit>) {
    if (effects.isEmpty()) return
    scope.launch { effects.forEach { it() } }
  }

  private fun networkChanged(nowAllowed: Boolean) {
    val effects = mutableListOf<() -> Unit>()
    synchronized(lock) {
      if (nowAllowed == allowed) return
      allowed = nowAllowed
      for (task in live.values.toList()) {
        if (nowAllowed) task.networkReturnedLocked() else task.networkLostLocked(effects)
      }
    }
    post(effects)
  }

  private enum class Phase { suspended, running, waiting, parking, canceling, completed }

  /** A cancel that arrived while the inner task was parking. */
  private class CancelRequest(val produce: Boolean, val handler: ((ByteArray?) -> Unit)?)

  private inner class GatedTask(
    override val taskIdentifier: Int,
    first: DownloadTask,
  ) : DownloadTask {
    @Volatile
    override var taskDescription: String? = null

    override val originalRequest: Request? = first.originalRequest

    // the running or ready inner task. null while parked.
    private var current: DownloadTask? = first

    // the last inner task, kept for its response and byte count after it stops.
    private var latest: DownloadTask = first
    private var phase = Phase.suspended
    private var parkedData: ByteArray? = null
    private var pendingCancel: CancelRequest? = null

    @Volatile
    private var lastReceived = 0L

    override val response: DownloadResponse? get() = synchronized(lock) { latest.response }

    override val countOfBytesReceived: Long get() = max(lastReceived, synchronized(lock) { latest.countOfBytesReceived })

    @Volatile
    override var countOfBytesClientExpectsToReceive: Long = -1
      set(value) {
        field = value
        synchronized(lock) { current?.countOfBytesClientExpectsToReceive = value }
      }

    override val state: DownloadTaskState
      get() = when (synchronized(lock) { phase }) {
        Phase.suspended -> DownloadTaskState.suspended
        Phase.running, Phase.waiting, Phase.parking -> DownloadTaskState.running
        Phase.canceling -> DownloadTaskState.canceling
        Phase.completed -> DownloadTaskState.completed
      }

    override fun resume() {
      val effects = mutableListOf<() -> Unit>()
      synchronized(lock) {
        if (phase != Phase.suspended) return
        when {
          allowed -> startLocked(effects)
          configuration.waitsForConnectivity -> {
            phase = Phase.waiting
            effects += { delegate?.taskIsWaitingForConnectivity(this) }
          }
          else -> {
            // a session that does not wait fails at once, as URLSession does offline.
            current?.let { stopQuietlyLocked(it) }
            finishLocked()
            effects += { delegate?.didCompleteWithError(this, DownloadTransportError(DownloadTransportError.Code.notConnectedToInternet)) }
          }
        }
      }
      post(effects)
    }

    override fun cancel() {
      request(CancelRequest(produce = false, handler = null))
    }

    override fun cancel(byProducingResumeData: (ByteArray?) -> Unit) {
      request(CancelRequest(produce = true, handler = byProducingResumeData))
    }

    private fun request(cancel: CancelRequest) {
      val effects = mutableListOf<() -> Unit>()
      synchronized(lock) { cancelLocked(cancel, effects) }
      post(effects)
    }

    fun cancelLocked(cancel: CancelRequest, effects: MutableList<() -> Unit>) {
      when (phase) {
        Phase.completed, Phase.canceling -> cancel.handler?.let { handler -> effects += { handler(null) } }
        Phase.parking -> pendingCancel = cancel
        Phase.suspended, Phase.running, Phase.waiting -> {
          val running = current
          when {
            running != null -> {
              phase = Phase.canceling
              // the inner task reports the cancellation, and its resume data, through the relay.
              if (cancel.produce) running.cancel(cancel.handler ?: {}) else running.cancel()
            }
            cancel.produce -> {
              // parked: the resume data is already here.
              val data = parkedData
              parkedData = null
              finishLocked()
              effects += {
                cancel.handler?.invoke(data)
                delegate?.didCompleteWithError(this, DownloadTransportError(DownloadTransportError.Code.cancelled, resumeData = data))
              }
            }
            else -> {
              val data = parkedData
              parkedData = null
              if (data != null) {
                // an inner task made from the data deletes the partial file when it is cancelled.
                phase = Phase.canceling
                adoptLocked(inner.downloadTask(data)).cancel()
              } else {
                finishLocked()
                effects += { delegate?.didCompleteWithError(this, DownloadTransportError(DownloadTransportError.Code.cancelled)) }
              }
            }
          }
        }
      }
    }

    fun networkLostLocked(effects: MutableList<() -> Unit>) {
      if (phase != Phase.running) return
      val running = current ?: return
      phase = Phase.parking
      parked += running.taskIdentifier
      running.cancel { data -> parked(running, data) }
      effects += { delegate?.taskIsWaitingForConnectivity(this) }
    }

    fun networkReturnedLocked() {
      if (phase != Phase.waiting) return
      startLocked(mutableListOf())
    }

    private fun parked(task: DownloadTask, data: ByteArray?) {
      val effects = mutableListOf<() -> Unit>()
      synchronized(lock) {
        if (current === task) current = null
        if (phase != Phase.parking) return
        phase = Phase.waiting
        parkedData = data
        val cancel = pendingCancel
        pendingCancel = null
        when {
          cancel != null -> cancelLocked(cancel, effects)
          allowed -> startLocked(effects)
        }
      }
      post(effects)
    }

    private fun startLocked(effects: MutableList<() -> Unit>) {
      val next = current ?: run {
        val data = parkedData
        parkedData = null
        val request = originalRequest
        when {
          data != null -> adoptLocked(inner.downloadTask(data))
          request != null -> adoptLocked(inner.downloadTask(request))
          else -> {
            finishLocked()
            effects += { delegate?.didCompleteWithError(this, DownloadTransportError(DownloadTransportError.Code.cannotResume)) }
            return
          }
        }
      }
      if (countOfBytesClientExpectsToReceive >= 0) next.countOfBytesClientExpectsToReceive = countOfBytesClientExpectsToReceive
      phase = Phase.running
      next.resume()
    }

    private fun adoptLocked(task: DownloadTask): DownloadTask {
      owners[task.taskIdentifier] = this
      current = task
      latest = task
      return task
    }

    private fun stopQuietlyLocked(task: DownloadTask) {
      parked += task.taskIdentifier
      task.cancel()
      if (current === task) current = null
    }

    private fun finishLocked() {
      phase = Phase.completed
      live.remove(taskIdentifier)
    }

    /** True when [task] is the inner task whose bytes this wrapper reports. */
    fun isCurrentLocked(task: DownloadTask): Boolean = current === task

    fun wroteLocked(total: Long) {
      lastReceived = total
    }

    /**
     * A parked inner task finished its body before the cancel landed. The
     * file is whole, so it wins over the parking: drop any newer inner task.
     */
    fun finishedBodyLocked(task: DownloadTask) {
      parked -= task.taskIdentifier
      val newer = current
      if (newer != null && newer !== task) stopQuietlyLocked(newer)
      current = task
      latest = task
      pendingCancel = null
      if (phase == Phase.parking || phase == Phase.waiting) phase = Phase.running
    }

    fun completedLocked() {
      finishLocked()
    }
  }

  /** Forwards inner events to the manager as events of the wrapper that owns them. */
  private inner class Relay : DownloadTransportDelegate {
    override fun didWriteData(task: DownloadTask, bytesWritten: Long, totalBytesWritten: Long, totalBytesExpectedToWrite: Long) {
      val owner = synchronized(lock) {
        owners[task.taskIdentifier]?.takeIf { it.isCurrentLocked(task) }?.also { it.wroteLocked(totalBytesWritten) }
      } ?: return
      delegate?.didWriteData(owner, bytesWritten, totalBytesWritten, totalBytesExpectedToWrite)
    }

    override fun taskIsWaitingForConnectivity(task: DownloadTask) {
      val owner = synchronized(lock) { owners[task.taskIdentifier] } ?: return
      delegate?.taskIsWaitingForConnectivity(owner)
    }

    override fun didFinishDownloadingTo(task: DownloadTask, location: File) {
      val owner = synchronized(lock) { owners[task.taskIdentifier]?.also { it.finishedBodyLocked(task) } } ?: return
      delegate?.didFinishDownloadingTo(owner, location)
    }

    override fun didCompleteWithError(task: DownloadTask, error: Throwable?) {
      val owner = synchronized(lock) {
        val owner = owners.remove(task.taskIdentifier)
        val ours = parked.remove(task.taskIdentifier)
        if (owner == null || ours) return
        owner.completedLocked()
        owner
      }
      delegate?.didCompleteWithError(owner, error)
    }

    override fun didFinishEventsForBackgroundSession() {
      delegate?.didFinishEventsForBackgroundSession()
    }

    override fun willPerformHTTPRedirection(task: DownloadTask, response: DownloadResponse, newRequest: Request): Request? {
      val owner = synchronized(lock) { owners[task.taskIdentifier] } ?: return null
      val handler = delegate ?: return newRequest
      return handler.willPerformHTTPRedirection(owner, response, newRequest)
    }
  }
}
