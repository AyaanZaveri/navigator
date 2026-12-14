package app.navigator.ask.engine

import app.navigator.core.send
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Keeps the open model's file in app-private storage (`filesDir/ask-models/`).
 * A download writes `<file>.part`, resumes it with an HTTP range when the
 * server allows, checks the size and SHA-256, then renames it into place,
 * so a model file that exists is always complete.
 *
 * Plain JVM code (no Android types), so the JVM tests run it against a
 * local server.
 */
class AskModelStore(
  /** The folder that holds the model files. Created on first use. */
  val directory: File,
  http: OkHttpClient,
  /** Free bytes on the volume that holds [directory]; a test can pass a fake. */
  private val freeBytes: (File) -> Long = { it.usableSpace },
) {
  // a model is hundreds of MB: no call timeout, and a longer gap between packets than
  // the shared client's 15 s. newBuilder keeps the shared connection pool.
  private val http: OkHttpClient = http.newBuilder().callTimeout(0, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

  /** The complete model file (it may not exist). */
  fun file(spec: AskOpenModelSpec): File = File(directory, spec.fileName)

  private fun partFile(spec: AskOpenModelSpec): File = File(directory, spec.fileName + PART_SUFFIX)

  /** True when the complete file is on the device. */
  fun isDownloaded(spec: AskOpenModelSpec): Boolean = file(spec).let { it.isFile && it.length() == spec.bytes }

  /**
   * Downloads [spec] into place. Reports progress as (downloaded, total)
   * bytes from the IO thread that writes the file. Resumes a `.part` file left by an
   * earlier failed attempt. Throws [AskModelDownloadException] for a
   * failure the person can act on; cancelling stops the transfer and
   * keeps the partial file (call [deletePartial] to drop it).
   */
  suspend fun download(spec: AskOpenModelSpec, onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }) {
    if (isDownloaded(spec)) {
      onProgress(spec.bytes, spec.bytes)
      return
    }
    withContext(Dispatchers.IO) { directory.mkdirs() }
    val part = partFile(spec)
    var offset = withContext(Dispatchers.IO) { part.length().takeIf { part.isFile && it <= spec.bytes } ?: 0L }
    if (offset == 0L) withContext(Dispatchers.IO) { part.delete() }

    // the file plus room for the app to keep working; checked again if the server ignores the range
    checkSpace(spec, alreadyDownloaded = offset)

    val request =
      Request.Builder()
        .url(spec.url)
        .apply { if (offset > 0) header("Range", "bytes=$offset-") }
        .build()
    val response =
      try {
        http.send(request)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: IOException) {
        throw AskModelDownloadException(AskModelDownloadException.Kind.network, error)
      }
    response.use {
      when {
        response.code == 206 && offset > 0 -> Unit
        response.isSuccessful -> {
          // the server sent the whole file: start over
          if (offset > 0) {
            offset = 0
            withContext(Dispatchers.IO) { part.delete() }
            checkSpace(spec, alreadyDownloaded = 0)
          }
        }
        response.code == 416 -> {
          // the partial file does not match the server's file any more
          withContext(Dispatchers.IO) { part.delete() }
          throw AskModelDownloadException(AskModelDownloadException.Kind.network, IOException("HTTP 416"))
        }
        else -> throw AskModelDownloadException(AskModelDownloadException.Kind.network, IOException("HTTP ${response.code}"))
      }
      withContext(Dispatchers.IO) {
        val digest = spec.sha256?.let { MessageDigest.getInstance("SHA-256") }
        // a resumed file hashes its first part again, since the digest cannot be stored
        if (digest != null && offset > 0) hashPrefix(part, offset, digest)
        writeBody(response.body.byteStream(), part, offset, spec.bytes, digest, onProgress)
        verifyAndMove(spec, part, digest)
      }
    }
  }

  private suspend fun checkSpace(spec: AskOpenModelSpec, alreadyDownloaded: Long) {
    val needed = spec.bytes - alreadyDownloaded + FREE_SPACE_MARGIN_BYTES
    val free = withContext(Dispatchers.IO) { freeBytes(directory) }
    if (free < needed) throw AskModelDownloadException(AskModelDownloadException.Kind.noSpace, neededBytes = needed)
  }

  // a CoroutineScope receiver so the copy loop stops when the download is cancelled
  private fun CoroutineScope.writeBody(
    body: java.io.InputStream,
    part: File,
    startOffset: Long,
    total: Long,
    digest: MessageDigest?,
    onProgress: (Long, Long) -> Unit,
  ) {
    var written = startOffset
    var lastReport = -1L
    RandomAccessFile(part, "rw").use { output ->
      output.setLength(startOffset)
      output.seek(startOffset)
      val buffer = ByteArray(BUFFER_BYTES)
      while (true) {
        ensureActive()
        val count =
          try {
            body.read(buffer)
          } catch (error: IOException) {
            throw AskModelDownloadException(AskModelDownloadException.Kind.network, error)
          }
        if (count < 0) break
        if (written + count > total) {
          throw AskModelDownloadException(AskModelDownloadException.Kind.corrupt, IOException("more bytes than expected"))
        }
        output.write(buffer, 0, count)
        digest?.update(buffer, 0, count)
        written += count
        // a report per 256 KB keeps the state flow from churning on every 64 KB read
        if (written - lastReport >= REPORT_EVERY_BYTES || written == total) {
          lastReport = written
          onProgress(written, total)
        }
      }
    }
    if (written != total) {
      // the connection ended early: keep the part file so the next attempt resumes
      throw AskModelDownloadException(AskModelDownloadException.Kind.network, IOException("ended at $written of $total bytes"))
    }
  }

  private fun verifyAndMove(spec: AskOpenModelSpec, part: File, digest: MessageDigest?) {
    if (part.length() != spec.bytes) {
      part.delete()
      throw AskModelDownloadException(AskModelDownloadException.Kind.corrupt, IOException("size ${part.length()} != ${spec.bytes}"))
    }
    if (digest != null) {
      val hex = digest.digest().joinToString("") { "%02x".format(it) }
      if (!hex.equals(spec.sha256, ignoreCase = true)) {
        part.delete()
        throw AskModelDownloadException(AskModelDownloadException.Kind.corrupt, IOException("sha256 $hex"))
      }
    }
    val target = file(spec)
    if (!part.renameTo(target)) {
      throw AskModelDownloadException(AskModelDownloadException.Kind.network, IOException("rename failed"))
    }
  }

  private fun hashPrefix(part: File, length: Long, digest: MessageDigest) {
    part.inputStream().use { input ->
      val buffer = ByteArray(BUFFER_BYTES)
      var remaining = length
      while (remaining > 0) {
        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (count < 0) break
        digest.update(buffer, 0, count)
        remaining -= count
      }
    }
  }

  /** Deletes a partial download, after the person cancelled it. */
  suspend fun deletePartial(spec: AskOpenModelSpec): Unit = withContext(Dispatchers.IO) { partFile(spec).delete() }

  /** Deletes the model file and any partial download. */
  suspend fun delete(spec: AskOpenModelSpec): Unit =
    withContext(Dispatchers.IO) {
      file(spec).delete()
      partFile(spec).delete()
    }

  /**
   * Deletes files of models other than [keep], such as an older model an
   * app update replaced, so they do not hold storage forever.
   */
  suspend fun deleteOthers(keep: AskOpenModelSpec): Unit =
    withContext(Dispatchers.IO) {
      val kept = setOf(keep.fileName, keep.fileName + PART_SUFFIX)
      directory.listFiles()?.filter { it.isFile && it.name !in kept }?.forEach { it.delete() }
    }

  companion object {
    /** Room left for the app and the system after the model is on disk. */
    const val FREE_SPACE_MARGIN_BYTES: Long = 200L * 1024L * 1024L
    private const val PART_SUFFIX = ".part"
    private const val BUFFER_BYTES = 64 * 1024
    private const val REPORT_EVERY_BYTES = 256L * 1024L

    /** `filesDir/ask-models`. */
    fun directory(filesDir: File): File = File(filesDir, "ask-models")
  }
}

/** A model download failed in a way the person can act on. */
class AskModelDownloadException(
  val kind: Kind,
  cause: Throwable? = null,
  /** For [Kind.noSpace]: the free bytes the download needs. */
  val neededBytes: Long = 0,
) : Exception("${kind.name}${cause?.message?.let { ": $it" } ?: ""}", cause) {
  enum class Kind {
    /** The connection failed or ended early. Trying again resumes. */
    network,

    /** Not enough free storage. */
    noSpace,

    /** The file did not match its size or checksum. It was deleted. */
    corrupt,
  }
}
