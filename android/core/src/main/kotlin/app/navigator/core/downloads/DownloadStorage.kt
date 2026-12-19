package app.navigator.core

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** A manifest and media files share a durable, backup-excluded directory. */
internal data class DownloadStorage(val root: File) {
  private val manifest: File get() = File(root, "manifest-v1.json")

  fun prepare() {
    makeDirectory(root)
    // ios flags the folder as excluded from backup here. android has no per-file flag:
    // the app passes a folder under noBackupFilesDir, which auto backup never copies.
  }

  fun load(): List<DownloadRecord> {
    if (!manifest.exists()) return emptyList()
    return NavigatorJson.decodeFromString(ListSerializer(DownloadRecord.serializer()), manifest.readText())
  }

  fun save(records: List<DownloadRecord>) {
    write(NavigatorJson.encodeToString(ListSerializer(DownloadRecord.serializer()), records).toByteArray(), manifest)
  }

  fun folder(id: String): File = File(root, id)

  fun mediaURL(record: DownloadRecord): File = File(folder(record.id), record.mediaFileName)

  fun posterURL(record: DownloadRecord): File = File(folder(record.id), "poster")

  fun artworkURL(record: DownloadRecord, kind: DownloadArtwork): File =
    if (kind == DownloadArtwork.poster) posterURL(record) else File(folder(record.id), kind.rawValue)

  fun subtitleURL(record: DownloadRecord, index: Int): File = File(folder(record.id), "subtitle-$index.vtt")

  fun resumeURL(record: DownloadRecord): File = File(folder(record.id), "resume.bin")

  fun fileSize(url: File): Long? = if (url.isFile) url.length() else null

  fun loadResume(record: DownloadRecord): ByteArray? = runCatching { resumeURL(record).readBytes() }.getOrNull()

  fun storeResume(data: ByteArray?, record: DownloadRecord) {
    val url = resumeURL(record)
    if (data != null && data.isNotEmpty()) {
      write(data, url)
    } else {
      removeFile(url)
    }
  }

  fun removeFile(url: File) {
    if (url.exists() && !url.deleteRecursively()) throw IOException("could not remove ${url.name}")
  }

  fun prepareRecord(id: String) {
    makeDirectory(folder(id))
  }

  fun publish(source: File, destination: File) {
    removeFile(destination)
    // a plain move: a rename on the same volume, a copy and delete across volumes.
    Files.move(source.toPath(), destination.toPath())
    // ios sets file protection on the published file and removes it if that fails.
    // android's credential-encrypted app storage already gives the same protection.
  }

  fun storeSidecar(data: ByteArray, url: File) {
    write(data, url)
  }

  fun removeOrphans(ids: Set<String>) {
    val keeping = ids.map { it.lowercase() }.toSet()
    val entries = root.listFiles() ?: throw IOException("could not list download storage")
    for (entry in entries) {
      val id = strictUUID(entry.name) ?: continue
      if (id in keeping || !entry.isDirectory) continue
      runCatching { removeFile(entry) }
    }
  }

  fun removeRecord(id: String) {
    removeFile(folder(id))
  }

  /** Free bytes on the storage volume, or nil when the system cannot say. */
  fun capacity(): Long? =
    // ios asks for the capacity for important usage. the app can refine this with
    // StorageManager.getAllocatableBytes; the core module reads the volume's usable space.
    runCatching { Files.getFileStore(root.toPath()).usableSpace }.getOrNull()

  private fun makeDirectory(url: File) {
    if (!url.isDirectory && !url.mkdirs() && !url.isDirectory) {
      throw IOException("could not create ${url.name}")
    }
  }

  private fun write(data: ByteArray, url: File) {
    // an atomic write: a crash leaves either the old file or the new one, never half of it.
    val temporary = File(url.parentFile, ".${url.name}.${System.nanoTime()}.tmp")
    try {
      temporary.writeBytes(data)
      try {
        Files.move(
          temporary.toPath(), url.toPath(),
          StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
        )
      } catch (_: AtomicMoveNotSupportedException) {
        Files.move(temporary.toPath(), url.toPath(), StandardCopyOption.REPLACE_EXISTING)
      }
    } finally {
      temporary.delete()
    }
  }
}

/** A successful HTTP status alone does not make a downloaded file valid. */
internal object DownloadValidation {
  fun validate(
    response: DownloadResponse?,
    fileSize: Long,
    expectedBytes: Long?,
    delivery: DownloadDelivery = DownloadDelivery.serverFile,
  ) {
    if (response == null) throw DownloadError.InvalidResponse
    if (response.statusCode == 401 || response.statusCode == 403) throw DownloadError.Unauthorized
    if (!(response.statusCode == 200 || response.statusCode == 206)) {
      throw DownloadError.ServerStatus(response.statusCode)
    }
    if (fileSize <= 0) throw DownloadError.EmptyFile
    val type = response.mimeType?.lowercase() ?: ""
    if (type.contains("html") || type.contains("json") || type.contains("xml") || type.startsWith("text/")) {
      throw DownloadError.InvalidResponse
    }
    if (delivery == DownloadDelivery.authorizedRemote) {
      // Unlike known server files, the authorized provider's HEAD
      // contract guarantees a finite binary resource of known size.
      val binary = type.startsWith("video/") ||
        type in listOf("application/octet-stream", "binary/octet-stream", "application/x-matroska", "application/mp4")
      val identity = response.header("Content-Encoding")?.let { it.lowercase() == "identity" } ?: true
      if (expectedBytes == null || expectedBytes <= 0 ||
        type.contains("mpegurl") || type.contains("playlist") || !binary || !identity
      ) {
        throw DownloadError.InvalidResponse
      }
    }
    if (expectedBytes != null && expectedBytes != fileSize) throw DownloadError.WrongSize
    if (response.statusCode == 206) {
      // The temporary file from a resumed task is the complete resource.
      // Its final response can describe only the suffix sent by the server.
      val parts = response.header("Content-Range")?.let { rangeComponents(it) }
      if (parts == null || parts.total != fileSize || parts.end != parts.total - 1) {
        throw DownloadError.WrongSize
      }
    } else if (response.expectedContentLength > 0 && response.expectedContentLength != fileSize) {
      throw DownloadError.WrongSize
    }
  }

  private data class RangeComponents(val start: Long, val end: Long, val total: Long)

  private fun rangeComponents(header: String): RangeComponents? {
    val fields = header.split(" ").filter { it.isNotEmpty() }
    if (fields.size != 2 || fields[0].lowercase() != "bytes") return null
    val rangeTotal = fields[1].split("/").filter { it.isNotEmpty() }
    if (rangeTotal.size != 2) return null
    val total = rangeTotal[1].toLongOrNull() ?: return null
    if (total <= 0) return null
    val bounds = rangeTotal[0].split("-").filter { it.isNotEmpty() }
    if (bounds.size != 2) return null
    val start = bounds[0].toLongOrNull() ?: return null
    val end = bounds[1].toLongOrNull() ?: return null
    if (start < 0 || end < start || end >= total) return null
    return RangeComponents(start, end, total)
  }

  fun sameOrigin(first: String, second: String): Boolean {
    val a = first.toHttpUrlOrNull() ?: return false
    val b = second.toHttpUrlOrNull() ?: return false
    return sameOrigin(a, b)
  }

  // httpurl fills in the scheme's default port, like the swift fallback to 443 or 80.
  fun sameOrigin(first: HttpUrl, second: HttpUrl): Boolean =
    first.scheme.lowercase() == second.scheme.lowercase() &&
      first.host.lowercase() == second.host.lowercase() &&
      first.port == second.port &&
      second.username.isEmpty() && second.password.isEmpty()

  fun isValidRequest(request: Request, account: DownloadAccount, sourceID: String, delivery: DownloadDelivery): Boolean =
    when (delivery) {
      DownloadDelivery.serverFile -> isOriginalRequest(request, account, sourceID)
      DownloadDelivery.authorizedRemote -> isAuthorizedRemoteRequest(request)
    }

  fun isValidResponseURL(url: String, account: DownloadAccount, delivery: DownloadDelivery): Boolean =
    when (delivery) {
      DownloadDelivery.serverFile -> sameOrigin(account.server, url)
      DownloadDelivery.authorizedRemote -> url.toHttpUrlOrNull()?.let { isHTTPSWithoutUserInfo(it) } ?: false
    }

  fun isAuthorizedRemoteRequest(request: Request, allowRange: Boolean = false): Boolean {
    if (!isHTTPSWithoutUserInfo(request.url) || request.method != "GET" || request.body != null ||
      (!allowRange && request.header("Range") != null)
    ) {
      return false
    }
    // The signed URL is all authorization the remote host needs. Limit
    // caller-supplied headers rather than risking a Jellyfin credential
    // under a header name that we did not anticipate.
    val publicHeaders = setOf("accept", "accept-encoding", "user-agent", "cache-control")
    val resumeHeaders = setOf("range", "if-range", "if-match", "if-unmodified-since")
    return request.headers.names().all {
      val name = it.lowercase()
      name in publicHeaders || (allowRange && name in resumeHeaders)
    }
  }

  private fun isHTTPSWithoutUserInfo(url: HttpUrl): Boolean =
    url.scheme.lowercase() == "https" && url.host.isNotEmpty() &&
      url.username.isEmpty() && url.password.isEmpty() && url.fragment == null

  fun isOriginalRequest(request: Request, account: DownloadAccount, sourceID: String): Boolean {
    val url = request.url
    val server = account.server.toHttpUrlOrNull() ?: return false
    val scheme = url.scheme.lowercase()
    if (!sameOrigin(server, url) || !(scheme == "https" || scheme == "http") ||
      url.encodedQuery != null || url.fragment != null ||
      request.method != "GET" || request.header("Range") != null
    ) {
      return false
    }
    val expected = server.downloadAppendingPath("Items/$sourceID/Download")
    return expected.encodedPath == url.encodedPath
  }
}

/**
 * Appends path segments the way Swift's `URL.appending(path:)` does: a trailing
 * slash on the base does not produce an empty segment.
 */
internal fun HttpUrl.downloadAppendingPath(path: String): HttpUrl =
  newBuilder().addPathSegments(path.trimStart('/')).build()

/** The server address with a path appended, or null when the address is not a web URL. */
internal fun downloadAppendingPath(server: String, path: String): HttpUrl? =
  server.toHttpUrlOrNull()?.downloadAppendingPath(path)
