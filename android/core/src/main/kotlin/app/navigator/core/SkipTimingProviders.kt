package app.navigator.core

import java.io.IOException
import java.io.InterruptedIOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.CacheControl
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

// TheIntroDB, SkipDB and IntroDB supply online skip timings. Each client
// builds one request, reads the disk cache first and returns segments that
// are checked against the query's runtime, with `trust` set. The merge rules
// live in `SkipSegmentPlan`. Plan: apple/docs/skip-and-next-episode.md,
// section 2. The parsing rules follow the desktop `normalizeSkipSegments`
// in lib/media/skip-segments.ts and its tests.

/** Builds skip timing lookups for the enabled online providers. */
public object SkipTimingProviders {
  /** The longest time one request may take, in seconds. */
  public const val requestTimeout: Double = 5.0

  /** The client for provider requests: no cookies, no shared cache. */
  public val session: OkHttpClient by lazy {
    // okhttp keeps no cache unless one is set; the cookie jar stays empty.
    OkHttpClient.Builder()
      .cookieJar(CookieJar.NO_COOKIES)
      .cache(null)
      .callTimeout((requestTimeout * 1000).toLong(), TimeUnit.MILLISECONDS)
      .readTimeout((requestTimeout * 1000).toLong(), TimeUnit.MILLISECONDS)
      .build()
  }

  /**
   * The lookups for the enabled sources, in the order TheIntroDB, SkipDB,
   * IntroDB. `jellyfin` is not an online source and is ignored.
   */
  public fun lookups(
    enabled: Set<SkipSegment.Source>,
    session: OkHttpClient = SkipTimingProviders.session,
    cache: SkipTimingCache? = SkipTimingCache.shared,
    rateLimiter: SkipTimingRateLimiter = SkipTimingRateLimiter.shared,
  ): List<SkipTimingLookup> {
    val http = SkipTimingHTTP(session = session, rateLimiter = rateLimiter)
    val lookups = mutableListOf<SkipTimingLookup>()
    if (SkipSegment.Source.theIntroDB in enabled) lookups += TheIntroDBClient(http, cache)
    if (SkipSegment.Source.skipDB in enabled) lookups += SkipDBClient(http, cache)
    if (SkipSegment.Source.introDB in enabled) lookups += IntroDBClient(http, cache)
    return lookups
  }

  /**
   * The app's version, such as "1.4.2". Swift reads it from the bundle; the
   * app module sets it at launch. It only shapes the User-Agent.
   */
  @Volatile
  public var appVersion: String? = null

  /** "Navigator/<version>", with no device or account details. */
  internal val userAgent: String get() = userAgent(appVersion)

  internal fun userAgent(version: String?): String {
    if (version == null || !Regex("[0-9]+(\\.[0-9]+){0,3}").matches(version)) return "Navigator"
    return "Navigator/$version"
  }
}

/**
 * Why an online lookup gave no answer. The caller treats every case as
 * "no timings from this provider".
 */
public sealed class SkipTimingError(message: String) : Exception(message) {
  /** The request took longer than `SkipTimingProviders.requestTimeout`. */
  public data object TimedOut : SkipTimingError("The skip timing request timed out.")

  /** The provider asked Navigator to wait until this time. */
  public data class RateLimited(val until: Instant) : SkipTimingError("The skip timing provider asked to wait until $until.")

  public data class HttpStatus(val status: Int) : SkipTimingError("The skip timing provider answered with status $status.")

  public data object Unavailable : SkipTimingError("The skip timing provider could not be reached.")

  public data object InvalidResponse : SkipTimingError("The skip timing provider returned an unexpected response.")

  /** The response is for another title or episode. */
  public data object MismatchedResponse : SkipTimingError("The skip timing response is for another title or episode.")
}

// MARK: - TheIntroDB

/**
 * TheIntroDB: `api.theintrodb.org/v4/media`. Returns a release group with
 * its runtime, so a group more than 15 s from the file is unverified.
 */
public class TheIntroDBClient internal constructor(
  internal val http: SkipTimingHTTP,
  internal val cache: SkipTimingCache?,
) : SkipTimingLookup {
  public constructor(
    session: OkHttpClient = SkipTimingProviders.session,
    cache: SkipTimingCache? = SkipTimingCache.shared,
    rateLimiter: SkipTimingRateLimiter = SkipTimingRateLimiter.shared,
  ) : this(SkipTimingHTTP(session = session, rateLimiter = rateLimiter), cache)

  override val source: SkipSegment.Source get() = SkipSegment.Source.theIntroDB

  override suspend fun segments(query: SkipTimingQuery): List<SkipSegment> {
    val request = request(query) ?: return emptyList()
    return SkipTimingFetch.segments(source, request, query, http, cache) { json, lookup -> parse(json, lookup) }
  }

  public companion object {
    private const val endpoint = "https://api.theintrodb.org/v4/media"

    /** The request URL and the cache ID, or null when the query has no usable ID. */
    internal fun request(query: SkipTimingQuery): SkipTimingRequest? {
      if (!query.hasValidRuntime || !query.hasValidNumbers(minimumSeason = 0)) return null
      val tvdb = query.tvdbID?.takeIf { it > 0 }
      val tmdb = query.tmdbID?.takeIf { it > 0 }
      val imdb = query.imdbID?.takeIf { it.isIMDbID }
      // Shows are keyed by TVDB first, movies by TMDB first.
      val ids: List<Pair<String, String>?> = if (query.kind == SkipTimingQuery.Kind.episode) {
        listOf(tvdb?.let { "tvdb_id" to it.toString() }, tmdb?.let { "tmdb_id" to it.toString() }, imdb?.let { "imdb_id" to it })
      } else {
        listOf(tmdb?.let { "tmdb_id" to it.toString() }, imdb?.let { "imdb_id" to it }, tvdb?.let { "tvdb_id" to it.toString() })
      }
      val (name, value) = ids.firstNotNullOfOrNull { it } ?: return null
      val items = mutableListOf(name to value)
      val season = query.season
      val episode = query.episode
      if (query.kind == SkipTimingQuery.Kind.episode && season != null && episode != null) {
        items += "season" to season.toString()
        items += "episode" to episode.toString()
        val id = query.tvdbEpisodeID
        if (id != null && id > 0) {
          items += "tvdb_episode_id" to id.toString()
        }
      }
      items += "duration_ms" to Math.round(query.durationSeconds * 1000).toString()
      items += "details" to "true"
      items += "merge_unknown" to "false"
      return SkipTimingRequest(url = endpoint, items = items, cacheID = "${name.dropLast(3)}:$value")
    }

    internal fun parse(body: ProviderJSON, query: SkipTimingQuery): List<SkipSegment> {
      if (body.`object` == null) return emptyList()
      val duration = query.durationSeconds
      // TheIntroDB can fall back to a popular release whose runtime is far off.
      var groupTrust = SkipSegment.Trust.verified
      var groupMatchesExactly = false
      val group = body["group_duration_ms"]?.number
      if (group != null && group.isFinite() && group > 0) {
        val offset = abs(group - duration * 1000)
        if (offset > 15_000) groupTrust = SkipSegment.Trust.unverified else if (offset <= 2000) groupMatchesExactly = true
      }
      val result = mutableListOf<SkipSegment>()
      val kinds = listOf(
        "intro" to SkipSegment.Kind.intro,
        "recap" to SkipSegment.Kind.recap,
        "credits" to SkipSegment.Kind.credits,
        "preview" to SkipSegment.Kind.preview,
      )
      for ((key, kind) in kinds) {
        for (row in SkipTimingParse.rows(body[key])) {
          val confidence = SkipTimingParse.confidence(row)
          if (confidence == SkipTimingParse.Confidence.Invalid) continue
          val (start, end) = SkipTimingParse.range(row, duration) ?: continue
          var trust = groupTrust
          // An exact runtime alone does not make weak consensus safe to auto-skip.
          if (groupMatchesExactly && (confidence.number ?: 1.0) >= 0.8) trust = SkipSegment.Trust.exact
          result += SkipSegment(
            kind = kind,
            start = start,
            end = end,
            source = SkipSegment.Source.theIntroDB,
            trust = trust,
            confidence = confidence.number,
          )
        }
      }
      return SkipTimingParse.sorted(result)
    }
  }
}

// MARK: - SkipDB

/**
 * SkipDB: `api.skipdb.tv/api/segments`. Each segment says how its
 * reference release matches the file's runtime. Asks for the original
 * boundaries (`adjust=none`), never a shifted guess.
 */
public class SkipDBClient internal constructor(
  internal val http: SkipTimingHTTP,
  internal val cache: SkipTimingCache?,
) : SkipTimingLookup {
  public constructor(
    session: OkHttpClient = SkipTimingProviders.session,
    cache: SkipTimingCache? = SkipTimingCache.shared,
    rateLimiter: SkipTimingRateLimiter = SkipTimingRateLimiter.shared,
  ) : this(SkipTimingHTTP(session = session, rateLimiter = rateLimiter), cache)

  override val source: SkipSegment.Source get() = SkipSegment.Source.skipDB

  override suspend fun segments(query: SkipTimingQuery): List<SkipSegment> {
    val request = request(query) ?: return emptyList()
    return SkipTimingFetch.segments(source, request, query, http, cache) { json, lookup -> parse(json, lookup) }
  }

  public companion object {
    private const val endpoint = "https://api.skipdb.tv/api/segments"

    internal fun request(query: SkipTimingQuery): SkipTimingRequest? {
      if (!query.hasValidRuntime || !query.hasValidNumbers(minimumSeason = 0)) return null
      val imdb = query.imdbID?.takeIf { it.isIMDbID } ?: return null
      val items = mutableListOf("imdb_id" to imdb)
      val season = query.season
      val episode = query.episode
      if (query.kind == SkipTimingQuery.Kind.episode && season != null && episode != null) {
        items += "season" to season.toString()
        items += "episode" to episode.toString()
      }
      items += "duration" to SkipTimingParse.seconds(query.durationSeconds)
      items += "adjust" to "none"
      return SkipTimingRequest(url = endpoint, items = items, cacheID = imdb)
    }

    private val kinds: List<Pair<String, SkipSegment.Kind>> = listOf(
      "intro" to SkipSegment.Kind.intro,
      "recap" to SkipSegment.Kind.recap,
      "outro" to SkipSegment.Kind.credits,
      "preview" to SkipSegment.Kind.preview,
    )

    internal fun parse(body: ProviderJSON, query: SkipTimingQuery): List<SkipSegment> {
      // No segment rows (all null, or a season estimate only) is no answer.
      val segments = body["segments"] ?: return emptyList()
      if (kinds.none { SkipTimingParse.rows(segments[it.first]).isNotEmpty() }) return emptyList()
      // A response for another title or episode is never used.
      if (body["imdb_id"]?.string != query.imdbID) throw SkipTimingError.MismatchedResponse
      if (query.kind == SkipTimingQuery.Kind.episode) {
        if (body["season"]?.integer != query.season || body["episode"]?.integer != query.episode) {
          throw SkipTimingError.MismatchedResponse
        }
      }
      val duration = query.durationSeconds
      val result = mutableListOf<SkipSegment>()
      for ((key, kind) in kinds) {
        for (row in SkipTimingParse.rows(segments[key])) {
          val trust = matchTrust(row) ?: continue
          val confidence = row["confidence"]?.number ?: continue
          val (start, end) = SkipTimingParse.range(row, duration) ?: continue
          result += SkipSegment(
            kind = kind,
            start = start,
            end = end,
            source = SkipSegment.Source.skipDB,
            trust = trust,
            confidence = confidence,
          )
        }
      }
      return SkipTimingParse.sorted(result)
    }

    /** The desktop match rules. Null drops the segment. */
    internal fun matchTrust(row: ProviderJSON): SkipSegment.Trust? {
      val confidence = row["confidence"]?.number ?: return null
      if (!confidence.isFinite() || confidence < 0.5 || confidence > 1) return null
      val offset = row["offset_ms"]?.number ?: return null
      if (!offset.isFinite()) return null
      val adjusted = row["adjusted"]?.boolean
      return when (val match = row["match"]?.string) {
        "exact", "shifted" -> {
          val exact = match == "exact"
          // With adjust=none SkipDB labels an unshifted nearby release
          // "exact" even when its offset is more than 2 seconds.
          if (adjusted == true || abs(offset) > 15_000 || (exact && abs(offset) > 2000 && adjusted != false)) return null
          if (confidence < 0.8) return SkipSegment.Trust.unverified
          if (exact && abs(offset) <= 2000) SkipSegment.Trust.exact else SkipSegment.Trust.verified
        }
        "out-of-range", "agnostic" -> {
          // Only the original boundaries; never a shift from the runtime difference.
          if (adjusted == true || (match == "agnostic" && offset != 0.0)) return null
          SkipSegment.Trust.unverified
        }
        else -> null
      }
    }
  }
}

// MARK: - IntroDB

/**
 * IntroDB: `api.introdb.app/segments`. It has no runtime check, so its
 * timings are `verified` at best.
 */
public class IntroDBClient internal constructor(
  internal val http: SkipTimingHTTP,
  internal val cache: SkipTimingCache?,
) : SkipTimingLookup {
  public constructor(
    session: OkHttpClient = SkipTimingProviders.session,
    cache: SkipTimingCache? = SkipTimingCache.shared,
    rateLimiter: SkipTimingRateLimiter = SkipTimingRateLimiter.shared,
  ) : this(SkipTimingHTTP(session = session, rateLimiter = rateLimiter), cache)

  override val source: SkipSegment.Source get() = SkipSegment.Source.introDB

  override suspend fun segments(query: SkipTimingQuery): List<SkipSegment> {
    val request = request(query) ?: return emptyList()
    return SkipTimingFetch.segments(source, request, query, http, cache) { json, lookup -> parse(json, lookup) }
  }

  public companion object {
    private const val endpoint = "https://api.introdb.app/segments"
    private val imdbPattern = Regex("tt[0-9]{7,8}")

    internal fun request(query: SkipTimingQuery): SkipTimingRequest? {
      if (!query.hasValidRuntime) return null
      val imdb = query.imdbID?.takeIf { imdbPattern.matches(it) } ?: return null
      val items = mutableListOf("imdb_id" to imdb)
      when (query.kind) {
        SkipTimingQuery.Kind.movie -> items += "is_movie" to "true"
        SkipTimingQuery.Kind.episode -> {
          val season = query.season?.takeIf { it >= 1 } ?: return null
          val episode = query.episode?.takeIf { it >= 1 } ?: return null
          items += "season" to season.toString()
          items += "episode" to episode.toString()
        }
      }
      return SkipTimingRequest(url = endpoint, items = items, cacheID = imdb)
    }

    internal fun parse(body: ProviderJSON, query: SkipTimingQuery): List<SkipSegment> {
      if (body.`object` == null) return emptyList()
      val duration = query.durationSeconds
      val result = mutableListOf<SkipSegment>()
      // `post_credits` is left out for now.
      val kinds = listOf("intro" to SkipSegment.Kind.intro, "recap" to SkipSegment.Kind.recap, "outro" to SkipSegment.Kind.credits)
      for ((key, kind) in kinds) {
        for (row in SkipTimingParse.rows(body[key])) {
          val confidence = SkipTimingParse.confidence(row)
          if (confidence == SkipTimingParse.Confidence.Invalid) continue
          val (start, end) = SkipTimingParse.range(row, duration) ?: continue
          result += SkipSegment(
            kind = kind,
            start = start,
            end = end,
            source = SkipSegment.Source.introDB,
            trust = SkipSegment.Trust.verified,
            confidence = confidence.number,
          )
        }
      }
      return SkipTimingParse.sorted(result)
    }
  }
}

// MARK: - Shared request and parsing

/**
 * One provider request: the URL with its query and the ID part of its
 * cache key.
 */
internal data class SkipTimingRequest(val url: String, val cacheID: String) {
  constructor(url: String, items: List<Pair<String, String>>, cacheID: String) : this(
    url = url.toHttpUrl().newBuilder().apply { items.forEach { (name, value) -> addQueryParameter(name, value) } }.build().toString(),
    cacheID = cacheID,
  )
}

internal object SkipTimingFetch {
  /**
   * Reads the cache, then the network. A 404 or an empty body is a
   * miss. Failures throw and are not cached.
   */
  suspend fun segments(
    source: SkipSegment.Source,
    request: SkipTimingRequest,
    query: SkipTimingQuery,
    http: SkipTimingHTTP,
    cache: SkipTimingCache?,
    parse: (ProviderJSON, SkipTimingQuery) -> List<SkipSegment>,
  ): List<SkipSegment> {
    val key = SkipTimingCache.Key(
      source = source,
      id = request.cacheID,
      season = query.season,
      episode = query.episode,
      durationSeconds = query.durationSeconds,
    )
    val cached = cache?.entry(key)
    if (cached != null) {
      val body = cached.body ?: return emptyList()
      // A saved body that no longer parses is ignored, not trusted.
      val json = runCatchingCancellable { ProviderJSON.decode(body) }.getOrNull()
      val segments = json?.let { runCatchingCancellable { parse(it, query) }.getOrNull() }
      if (segments != null) return segments
    }
    val body = http.body(request.url, source)
    currentCoroutineContext().ensureActive()
    if (body == null) {
      runCatchingCancellable { cache?.save(null, key, hasSegments = false) }
      return emptyList()
    }
    val json = runCatchingCancellable { ProviderJSON.decode(body) }.getOrNull() ?: throw SkipTimingError.InvalidResponse
    val segments = parse(json, query)
    runCatchingCancellable { cache?.save(body, key, hasSegments = segments.isNotEmpty()) }
    return segments
  }
}

internal object SkipTimingParse {
  /** A provider field as a list: an array of objects, one object, or none. */
  fun rows(value: ProviderJSON?): List<ProviderJSON> {
    if (value == null) return emptyList()
    if (value.array != null) return value.rows
    return if (value.`object` != null) listOf(value) else emptyList()
  }

  /** A row's confidence, when it has one. */
  sealed interface Confidence {
    data object None : Confidence

    data class Value(val value: Double) : Confidence

    /** Present but not in 0 < c <= 1. A zero is an empty average. */
    data object Invalid : Confidence

    val number: Double? get() = (this as? Value)?.value
  }

  fun confidence(row: ProviderJSON): Confidence {
    val field = row["confidence"]
    if (field == null || field.isNull) return Confidence.None
    val value = field.number
    if (value == null || !value.isFinite() || !(value > 0) || value > 1) return Confidence.Invalid
    return Confidence.Value(value)
  }

  /**
   * The range in seconds. A null start is 0 and a null end is the
   * runtime. Missing fields, null on both sides, or a range outside
   * the runtime drop the row. Times are never shifted.
   */
  fun range(row: ProviderJSON, duration: Double): kotlin.Pair<Double, Double>? {
    val start = edge(row, "start") ?: return null
    val end = edge(row, "end") ?: return null
    if (start.milliseconds == null && end.milliseconds == null) return null
    val from = start.milliseconds?.let { it / 1000 } ?: 0.0
    val to = end.milliseconds?.let { it / 1000 } ?: duration
    if (!(from >= 0) || !(to <= duration + 1) || !(to > from)) return null
    return from to to
  }

  /** One present edge; `milliseconds` is null when the field is JSON null. */
  private data class Edge(val milliseconds: Double?)

  /**
   * One edge in milliseconds: null when missing or invalid, an `Edge` with
   * null inside when null. Falls back to `<edge>_sec`, which IntroDB also sends.
   */
  private fun edge(row: ProviderJSON, name: String): Edge? {
    row["${name}_ms"]?.let { field ->
      if (field.isNull) return Edge(null)
      val value = field.number ?: return null
      if (!value.isFinite()) return null
      return Edge(value)
    }
    row["${name}_sec"]?.let { field ->
      if (field.isNull) return Edge(null)
      val value = field.number ?: return null
      if (!value.isFinite()) return null
      return Edge(value * 1000)
    }
    return null
  }

  fun sorted(segments: List<SkipSegment>): List<SkipSegment> =
    segments.sortedWith(compareBy<SkipSegment> { it.start }.thenBy { it.end })

  /** Seconds as short decimal text: 1342.1, not 1342.0999999. */
  fun seconds(value: Double): String {
    // swift's rounded() rounds half away from zero.
    val scaled = value * 1000
    val rounded = (if (scaled >= 0) Math.floor(scaled + 0.5) else Math.ceil(scaled - 0.5)) / 1000
    return if (rounded == Math.rint(rounded) && abs(rounded) < Long.MAX_VALUE) rounded.toLong().toString() else rounded.toString()
  }
}

internal val SkipTimingQuery.hasValidRuntime: Boolean get() = durationSeconds.isFinite() && durationSeconds > 0

/** An episode needs its season and episode numbers. Season 0 holds specials. */
internal fun SkipTimingQuery.hasValidNumbers(minimumSeason: Int): Boolean {
  if (kind != SkipTimingQuery.Kind.episode) return true
  val season = season ?: return false
  val episode = episode ?: return false
  return season >= minimumSeason && episode >= 1
}

// MARK: - HTTP

/** GET with a 5 s cap, a plain User-Agent and the rate limit back-off. */
internal data class SkipTimingHTTP(
  val session: OkHttpClient,
  val rateLimiter: SkipTimingRateLimiter,
  val timeout: Double = SkipTimingProviders.requestTimeout,
) {
  /** The body of a successful response, or null for a 404 or an empty body. */
  suspend fun body(url: String, source: SkipSegment.Source, now: Instant = Instant.now()): ByteArray? {
    rateLimiter.blockedUntil(source, now)?.let { throw SkipTimingError.RateLimited(it) }
    val request = Request.Builder()
      .url(url)
      .cacheControl(CacheControl.FORCE_NETWORK)
      .header("Accept", "application/json")
      .header("User-Agent", SkipTimingProviders.userAgent)
      .get()
      .build()
    val (response, data) = limited(request)
    return when (response.code) {
      in 200 until 300 -> if (data.any { it !in whitespace }) data else null
      404 -> null
      429 -> {
        val until = SkipTimingRateLimiter.resetDate(response, Instant.now())
        rateLimiter.limit(source, until)
        throw SkipTimingError.RateLimited(until)
      }
      else -> throw SkipTimingError.HttpStatus(response.code)
    }
  }

  /**
   * Races the request against the timeout. Cancelling the calling coroutine
   * cancels the request.
   */
  private suspend fun limited(request: Request): kotlin.Pair<Response, ByteArray> {
    val result = withTimeoutOrNull((timeout * 1000).toLong()) {
      val response = try {
        session.send(request)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: IOException) {
        currentCoroutineContext().ensureActive()
        if (error is InterruptedIOException) throw SkipTimingError.TimedOut
        throw SkipTimingError.Unavailable
      }
      // the body read blocks, so it runs where cancellation can interrupt it.
      val data = try {
        runInterruptible(Dispatchers.IO) { response.use { it.body.bytes() } }
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: IOException) {
        currentCoroutineContext().ensureActive()
        if (error is InterruptedIOException) throw SkipTimingError.TimedOut
        throw SkipTimingError.Unavailable
      }
      response to data
    }
    return result ?: throw SkipTimingError.TimedOut
  }

  private companion object {
    val whitespace: Set<Byte> = setOf<Byte>(0x20, 0x09, 0x0A, 0x0D)
  }
}

/**
 * Remembers, in memory, which providers asked Navigator to wait after a
 * 429 response, and until when.
 *
 * An actor in Swift: a Mutex guards its state and every method suspends.
 */
public class SkipTimingRateLimiter {
  private val mutex = Mutex()
  private val limits = mutableMapOf<SkipSegment.Source, Instant>()

  public suspend fun blockedUntil(source: SkipSegment.Source, now: Instant = Instant.now()): Instant? = mutex.withLock {
    val until = limits[source] ?: return@withLock null
    if (until.isAfter(now)) return@withLock until
    limits.remove(source)
    null
  }

  public suspend fun limit(source: SkipSegment.Source, until: Instant): Unit = mutex.withLock {
    val current = limits[source] ?: until
    limits[source] = if (current.isAfter(until)) current else until
  }

  public companion object {
    public val shared: SkipTimingRateLimiter = SkipTimingRateLimiter()

    /** The wait when a 429 response gives no reset time, in seconds. */
    internal const val defaultWait: Double = 60.0

    /**
     * The longest wait Navigator honors, so a bad header cannot turn a
     * provider off for good.
     */
    internal const val maximumWait: Double = 60.0 * 60

    /**
     * The end of the wait from `X-RateLimit-Reset` or `Retry-After`.
     * TheIntroDB sends seconds until the reset (for example 10). An
     * epoch time in seconds or milliseconds is accepted too.
     */
    internal fun resetDate(response: Response, now: Instant): Instant {
      val header = response.header("X-RateLimit-Reset") ?: response.header("Retry-After")
      val nowSeconds = now.toEpochMilli() / 1000.0
      var wait = defaultWait
      val value = header?.trim { it == ' ' || it == '\t' }?.toDoubleOrNull()
      if (value != null && value.isFinite() && value >= 0) {
        wait = when {
          value > 1_000_000_000_000 -> value / 1000 - nowSeconds
          value > 1_000_000_000 -> value - nowSeconds
          else -> value
        }
      }
      val seconds = min(max(wait, 1.0), maximumWait)
      return now.plusNanos((seconds * 1_000_000_000).toLong())
    }
  }
}
