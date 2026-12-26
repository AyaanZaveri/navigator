package app.navigator.player

import android.media.MediaExtractor
import android.media.MediaFormat
import app.navigator.core.LiveStream
import app.navigator.core.NavigatorHttp
import app.navigator.core.PlayerVideoFacts
import app.navigator.core.closingOnCancel
import app.navigator.core.player.HLSOutline
import app.navigator.core.player.TransportFrames
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

// parity: browse.live-versions
/**
 * Reads the first seconds of a live stream to learn its picture, without
 * playing it. Port of `StreamMeter.swift`. The connection is closed when
 * [measure] returns. [folder] holds the sample while the platform reads
 * the size from it, and the sample never outlives the call.
 */
class StreamMeter(http: OkHttpClient = NavigatorHttp.default, private val folder: File) {
  // a stream can take its time, so the call has its own limits and no others.
  private val client = http.newBuilder()
    .connectTimeout(REQUEST_SECONDS, TimeUnit.SECONDS)
    .readTimeout(REQUEST_SECONDS, TimeUnit.SECONDS)
    .callTimeout(0, TimeUnit.SECONDS)
    .build()

  /** A stream may take longer to start than a list does. */
  private val patient = client.newBuilder().readTimeout(START_SECONDS, TimeUnit.SECONDS).build()

  /** The picture of a stream, or null when it does not say. Throws when no stream comes. */
  suspend fun measure(stream: LiveStream): PlayerVideoFacts? = withContext(Dispatchers.IO) {
    if (!stream.isPlaylist) return@withContext video(stream.url, stream)
    var url = stream.url
    // a list of versions, then the list of one version's segments.
    repeat(2) {
      val (text, at) = client.newCall(request(url, stream)).closingOnCancel { call ->
        call.execute().use { response ->
          if (!response.isSuccessful) throw IOException("bad server response ${response.code}")
          // a relative address counts from where the playlist really came from.
          response.body.string() to response.request.url.toString()
        }
      }
      val outline = HLSOutline(text, at) ?: return@withContext null
      outline.segment?.let { return@withContext video(it, stream) }
      val best = outline.best ?: return@withContext null
      val rate = best.frameRate
      if (best.height > 0 && rate != null) return@withContext PlayerVideoFacts(best.width, best.height, rate, isCounted = true)
      url = best.url
    }
    null
  }

  private fun request(url: String, stream: LiveStream): Request {
    val builder = Request.Builder().url(url)
    // the headers can hold a sign-in, which is for the stream's own server only.
    val from = stream.url.toHttpUrlOrNull()
    val to = url.toHttpUrlOrNull()
    if (from != null && to != null && from.scheme == to.scheme && from.host == to.host && from.port == to.port) {
      for ((name, value) in stream.headers) builder.header(name, value)
    }
    return builder.build()
  }

  private suspend fun video(url: String, stream: LiveStream): PlayerVideoFacts? {
    folder.mkdirs()
    // the platform reads the size from a file. one connection is all a provider has to give.
    val file = File(folder, "sample-${UUID.randomUUID()}")
    try {
      return probe(file, sample(request(url, stream), file))
    } finally {
      file.delete()
    }
  }

  /** Writes the start of the stream to [file]. Gives the counted rate, or null when the pictures could not be counted. */
  private suspend fun sample(request: Request, file: File): Double? = patient.newCall(request).closingOnCancel { call ->
    val frames = TransportFrames()
    var total = 0L
    try {
      call.execute().use { response ->
        // an error page is no video.
        if (!response.isSuccessful) throw IOException("bad server response ${response.code}")
        // a slow start takes nothing from the time to count.
        var deadline: Long? = null
        val buffer = ByteArray(CHUNK)
        FileOutputStream(file).use { output ->
          val input = response.body.byteStream()
          while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            frames.read(buffer, count)
            total += count
            if (frames.isDone || total >= (if (frames.isEmpty) HEADER_LIMIT else LIMIT)) break
            // a slow stream runs out of time with enough to look at.
            val end = deadline ?: (System.nanoTime() + TimeUnit.SECONDS.toNanos(PATIENCE_SECONDS)).also { deadline = it }
            if (System.nanoTime() > end) break
          }
        }
      }
    } catch (error: IOException) {
      // a timeout with data in hand is still enough.
      if (total == 0L || error !is InterruptedIOException) throw error
    } finally {
      call.cancel()
    }
    if (total == 0L) throw IOException("the stream is empty")
    frames.rate
  }

  /** Reads the size from the sample. */
  private fun probe(file: File, rate: Double?): PlayerVideoFacts? {
    val extractor = MediaExtractor()
    try {
      extractor.setDataSource(file.absolutePath)
      for (index in 0 until extractor.trackCount) {
        val format = extractor.getTrackFormat(index)
        if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") != true) continue
        val width = format.integer(MediaFormat.KEY_WIDTH) ?: continue
        val height = format.integer(MediaFormat.KEY_HEIGHT) ?: continue
        if (height <= 0) continue
        val own = format.integer(MediaFormat.KEY_FRAME_RATE)?.toDouble()?.takeIf { it > 0 }
        return PlayerVideoFacts(width, height, rate ?: own, isCounted = rate != null)
      }
      return null
    } catch (_: Exception) {
      return null
    } finally {
      extractor.release()
    }
  }

  private fun MediaFormat.integer(key: String): Int? = if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

  private companion object {
    /** Some seconds of a 4K channel. Most channels need 1 to 3 MB. */
    const val LIMIT = 16 shl 20

    /** A stream whose pictures can't be counted only has to show its header. */
    const val HEADER_LIMIT = 4 shl 20

    /** How long a stream may take to start. Some 4K channels need 10 seconds. */
    const val START_SECONDS = 20L

    /** Then how long it may take to show enough pictures. */
    const val PATIENCE_SECONDS = 12L
    const val REQUEST_SECONDS = 10L
    const val CHUNK = 64 shl 10
  }
}
