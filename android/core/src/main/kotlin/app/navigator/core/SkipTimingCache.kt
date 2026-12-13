package app.navigator.core

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * The online skip timing answers last read, on disk, shared by the
 * providers. It keeps each provider's response body, not the segments, so
 * a hit is parsed again and checked against the exact runtime of the file
 * that plays. Answers with segments are kept 30 days and empty answers 3
 * days. Failures are never saved. One small JSON file in the cache
 * directory, like `StartupCache`.
 *
 * An actor in Swift: a Mutex guards its state and every method suspends.
 */
public class SkipTimingCache(
  private val directory: File,
  private val now: () -> Instant = { Instant.now() },
) {
  /** Provider, ID, season, episode and runtime rounded to 10 seconds. */
  @Serializable
  public data class Key private constructor(
    val source: SkipSegment.Source,
    /** The ID the request used, such as "tvdb:81189" or "tt0903747". */
    val id: String,
    val season: Int?,
    val episode: Int?,
    /** The runtime in seconds, rounded to the nearest 10. */
    val runtime: Int,
  ) {
    public constructor(source: SkipSegment.Source, id: String, season: Int?, episode: Int?, durationSeconds: Double) :
      this(source, id, season, episode, roundedRuntime(durationSeconds))

    public companion object {
      internal fun roundedRuntime(seconds: Double): Int {
        if (!seconds.isFinite() || !(seconds > 0)) return 0
        // swift's rounded() rounds half away from zero; the value is positive here.
        return Math.round(seconds / 10).toInt() * 10
      }
    }
  }

  /**
   * A saved answer. `body` is null when the provider had nothing (404 or
   * an empty body).
   */
  @Serializable
  public class Entry internal constructor(
    @Serializable(with = BodySerializer::class)
    public val body: ByteArray?,
    public val hasSegments: Boolean,
    @Serializable(with = InstantSerializer::class)
    public val savedAt: Instant,
  ) {
    override fun equals(other: Any?): Boolean =
      other is Entry &&
        (if (body == null) other.body == null else other.body != null && body.contentEquals(other.body)) &&
        hasSegments == other.hasSegments &&
        savedAt == other.savedAt

    override fun hashCode(): Int = listOf(body?.contentHashCode(), hasSegments, savedAt).hashCode()

    override fun toString(): String = "Entry(body=${body?.size} bytes, hasSegments=$hasSegments, savedAt=$savedAt)"
  }

  @Serializable
  private data class Record(val key: Key, val entry: Entry)

  private val mutex = Mutex()

  /** The file's records, newest first, read on first use. */
  private var records: List<Record>? = null

  private val file: File get() = File(directory, "timings.json")

  /** The saved answer for this key, or null when there is none or it expired. */
  public suspend fun entry(key: Key): Entry? = mutex.withLock {
    val time = now()
    load().firstOrNull { it.key == key && valid(it, time) }?.entry
  }

  /**
   * Saves an answer. A body over 16 KB is not saved. Keeps the newest
   * 500 answers.
   */
  public suspend fun save(body: ByteArray?, key: Key, hasSegments: Boolean): Unit = mutex.withLock {
    if (body != null && body.size > maxBodyBytes) return@withLock
    val time = now()
    var saved = load().filter { it.key != key && valid(it, time) }
    saved = listOf(Record(key, Entry(body, hasSegments, time))) + saved
    saved = saved.take(maxEntries)
    var data = encode(saved)
    while (data.size > maxFileBytes && saved.isNotEmpty()) {
      saved = saved.dropLast(maxOf(1, saved.size / 8))
      data = encode(saved)
    }
    records = saved
    withContext(Dispatchers.IO) {
      directory.mkdirs()
      writeAtomically(data)
    }
  }

  public suspend fun removeAll(): Unit = mutex.withLock {
    records = emptyList()
    withContext(Dispatchers.IO) {
      if (file.exists() && !file.delete()) throw java.io.IOException("Could not remove ${file.path}")
    }
  }

  private fun encode(records: List<Record>): ByteArray =
    NavigatorJson.encodeToString(ListSerializer(Record.serializer()), records).toByteArray(Charsets.UTF_8)

  private fun writeAtomically(data: ByteArray) {
    val temporary = File.createTempFile("timings", ".tmp", directory)
    try {
      temporary.writeBytes(data)
      Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
      temporary.delete()
    }
  }

  private suspend fun load(): List<Record> {
    records?.let { return it }
    val loaded = withContext(Dispatchers.IO) {
      runCatching {
        if (!file.isFile || file.length() > maxFileBytes) return@runCatching null
        NavigatorJson.decodeFromString(ListSerializer(Record.serializer()), file.readText(Charsets.UTF_8))
      }.getOrNull()
    } ?: emptyList()
    records = loaded
    return loaded
  }

  /** Swift's `Data` encodes as base64 text; this keeps the file compact the same way. */
  internal object BodySerializer : KSerializer<ByteArray> {
    override val descriptor: SerialDescriptor =
      PrimitiveSerialDescriptor("app.navigator.core.SkipTimingCache.Body", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ByteArray) {
      encoder.encodeString(Base64.getEncoder().encodeToString(value))
    }

    override fun deserialize(decoder: Decoder): ByteArray = Base64.getDecoder().decode(decoder.decodeString())
  }

  internal object InstantSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
      PrimitiveSerialDescriptor("app.navigator.core.SkipTimingCache.Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) {
      encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
  }

  public companion object {
    @Volatile private var configured: SkipTimingCache? = null

    /**
     * The app-wide cache. Swift keeps it in Caches/Navigator/SkipTimings;
     * the app calls `configureShared` at launch with its cache directory.
     */
    public val shared: SkipTimingCache
      get() = configured ?: error(
        "SkipTimingCache.shared is not configured. Call SkipTimingCache.configureShared(directory) at app launch.",
      )

    /** Sets the directory of `shared`, such as `File(context.cacheDir, "Navigator/SkipTimings")`. */
    public fun configureShared(directory: File) {
      configured = SkipTimingCache(directory)
    }

    public const val hitLifetime: Double = 30.0 * 24 * 60 * 60
    public const val missLifetime: Double = 3.0 * 24 * 60 * 60

    /**
     * TheIntroDB's terms allow only temporary client-side caching for
     * performance, so its answers last one day, found or not.
     */
    public const val theIntroDBLifetime: Double = 24.0 * 60 * 60

    /** How long an answer from this source stays valid, in seconds. */
    public fun lifetime(source: SkipSegment.Source, hasSegments: Boolean): Double {
      if (source == SkipSegment.Source.theIntroDB) return theIntroDBLifetime
      return if (hasSegments) hitLifetime else missLifetime
    }

    internal const val maxEntries: Int = 500
    internal const val maxBodyBytes: Int = 16 * 1024
    internal const val maxFileBytes: Int = 1_000_000

    private fun valid(record: Record, now: Instant): Boolean {
      val entry = record.entry
      val lifetime = lifetime(record.key.source, entry.hasSegments)
      return entry.savedAt > now.minusNanos((lifetime * 1_000_000_000).toLong()) &&
        !entry.savedAt.isAfter(now.plusSeconds(60))
    }
  }
}
