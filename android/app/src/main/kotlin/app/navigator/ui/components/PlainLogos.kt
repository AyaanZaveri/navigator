package app.navigator.ui.components

import app.navigator.core.CatalogKind
import app.navigator.core.NavigatorHttp
import app.navigator.core.SettingsStore
import app.navigator.core.TMDBClient
import app.navigator.core.Wordmark
import app.navigator.core.runCatchingCancellable
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import okhttp3.OkHttpClient

/**
 * The title a logo belongs to, so light mode can look for a plain version.
 * Make one with `PlainLogoTitle(kind, imdbID, tmdbID)`, which is null unless
 * the ID is an IMDb ID.
 */
@ConsistentCopyVisibility
data class PlainLogoTitle private constructor(
  val kind: CatalogKind,
  val imdbID: String,
  val tmdbID: Int? = null,
) {
  val key: String get() = "${kind.rawValue}:$imdbID"

  companion object {
    /** Null unless [imdbID] is an IMDb ID, as the failable Swift init. */
    operator fun invoke(kind: CatalogKind, imdbID: String?, tmdbID: Int? = null): PlainLogoTitle? {
      if (imdbID == null || !imdbID.startsWith("tt")) return null
      return PlainLogoTitle(kind = kind, imdbID = imdbID, tmdbID = tmdbID)
    }
  }
}

/**
 * Finds a one-color version of a title's logo on TMDB, for light mode,
 * ported from `PlainLogos.swift`.
 *
 * A colored logo (gold, red, a gradient) loses its highlights on the white
 * wash, and each one would need its own fix. Most titles also have an all
 * white or all black logo on TMDB. Light mode draws that one instead, in
 * near-black ink, so every logo in the carousel reads the same way.
 *
 * - One TMDB request lists a title's logos, best voted first.
 * - Up to [checkLimit] tiny thumbnails are measured at once. The best voted
 *   plain one wins.
 * - The answer, found or not, is kept per title in memory and on the
 *   device, so each title is looked up once. A failed request is not kept.
 * - Without a TMDB token, nothing is looked up.
 */
class PlainLogos(
  private val store: SettingsStore? = null,
  private val session: OkHttpClient = NavigatorHttp.default,
) {
  /** A stored answer: a TMDB file path, or "" for "this title has none". */
  private val answers = ConcurrentHashMap<String, String>()
  private val inFlight = ConcurrentHashMap<String, Deferred<String?>>()

  /** Lookups outlive the view that asked, so a late answer is still kept per title. */
  val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  init {
    store?.getStringList(storeKey)?.forEach { line ->
      val parts = line.split('\t', limit = 2)
      if (parts.size == 2) answers[parts[0]] = parts[1]
    }
  }

  /** The plain logo already found for a title, without a request. */
  fun cached(title: PlainLogoTitle): String? = answers[title.key]?.let(::displayURL)

  /** True when the title was looked up before, found or not. */
  fun isKnown(title: PlainLogoTitle): Boolean = answers.containsKey(title.key)

  /** The title's plain logo, or null when it has none or TMDB is not set up. */
  suspend fun url(title: PlainLogoTitle, token: String?): String? {
    answers[title.key]?.let { return displayURL(it) }
    if (token == null) return null
    val task = inFlight.getOrPut(title.key) { scope.async { find(title, token) } }
    return try {
      task.await()
    } finally {
      inFlight.remove(title.key, task)
    }
  }

  /**
   * Finds and downloads the plain logos of titles about to show, a few at
   * a time in the given order, so each one draws on its first view.
   */
  suspend fun prefetch(titles: List<PlainLogoTitle>, token: String?) {
    if (token == null) return
    for (batch in titles.chunked(prefetchWidth)) {
      if (!currentCoroutineContext().isActive) return
      coroutineScope {
        batch.map { title ->
          async {
            val url = url(title, token) ?: return@async
            // downloads, decodes and measures it.
            ImagePipeline.shared?.wordmark(url)
          }
        }.awaitAll()
      }
    }
  }

  private suspend fun find(title: PlainLogoTitle, token: String): String? {
    val pipeline = ImagePipeline.shared ?: return null
    val client = TMDBClient(token = token, session = session)
    val paths = runCatchingCancellable { client.logoPaths(kind = title.kind, imdbID = title.imdbID, tmdbID = title.tmdbID) }
      .getOrNull() ?: return null
    // all thumbnails at once, at the smallest size that still measures color
    // reliably (92 px wide). the best voted plain one wins, as soon as every
    // better voted one is known not to be plain.
    val candidates = paths.take(checkLimit)
    val (answer, complete) = coroutineScope {
      val checks = candidates.map { path ->
        // null when the thumbnail did not load.
        async<Boolean?> {
          val thumbnail = TMDBClient.imageURL(path = path, size = "w92") ?: return@async false
          pipeline.wordmark(thumbnail)?.let(Wordmark::isPlain)
        }
      }
      var complete = true
      for ((path, check) in candidates.zip(checks)) {
        when (check.await()) {
          true -> {
            checks.forEach { it.cancel() }
            return@coroutineScope path to true
          }
          false -> Unit
          null -> complete = false
        }
      }
      "" to complete
    }
    // a "none" from a failed download is not kept, so it is tried again.
    if (answer.isEmpty() && !complete) return null
    remember(answer, title)
    return displayURL(answer)
  }

  private fun remember(answer: String, title: PlainLogoTitle) {
    if (answers.size >= storeLimit) answers.clear()
    answers[title.key] = answer
    store?.setStringList(storeKey, answers.map { (key, value) -> "$key\t$value" })
  }

  companion object {
    /** Set once by `AppContainer.create`. Null in previews and JVM tests. */
    @Volatile
    var shared: PlainLogos? = null
      private set

    fun install(logos: PlainLogos) {
      shared = logos
    }

    /** Thumbnails measured per title. The plain logo is usually in the top few votes. */
    const val checkLimit: Int = 6
    private const val storeKey = "plain-logos.v1"
    private const val storeLimit = 600

    /** Titles looked up at once by [prefetch]. */
    private const val prefetchWidth = 3

    private fun displayURL(path: String): String? = if (path.isEmpty()) null else TMDBClient.imageURL(path = path, size = "w500")
  }
}
