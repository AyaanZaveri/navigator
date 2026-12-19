package app.navigator.player

import android.util.Log
import app.navigator.core.PlaybackChapter
import app.navigator.core.player.MatroskaChapters
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

// parity: player.chapters
/**
 * Chapters stored inside the file, for servers that send none. The iOS
 * player reads these through AVFoundation or FFmpeg; media3 has no chapter
 * api, so this reads the Matroska chapter list directly with a few small
 * range requests (or file reads for a download).
 */
object EmbeddedChapters {
  private const val LOG_TAG = "NavigatorChapters"

  /** True when [container] may hold Matroska chapters. Unknown containers are tried too. */
  fun mayHaveChapters(container: String?): Boolean {
    val name = container?.lowercase() ?: return true
    return name.contains("mkv") || name.contains("matroska") || name.contains("webm")
  }

  suspend fun read(url: String, headers: Map<String, String>, http: OkHttpClient): List<PlaybackChapter> = withContext(Dispatchers.IO) {
    try {
      val started = System.nanoTime()
      val localPath = MediaMetadataOriginSession.localFilePath(url)
      val chapters = if (localPath != null) {
        RandomAccessFile(localPath, "r").use { file -> MatroskaChapters.read(fileReader(file)) }
      } else if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
        val target = OriginRedirect.resolve(url, headers, http)
        MatroskaChapters.read(httpReader(target.url, target.headers, target.contentLength, http))
      } else {
        emptyList()
      }
      // the count and timing only, never the url: it carries the server key.
      Log.i(LOG_TAG, "embedded chapters: ${chapters.size} in ${(System.nanoTime() - started) / 1_000_000} ms (local=${localPath != null})")
      chapters
    } catch (t: Throwable) {
      if (t is CancellationException) throw t
      Log.w(LOG_TAG, "embedded chapters unavailable: ${t.javaClass.simpleName}")
      emptyList()
    }
  }

  private fun fileReader(file: RandomAccessFile) = MatroskaChapters.Reader { position, length ->
    val size = file.length()
    if (position >= size) return@Reader ByteArray(0)
    val buffer = ByteArray(min(length.toLong(), size - position).toInt())
    file.seek(position)
    file.readFully(buffer)
    buffer
  }

  private fun httpReader(url: String, headers: Map<String, String>, size: Long?, http: OkHttpClient) = MatroskaChapters.Reader { position, length ->
    if (size != null && position >= size) return@Reader ByteArray(0)
    val last = position + length - 1
    val request = Request.Builder()
      .url(url)
      .apply { headers.forEach { (name, value) -> header(name, value) } }
      .header("Range", "bytes=$position-${if (size != null) min(last, size - 1) else last}")
      .build()
    http.newCall(request).execute().use { response ->
      // a server that ignores the range sends the whole file: only its start is usable.
      if (response.code != 206 && !(response.code == 200 && position == 0L)) throw IOException("HTTP ${response.code}")
      val source = response.body.source()
      source.request(length.toLong())
      source.buffer.readByteArray(min(length.toLong(), source.buffer.size))
    }
  }
}
