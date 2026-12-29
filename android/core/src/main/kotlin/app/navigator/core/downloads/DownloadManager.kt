package app.navigator.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * The app-level owner of a native file transfer session and offline library.
 *
 * The background daemon carries the media bytes. The main actor owns only
 * metadata, scheduling and short file operations. The session delegate uses
 * the main operation queue so transaction and callback order are explicit.
 *
 * On the JVM a [DownloadTransport] plays the part of the background URLSession,
 * and one lock plays the part of the main actor: every public method and every
 * transport callback runs while holding it, so they never interleave.
 *
 * [directory] is the durable storage folder (on Android, a folder under
 * `noBackupFilesDir`). [configuration] matches the Swift `configuration`
 * argument: null means the background defaults. [transport] replaces the
 * default OkHttp transport, for tests and for the Android background driver;
 * it carries its own configuration. [http] is the base client for the
 * default transport and for artwork and subtitle requests.
 */
public class DownloadManager(
  directory: File,
  configuration: DownloadTransportConfiguration? = null,
  transport: DownloadTransport? = null,
  http: OkHttpClient = NavigatorHttp.default,
) {
  public companion object {
    public const val sessionIdentifier: String = "app.navigator.apple.downloads.v1"

    /**
     * The app's manager. Swift builds it from the Application Support folder;
     * a JVM module has no such folder, so the app assigns this at startup.
     */
    public lateinit var shared: DownloadManager

    internal fun credentialDigest(request: Request): String {
      // The opaque resume blob can contain the previous request. A changed
      // server token or signed provider URL invalidates it. Only this hash,
      // not the header or provider URL, enters our durable manifest.
      val header = request.header("Authorization") ?: ""
      val identity = request.url.toString() + "\n" + header
      return identity.sha256Hex()
    }

    private fun retryDelay(header: String?): Double? {
      if (header == null) return null
      header.toDoubleOrNull()?.let { seconds -> if (seconds.isFinite()) return max(0.0, seconds) }
      val date = runCatching { ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()
      return date?.let { max(0.0, secondsBetween(Instant.now(), it)) }
    }

    /**
     * Where a picture's redirect may lead, or null to refuse it. Some servers,
     * such as AIOStreams, keep no images: they answer every image request with
     * a redirect to TMDB, Metahub or another public host. Another host gets a
     * new request with nothing from the first one, so the account's token
     * never leaves its server.
     */
    internal fun artworkRedirect(server: String, request: Request, next: HttpUrl, width: Int): Request? {
      if (DownloadValidation.sameOrigin(server, next.toString())) return request.newBuilder().url(next).build()
      val clean = Request.Builder().url(ArtworkURL.saved(next.toString(), width)).build()
      return clean.takeIf { isAllowedArtworkRequest(server, it) }
    }

    /**
     * [redirect] decides where a redirect may lead. Without it, the answer
     * must come from the origin that was asked.
     */
    private suspend fun sidecarData(
      session: OkHttpClient,
      request: Request,
      limit: Int,
      redirect: ((Request, HttpUrl) -> Request?)? = null,
    ): ByteArray? =
      withContext(Dispatchers.IO) {
        // Stream small metadata responses with a hard upper bound, never
        // hold an unbounded response in memory.
        try {
          val origin = request.url
          var current = request
          var response = session.send(current)
          var hops = 0
          // the sidecar client follows no redirect by itself. like the swift delegate,
          // a subtitle may only redirect within its own server origin.
          while (response.code in downloadRedirectCodes && hops < maximumRedirects) {
            val next = response.header("Location")?.let { current.url.resolve(it) }
            if (next == null) break
            val following = if (redirect != null) {
              redirect(current, next)
            } else {
              current.newBuilder().url(next).build().takeIf { DownloadValidation.sameOrigin(origin, next) }
            }
            if (following == null) break
            response.close()
            current = following
            response = session.send(current)
            hops += 1
          }
          response.use { http ->
            val length = http.body.contentLength()
            val expected = redirect != null || DownloadValidation.sameOrigin(origin, http.request.url)
            if (http.code != 200 || !expected || length > limit) {
              return@withContext null
            }
            val data = ByteArrayOutputStream(min(limit.toLong(), max(0L, length)).toInt())
            val input = http.body.byteStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
              val count = input.read(buffer)
              if (count < 0) break
              if (data.size() + count > limit) return@withContext null
              data.write(buffer, 0, count)
            }
            if (data.size() == 0) null else data.toByteArray()
          }
        } catch (cancel: CancellationException) {
          throw cancel
        } catch (error: Exception) {
          null
        }
      }

    /**
     * Jellyfin artwork carries the account's Authorization header and must stay
     * on the signed-in server. Provider artwork (TMDB, Cinemeta) is fetched over
     * HTTPS without credentials so no account token can ever leave the server.
     */
    internal fun isAllowedArtworkRequest(server: String, request: Request): Boolean {
      if (DownloadValidation.sameOrigin(server, request.url.toString())) return true
      val url = request.url
      return request.header("Authorization") == null &&
        url.scheme.equals("https", ignoreCase = true) &&
        url.host.isNotEmpty() &&
        url.username.isEmpty() &&
        url.password.isEmpty()
    }

    private fun isWebVTT(data: ByteArray): Boolean {
      val signature = "WEBVTT".toByteArray()
      return data.startsWith(signature) ||
        data.startsWith(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + signature)
    }

    private fun isImage(data: ByteArray): Boolean =
      data.startsWith(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())) || // JPEG
        data.startsWith(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) || // PNG
        data.startsWith("GIF8".toByteArray()) ||
        (data.startsWith("RIFF".toByteArray()) && data.startsWith("WEBP".toByteArray(), offset = 8))
  }

  private data class ProgressSample(val date: Instant, val bytes: Long)

  // swift confines this class to the main actor. one lock gives the same ordering here.
  private val lock = Any()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private val _records = MutableStateFlow<List<DownloadRecord>>(emptyList())
  private val _isPreviewing = MutableStateFlow(false)

  private val storage: DownloadStorage = DownloadStorage(directory)
  private val transport: DownloadTransport = transport ?: OkHttpDownloadTransport(
    session = http,
    // partial files live beside the library, so publishing one is a rename on the same volume.
    workDirectory = File(directory, "partial"),
    configuration = configuration ?: DownloadTransportConfiguration.background(sessionIdentifier),
  )
  private val configuration: DownloadTransportConfiguration get() = transport.configuration
  private val delegate = DownloadSessionDelegate()
  private val http: OkHttpClient = http
  private var session: DownloadTransport? = null
  private var sidecarSession: OkHttpClient? = null
  private val tasks = mutableMapOf<String, DownloadTask>()
  private val requests = mutableMapOf<String, Request>()
  private val sidecarTasks = mutableMapOf<String, Job>()
  private var activationResolved = false
  private val resumedAttempts = mutableSetOf<DownloadAttempt>()
  private val retryTasks = mutableMapOf<String, Job>()
  private val progressSamples = mutableMapOf<String, ProgressSample>()
  private val backgroundCompletions = mutableListOf<() -> Unit>()
  private var lastProgressSave: Instant = Instant.EPOCH
  private var storageAvailable = true
  private var allRecords: Map<String, DownloadRecord> = emptyMap()
    set(value) {
      field = value
      publishRecords()
    }
  private var account: DownloadAccount? = null
    set(value) {
      field = value
      publishRecords()
    }

  /**
   * Sample records that stand in for the library while `isPreviewing`.
   * They live in memory only and are never saved.
   */
  private var previewRecords: Map<String, DownloadRecord> = emptyMap()
    set(value) {
      field = value
      publishRecords()
    }
  private val previewArtwork = mutableMapOf<String, Map<DownloadArtwork, String>>()
  private var previewTicker: Job? = null

  /** True while sample records replace the library, for design review. */
  public val isPreviewing: StateFlow<Boolean> = _isPreviewing.asStateFlow()

  /** Current account only. Hidden records retain their own local playback state. */
  public val records: StateFlow<List<DownloadRecord>> = _records.asStateFlow()

  private fun publishRecords() {
    _records.value = if (_isPreviewing.value) {
      previewRecords.values.sortedByDescending { it.createdAt }
    } else {
      val account = account
      if (account == null) {
        emptyList()
      } else {
        allRecords.values.filter { it.account == account }.sortedByDescending { it.createdAt }
      }
    }
  }

  init {
    synchronized(lock) {
      try {
        storage.prepare()
        for (stored in storage.load()) {
          val record = stored.copy(bytesPerSecond = 0.0)
          allRecords = allRecords + (record.id to record)
          recoverFile(record.id)
        }
        persist()
        // A crash after committing a deletion but before removing its
        // files can leave a UUID folder with no record.
        runCatching { storage.removeOrphans(allRecords.keys) }
      } catch (error: Exception) {
        // Never replace an unreadable manifest with an empty library.
        storageAvailable = false
      }
      if (storageAvailable) attachSession()
    }
  }

  /**
   * Cancel the previous account's actively scheduled work, but keep its
   * records and files private until the same account signs in again.
   */
  public fun activate(account: DownloadAccount?) {
    synchronized(lock) {
      val nextAccount = account
      if (nextAccount == this.account && activationResolved) return
      activationResolved = true
      this.account = nextAccount
      // On a cold launch, restoration may discover a different account
      // from the account that originally scheduled the daemon tasks.
      val inactiveIDs = allRecords.values.filter { it.account != nextAccount }.map { it.id }
      for (id in inactiveIDs) {
        sidecarTasks.remove(id)?.cancel()
        if (allRecords[id]?.state?.acceptsTransferEvents == true) pauseTransfer(id)
        requests.remove(id)
      }
    }
  }

  public fun enqueue(plan: JellyfinDownloadPlan) {
    synchronized(lock) {
      requireStorage()
      if (account != plan.account) throw DownloadError.AccountMismatch
      if (!DownloadValidation.isValidRequest(plan.request, plan.account, plan.mediaSourceID, plan.delivery) ||
        !(plan.delivery == DownloadDelivery.serverFile || (plan.expectedBytes ?: 0) > 0)
      ) {
        throw DownloadError.InvalidRequest
      }
      if (allRecords.values.any {
          it.account == plan.account && it.item.id == plan.item.id && it.mediaSourceID == plan.mediaSourceID
        }
      ) {
        throw DownloadError.AlreadyDownloaded
      }
      val record = DownloadRecord(plan)
      checkSpace(record.expectedBytes)
      storage.prepareRecord(record.id)
      allRecords = allRecords + (record.id to record)
      try {
        persist()
        start(record.id, plan.request, permitResume = false)
      } catch (error: Exception) {
        allRecords = allRecords - record.id
        requests.remove(record.id)
        runCatching { persist() }
        runCatching { storage.removeRecord(record.id) }
        throw error
      }
      fetchSidecars(record.id, plan)
    }
  }

  public fun pause(id: String) {
    synchronized(lock) {
      if (_isPreviewing.value) return setPreviewState(id, DownloadState.paused)
      if (ownRecord(id) == null) return
      pauseTransfer(id)
    }
  }

  private fun pauseTransfer(id: String) {
    var record = allRecords[id] ?: return
    if (!record.state.acceptsTransferEvents) return
    retryTasks.remove(id)?.cancel()
    record = record.copy(state = DownloadState.paused, errorMessage = null, bytesPerSecond = 0.0)
    allRecords = allRecords + (id to record)
    saveBestEffort()
    val task = tasks.remove(id)
    val generation = record.attempt
    if (task != null && generation != null) {
      record = record.copy(receivedBytes = max(record.receivedBytes, task.countOfBytesReceived))
      allRecords = allRecords + (id to record)
      resumedAttempts.remove(DownloadAttempt(id = id, generation = generation))
      task.cancel { data -> synchronized(lock) { capturePauseData(data, id, generation) } }
    }
    requests.remove(id)
    progressSamples.remove(id)
  }

  public fun canResume(id: String): Boolean {
    return synchronized(lock) {
      if (_isPreviewing.value) {
        return previewRecords[id]?.let { it.state == DownloadState.paused || it.state == DownloadState.failed } ?: false
      }
      val record = ownRecord(id) ?: return false
      if (tasks[id] != null || retryTasks[id] != null) return false
      record.state == DownloadState.paused || record.state == DownloadState.failed || record.state == DownloadState.waiting
    }
  }

  public fun resume(id: String, request: Request) {
    synchronized(lock) {
      if (_isPreviewing.value) return setPreviewState(id, DownloadState.transferring)
      requireStorage()
      var record = ownRecord(id) ?: throw DownloadError.NotFound
      if (!(record.state == DownloadState.paused || record.state == DownloadState.waiting ||
          record.state == DownloadState.failed) || tasks[id] != null
      ) {
        throw DownloadError.InvalidState
      }
      if (!DownloadValidation.isValidRequest(request, record.account, record.mediaSourceID, record.delivery)) {
        throw DownloadError.InvalidRequest
      }
      retryTasks.remove(id)?.cancel()
      record = record.copy(retryCount = 0)
      allRecords = allRecords + (id to record)
      start(id, request, permitResume = true)
    }
  }

  public fun remove(id: String) {
    synchronized(lock) {
      if (_isPreviewing.value) {
        previewRecords = previewRecords - id
        previewArtwork.remove(id)
        return
      }
      val record = ownRecord(id) ?: return
      // Invalidate the generation in persistent storage first. A delayed
      // completion event must never recreate the deleted record.
      allRecords = allRecords - id
      try {
        persist()
      } catch (error: Exception) {
        allRecords = allRecords + (id to record)
        return
      }
      tasks.remove(id)?.cancel()
      retryTasks.remove(id)?.cancel()
      sidecarTasks.remove(id)?.cancel()
      requests.remove(id)
      progressSamples.remove(id)
      runCatching { storage.removeRecord(id) }
    }
  }

  public fun localURL(id: String): File? {
    return synchronized(lock) {
      val record = ownRecord(id) ?: return null
      if (record.state != DownloadState.ready) return null
      val url = storage.mediaURL(record)
      val size = storage.fileSize(url) ?: return null
      if (size <= 0 || !(record.expectedBytes == null || record.expectedBytes == size) || size != record.receivedBytes) {
        return null
      }
      url
    }
  }

  /** The saved poster. */
  public fun artworkURL(id: String): String? = artworkURL(id, DownloadArtwork.poster)

  /**
   * A saved artwork file, or nil when it was not saved. A `file:` URL for a
   * saved file; a sample's web URL while previewing.
   */
  public fun artworkURL(id: String, kind: DownloadArtwork): String? {
    return synchronized(lock) {
      if (_isPreviewing.value) return previewArtwork[id]?.get(kind)
      val record = ownRecord(id) ?: return null
      val saved = if (kind == DownloadArtwork.poster) record.posterAvailable else record.artwork?.contains(kind) == true
      if (!saved) return null
      val url = storage.artworkURL(record, kind)
      if (storage.fileSize(url)?.let { it > 0 } == true) url.fileURL() else null
    }
  }

  public fun localPlaybackSession(id: String): PlaybackSession? {
    return synchronized(lock) {
      val record = ownRecord(id) ?: return null
      val url = localURL(id) ?: return null
      val subtitles: List<ExternalSubtitle> = record.subtitles.mapNotNull { subtitle ->
        val file = storage.subtitleURL(record, subtitle.streamIndex)
        if (storage.fileSize(file)?.let { it > 0 } != true) return@mapNotNull null
        ExternalSubtitle(
          streamIndex = subtitle.streamIndex, url = file.fileURL(), language = subtitle.language,
          title = subtitle.title, codec = subtitle.codec, isForced = subtitle.isForced,
          isDefault = subtitle.isDefault,
        )
      }
      PlaybackSession(
        itemID = record.item.id, mediaSourceID = record.mediaSourceID,
        playSessionID = null, url = url.fileURL(), method = PlaybackMethod.directPlay,
        startSeconds = if (record.isPlayed) 0.0 else record.positionSeconds,
        durationSeconds = record.durationSeconds, container = record.container,
        streams = record.streams, externalSubtitles = subtitles, chapters = record.chapters,
        technicalLine = record.technicalLine, hasSegments = false,
      )
    }
  }

  public fun saveProgress(id: String, position: Double, played: Boolean) {
    synchronized(lock) {
      var record = ownRecord(id) ?: return
      if (record.state != DownloadState.ready || !position.isFinite()) return
      record = record.copy(positionSeconds = max(0.0, min(position, record.durationSeconds ?: position)))
      if (record.positionSeconds == allRecords[id]?.positionSeconds && record.isPlayed == played) return
      record = record.copy(isPlayed = played, lastPlayedAt = Instant.now())
      allRecords = allRecords + (id to record)
      saveBestEffort()
    }
  }

  /** Only unacknowledged progress for the active account. */
  public val pendingProgressRecords: List<DownloadRecord>
    get() = synchronized(lock) {
      _records.value.filter { record ->
        val date = record.lastPlayedAt ?: return@filter false
        record.progressSyncedAt?.let { it < date } ?: true
      }.sortedBy { it.lastPlayedAt ?: Instant.MIN }
    }

  public fun markProgressSynced(id: String, playedAt: Instant) {
    synchronized(lock) {
      val record = ownRecord(id) ?: return
      if (record.lastPlayedAt != playedAt) return
      allRecords = allRecords + (id to record.copy(progressSyncedAt = playedAt))
      saveBestEffort()
    }
  }

  /**
   * Used by the app delegate when iOS wakes the app for a background session.
   * On Android the background driver calls it when it restarts transfers for
   * this manager's transport identifier.
   */
  public fun handleBackgroundEvents(identifier: String, completion: () -> Unit) {
    val accepted = synchronized(lock) {
      if (identifier != configuration.identifier || !storageAvailable) {
        false
      } else {
        backgroundCompletions.add(completion)
        attachSession()
        true
      }
    }
    if (!accepted) completion()
  }

  // MARK: Session setup and recovery

  private fun attachSession() {
    if (session != null || !storageAvailable) return
    val session = transport
    session.delegate = delegate
    this.session = session
    // Snapshot the generation before requesting the native tasks. New
    // jobs created while the daemon replies cannot be marked missing.
    val attempts = allRecords.values.mapNotNull { record ->
      record.attempt?.let { DownloadAttempt(id = record.id, generation = it) }
    }
    session.getAllTasks { existing ->
      synchronized(lock) { reconcile(existing, attempts) }
    }
  }

  private fun reconcile(existing: List<DownloadTask>, attempts: List<DownloadAttempt>) {
    for (task in existing) {
      val attempt = DownloadAttempt(task.taskDescription)
      val record = attempt?.let { allRecords[it.id] }
      if (attempt == null || record == null || record.attempt != attempt.generation) {
        task.cancel()
        continue
      }
      if (record.state == DownloadState.paused || (activationResolved && record.account != account)) {
        val current = tasks[record.id]
        if (current != null && current.taskIdentifier != task.taskIdentifier) {
          task.cancel()
        } else {
          task.cancel { data -> synchronized(lock) { capturePauseData(data, record.id, attempt.generation) } }
        }
        continue
      }
      if (!record.state.acceptsTransferEvents) {
        task.cancel()
        continue
      }
      val current = tasks[attempt.id]
      if (current != null && current.taskIdentifier != task.taskIdentifier) {
        // Keep the already-authoritative task, not a stale duplicate.
        task.cancel()
        continue
      }
      tasks[attempt.id] = task
      if (task.state == DownloadTaskState.suspended) {
        task.resume()
      }
      val adopted = record.copy(
        state = DownloadState.transferring,
        receivedBytes = max(0L, task.countOfBytesReceived),
        bytesPerSecond = 0.0,
        errorMessage = null,
      )
      allRecords = allRecords + (record.id to adopted)
    }
    for (attempt in attempts) {
      var record = allRecords[attempt.id] ?: continue
      if (record.attempt != attempt.generation || !record.state.acceptsTransferEvents || tasks[record.id] != null) continue
      recoverFile(record.id)
      record = allRecords[record.id] ?: record
      if (record.state.acceptsTransferEvents) {
        // Keep the attempt. A pending daemon completion may arrive
        // after this snapshot and still needs to be accepted.
        record = record.copy(
          state = DownloadState.waiting,
          errorMessage = "Resume to continue the download.",
          bytesPerSecond = 0.0,
        )
        allRecords = allRecords + (record.id to record)
      }
    }
    saveBestEffort()
  }

  private fun recoverFile(id: String) {
    var record = allRecords[id] ?: return
    val url = storage.mediaURL(record)
    val size = storage.fileSize(url)
    if (size != null && size > 0 &&
      (record.expectedBytes == null || size == record.expectedBytes) &&
      (record.attempt != null || record.state == DownloadState.ready)
    ) {
      // Only validated successful delegate events publish to this path.
      record = record.copy(
        receivedBytes = size,
        state = DownloadState.ready,
        errorMessage = null,
        attempt = null,
        credentialDigest = null,
      )
      runCatching { storage.storeResume(null, record) }
    } else if (record.state == DownloadState.queued && record.attempt == null) {
      record = record.copy(state = DownloadState.waiting, errorMessage = "Resume to continue the download.")
    } else if (record.state == DownloadState.ready) {
      record = record.copy(
        state = DownloadState.failed,
        receivedBytes = 0,
        errorMessage = "The saved video file is missing or incomplete.",
      )
    }
    allRecords = allRecords + (id to record)
  }

  // MARK: Transfer lifecycle

  private fun start(id: String, request: Request, permitResume: Boolean) {
    var record = ownRecord(id) ?: throw DownloadError.NotFound
    attachSession()
    val session = session ?: throw DownloadError.UnavailableStorage
    val original = record
    val digest = credentialDigest(request)
    val resumeData = if (permitResume && record.credentialDigest == digest) storage.loadResume(record) else null
    // The daemon can discard its partial file at any time. Reserve the
    // full resource in case the opaque resume request restarts the GET.
    checkSpace(record.expectedBytes, excluding = record.id)
    val attempt = DownloadAttempt(id = record.id, generation = UUID.randomUUID().toString())
    record = record.copy(
      attempt = attempt.generation,
      credentialDigest = digest,
      state = DownloadState.transferring,
      errorMessage = null,
      bytesPerSecond = 0.0,
    )
    // okhttp clients here keep no cookie jar, the counterpart of httpShouldHandleCookies = false.
    val sanitized = request.newBuilder().header("Accept-Encoding", "identity").build()
    if (resumeData == null) {
      storage.storeResume(null, record)
      record = record.copy(receivedBytes = 0)
    }
    allRecords = allRecords + (id to record)
    try {
      // Durable generation mapping must exist before task.resume().
      persist()
    } catch (error: Exception) {
      allRecords = allRecords + (id to original)
      throw error
    }
    val task: DownloadTask
    if (resumeData != null) {
      task = session.downloadTask(resumeData)
      resumedAttempts.add(attempt)
    } else {
      task = session.downloadTask(sanitized)
    }
    record.expectedBytes?.let { expectedBytes ->
      task.countOfBytesClientExpectsToReceive = max(0L, expectedBytes - record.receivedBytes)
    }
    task.taskDescription = attempt.description
    tasks[id] = task
    requests[id] = sanitized
    progressSamples.remove(id)
    task.resume()
  }

  private fun capturePauseData(data: ByteArray?, id: String, generation: String) {
    val record = allRecords[id] ?: return
    if (record.attempt != generation || record.state != DownloadState.paused || data == null || data.isEmpty()) return
    try {
      storage.storeResume(data, record)
    } catch (error: Exception) {
      runCatching { storage.storeResume(null, record) }
    }
  }

  private fun didWrite(task: DownloadTask, written: Long, expected: Long) {
    val attempt = DownloadAttempt(task.taskDescription) ?: return
    var record = allRecords[attempt.id] ?: return
    if (record.attempt != attempt.generation || !record.state.acceptsTransferEvents) return
    val now = Instant.now()
    val old = progressSamples[record.id]
    if (old != null && secondsBetween(old.date, now) < 0.5) return
    if (old != null && written >= old.bytes) {
      record = record.copy(bytesPerSecond = (written - old.bytes).toDouble() / max(0.001, secondsBetween(old.date, now)))
    }
    record = record.copy(receivedBytes = max(0L, written))
    // A server-reported length is only an estimate; preserve the selected
    // version's known size. Final validation checks the actual response.
    val response = task.response
    if (record.expectedBytes == null && response != null) {
      if (response.statusCode == 200 && expected > 0) {
        record = record.copy(expectedBytes = expected)
      } else if (response.statusCode == 206) {
        val total = response.header("Content-Range")
          ?.split("/")?.filter { it.isNotEmpty() }?.lastOrNull()?.toLongOrNull()
        if (total != null && total > 0) record = record.copy(expectedBytes = total)
      }
    }
    record = record.copy(state = DownloadState.transferring, errorMessage = null)
    progressSamples[record.id] = ProgressSample(date = now, bytes = written)
    allRecords = allRecords + (record.id to record)
    if (secondsBetween(lastProgressSave, now) > 3) {
      lastProgressSave = now
      saveBestEffort()
    }
  }

  private fun didWait(task: DownloadTask) {
    val attempt = DownloadAttempt(task.taskDescription) ?: return
    val record = allRecords[attempt.id] ?: return
    if (record.attempt != attempt.generation || !record.state.acceptsTransferEvents) return
    allRecords = allRecords + (
      record.id to record.copy(
        state = DownloadState.waiting,
        errorMessage = "Waiting for Wi-Fi or network access.",
        bytesPerSecond = 0.0,
      )
      )
    saveBestEffort()
  }

  private fun didFinish(task: DownloadTask, location: File) {
    val attempt = DownloadAttempt(task.taskDescription) ?: return
    var record = allRecords[attempt.id] ?: return
    if (record.attempt != attempt.generation || !record.state.acceptsTransferEvents) return
    try {
      val size = storage.fileSize(location)
      val url = task.response?.url
      if (size == null || url == null ||
        !DownloadValidation.isValidResponseURL(url, record.account, record.delivery) ||
        !(record.delivery == DownloadDelivery.serverFile || (record.expectedBytes ?: 0) > 0)
      ) {
        throw DownloadError.InvalidResponse
      }
      DownloadValidation.validate(task.response, size, record.expectedBytes, record.delivery)
      storage.prepareRecord(record.id)
      // Move before the delegate returns. Only a validated response is
      // published to this path; that makes a crash before persist recoverable.
      storage.publish(location, storage.mediaURL(record))
      record = record.copy(
        state = DownloadState.ready,
        receivedBytes = size,
        expectedBytes = size,
        bytesPerSecond = 0.0,
        attempt = null,
        credentialDigest = null,
        errorMessage = null,
      )
      allRecords = allRecords + (record.id to record)
      resumedAttempts.remove(attempt)
      runCatching { storage.storeResume(null, record) }
      saveBestEffort()
      finishTracking(record.id)
    } catch (error: DownloadError) {
      resumedAttempts.remove(attempt)
      runCatching { storage.storeResume(null, record) }
      val status = task.response?.statusCode
      val retry = status == 429 || (status != null && status in 500..599)
      fail(record, error = error.message.orEmpty(), retryable = retry, retryAfter = task.response?.header("Retry-After"))
    } catch (error: Exception) {
      resumedAttempts.remove(attempt)
      fail(record, error = DownloadError.UnavailableStorage.message.orEmpty(), retryable = false)
    }
  }

  private fun didComplete(task: DownloadTask, error: Throwable?) {
    val attempt = DownloadAttempt(task.taskDescription) ?: return
    val record = allRecords[attempt.id] ?: return
    if (record.attempt != attempt.generation) return
    val wasResuming = resumedAttempts.remove(attempt)
    val transportError = error as? DownloadTransportError
    if (record.state == DownloadState.paused) {
      capturePauseData(transportError?.resumeData, record.id, attempt.generation)
      return
    }
    // didFinish marked successful or HTTP-failed jobs before this callback.
    if (!record.state.acceptsTransferEvents || retryTasks[record.id] != null) return
    val resumeData = transportError?.resumeData
    if (resumeData != null) {
      runCatching { storage.storeResume(resumeData, record) }
    } else {
      runCatching { storage.storeResume(null, record) }
    }
    val urlCode = transportError?.code
    val temporary = setOf(
      DownloadTransportError.Code.networkConnectionLost, DownloadTransportError.Code.timedOut,
      DownloadTransportError.Code.notConnectedToInternet, DownloadTransportError.Code.cannotConnectToHost,
      DownloadTransportError.Code.cannotFindHost, DownloadTransportError.Code.dnsLookupFailed,
      DownloadTransportError.Code.resourceUnavailable, DownloadTransportError.Code.cannotDecodeRawData,
    )
    val suspended = transportError?.backgroundTaskCancelledReason != null
    if (suspended || urlCode == DownloadTransportError.Code.cancelled) {
      allRecords = allRecords + (
        record.id to record.copy(
          state = DownloadState.paused,
          errorMessage = "Resume to continue the download.",
          bytesPerSecond = 0.0,
        )
        )
      saveBestEffort()
      finishTracking(record.id)
      return
    }
    // A stale/unusable resume blob has no data in the next attempt. Retry
    // using the fresh authorized GET rather than parsing the opaque blob.
    val transientNetworkError = urlCode != null && urlCode in temporary
    if (wasResuming && !transientNetworkError) runCatching { storage.storeResume(null, record) }
    val retryable = transientNetworkError || (error != null && wasResuming)
    fail(record, error = "The download did not finish. Try again.", retryable = retryable)
  }

  private fun fail(record: DownloadRecord, error: String, retryable: Boolean, retryAfter: String? = null) {
    var updated = record.copy(bytesPerSecond = 0.0, errorMessage = error)
    tasks.remove(record.id)
    progressSamples.remove(record.id)
    val serverDelay = retryDelay(retryAfter) ?: 0.0
    val request = requests[record.id]
    val generation = record.attempt
    if (retryable && updated.retryCount < 3 && serverDelay <= 24 * 60 * 60 &&
      request != null && account == record.account && generation != null
    ) {
      updated = updated.copy(state = DownloadState.waiting, retryCount = updated.retryCount + 1)
      allRecords = allRecords + (record.id to updated)
      saveBestEffort()
      val backoff = max((1 shl updated.retryCount).toDouble() + Random.nextDouble(0.0, 0.5), serverDelay)
      val id = record.id
      retryTasks[id] = scope.launch {
        delay((backoff * 1000).toLong())
        synchronized(lock) {
          if (!isActive) return@synchronized
          if (ownRecord(id)?.attempt != generation || ownRecord(id)?.state != DownloadState.waiting) {
            return@synchronized
          }
          retryTasks.remove(id)
          try {
            start(id, request, permitResume = true)
          } catch (error: Exception) {
            ownRecord(id)?.let { stuck ->
              allRecords = allRecords + (
                id to stuck.copy(state = DownloadState.failed, errorMessage = "The download could not restart.")
                )
              saveBestEffort()
              finishTracking(id)
            }
          }
        }
      }
      return
    }
    updated = updated.copy(state = DownloadState.failed)
    allRecords = allRecords + (record.id to updated)
    saveBestEffort()
    finishTracking(record.id)
  }

  private fun finishTracking(id: String) {
    tasks.remove(id)
    requests.remove(id)
    retryTasks.remove(id)?.cancel()
    progressSamples.remove(id)
  }

  private fun redirectRequest(task: DownloadTask, request: Request): Request? {
    val attempt = DownloadAttempt(task.taskDescription)
    if (attempt != null) {
      val record = allRecords[attempt.id]
      if (record == null || record.attempt != attempt.generation || !record.state.acceptsTransferEvents) return null
      if (record.delivery == DownloadDelivery.authorizedRemote) {
        if (!DownloadValidation.isAuthorizedRemoteRequest(request, allowRange = true)) return null
        return request
      }
    }
    // Original Jellyfin and metadata requests may only redirect within
    // the same server origin. Never forward server authorization elsewhere.
    val origin = task.originalRequest?.url ?: return null
    if (!DownloadValidation.sameOrigin(origin, request.url)) return null
    return request
  }

  private fun backgroundEventsFinished(): List<() -> Unit> {
    saveBestEffort()
    val completions = backgroundCompletions.toList()
    backgroundCompletions.clear()
    return completions
  }

  // MARK: Preview library

  /**
   * Replaces the library with sample records, for design review and
   * screenshots without a server. Samples are never saved, have no
   * media file and draw their artwork from the given URLs. Transfers
   * advance on their own, so rings fill and finish.
   */
  public fun showPreview(samples: List<DownloadPreviewSample>) {
    synchronized(lock) {
      var preview = emptyMap<String, DownloadRecord>()
      previewArtwork.clear()
      val account = DownloadPreviewSample.account
      samples.forEachIndexed { index, sample ->
        val plan = JellyfinDownloadPlan(
          account = account, item = sample.item, mediaSourceID = sample.item.id, container = "mkv",
          technicalLine = sample.technicalLine, versionTitle = sample.versionTitle,
          expectedBytes = sample.expectedBytes, durationSeconds = sample.durationSeconds,
          streams = emptyList(), chapters = emptyList(), request = Request.Builder().url(account.server).build(),
        )
        val record = DownloadRecord(plan, createdAt = Instant.now().plusSeconds((index - samples.size).toLong())).copy(
          state = sample.state,
          receivedBytes = (sample.expectedBytes.toDouble() * min(1.0, max(0.0, sample.received))).toLong(),
          bytesPerSecond = if (sample.state == DownloadState.transferring) sample.bytesPerSecond else 0.0,
          positionSeconds = (sample.durationSeconds ?: 0.0) * min(1.0, max(0.0, sample.watched)),
          isPlayed = sample.isPlayed,
          errorMessage = if (sample.state == DownloadState.failed) "The server stopped responding. Try again." else null,
        )
        preview = preview + (record.id to record)
        previewArtwork[record.id] = sample.artwork
      }
      previewRecords = preview
      _isPreviewing.value = true
      publishRecords()
      previewTicker?.cancel()
      previewTicker = scope.launch {
        while (isActive) {
          delay(500)
          synchronized(lock) { advancePreviewLocked(0.5) }
        }
      }
    }
  }

  /**
   * Moves sample transfers forward. A finished transfer starts the next
   * queued sample.
   */
  internal fun advancePreview(seconds: Double) {
    synchronized(lock) { advancePreviewLocked(seconds) }
  }

  private fun advancePreviewLocked(seconds: Double) {
    var preview = previewRecords
    for ((id, sample) in previewRecords) {
      if (sample.state != DownloadState.transferring) continue
      val expected = sample.expectedBytes ?: 0
      var record = sample.copy(receivedBytes = min(expected, sample.receivedBytes + (sample.bytesPerSecond * seconds).toLong()))
      if (record.receivedBytes >= expected) {
        record = record.copy(state = DownloadState.ready, bytesPerSecond = 0.0)
      }
      preview = preview + (id to record)
    }
    previewRecords = preview
    if (previewRecords.values.none { it.state == DownloadState.transferring }) {
      previewRecords.values.filter { it.state == DownloadState.queued }.minByOrNull { it.createdAt }?.let { next ->
        setPreviewState(next.id, DownloadState.transferring)
      }
    }
  }

  private fun setPreviewState(id: String, state: DownloadState) {
    val record = previewRecords[id] ?: return
    val expected = (record.expectedBytes ?: 0).toDouble()
    previewRecords = previewRecords + (
      id to record.copy(
        state = state,
        errorMessage = null,
        // About two minutes for a whole file, so a demo ring visibly moves.
        bytesPerSecond = if (state == DownloadState.transferring) max(1.0, expected / 120) else 0.0,
      )
      )
  }

  // MARK: Optional metadata assets

  private fun fetchSidecars(id: String, plan: JellyfinDownloadPlan) {
    if (plan.artworkRequests.isEmpty() && plan.subtitleRequests.isEmpty()) return
    if (sidecarSession == null) {
      // okhttp has no per-network switch for cellular, expensive or constrained
      // networks; the android driver applies `configuration`'s network rules.
      sidecarSession = http.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()
    }
    val sidecarSession = sidecarSession ?: return
    sidecarTasks[id] = scope.launch {
      // Sequential subtitle requests avoid Jellyfin's concurrent
      // extraction edge cases. Media transfer does not wait for them.
      try {
        // The poster first: Downloads shows it while the rest arrive.
        for (kind in DownloadArtwork.entries) {
          if (!isActive || synchronized(lock) { ownRecord(id) } == null) return@launch
          val request = plan.artworkRequests[kind] ?: continue
          if (!isAllowedArtworkRequest(plan.account.server, request)) continue
          val data = sidecarData(sidecarSession, request, limit = 8 * 1024 * 1024) { from, next ->
            artworkRedirect(plan.account.server, from, next, kind.maxWidth)
          } ?: continue
          if (!isActive || !isImage(data)) continue
          synchronized(lock) {
            var record = ownRecord(id) ?: return@synchronized
            try {
              storage.storeSidecar(data, storage.artworkURL(record, kind))
              record = if (kind == DownloadArtwork.poster) {
                record.copy(posterAvailable = true)
              } else {
                record.copy(artwork = (record.artwork ?: emptySet()) + kind)
              }
              allRecords = allRecords + (id to record)
              saveBestEffort()
            } catch (_: Exception) {
            }
          }
        }
        for (subtitle in plan.subtitleRequests) {
          if (!isActive || synchronized(lock) { ownRecord(id) } == null) return@launch
          if (!DownloadValidation.sameOrigin(plan.account.server, subtitle.request.url.toString())) continue
          val data = sidecarData(sidecarSession, subtitle.request, limit = 4 * 1024 * 1024) ?: continue
          if (!isActive || !isWebVTT(data)) continue
          synchronized(lock) {
            var record = ownRecord(id) ?: return@synchronized
            try {
              storage.storeSidecar(data, storage.subtitleURL(record, subtitle.streamIndex))
              record = record.copy(
                subtitles = record.subtitles.filter { it.streamIndex != subtitle.streamIndex } +
                  SavedDownloadSubtitle(
                    streamIndex = subtitle.streamIndex, language = subtitle.language,
                    title = subtitle.title, codec = subtitle.codec,
                    isForced = subtitle.isForced, isDefault = subtitle.isDefault,
                  ),
              )
              allRecords = allRecords + (id to record)
              saveBestEffort()
            } catch (_: Exception) {
            }
          }
        }
      } finally {
        synchronized(lock) { sidecarTasks.remove(id) }
      }
    }
  }

  // MARK: Durable metadata and disk admission

  private fun ownRecord(id: String): DownloadRecord? {
    val account = account ?: return null
    val record = allRecords[id] ?: return null
    return if (record.account == account) record else null
  }

  private fun requireStorage() {
    if (!storageAvailable) throw DownloadError.UnavailableStorage
  }

  private fun persist() {
    storage.save(allRecords.values.sortedBy { it.createdAt })
  }

  private fun saveBestEffort() {
    // Keep the record in memory on a transient write failure. Do not
    // turn an already-loaded store into an empty or irrecoverable library.
    runCatching { persist() }
  }

  private fun checkSpace(bytes: Long?, excluding: String? = null) {
    val available = storage.capacity() ?: return
    val outstanding = allRecords.values.filter {
      it.id != excluding && it.state.acceptsTransferEvents
    }.fold(0L) { sum, record ->
      val remaining = max(0L, (record.expectedBytes ?: 0) - record.receivedBytes)
      try {
        Math.addExact(sum, remaining)
      } catch (_: ArithmeticException) {
        Long.MAX_VALUE
      }
    }
    val margin = 64L * 1024 * 1024
    if (!(available > margin && outstanding <= available - margin && (bytes ?: 0) <= available - margin - outstanding)) {
      throw DownloadError.InsufficientSpace
    }
  }

  /**
   * Transport callbacks. Swift delivers them on the main queue; here each one
   * takes the manager's lock, which keeps transactions and callbacks in order.
   */
  private inner class DownloadSessionDelegate : DownloadTransportDelegate {
    override fun didWriteData(task: DownloadTask, bytesWritten: Long, totalBytesWritten: Long, totalBytesExpectedToWrite: Long) {
      synchronized(lock) { didWrite(task, written = totalBytesWritten, expected = totalBytesExpectedToWrite) }
    }

    override fun taskIsWaitingForConnectivity(task: DownloadTask) {
      synchronized(lock) { didWait(task) }
    }

    override fun didFinishDownloadingTo(task: DownloadTask, location: File) {
      synchronized(lock) { didFinish(task, location) }
    }

    override fun didCompleteWithError(task: DownloadTask, error: Throwable?) {
      synchronized(lock) { didComplete(task, error) }
    }

    override fun didFinishEventsForBackgroundSession() {
      // completions are app callbacks; run them after releasing the lock.
      val completions = synchronized(lock) { backgroundEventsFinished() }
      completions.forEach { it() }
    }

    // Reject cross-origin redirects for server requests. Completion
    // validation also checks the final response origin.
    override fun willPerformHTTPRedirection(task: DownloadTask, response: DownloadResponse, newRequest: Request): Request? =
      synchronized(lock) { redirectRequest(task, newRequest) }
  }
}

// MARK: Transport seam

// the swift manager drives a background URLSession directly. kotlin has no system
// download daemon, so DownloadManager talks to this seam instead. core ships
// OkHttpDownloadTransport, which runs transfers in-process. the android app adds a
// WorkManager or foreground-service driver that implements DownloadTransport (or wraps
// OkHttpDownloadTransport), keeps transfers alive outside the activity, applies the
// configuration's network rules, calls taskIsWaitingForConnectivity while it waits
// for a network, and calls didFinishEventsForBackgroundSession after a background batch.

/**
 * The settings a transport applies, in the words of `URLSessionConfiguration`.
 * The network rules (cellular, expensive, constrained, waiting for
 * connectivity) need platform network state, so the Android driver enforces
 * them; the in-process OkHttp transport applies the limits and timeouts.
 */
public data class DownloadTransportConfiguration(
  /** The background session identifier; null for a foreground session. */
  val identifier: String? = null,
  val allowsCellularAccess: Boolean = true,
  val allowsExpensiveNetworkAccess: Boolean = true,
  val allowsConstrainedNetworkAccess: Boolean = true,
  val waitsForConnectivity: Boolean = false,
  val httpMaximumConnectionsPerHost: Int = 6,
  /** Seconds without data before a request times out. */
  val timeoutIntervalForRequest: Double = 60.0,
  /** Seconds a whole transfer may take. */
  val timeoutIntervalForResource: Double = 7.0 * 24 * 60 * 60,
) {
  public companion object {
    /** A foreground session with no network rules, like `URLSessionConfiguration.ephemeral`. */
    public val ephemeral: DownloadTransportConfiguration = DownloadTransportConfiguration()

    /** The settings DownloadManager uses when it is given no configuration. */
    public fun background(identifier: String): DownloadTransportConfiguration =
      DownloadTransportConfiguration(
        identifier = identifier,
        allowsCellularAccess = false,
        allowsExpensiveNetworkAccess = false,
        allowsConstrainedNetworkAccess = false,
        waitsForConnectivity = true,
        httpMaximumConnectionsPerHost = 2,
        timeoutIntervalForRequest = 120.0,
        timeoutIntervalForResource = 7.0 * 24 * 60 * 60,
      )
  }
}

/** The head of an HTTP response a transfer received; stands in for `HTTPURLResponse`. */
public data class DownloadResponse(
  /** The URL that answered, after any redirects. */
  val url: String,
  val statusCode: Int,
  val headers: Headers = Headers.headersOf(),
) {
  public constructor(url: String, statusCode: Int, headerFields: Map<String, String>) :
    this(url, statusCode, headerFields.toHeaders())

  /** A header value; names are not case-sensitive. */
  public fun header(name: String): String? = headers[name]

  /** The media type without parameters, from `Content-Type`. */
  public val mimeType: String?
    get() = headers["Content-Type"]?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

  /** `Content-Length`, or -1 when the server did not send it. */
  public val expectedContentLength: Long
    get() = headers["Content-Length"]?.trim()?.toLongOrNull() ?: -1
}

/** The lifecycle of a transfer, like `URLSessionTask.State`. */
public enum class DownloadTaskState {
  running,
  suspended,
  canceling,
  completed,
}

/** One transfer, like `URLSessionDownloadTask`. */
public interface DownloadTask {
  /** Unique within its transport for the life of the process. */
  public val taskIdentifier: Int

  /** Durable text the manager uses to match the task to its record. */
  public var taskDescription: String?

  public val originalRequest: Request?

  /** The final response head, once the server answered. */
  public val response: DownloadResponse?

  public val countOfBytesReceived: Long

  /** A hint for the scheduler; the transfer does not depend on it. */
  public var countOfBytesClientExpectsToReceive: Long

  public val state: DownloadTaskState

  /** Starts a suspended task. */
  public fun resume()

  /** Cancels the task and discards its partial data. */
  public fun cancel()

  /**
   * Cancels the task and hands back opaque data that can continue it later,
   * or null when the transfer cannot resume. The handler can run on any thread.
   */
  public fun cancel(byProducingResumeData: (ByteArray?) -> Unit)
}

/**
 * Transfer events, like `URLSessionDownloadDelegate`. Calls can arrive on any
 * thread, one at a time per task, in the order URLSession uses: progress,
 * then didFinishDownloadingTo for a body that arrived, then didCompleteWithError.
 */
public interface DownloadTransportDelegate {
  public fun didWriteData(task: DownloadTask, bytesWritten: Long, totalBytesWritten: Long, totalBytesExpectedToWrite: Long)

  public fun taskIsWaitingForConnectivity(task: DownloadTask)

  /** The body is complete at [location]. Move it before returning; the transport then deletes it. */
  public fun didFinishDownloadingTo(task: DownloadTask, location: File)

  /** Null for success. A [DownloadTransportError] carries the reason and any resume data. */
  public fun didCompleteWithError(task: DownloadTask, error: Throwable?)

  public fun didFinishEventsForBackgroundSession()

  /** The request to follow a redirect with, or null to stop at the redirect response. */
  public fun willPerformHTTPRedirection(task: DownloadTask, response: DownloadResponse, newRequest: Request): Request?
}

/**
 * What carries media bytes for DownloadManager, like a background `URLSession`.
 * Implementations keep no cookies, cache or credential store: server
 * authorization travels explicitly in its header and must not reach a provider.
 */
public interface DownloadTransport {
  public val configuration: DownloadTransportConfiguration

  /** Set by DownloadManager before it creates any task. */
  public var delegate: DownloadTransportDelegate?

  /** A suspended task for a fresh GET. */
  public fun downloadTask(request: Request): DownloadTask

  /** A suspended task that continues from data an earlier cancel or failure produced. */
  public fun downloadTask(resumeData: ByteArray): DownloadTask

  /** The tasks the transport still holds, like `getAllTasks`. The handler can run on any thread. */
  public fun getAllTasks(completionHandler: (List<DownloadTask>) -> Unit)
}

/** Why a transfer stopped, in the words of `URLError`. Never contains the URL, which can be signed. */
public class DownloadTransportError(
  public val code: Code,
  /** Data that continues the transfer, like `NSURLSessionDownloadTaskResumeData`. */
  public val resumeData: ByteArray? = null,
  /** Set when the system stopped a background transfer, like `NSURLErrorBackgroundTaskCancelledReasonKey`. */
  public val backgroundTaskCancelledReason: Int? = null,
  cause: Throwable? = null,
) : Exception("The download transfer stopped ($code).", cause) {
  public enum class Code {
    cancelled,
    networkConnectionLost,
    timedOut,
    notConnectedToInternet,
    cannotConnectToHost,
    cannotFindHost,
    dnsLookupFailed,
    resourceUnavailable,
    cannotDecodeRawData,
    cannotResume,
    unknown,
  }
}

/**
 * The default in-process transport. It streams each response to a partial
 * file in [workDirectory] and resumes with a `Range` request when the server
 * named a validator (`ETag` or `Last-Modified`) and accepts byte ranges.
 * Redirects go through the delegate one hop at a time.
 */
public class OkHttpDownloadTransport(
  session: OkHttpClient = NavigatorHttp.default,
  public val workDirectory: File,
  override val configuration: DownloadTransportConfiguration = DownloadTransportConfiguration.ephemeral,
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : DownloadTransport {
  @Volatile
  override var delegate: DownloadTransportDelegate? = null

  private val client: OkHttpClient = session.newBuilder()
    .cookieJar(CookieJar.NO_COOKIES)
    .cache(null)
    .followRedirects(false)
    .followSslRedirects(false)
    .readTimeout(milliseconds(configuration.timeoutIntervalForRequest), TimeUnit.MILLISECONDS)
    .callTimeout(milliseconds(configuration.timeoutIntervalForResource), TimeUnit.MILLISECONDS)
    .build()
  private val identifiers = AtomicInteger(0)
  private val activeTasks = ConcurrentHashMap<Int, Task>()
  private val hostLimits = ConcurrentHashMap<String, Semaphore>()

  init {
    prune()
  }

  override fun downloadTask(request: Request): DownloadTask = register(Task(identifiers.incrementAndGet(), request, null))

  override fun downloadTask(resumeData: ByteArray): DownloadTask {
    val state = runCatching { NavigatorJson.decodeFromString(ResumeState.serializer(), resumeData.decodeToString()) }
      .getOrNull()
      ?.takeIf { isOwnPartial(File(it.partialFile)) }
    // like URLSession, unusable resume data still makes a task; it fails when resumed.
    return register(Task(identifiers.incrementAndGet(), state?.request(), state, invalidResumeData = state == null))
  }

  override fun getAllTasks(completionHandler: (List<DownloadTask>) -> Unit) {
    val snapshot = activeTasks.values.sortedBy { it.taskIdentifier }
    scope.launch { completionHandler(snapshot) }
  }

  private fun register(task: Task): Task {
    activeTasks[task.taskIdentifier] = task
    return task
  }

  private fun isOwnPartial(file: File): Boolean =
    runCatching { file.canonicalFile.parentFile == workDirectory.canonicalFile }.getOrDefault(false)

  /**
   * Deletes finished files a crash left behind and partial files older than the
   * resource timeout, whose resume data has expired like URLSession's.
   */
  private fun prune() {
    val entries = workDirectory.listFiles() ?: return
    val cutoff = System.currentTimeMillis() - milliseconds(configuration.timeoutIntervalForResource)
    for (entry in entries) {
      if (entry.name.endsWith(".download") || (entry.name.endsWith(".partial") && entry.lastModified() < cutoff)) {
        entry.delete()
      }
    }
  }

  private fun limiter(host: String): Semaphore =
    hostLimits.getOrPut(host) { Semaphore(max(1, configuration.httpMaximumConnectionsPerHost)) }

  /** What resume data holds: the original request, the partial file and its validator. */
  @Serializable
  private data class ResumeState(
    val url: String,
    // like apple's opaque blob, this includes the request headers. it is stored only
    // in the record's own folder and used only while the credential digest matches.
    val headers: List<ResumeHeader>,
    val partialFile: String,
    val validator: String? = null,
  ) {
    fun request(): Request? {
      val url = url.toHttpUrlOrNull() ?: return null
      val builder = Request.Builder().url(url).get()
      headers.forEach { builder.addHeader(it.name, it.value) }
      return builder.build()
    }
  }

  @Serializable
  private data class ResumeHeader(val name: String, val value: String)

  private enum class CancelMode { discard, produceResumeData }

  private inner class Task(
    override val taskIdentifier: Int,
    override val originalRequest: Request?,
    private val resume: ResumeState?,
    private val invalidResumeData: Boolean = false,
  ) : DownloadTask {
    @Volatile
    override var taskDescription: String? = null

    @Volatile
    override var response: DownloadResponse? = null

    private val received = AtomicLong(0)
    override val countOfBytesReceived: Long get() = received.get()

    @Volatile
    override var countOfBytesClientExpectsToReceive: Long = -1

    private val stateLock = Any()

    @Volatile
    override var state: DownloadTaskState = DownloadTaskState.suspended
      private set

    private var job: Job? = null
    private var cancelMode: CancelMode? = null
    private var resumeDataHandler: ((ByteArray?) -> Unit)? = null

    @Volatile
    private var call: Call? = null

    // the final response's status and headers, kept to decide whether resume data is possible.
    @Volatile
    private var finalCode: Int? = null

    @Volatile
    private var finalHeaders: Headers? = null

    private val partial: File = resume?.let { File(it.partialFile) }
      ?: File(workDirectory, "${UUID.randomUUID()}.partial")

    override fun resume() {
      synchronized(stateLock) {
        if (state != DownloadTaskState.suspended || job != null) return
        state = DownloadTaskState.running
        job = scope.launch { run() }
      }
    }

    override fun cancel() {
      requestCancel(CancelMode.discard, null)
    }

    override fun cancel(byProducingResumeData: (ByteArray?) -> Unit) {
      requestCancel(CancelMode.produceResumeData, byProducingResumeData)
    }

    private fun requestCancel(mode: CancelMode, handler: ((ByteArray?) -> Unit)?) {
      var lateHandler: ((ByteArray?) -> Unit)? = null
      var running: Job? = null
      synchronized(stateLock) {
        if (state == DownloadTaskState.completed || state == DownloadTaskState.canceling) {
          lateHandler = handler
        } else {
          state = DownloadTaskState.canceling
          cancelMode = mode
          resumeDataHandler = handler
          running = job
          // a task that never started still reports its cancellation, like URLSession.
          if (running == null) job = scope.launch { finish(finished = null, failure = null) }
        }
      }
      // a task that already ended has nothing to hand back.
      lateHandler?.let { scope.launch { it(null) } }
      running?.let {
        call?.cancel()
        it.cancel()
      }
    }

    private val cancelRequested: Boolean get() = synchronized(stateLock) { cancelMode != null }

    private suspend fun run() {
      var finished: File? = null
      var failure: Throwable? = null
      try {
        if (invalidResumeData) throw DownloadTransportError(DownloadTransportError.Code.cannotResume)
        val request = originalRequest ?: throw DownloadTransportError(DownloadTransportError.Code.cannotResume)
        limiter(request.url.host).withPermit {
          finished = transfer(request)
        }
      } catch (error: Throwable) {
        failure = error
      }
      // every task ends with its completion callbacks, even when its coroutine was cancelled.
      finish(finished, failure)
      if (failure is CancellationException) throw failure
    }

    private fun transfer(base: Request): File {
      if (!workDirectory.isDirectory && !workDirectory.mkdirs() && !workDirectory.isDirectory) {
        throw IOException("could not create the transfer folder")
      }
      var offset = 0L
      var request = base
      if (resume != null) {
        // the partial file is the resume point. without it the transfer cannot continue.
        if (!partial.isFile) throw DownloadTransportError(DownloadTransportError.Code.cannotResume)
        offset = partial.length()
        request = base.newBuilder()
          .header("Range", "bytes=$offset-")
          .apply { resume.validator?.let { header("If-Range", it) } }
          .build()
      } else if (partial.exists()) {
        partial.delete()
      }
      received.set(offset)

      var current = request
      var hops = 0
      var response = execute(current)
      while (true) {
        val location = response.header("Location")
        if (response.code !in downloadRedirectCodes || location == null || hops >= maximumRedirects) break
        val next = current.url.resolve(location) ?: break
        val redirectCode = response.code
        val proposed = current.newBuilder().url(next)
          .apply { if (redirectCode == 303 && current.method != "HEAD") get() }
          .build()
        val head = DownloadResponse(current.url.toString(), response.code, response.headers)
        // with no delegate a redirect is followed, like URLSession's default.
        val handler = delegate
        val approved = (if (handler == null) proposed else handler.willPerformHTTPRedirection(this, head, proposed))
          ?: break
        response.close()
        current = approved
        hops += 1
        response = execute(current)
      }

      response.use { http ->
        this.response = DownloadResponse(current.url.toString(), http.code, http.headers)
        finalCode = http.code
        finalHeaders = http.headers
        val append = offset > 0 && http.code == 206
        if (append) {
          val start = contentRange(http.header("Content-Range"))?.first
          if (start != offset) throw DownloadTransportError(DownloadTransportError.Code.cannotResume)
        } else {
          offset = 0
          received.set(0)
        }
        val length = http.body.contentLength()
        val expected = if (http.code == 206) {
          contentRange(http.header("Content-Range"))?.second ?: if (length >= 0) offset + length else -1
        } else {
          length
        }
        FileOutputStream(partial, append).use { output ->
          val input = http.body.byteStream()
          val buffer = ByteArray(64 * 1024)
          var pending = 0L
          var lastReport = 0L
          while (true) {
            checkCancelled()
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            val total = received.addAndGet(count.toLong())
            pending += count
            val now = System.nanoTime()
            // report about ten times a second; the manager samples speed every half second.
            if (now - lastReport >= 100_000_000L) {
              lastReport = now
              delegate?.didWriteData(this, pending, total, expected)
              pending = 0
            }
          }
          if (pending > 0) delegate?.didWriteData(this, pending, received.get(), expected)
        }
      }

      val location = File(workDirectory, "${UUID.randomUUID()}.download")
      Files.move(partial.toPath(), location.toPath(), StandardCopyOption.REPLACE_EXISTING)
      return location
    }

    private fun execute(request: Request): Response {
      checkCancelled()
      val call = client.newCall(request)
      this.call = call
      // a cancel that raced the assignment above still stops this call.
      if (cancelRequested) call.cancel()
      return call.execute()
    }

    private fun checkCancelled() {
      if (cancelRequested) throw DownloadTransportError(DownloadTransportError.Code.cancelled)
    }

    private fun finish(finished: File?, failure: Throwable?) {
      val mode: CancelMode?
      val handler: ((ByteArray?) -> Unit)?
      synchronized(stateLock) {
        mode = cancelMode
        handler = resumeDataHandler
        resumeDataHandler = null
        state = DownloadTaskState.completed
      }
      activeTasks.remove(taskIdentifier)
      val delegate = delegate
      if (finished != null) {
        // the body finished before a late cancel took effect, so there is nothing to resume.
        handler?.invoke(null)
        try {
          delegate?.didFinishDownloadingTo(this, finished)
        } finally {
          if (finished.exists()) finished.delete()
        }
        delegate?.didCompleteWithError(this, null)
        return
      }
      val code = when {
        mode != null || failure is CancellationException -> DownloadTransportError.Code.cancelled
        failure is DownloadTransportError -> failure.code
        failure is SocketTimeoutException -> DownloadTransportError.Code.timedOut
        // okhttp reports its whole-call timeout as an interrupted read.
        failure is InterruptedIOException -> DownloadTransportError.Code.timedOut
        failure is UnknownHostException -> DownloadTransportError.Code.cannotFindHost
        failure is ConnectException || failure is NoRouteToHostException -> DownloadTransportError.Code.cannotConnectToHost
        failure is javax.net.ssl.SSLException -> DownloadTransportError.Code.unknown
        failure is IOException -> DownloadTransportError.Code.networkConnectionLost
        else -> DownloadTransportError.Code.unknown
      }
      val resumeData = if (mode == CancelMode.discard || code == DownloadTransportError.Code.cannotResume) {
        null
      } else {
        resumeData()
      }
      // without resume data nothing refers to the partial file any more.
      if (resumeData == null) partial.delete()
      handler?.invoke(resumeData)
      delegate?.didCompleteWithError(this, DownloadTransportError(code, resumeData, cause = failure))
    }

    /** Resume data for the bytes on disk, or null when the server cannot continue them. */
    private fun resumeData(): ByteArray? {
      val request = originalRequest ?: return null
      if (request.method != "GET" || !partial.isFile || partial.length() <= 0) return null
      val code = finalCode
      val headers = finalHeaders
      val validator: String?
      if (code == null || headers == null) {
        // no response this time: the earlier resume point still holds.
        validator = resume?.validator ?: return null
      } else {
        if (code != 200 && code != 206) return null
        val acceptsRanges = code == 206 || headers["Accept-Ranges"]?.lowercase()?.contains("bytes") == true
        val etag = headers["ETag"]?.takeIf { !it.startsWith("W/") }
        validator = etag ?: headers["Last-Modified"] ?: (if (code == 206) resume?.validator else null)
        if (!acceptsRanges || validator == null) return null
      }
      val state = ResumeState(
        url = request.url.toString(),
        headers = request.headers
          .filter { (name, _) -> !name.equals("Range", ignoreCase = true) && !name.equals("If-Range", ignoreCase = true) }
          .map { (name, value) -> ResumeHeader(name, value) },
        partialFile = partial.absolutePath,
        validator = validator,
      )
      return NavigatorJson.encodeToString(ResumeState.serializer(), state).toByteArray()
    }
  }

  private companion object {
    fun milliseconds(seconds: Double): Long = min(Int.MAX_VALUE.toDouble(), max(0.0, seconds * 1000)).toLong()

    /** The first byte and the total from `Content-Range: bytes first-last/total`. */
    fun contentRange(header: String?): Pair<Long, Long?>? {
      val fields = header?.split(" ")?.filter { it.isNotEmpty() } ?: return null
      if (fields.size != 2 || fields[0].lowercase() != "bytes") return null
      val rangeTotal = fields[1].split("/")
      if (rangeTotal.size != 2) return null
      val start = rangeTotal[0].substringBefore('-').toLongOrNull() ?: return null
      return start to rangeTotal[1].toLongOrNull()?.takeIf { it > 0 }
    }
  }
}

private val downloadRedirectCodes = setOf(301, 302, 303, 307, 308)

// URLSession stops after 16 redirects.
private const val maximumRedirects = 16

private fun secondsBetween(start: Instant, end: Instant): Double {
  val duration = Duration.between(start, end)
  return duration.seconds + duration.nano / 1_000_000_000.0
}

/** A local file as a `file:///` URL string, like a Swift file URL's absoluteString. */
private fun File.fileURL(): String = toPath().toAbsolutePath().toUri().toString()

private fun ByteArray.startsWith(prefix: ByteArray, offset: Int = 0): Boolean {
  if (size < offset + prefix.size) return false
  for (index in prefix.indices) {
    if (this[offset + index] != prefix[index]) return false
  }
  return true
}
