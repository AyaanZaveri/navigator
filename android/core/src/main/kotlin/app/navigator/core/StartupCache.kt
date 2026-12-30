package app.navigator.core

import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
 * A library title page as it last loaded: the details, a show's seasons,
 * the episodes of the seasons it showed, the resume episode, the related
 * titles and a movie's collection. The page draws it at once and then
 * refreshes it from the server.
 */
@Serializable
public data class LibraryTitleSnapshot(
  val details: TitleDetails,
  val seasons: List<SeriesSeason> = emptyList(),
  val episodesBySeason: Map<Int, List<SeriesEpisode>> = emptyMap(),
  val resume: SeriesEpisode? = null,
  // defaults, so a page saved before these existed still opens.
  val related: List<MediaItem> = emptyList(),
  val collection: MovieCollection? = null,
)

/**
 * The last Home, titles and library title pages, saved as small JSON files
 * so the app can draw them at launch before any network work.
 *
 * An actor in Swift: a Mutex guards it and every method suspends. The app
 * sets the shared instance's directory at launch with `configureShared`.
 */
public class StartupCache(private val directory: File) {
  @Serializable
  public data class Scope private constructor(
    val server: String?,
    val userID: String?,
  ) {
    public constructor(session: StoredSession) : this(sanitizedServer(session.server), session.userID)

    public companion object {
      public val publicDiscovery: Scope = Scope(server = null, userID = null)

      // the account's address without credentials, query or fragment, like
      // URLComponents with user, password, query and fragment cleared.
      private fun sanitizedServer(server: String): String? =
        runCatching {
          val uri = URI(server)
          URI(uri.scheme, null, uri.host, uri.port, uri.path, null, null).toString()
        }.getOrNull()
    }
  }

  private class EntryTooLarge : Exception("The cache entry is too large.")

  private val mutex = Mutex()

  // the decoded titles file by revision, so repeated title(...) reads do not
  // read and decode it again. the mutex guards it; a write replaces it.
  private val titleRecords = HashMap<Int, List<TitleRecord>>()
  private val titlesChanged = HashSet<Int>()
  private val titleWrites = HashSet<Int>()
  private val titlesFile = Mutex()
  private var librarySaves = 0
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** The saved Home, or null when there is none, it expired or it belongs to another revision. */
  public suspend fun home(scope: Scope, titleRevision: Int = 0, now: Instant = Instant.now()): LibraryHomeContent? =
    mutex.withLock { loadHomeRecord(scope, titleRevision, now)?.content }

  public suspend fun saveHome(content: LibraryHomeContent, scope: Scope, titleRevision: Int = 0, now: Instant = Instant.now()): Unit =
    mutex.withLock {
      val previous = loadHomeRecord(scope, titleRevision, now)
      storeHomeRecord(
        HomeRecord(
          scope = scope,
          revision = titleRevision,
          updatedAt = now,
          content = content,
          hiddenEpisodeIDs = previous?.hiddenEpisodeIDs ?: emptyList(),
        ),
      )
    }

  internal suspend fun homeRecord(scope: Scope, titleRevision: Int, now: Instant = Instant.now()): HomeRecord? =
    mutex.withLock { loadHomeRecord(scope, titleRevision, now) }

  internal suspend fun saveHomeRecord(record: HomeRecord): Unit = mutex.withLock { storeHomeRecord(record) }

  private suspend fun loadHomeRecord(scope: Scope, titleRevision: Int, now: Instant): HomeRecord? {
    val value = read(file("home", scope, titleRevision), HomeRecord.serializer()) ?: return null
    if (value.scope != scope || value.revision != titleRevision || !valid(value.updatedAt, now)) return null
    return value
  }

  private suspend fun storeHomeRecord(record: HomeRecord) {
    val url = file("home", record.scope, record.revision)
    try {
      write(record, HomeRecord.serializer(), url)
    } catch (tooLarge: EntryTooLarge) {
      val compact = record.copy(content = record.content.copy(index = null))
      try {
        write(compact, HomeRecord.serializer(), url)
      } catch (stillTooLarge: EntryTooLarge) {
        // the rows matter more than their provider copies, which load again.
        write(compact.copy(details = null, cardArtwork = null), HomeRecord.serializer(), url)
      }
    }
  }

  public suspend fun title(imdbID: String, kind: CatalogKind, titleRevision: Int = 0, now: Instant = Instant.now()): CatalogTitle? =
    mutex.withLock {
      titles(titleRevision, now).firstOrNull { it.title.id == imdbID && it.title.kind == kind }?.title
    }

  /** The saved titles among these, by kind and IMDb ID, in one read. */
  internal suspend fun titles(
    keys: Set<Pair<CatalogKind, String>>,
    titleRevision: Int = 0,
    now: Instant = Instant.now(),
  ): List<CatalogTitle> = mutex.withLock {
    if (keys.isEmpty()) return@withLock emptyList()
    titles(titleRevision, now).map { it.title }.filter { (it.kind to it.id) in keys }
  }

  public suspend fun saveTitle(title: CatalogTitle, titleRevision: Int = 0, now: Instant = Instant.now()): Unit = mutex.withLock {
    if (!title.id.isIMDbID) return@withLock
    var records = titles(titleRevision, now)
    val existing = records.firstOrNull { it.title.id == title.id && it.title.kind == title.kind }
    records = records.filterNot { it.title.id == title.id && it.title.kind == title.kind }
    var merged = CatalogTitle.merge(existing?.title, title) ?: title
    if (encodedSize(merged, CatalogTitle.serializer()) > maxTitleBytes) {
      merged = merged.copy(episodes = null, seasons = null, people = null, castNames = null)
    }
    if (encodedSize(merged, CatalogTitle.serializer()) > maxTitleBytes) return@withLock
    records = (listOf(TitleRecord(updatedAt = now, title = merged)) + records).take(maxTitles)
    titleRecords[titleRevision] = records
    titlesChanged += titleRevision
    scheduleTitlesWrite(titleRevision)
  }

  /**
   * Writes the titles file once for all the titles saved close together. It
   * is up to 4 MB, and a screen of cards saves dozens of titles: a write for
   * each one kept every lookup waiting behind it. The caller holds the mutex.
   */
  private fun scheduleTitlesWrite(revision: Int) {
    if (!titleWrites.add(revision)) return
    scope.launch {
      delay(WRITE_DELAY)
      mutex.withLock { titleWrites -= revision }
      writeTitles(revision)
    }
  }

  /** Outside the main lock, so a lookup never waits for the encoding. */
  private suspend fun writeTitles(revision: Int): Unit = titlesFile.withLock {
    var records = mutex.withLock { if (titlesChanged.remove(revision)) titleRecords[revision] else null } ?: return@withLock
    val serializer = ListSerializer(TitleRecord.serializer())
    while (true) {
      val size = encodedSize(records, serializer)
      if (size <= maxTitlesFileBytes || records.size <= 1) break
      // drop the oldest share that is over the limit, not one title at a time.
      records = records.dropLast(maxOf(1, (records.size.toLong() * (size - maxTitlesFileBytes) / size).toInt()))
    }
    // a failed write only means the next launch loads these titles again.
    runCatchingCancellable { write(records, serializer, file("titles", Scope.publicDiscovery, revision), maxBytes = maxTitlesFileBytes) }
  }

  /** Writes what is still waiting, without the delay. */
  internal suspend fun flush() {
    for (revision in mutex.withLock { titlesChanged.toList() }) writeTitles(revision)
  }

  /**
   * The library title page last saved for this account and metadata
   * revision, by its Jellyfin item ID.
   */
  public suspend fun libraryTitle(id: String, scope: Scope, titleRevision: Int = 0, now: Instant = Instant.now()): LibraryTitleSnapshot? =
    mutex.withLock {
      read(libraryTitleFile(id, scope, titleRevision), LibraryTitleRecord.serializer())
        ?.takeIf { it.id == id && valid(it.updatedAt, now) }?.snapshot
    }

  /**
   * Saves a library title page. Keeps the most recent titles, one file each,
   * so a save writes one page and an opening page reads one. A page too large
   * to keep whole drops its episodes first.
   */
  public suspend fun saveLibraryTitle(
    snapshot: LibraryTitleSnapshot,
    id: String,
    scope: Scope,
    titleRevision: Int = 0,
    now: Instant = Instant.now(),
  ): Unit = mutex.withLock {
    var saved = snapshot
    if (encodedSize(saved, LibraryTitleSnapshot.serializer()) > maxLibraryTitleBytes) saved = saved.copy(episodesBySeason = emptyMap())
    if (encodedSize(saved, LibraryTitleSnapshot.serializer()) > maxLibraryTitleBytes) return@withLock
    write(
      LibraryTitleRecord(id = id, updatedAt = now, snapshot = saved),
      LibraryTitleRecord.serializer(),
      libraryTitleFile(id, scope, titleRevision),
    )
    librarySaves += 1
    if (librarySaves % 50 == 1) pruneLibraryTitles()
  }

  private fun libraryTitleFile(id: String, scope: Scope, revision: Int): File? =
    file("$LIBRARY_TITLE_PREFIX${id.sha256Hex().take(24)}", scope, revision)

  /**
   * What a tab showed first the last time, so it opens with that and not with
   * a skeleton while the server answers. [name] says which list.
   */
  // one place for every such list, so a new tab gets the age limit, the size limit and the sign-out for free.
  public suspend fun <T> screen(name: String, serializer: KSerializer<T>, scope: Scope, now: Instant = Instant.now()): T? =
    mutex.withLock {
      read(screenFile(name, scope), ScreenRecord.serializer(serializer))
        ?.takeIf { it.name == name && valid(it.updatedAt, now) }?.value
    }

  public suspend fun <T> saveScreen(value: T, name: String, serializer: KSerializer<T>, scope: Scope, now: Instant = Instant.now()): Unit =
    mutex.withLock {
      write(ScreenRecord(name = name, updatedAt = now, value = value), ScreenRecord.serializer(serializer), screenFile(name, scope))
    }

  public suspend fun removeScreen(name: String, scope: Scope): Unit = mutex.withLock {
    withContext(Dispatchers.IO) { screenFile(name, scope)?.delete() }
  }

  private fun screenFile(name: String, scope: Scope): File? {
    val hash = runCatching { key(scope) }.getOrNull() ?: return null
    // the account first, so a sign-out finds every list of it.
    return File(directory, "screen-$hash-${name.sha256Hex().take(24)}.json")
  }

  /**
   * Deletes the oldest pages past the limit, the single file older versions
   * kept every page in, and what is too old to use.
   */
  // the system never clears this folder, so an account or source nobody uses any more must not stay in it.
  private suspend fun pruneLibraryTitles(): Unit = withContext(Dispatchers.IO) {
    val oldest = System.currentTimeMillis() - (maxAge * 1_000).toLong()
    val (expired, files) = directory.listFiles().orEmpty()
      // card artwork stays usable for longer and drops its own old entries.
      .partition { it.name.startsWith("library-titles-") || (it.name != CardArtworkCache.fileName && it.lastModified() < oldest) }
    expired.forEach { it.delete() }
    files.filter { it.name.startsWith(LIBRARY_TITLE_PREFIX) }.map { it to it.lastModified() }
      .sortedByDescending { it.second }.drop(MAX_LIBRARY_TITLES).forEach { it.first.delete() }
  }

  /** Removes the saved Home and the other tabs' first screens. */
  public suspend fun clearHome(scope: Scope): Unit = mutex.withLock {
    val key = key(scope)
    val prefixes = listOf("home-$key-", "screen-$key-")
    withContext(Dispatchers.IO) {
      if (!directory.exists()) return@withContext
      val files = directory.listFiles() ?: throw IOException("Could not list ${directory.path}")
      for (file in files) {
        if (prefixes.any { file.name.startsWith(it) } && !file.delete()) throw IOException("Could not remove ${file.path}")
      }
    }
  }

  @Serializable
  internal data class HomeRecord(
    val scope: Scope,
    val revision: Int,
    @Serializable(with = InstantSerializer::class)
    val updatedAt: Instant,
    val content: LibraryHomeContent,
    val hiddenEpisodeIDs: List<String>,
    /**
     * Whether the discovery rows hold only library titles. Records saved
     * before this setting existed have none and were library only.
     */
    val libraryOnly: Boolean? = null,
    /**
     * The selected provider's copies of the hero and Continue Watching
     * titles, so a launch draws their artwork on the first frame instead of
     * the summary's and then a swap. Older records have none.
     */
    val details: List<CatalogTitle>? = null,
    /** Poster card artwork found for the rows, by `CardArtworkCache` key. */
    val cardArtwork: Map<String, CardArtwork>? = null,
  )

  @Serializable
  private data class TitleRecord(
    @Serializable(with = InstantSerializer::class)
    val updatedAt: Instant,
    val title: CatalogTitle,
  )

  @Serializable
  private data class LibraryTitleRecord(
    val id: String,
    @Serializable(with = InstantSerializer::class)
    val updatedAt: Instant,
    val snapshot: LibraryTitleSnapshot,
  )

  @Serializable
  private class ScreenRecord<T>(
    val name: String,
    @Serializable(with = InstantSerializer::class)
    val updatedAt: Instant,
    val value: T,
  )

  private suspend fun titles(revision: Int, now: Instant): List<TitleRecord> {
    val records = titleRecords[revision]
      ?: (
        read(file("titles", Scope.publicDiscovery, revision), ListSerializer(TitleRecord.serializer()), maxBytes = maxTitlesFileBytes)
          ?: emptyList()
        ).also { titleRecords[revision] = it }
    return records.filter { valid(it.updatedAt, now) && it.title.id.isIMDbID }
  }

  /** The SHA-256 of the scope's JSON with sorted keys, so file names carry no account details. */
  private fun key(scope: Scope): String =
    // the properties are declared in sorted order (server, userID), matching .sortedKeys.
    NavigatorJson.encodeToString(Scope.serializer(), scope).sha256Hex()

  private fun file(name: String, scope: Scope, revision: Int): File? {
    val hash = runCatching { key(scope) }.getOrNull() ?: return null
    return File(directory, "$name-$hash-$revision.json")
  }

  private fun <T> encodedSize(value: T, serializer: KSerializer<T>): Int =
    NavigatorJson.encodeToString(serializer, value).toByteArray(Charsets.UTF_8).size

  private suspend fun <T> read(url: File?, serializer: KSerializer<T>, maxBytes: Int = maxFileBytes): T? {
    if (url == null) return null
    return withContext(Dispatchers.IO) {
      runCatching {
        if (!url.isFile || url.length() > maxBytes) return@runCatching null
        NavigatorJson.decodeFromString(serializer, url.readText(Charsets.UTF_8))
      }.getOrNull()
    }
  }

  private suspend fun <T> write(value: T, serializer: KSerializer<T>, url: File?, maxBytes: Int = maxFileBytes) {
    if (url == null) throw IOException("The cache file name is invalid.")
    val data = NavigatorJson.encodeToString(serializer, value).toByteArray(Charsets.UTF_8)
    if (data.size > maxBytes) throw EntryTooLarge()
    withContext(Dispatchers.IO) {
      directory.mkdirs()
      val temporary = File.createTempFile(url.name, ".tmp", directory)
      try {
        temporary.writeBytes(data)
        Files.move(temporary.toPath(), url.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
      } finally {
        temporary.delete()
      }
    }
  }

  internal object InstantSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
      PrimitiveSerialDescriptor("app.navigator.core.StartupCache.Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) {
      encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
  }

  public companion object {
    @Volatile private var configured: StartupCache? = null

    /**
     * The app-wide cache. Swift keeps it in Application Support; the app
     * calls `configureShared` at launch with its directory.
     */
    public val shared: StartupCache
      get() = configured ?: error(
        "StartupCache.shared is not configured. Call StartupCache.configureShared(directory) at app launch.",
      )

    /**
     * Sets the directory of `shared`, such as `File(context.noBackupFilesDir, "Navigator/Startup")`.
     * [previous] is where older versions kept the files. They move once.
     */
    // not the cache folder: android empties that every minute while storage is low, and then each
    // launch had no saved home to draw and showed the skeleton until the server had answered.
    public fun configureShared(directory: File, previous: File? = null) {
      if (previous != null) move(previous, directory)
      configured = StartupCache(directory)
      // card artwork keeps its own file beside the home records and starts loading now.
      CardArtworkCache.shared.configure(File(directory, CardArtworkCache.fileName))
    }

    /** Both folders are on the app's own volume, so this is a rename. A failure only means one slower launch. */
    internal fun move(previous: File, directory: File) {
      if (directory.exists() || !previous.isDirectory) return
      directory.absoluteFile.parentFile?.mkdirs()
      previous.renameTo(directory)
    }

    /** How long a saved entry stays usable, in seconds. */
    public const val maxAge: Double = 7.0 * 24 * 60 * 60

    internal const val MAX_LIBRARY_TITLES = 200
    private const val LIBRARY_TITLE_PREFIX = "library-title-"
    private const val WRITE_DELAY = 1_000L

    private const val maxFileBytes = 1_600_000
    // the titles file holds more titles than the other files hold records.
    private const val maxTitlesFileBytes = 4_000_000
    internal const val maxTitles = 128
    private const val maxTitleBytes = 96 * 1024
    private const val maxLibraryTitleBytes = 192 * 1024

    private fun valid(saved: Instant, now: Instant): Boolean =
      saved.isAfter(now.minusSeconds(maxAge.toLong())) && !saved.isAfter(now.plusSeconds(60))
  }
}
