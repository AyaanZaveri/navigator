package app.navigator.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import okhttp3.Call
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request

// parity: browse.live-tv
/**
 * A live channel written to disk while it arrives, so the viewer can pause
 * and go back. The player reads the files, not the network: ExoPlayer has no
 * rewind for a plain live stream, and keeps only what fits in memory.
 *
 * It keeps the last [KEEP_SECONDS], or less when storage is short, and
 * deletes the files on [close].
 */
internal class LiveRecording(
  http: OkHttpClient,
  private val url: String,
  private val headers: Map<String, String>,
  parent: File,
  private val userAgent: String,
  private val maxBytes: Long = budget(parent),
  private val partBytes: Long = 8L shl 20,
) : Closeable {
  /** What the address turned out to be. Only [transport] is recorded. */
  enum class Kind { transport, playlist, other }

  // a live answer never ends, so only silence counts as a fault. nothing of it belongs in the shared cache.
  private val http = http.newBuilder().cache(null).callTimeout(0, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
  private val folder = File(parent, UUID.randomUUID().toString())
  private val lock = Object()
  private val index = TransportStreamIndex()

  /** The files, oldest first, by the byte each starts at. */
  private val parts = ArrayDeque<Part>()
  private var end = 0L
  private var finished = false
  private var closed = false
  @Volatile private var call: Call? = null

  private class Part(val start: Long, val file: File)

  /** Set when the first bytes arrive, or failed when the address does not answer. */
  val kind = CompletableDeferred<Kind>()

  fun start() {
    thread(name = "live-recording", isDaemon = true) { record() }
  }

  private fun record() {
    try {
      val request = Request.Builder().url(url).header("User-Agent", userAgent).apply {
        headers.toHeaders().forEach { (name, value) -> header(name, value) }
      }.build()
      val call = http.newCall(request).also { this.call = it }
      if (synchronized(lock) { closed }) return
      call.execute().use { response ->
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        val source = response.body.source()
        source.request(TransportStreamIndex.PACKET * 2L)
        val head = ByteArray(TransportStreamIndex.PACKET * 2)
        val count = source.peek().read(head).coerceAtLeast(0)
        val found = kind(head.copyOf(count), response.header("Content-Type"))
        kind.complete(found)
        if (found != Kind.transport) return
        folder.mkdirs()
        val buffer = ByteArray(64 shl 10)
        var file: RandomAccessFile? = null
        try {
          while (true) {
            val read = source.read(buffer)
            if (read < 0) break
            val current = file
            if (current == null || current.filePointer >= partBytes) {
              current?.close()
              file = nextPart() ?: return
            }
            file!!.write(buffer, 0, read)
            if (!keep(buffer, read)) return
          }
        } finally {
          file?.close()
        }
      }
    } catch (error: IOException) {
      kind.completeExceptionally(error)
    } catch (error: IllegalArgumentException) {
      // an address or a header okhttp refuses.
      kind.completeExceptionally(IOException("Bad address", error))
    } finally {
      synchronized(lock) {
        finished = true
        lock.notifyAll()
        if (closed) folder.deleteRecursively()
      }
    }
  }

  private fun nextPart(): RandomAccessFile? = synchronized(lock) {
    if (closed) return null
    val part = Part(end, File(folder, "$end.ts"))
    parts.addLast(part)
    RandomAccessFile(part.file, "rw")
  }

  /** Counts new bytes in and drops the oldest file when there is too much. False once closed. */
  private fun keep(buffer: ByteArray, count: Int): Boolean = synchronized(lock) {
    if (closed) return false
    index.feed(buffer, count, end)
    end += count
    while (parts.size > 2 && (end - parts.first().start > maxBytes || index.edge - index.start > KEEP_SECONDS)) {
      // a reader that has it open keeps its copy until it is done.
      parts.removeFirst().file.delete()
      index.dropBefore(parts.first().start)
    }
    lock.notifyAll()
    true
  }

  /** The times that can be played, in seconds from the start of the channel. */
  val range: ClosedFloatingPointRange<Double>
    get() = synchronized(lock) { index.start..maxOf(index.start, index.edge) }

  /** The stream's clock jumped, so only a new load can follow it. */
  val broken: Boolean get() = synchronized(lock) { index.broken }

  private fun seekPoint(timeUs: Long): SeekPoint = synchronized(lock) {
    val (seconds, offset) = index.point(timeUs / 1_000_000.0) ?: (0.0 to (parts.firstOrNull()?.start ?: 0L))
    SeekPoint((seconds * 1_000_000).toLong().coerceIn(0, maxOf(0, timeUs)), offset)
  }

  override fun close() {
    call?.cancel()
    synchronized(lock) {
      if (closed) return
      closed = true
      lock.notifyAll()
      // the writer cleans up when it is still running.
      if (finished) folder.deleteRecursively()
    }
  }

  /** What the player reads. It waits at the end for more to arrive. */
  internal inner class Reader {
    private var file: RandomAccessFile? = null
    private var part: Part? = null

    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
      val (next, available) = synchronized(lock) {
        while (!closed && !finished && position >= end) {
          try {
            lock.wait()
          } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
          }
        }
        if (closed) throw IOException("The recording is closed")
        if (position >= end) return C.RESULT_END_OF_INPUT
        val found = parts.lastOrNull { it.start <= position } ?: throw IOException("This part is no longer recorded")
        val stop = parts.firstOrNull { it.start > position }?.start ?: end
        found to stop - position
      }
      if (part !== next) {
        close()
        file = RandomAccessFile(next.file, "r")
        part = next
      }
      val open = file!!
      open.seek(position - next.start)
      return open.read(buffer, offset, minOf(length.toLong(), available).toInt())
    }

    fun close() {
      file?.close()
      file = null
      part = null
    }
  }

  // MARK: Media3

  /** The recording as something ExoPlayer can play and seek in. */
  @OptIn(UnstableApi::class)
  fun mediaSource(item: androidx.media3.common.MediaItem): MediaSource =
    ProgressiveMediaSource.Factory({ RecordingDataSource() }, ExtractorsFactory { arrayOf(liveExtractor()) })
      // the file does not heal by reading it again; the player opens the channel anew.
      .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
      .createMediaSource(item)

  @OptIn(UnstableApi::class)
  private fun liveExtractor(): Extractor {
    val extractor = DefaultExtractorsFactory()
      // many channels never send a full keyframe, only frames a decoder can recover from.
      .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)
      // most channels hide their captions in the picture and never say so, so the player asks for them.
      .setTsSubtitleFormats(listOf(Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).setAccessibilityChannel(1).build()))
      .createExtractors().first { it.underlyingImplementation is TsExtractor }
    return object : ForwardingExtractor(extractor) {
      override fun init(output: ExtractorOutput) = super.init(object : ForwardingExtractorOutput(output) {
        // a transport stream with no length says it cannot seek; the recording can.
        override fun seekMap(seekMap: SeekMap) = super.seekMap(RecordingSeekMap())
      })
    }
  }

  @OptIn(UnstableApi::class)
  private inner class RecordingSeekMap : SeekMap {
    override fun isSeekable() = true

    override fun getDurationUs() = C.TIME_UNSET

    override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(seekPoint(timeUs))
  }

  @OptIn(UnstableApi::class)
  private inner class RecordingDataSource : BaseDataSource(/* isNetwork = */ false), DataSource {
    private val reader = Reader()
    private var position = 0L
    private var spec: DataSpec? = null

    override fun open(dataSpec: DataSpec): Long {
      transferInitializing(dataSpec)
      spec = dataSpec
      position = dataSpec.position
      transferStarted(dataSpec)
      return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
      if (length == 0) return 0
      val count = reader.read(position, buffer, offset, length)
      if (count > 0) {
        position += count
        bytesTransferred(count)
      }
      return count
    }

    override fun getUri(): Uri? = spec?.uri

    override fun close() {
      reader.close()
      if (spec != null) transferEnded()
      spec = null
    }
  }

  companion object {
    /** How far back a viewer can go, as `AetherPlayerEngine.liveRewindSeconds`. */
    const val KEEP_SECONDS = 1800.0

    /** At most 2 GB, and never more than a quarter of what is free. */
    fun budget(folder: File): Long {
      folder.mkdirs()
      return (folder.usableSpace / 4).coerceIn(48L shl 20, 2L shl 30)
    }

    fun kind(head: ByteArray, contentType: String?): Kind = when {
      TransportStreamIndex.matches(head) -> Kind.transport
      contentType?.contains("mpegurl", ignoreCase = true) == true || head.decodeToString().trimStart('﻿').startsWith("#EXTM3U") -> Kind.playlist
      else -> Kind.other
    }
  }
}
