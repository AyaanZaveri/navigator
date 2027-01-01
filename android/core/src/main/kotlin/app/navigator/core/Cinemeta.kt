package app.navigator.core

import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import java.time.Year
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

// Decode at the boundary because public catalogs can mix strings, numbers and
// objects in the same field. Invalid rows do not discard the rest of a catalog.
internal class ProviderJSON private constructor(
  val `object`: Map<String, ProviderJSON>?,
  val array: List<ProviderJSON>?,
  val string: String?,
  val number: Double?,
  val boolean: Boolean?,
  val isNull: Boolean,
) {
  operator fun get(key: String): ProviderJSON? = `object`?.get(key)

  val text: String? get() = string?.nonBlank

  val integer: Int?
    get() = number?.let { value ->
      // Int(exactly:): only whole numbers that fit.
      if (value.isFinite() && value == Math.floor(value) && value >= Int.MIN_VALUE && value <= Int.MAX_VALUE) value.toInt() else null
    }

  val positiveInteger: Int? get() = integer?.let { if (it > 0) it else null }

  val rows: List<ProviderJSON> get() = (array ?: emptyList()).filter { it.`object` != null }

  val texts: List<String>? get() = array?.mapNotNull { it.text }

  val rating: Double? get() = validRating(number ?: text?.toDoubleOrNull())

  companion object {
    // swift's JSONDecoder is strict, so the lenient app-wide settings do not apply here.
    private val strict = Json

    fun of(fields: Map<String, ProviderJSON>): ProviderJSON = ProviderJSON(fields, null, null, null, null, false)

    fun of(items: List<ProviderJSON>): ProviderJSON = ProviderJSON(null, items, null, null, null, false)

    fun of(text: String): ProviderJSON = ProviderJSON(null, null, text, null, null, false)

    fun decode(data: ByteArray): ProviderJSON = decode(data.toString(Charsets.UTF_8))

    fun decode(text: String): ProviderJSON = from(strict.parseToJsonElement(text))

    fun from(element: JsonElement): ProviderJSON =
      when (element) {
        is JsonObject -> ProviderJSON(element.mapValues { from(it.value) }, null, null, null, null, false)
        is JsonArray -> ProviderJSON(null, element.map { from(it) }, null, null, null, false)
        is JsonNull -> ProviderJSON(null, null, null, null, null, true)
        is JsonPrimitive ->
          when {
            element.isString -> ProviderJSON(null, null, element.content, null, null, false)
            element.content == "true" -> ProviderJSON(null, null, null, null, true, false)
            element.content == "false" -> ProviderJSON(null, null, null, null, false, false)
            else -> ProviderJSON(null, null, null, element.content.toDoubleOrNull(), null, false)
          }
      }
  }
}

public sealed class CatalogError(message: String) : Exception(message) {
  public data object Unavailable : CatalogError("The metadata service could not complete this request.")

  public data object InvalidResponse : CatalogError("The metadata service returned an unexpected response.")

  public data object InvalidCredential : CatalogError("Enter a valid access token or API key.")

  public data object RejectedCredential : CatalogError("The metadata service rejected this credential.")

  public data class HttpStatus(val status: Int) : CatalogError("The metadata service could not complete this request.")
}

internal class CatalogHTTP(val session: OkHttpClient) {
  /**
   * Sends one provider request. `timeout` is in seconds and, like
   * URLRequest's timeout, limits how long the request may sit idle.
   */
  suspend fun json(url: HttpUrl, timeout: Double, token: String? = null, requireJSON: Boolean = false): ProviderJSON {
    val request = Request.Builder()
      .url(url)
      .header("Accept", "application/json")
      .apply { if (token != null || url.host == "api.mdblist.com") header("Cache-Control", "no-store") }
      .apply { if (token != null) header("Authorization", "Bearer $token") }
      .build()
    val millis = (timeout * 1000).toLong().coerceAtLeast(1)
    // no cookies and no redirects, as the swift session delegate refuses them.
    val client = session.newBuilder()
      .connectTimeout(millis, TimeUnit.MILLISECONDS)
      .readTimeout(millis, TimeUnit.MILLISECONDS)
      .writeTimeout(millis, TimeUnit.MILLISECONDS)
      .followRedirects(false)
      .followSslRedirects(false)
      .cookieJar(CookieJar.NO_COOKIES)
      .build()
    val (status, contentType, body) = try {
      // the body read blocks, and android forbids network reads on the main thread callers run on.
      withContext(Dispatchers.IO) {
        client.send(request).use { response ->
          Triple(response.code, response.header("Content-Type") ?: response.body.contentType()?.toString(), response.body.string())
        }
      }
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Exception) {
      currentCoroutineContext().ensureActive()
      throw CatalogError.Unavailable
    }
    if (status !in 200 until 300) throw CatalogError.HttpStatus(status)
    if (requireJSON && contentType?.lowercase()?.contains("json") != true) throw CatalogError.InvalidResponse
    return ProviderJSON.decode(body)
  }

  /** Whether the server says there is nothing at `url`. False when it does not answer in `timeout` seconds. */
  suspend fun isMissing(url: String, timeout: Double): Boolean {
    val request = Request.Builder().url(url.toHttpUrlOrNull() ?: return false).head().build()
    val client = session.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
    // okhttp's own limit would not count the wait for one of its five calls per host.
    val status = withTimeoutOrNull((timeout * 1000).toLong()) {
      runCatchingCancellable { client.send(request).use { it.code } }.getOrNull()
    }
    return status == 404 || status == 410
  }

  companion object {
    /** Provider requests share the app's client; [CatalogHTTP] turns off its cookies per request. */
    val providerSession: OkHttpClient get() = NavigatorHttp.default
  }
}

public class CinemetaClient(session: OkHttpClient = NavigatorHttp.default) {
  private val http = CatalogHTTP(session)

  public suspend fun catalog(kind: CatalogKind, query: String? = null, limit: Int = 20): List<CatalogTitle> {
    if (limit <= 0) return emptyList()
    val basePath = "catalog/${kind.rawValue}/top"
    val data: ProviderJSON
    if (query != null) {
      val term = query.nonBlank ?: return emptyList()
      val encoded = percentEncodedForProvider(term, cinemetaAllowed)
      val url = base.newBuilder().addPathSegments(basePath).addEncodedPathSegment("search=$encoded.json").build()
      data = http.json(url, timeout = 8.0, requireJSON = true)
    } else {
      data = try {
        http.json(catalogs.newBuilder().addPathSegments("$basePath.json").build(), timeout = 8.0, requireJSON = true)
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        http.json(base.newBuilder().addPathSegments("$basePath.json").build(), timeout = 8.0, requireJSON = true)
      }
    }
    return parseCatalog(data, kind = kind, limit = limit)
  }

  public suspend fun title(kind: CatalogKind, imdbID: String): CatalogTitle {
    if (!imdbID.isIMDbID) throw CatalogError.InvalidResponse
    val url = base.newBuilder().addPathSegments("meta/${kind.rawValue}/$imdbID.json").build()
    val data = http.json(url, timeout = 8.0, requireJSON = true)
    val row = data["meta"] ?: throw CatalogError.InvalidResponse
    val title = parseTitle(row, kind = kind)
    if (title == null || title.id != imdbID) throw CatalogError.InvalidResponse
    return title
  }

  public companion object {
    private val base: HttpUrl = "https://v3-cinemeta.strem.io".toHttpUrl()
    private val catalogs: HttpUrl = "https://cinemeta-catalogs.strem.io/top".toHttpUrl()
    private const val cinemetaAllowed = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.!~*'()"

    internal fun parseCatalog(data: ProviderJSON, kind: CatalogKind, limit: Int): List<CatalogTitle> {
      val rows = data["metas"]?.array ?: throw CatalogError.InvalidResponse
      return unique(rows.mapNotNull { parseTitle(it, kind = kind) }) { it.id }.take(limit)
    }

    internal fun parseTitle(row: ProviderJSON, kind: CatalogKind): CatalogTitle? {
      if (row["type"]?.string != kind.rawValue) return null
      val id = row["id"]?.text ?: return null
      if (!id.isIMDbID) return null
      val name = row["name"]?.text ?: return null
      val actors = row["castMembers"]?.array?.mapNotNull { person ->
        val personID = person["id"]?.text ?: return@mapNotNull null
        val personName = person["name"]?.text ?: return@mapNotNull null
        TitlePerson(id = personID, name = personName, role = person["role"]?.text, credit = "Actor", publicImage = artwork(person["image"]?.string))
      }
      val directors = credits(row["director"]?.texts ?: emptyList(), credit = "Director")
      val writers = credits(row["writer"]?.texts ?: emptyList(), credit = "Writer")
      var title = CatalogTitle(
        id = id,
        kind = kind,
        name = name,
        tmdbID = row["moviedb_id"]?.positiveInteger,
        poster = artwork(row["poster"]?.string),
        backdrop = artwork(row["background"]?.string),
        logo = artwork(row["logo"]?.string),
        overview = row["description"]?.text,
        year = releaseYear(row["year"], row["releaseInfo"]),
        releaseInfo = row["releaseInfo"]?.text,
        releaseDate = row["released"]?.text,
        certification = row["contentRating"]?.text ?: row["contentRating"]?.get("value")?.text ?: row["certification"]?.text,
        imdbRating = row["imdbRating"]?.rating,
        genres = row["genres"]?.texts?.take(4),
        runtimeLabel = row["runtime"]?.text,
        castNames = row["cast"]?.texts,
        people = if (actors != null || directors.isNotEmpty() || writers.isNotEmpty()) (actors ?: emptyList()) + directors + writers else null,
      )
      if (kind == CatalogKind.series) {
        val videos = row["videos"]
        title = title.copy(
          episodes = parseEpisodes(if (videos?.isNull == false) videos else row["episodes"], id = id),
          seasons = parseSeasons(row["seasons"], videos = videos, id = id),
          networks = companies(row["networks"]),
        )
      }
      return title
    }

    private fun credits(names: List<String>, credit: String): List<TitlePerson> =
      unique(names) { it }.map { TitlePerson(id = "$credit:$it", name = it, credit = credit) }

    private fun parseEpisodes(value: ProviderJSON?, id: String): List<CatalogEpisode> {
      val episodes = (value?.rows ?: emptyList()).mapNotNull { row ->
        val season = row["season"]?.integer ?: return@mapNotNull null
        val episodeField = row["episode"]
        val number = (if (episodeField?.isNull == false) episodeField else row["number"])?.integer ?: return@mapNotNull null
        val coordinates = EpisodeCoordinates(season = season, episode = number) ?: return@mapNotNull null
        val duration = row["runtime"]?.number?.let { minutes ->
          if (minutes > 0) posixDecimal(minutes, minimumFractionDigits = 0, maximumFractionDigits = 6) + " min" else null
        }
        val rating = row["rating"]?.rating
        CatalogEpisode(
          id = "$id:$season:$number",
          coordinates = coordinates,
          name = row["title"]?.text ?: row["name"]?.text ?: "Episode $number",
          overview = row["description"]?.text ?: row["overview"]?.text,
          thumbnail = artwork(row["thumbnail"]?.string),
          releaseDate = row["released"]?.text,
          runtimeLabel = row["runtime"]?.text ?: duration,
          imdbRating = row["imdbRating"]?.rating,
          rating = rating,
          ratingSource = if (rating == null) null else CatalogEpisode.RatingSource.cinemeta,
        )
      }
      return unique(episodes) { it.id }.sortedWith(compareBy({ it.coordinates.season }, { it.coordinates.episode }))
    }

    private fun parseSeasons(value: ProviderJSON?, videos: ProviderJSON?, id: String): List<SeriesSeason>? {
      val seasonRows = value?.array
      if (seasonRows != null) {
        return seasonRows.mapNotNull { row ->
          val number = row["number"]?.integer ?: return@mapNotNull null
          if (number !in 0..10_000) return@mapNotNull null
          val count = row["episodeCount"]?.positiveInteger ?: return@mapNotNull null
          SeriesSeason(id = "$id:$number", number = number, name = row["name"]?.text, episodeCount = count)
        }.sortedBy { it.number }
      }
      val videoRows = videos?.rows ?: return null
      val grouped = HashMap<Int, MutableSet<Int>>()
      for (row in videoRows) {
        val season = row["season"]?.integer ?: continue
        if (season !in 0..10_000) continue
        val episode = row["episode"]?.positiveInteger ?: continue
        grouped.getOrPut(season) { HashSet() }.add(episode)
      }
      return grouped.keys.sorted().map { number ->
        SeriesSeason(id = "$id:$number", number = number, name = null, episodeCount = grouped[number]?.size)
      }
    }

    private fun companies(value: ProviderJSON?): List<TitleCompany>? {
      val rows = (value?.array ?: emptyList()).mapNotNull { row ->
        val name = row.text ?: row["name"]?.text ?: return@mapNotNull null
        val companyID = row["id"]?.positiveInteger?.toString() ?: row["id"]?.text ?: "name:${name.lowercase()}"
        TitleCompany(id = companyID, name = name, logo = artwork(row["logo"]?.string))
      }
      return distinctCompanies(rows)
    }
  }
}

internal fun distinctCompanies(values: List<TitleCompany>): List<TitleCompany>? {
  val ids = HashSet<String>()
  val names = HashSet<String>()
  val selected = values.filter { company ->
    val name = company.name.lowercase()
    if (ids.contains(company.id) || names.contains(name)) return@filter false
    ids.add(company.id)
    names.add(name)
    true
  }
  return if (selected.isEmpty()) null else selected.take(30)
}

private val leadingYear = Regex("""\A[0-9]{4}""")

internal fun releaseYear(year: ProviderJSON?, info: ProviderJSON?): Int? {
  val candidates = listOf(year, info).mapNotNull { row ->
    val text = row?.text
    val prefix = text?.let { leadingYear.find(it) }
    if (prefix != null) prefix.value.toInt() else row?.integer
  }
  val maximum = Year.now().value + 1
  return candidates.firstOrNull()?.let { if (it in 1888..maximum) it else null }
}

private val acceptedArtwork: List<Regex> = listOf(
  """\Ahttps://image\.tmdb\.org/t/p/(?:w[0-9]+|original)/[\w.-]+\.(?:jpg|jpeg|png|webp|svg)\z""",
  """\Ahttps://episodes\.metahub\.space/tt[0-9]+/[0-9]+/[0-9]+/(?:w[0-9]+|original)\.(?:jpg|jpeg|png|webp)\z""",
  """\Ahttps://images\.metahub\.space/(?:poster|background|logo)/(?:small|medium|large|original)/tt[0-9]+/img\z""",
  """\Ahttps://bingecat\.com/ui/artwork-cache/(?:(?!\.{1,2}(?:/|$))[\w.-]+/)+(?!\.{1,2}$)[\w.-]+\z""",
).map { icuRegex(it) }

/**
 * A case-insensitive regex that reads `\w`, `\b`, `\d` and `\s` as Unicode
 * classes, as the ICU engine behind NSRegularExpression does.
 */
internal fun icuRegex(pattern: String): Regex = icuPattern(pattern).toRegex()

/**
 * Compiles [pattern] with ICU rules. The JVM needs `UNICODE_CHARACTER_CLASS`
 * for that; android's regex engine is ICU already and throws on the flag.
 */
internal fun icuPattern(pattern: String): Pattern =
  try {
    Pattern.compile(pattern, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE or Pattern.UNICODE_CHARACTER_CLASS)
  } catch (_: IllegalArgumentException) {
    Pattern.compile(pattern, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
  }

internal fun artwork(value: String?): String? {
  if (value == null) return null
  if (acceptedArtwork.none { it.containsMatchIn(value) }) return null
  return value
}

/** Percent-encodes UTF-8 bytes outside `allowed`, as `addingPercentEncoding(withAllowedCharacters:)` does. */
internal fun percentEncodedForProvider(value: String, allowed: String): String {
  val builder = StringBuilder()
  for (byte in value.toByteArray(Charsets.UTF_8)) {
    val code = byte.toInt() and 0xff
    val character = code.toChar()
    if (code < 0x80 && allowed.indexOf(character) >= 0) {
      builder.append(character)
    } else {
      builder.append('%').append("0123456789ABCDEF"[code shr 4]).append("0123456789ABCDEF"[code and 0x0f])
    }
  }
  return builder.toString()
}
