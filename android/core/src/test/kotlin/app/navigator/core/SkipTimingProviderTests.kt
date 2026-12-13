package app.navigator.core

import java.io.File
import java.io.IOException
import java.time.Duration as JavaDuration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/**
 * Provider responses. The Breaking Bad S1E1 bodies are live responses from
 * 2026-12-10 (runtime asked: 3486 s). The Modern Family bodies are the
 * desktop fixtures in scripts/fixtures.
 */
internal object SkipFixtures {
  const val theIntroDBBreakingBad = """{"tvdb_id":81189,"type":"tv","season":1,"episode":1,"group_duration_ms":3500000,"intro":[{"start_ms":228664,"end_ms":246511,"confidence":0.8499999909132792,"submission_count":16}],"credits":[{"start_ms":3433024,"end_ms":null,"confidence":0.8499999963055499,"submission_count":20}]}"""
  const val skipDBBreakingBad = """{"imdb_id":"tt0903747","season":1,"episode":1,"segments":{"intro":{"start_ms":229500,"end_ms":246500,"adjusted":false,"offset_ms":-14000,"match":"exact","confidence":0.9},"recap":null,"outro":{"start_ms":3434000,"end_ms":3500000,"adjusted":false,"offset_ms":-14000,"match":"exact","confidence":0.9},"preview":null},"intro_length_estimate_ms":17000}"""
  const val introDBBreakingBad = """{"imdb_id":"tt0903747","media_type":"tv","is_movie":false,"season":1,"episode":1,"intro":null,"recap":null,"outro":{"start_sec":3431,"end_sec":3500,"start_ms":3431000,"end_ms":3500000,"confidence":1,"submission_count":1,"updated_at":"2026-04-14T12:21:01.935Z"},"post_credits":null,"no_intro":true,"no_recap":true,"no_outro":false}"""

  const val theIntroDBModernFamily = """{"tvdb_id":95011,"type":"tv","season":8,"episode":16,"group_duration_ms":1301049,"credits":[{"start_ms":641366,"end_ms":null,"confidence":0,"submission_count":2}]}"""
  const val introDBModernFamily = """{"imdb_id":"tt1442437","media_type":"tv","is_movie":false,"season":8,"episode":16,"intro":null,"recap":null,"outro":null,"post_credits":null,"no_intro":false,"no_recap":false,"no_outro":false}"""
  const val skipDBExactIntro = """{"start_ms":65700,"end_ms":78000,"adjusted":false,"offset_ms":0,"match":"exact","confidence":0.9}"""
  const val skipDBModernFamilyExact = """{"imdb_id":"tt1442437","season":8,"episode":16,"segments":{"intro":$skipDBExactIntro,"recap":null,"outro":{"start_ms":1263000,"end_ms":1342100,"adjusted":false,"offset_ms":0,"match":"exact","confidence":0.9},"preview":null},"intro_length_estimate_ms":12500}"""
  const val skipDBModernFamilyOtherRelease = """{"imdb_id":"tt1442437","season":8,"episode":16,"segments":{"intro":{"start_ms":65700,"end_ms":78000,"adjusted":false,"offset_ms":-52100,"match":"out-of-range","confidence":0.6},"recap":null,"outro":{"start_ms":1263000,"end_ms":1342100,"adjusted":false,"offset_ms":-52100,"match":"out-of-range","confidence":0.6},"preview":null},"intro_length_estimate_ms":12500}"""
  const val skipDBModernFamilyS5E11 = """{"imdb_id":"tt1442437","season":5,"episode":11,"segments":{"intro":{"start_ms":72700,"end_ms":85300,"adjusted":false,"offset_ms":0,"match":"exact","confidence":0.9},"recap":null,"outro":{"start_ms":1240300,"end_ms":1309500,"adjusted":false,"offset_ms":0,"match":"exact","confidence":0.9},"preview":null},"intro_length_estimate_ms":12500}"""

  val breakingBad = SkipTimingQuery(
    kind = SkipTimingQuery.Kind.episode, imdbID = "tt0903747", tmdbID = 1396, tvdbID = 81189,
    season = 1, episode = 1, durationSeconds = 3486.0,
  )
  val modernFamily = SkipTimingQuery(
    kind = SkipTimingQuery.Kind.episode, imdbID = "tt1442437", tmdbID = 1421, tvdbID = 95011,
    season = 8, episode = 16, durationSeconds = 1342.1,
  )

  fun json(text: String): ProviderJSON = ProviderJSON.decode(text.toByteArray(Charsets.UTF_8))

  /** A SkipDB response with one intro row, changed by `patch`. */
  fun skipDBIntro(patch: Map<String, JsonElement>, echo: Triple<String, Int, Int> = Triple("tt1442437", 8, 16)): ProviderJSON {
    val intro = JsonObject(NavigatorJson.parseToJsonElement(skipDBExactIntro).jsonObject + patch)
    val body = buildJsonObject {
      put("imdb_id", echo.first)
      put("season", echo.second)
      put("episode", echo.third)
      put("segments", buildJsonObject { put("intro", intro) })
    }
    return ProviderJSON.decode(body.toString().toByteArray(Charsets.UTF_8))
  }
}

private fun ranges(segments: List<SkipSegment>): List<List<String>> =
  segments.map { listOf(it.kind.rawValue, "${it.start}", "${it.end}", it.trust.rawValue) }

private fun patch(vararg pairs: Pair<String, Any?>): Map<String, JsonElement> =
  pairs.associate { (key, value) ->
    key to when (value) {
      null -> JsonNull
      is String -> JsonPrimitive(value)
      is Number -> JsonPrimitive(value)
      is Boolean -> JsonPrimitive(value)
      else -> error("unsupported $value")
    }
  }

class TheIntroDBParsingTests {
  @Test
  fun `live breaking bad response parses`() {
    val body = SkipFixtures.json(SkipFixtures.theIntroDBBreakingBad)
    val segments = TheIntroDBClient.parse(body, query = SkipFixtures.breakingBad)
    // The group is 14 s longer than the file: within 15 s, so verified.
    assertEquals(
      listOf(listOf("intro", "228.664", "246.511", "verified"), listOf("credits", "3433.024", "3486.0", "verified")),
      ranges(segments),
    )
    assertTrue(segments.all { it.source == SkipSegment.Source.theIntroDB && (it.confidence ?: 0.0) > 0.84 })
    val exactRuntime = SkipFixtures.breakingBad.copy(durationSeconds = 3501.0)
    assertTrue(TheIntroDBClient.parse(body, query = exactRuntime).all { it.trust == SkipSegment.Trust.exact })
  }

  @Test
  fun `group runtime more than 15 seconds off is unverified`() {
    val body = SkipFixtures.json("""{"group_duration_ms":4469000,"intro":[{"start_ms":0,"end_ms":31400,"confidence":0.3}]}""")
    val query = SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, tvdbID = 1, season = 1, episode = 1, durationSeconds = 1400.0)
    assertEquals(listOf(listOf("intro", "0.0", "31.4", "unverified")), ranges(TheIntroDBClient.parse(body, query = query)))
    var close = query.copy(durationSeconds = 4454.0)
    assertEquals(SkipSegment.Trust.verified, TheIntroDBClient.parse(body, query = close).firstOrNull()?.trust)
    // Exact runtime with weak consensus stays verified, so it never auto-skips.
    close = close.copy(durationSeconds = 4469.0)
    assertEquals(SkipSegment.Trust.verified, TheIntroDBClient.parse(body, query = close).firstOrNull()?.trust)
  }

  @Test
  fun `zero and invalid confidence are dropped`() {
    // Modern Family S08E16: credits from 10:41 with confidence 0 would skip half the story.
    val body = SkipFixtures.json(SkipFixtures.theIntroDBModernFamily)
    assertTrue(TheIntroDBClient.parse(body, query = SkipFixtures.modernFamily).isEmpty())
    val invalid = SkipFixtures.json(
      """{"intro":[{"start_ms":1000,"end_ms":2000,"confidence":1.2},{"start_ms":1000,"end_ms":2000,"confidence":"high"},{"start_ms":3000,"end_ms":4000,"confidence":null}]}""",
    )
    val segments = TheIntroDBClient.parse(invalid, query = SkipFixtures.modernFamily)
    assertEquals(listOf(listOf("intro", "3.0", "4.0", "verified")), ranges(segments))
    assertNull(segments.firstOrNull()?.confidence)
  }

  @Test
  fun `null edges missing fields and bounds`() {
    val body = SkipFixtures.json(
      """
      {"intro":[{"start_ms":null,"end_ms":30000},{"start_ms":null,"end_ms":null},{"start_ms":5000},{"start_ms":-1,"end_ms":9000},
                {"start_ms":9000,"end_ms":9000},{"start_ms":"1","end_ms":9000}],
       "recap":{"start_ms":40000,"end_ms":50000},
       "credits":[{"start_ms":1300000,"end_ms":null},{"start_ms":1300000,"end_ms":1343000},{"start_ms":1300000,"end_ms":1343200}],
       "preview":[{"start_ms":1330000,"end_ms":1340000}]}
      """.trimIndent(),
    )
    // Null start is 0, null end is the runtime, an end up to 1 s past the runtime stays, and no time moves.
    assertEquals(
      listOf(
        listOf("intro", "0.0", "30.0", "verified"), listOf("recap", "40.0", "50.0", "verified"),
        listOf("credits", "1300.0", "1342.1", "verified"), listOf("credits", "1300.0", "1343.0", "verified"),
        listOf("preview", "1330.0", "1340.0", "verified"),
      ),
      ranges(TheIntroDBClient.parse(body, query = SkipFixtures.modernFamily)),
    )
  }

  @Test
  fun `provider ordered credits are not judged here`() {
    // Breaking Bad S5E14: opening titles labelled as credits. The plan's
    // half-runtime rule drops the first range; the provider keeps both.
    val body = SkipFixtures.json(
      """{"credits":[{"start_ms":291000,"end_ms":307000,"confidence":0.1},{"start_ms":2787000,"end_ms":2846000,"confidence":0.175}]}""",
    )
    val query = SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, tvdbID = 81189, season = 5, episode = 14, durationSeconds = 2847.0)
    assertEquals(listOf(291.0, 2787.0), TheIntroDBClient.parse(body, query = query).map { it.start })
  }

  @Test
  fun `request prefers tvdb for shows and tmdb for movies`() {
    val query = SkipFixtures.breakingBad.copy(tvdbEpisodeID = 349232)
    val request = assertNotNull(TheIntroDBClient.request(query))
    assertEquals(
      mapOf(
        "tvdb_id" to "81189", "season" to "1", "episode" to "1", "tvdb_episode_id" to "349232",
        "duration_ms" to "3486000", "details" to "true", "merge_unknown" to "false",
      ),
      queryItems(request.url),
    )
    assertEquals("tvdb:81189", request.cacheID)
    val movie = SkipTimingQuery(kind = SkipTimingQuery.Kind.movie, imdbID = "tt0133093", tmdbID = 603, durationSeconds = 8160.4)
    val movieRequest = assertNotNull(TheIntroDBClient.request(movie))
    assertEquals(
      mapOf("tmdb_id" to "603", "duration_ms" to "8160400", "details" to "true", "merge_unknown" to "false"),
      queryItems(movieRequest.url),
    )
    val imdbOnly = SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, imdbID = "tt0903747", season = 0, episode = 2, durationSeconds = 600.0)
    assertEquals("tt0903747", queryItems(assertNotNull(TheIntroDBClient.request(imdbOnly)).url)["imdb_id"])
    assertNull(
      TheIntroDBClient.request(SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, imdbID = "nm123", season = 1, episode = 1, durationSeconds = 600.0)),
    )
    assertNull(TheIntroDBClient.request(SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, tvdbID = 1, season = 1, durationSeconds = 600.0)))
    assertNull(TheIntroDBClient.request(SkipTimingQuery(kind = SkipTimingQuery.Kind.movie, tmdbID = 1, durationSeconds = Double.NaN)))
  }
}

class SkipDBParsingTests {
  @Test
  fun `modern family exact release is exact`() {
    val segments = SkipDBClient.parse(SkipFixtures.json(SkipFixtures.skipDBModernFamilyExact), query = SkipFixtures.modernFamily)
    assertEquals(listOf(listOf("intro", "65.7", "78.0", "exact"), listOf("credits", "1263.0", "1342.1", "exact")), ranges(segments))
    assertTrue(segments.all { it.source == SkipSegment.Source.skipDB && it.confidence == 0.9 })
    val s5e11 = SkipFixtures.modernFamily.copy(season = 5, episode = 11, durationSeconds = 1309.5)
    assertEquals(
      listOf(listOf("intro", "72.7", "85.3", "exact"), listOf("credits", "1240.3", "1309.5", "exact")),
      ranges(SkipDBClient.parse(SkipFixtures.json(SkipFixtures.skipDBModernFamilyS5E11), query = s5e11)),
    )
  }

  @Test
  fun `other release keeps only in range timings as unverified`() {
    val query = SkipFixtures.modernFamily.copy(durationSeconds = 1290.0)
    // The credits end at 1342.1, past this 1290 s file, so they drop. Nothing shifts.
    assertEquals(
      listOf(listOf("intro", "65.7", "78.0", "unverified")),
      ranges(SkipDBClient.parse(SkipFixtures.json(SkipFixtures.skipDBModernFamilyOtherRelease), query = query)),
    )
  }

  @Test
  fun `live breaking bad response parses`() {
    // "exact" 14 s off with adjusted false: a nearby release, so verified.
    // The outro ends at 3500 s, past the 3486 s file, so it drops.
    val segments = SkipDBClient.parse(SkipFixtures.json(SkipFixtures.skipDBBreakingBad), query = SkipFixtures.breakingBad)
    assertEquals(listOf(listOf("intro", "229.5", "246.5", "verified")), ranges(segments))
  }

  @Test
  fun `echoed i ds must match the request`() {
    val wrongEpisode = SkipFixtures.skipDBIntro(emptyMap(), echo = Triple("tt1442437", 8, 15))
    assertEquals(
      SkipTimingError.MismatchedResponse,
      assertFailsWith<SkipTimingError> { SkipDBClient.parse(wrongEpisode, query = SkipFixtures.modernFamily) },
    )
    val wrongShow = SkipFixtures.skipDBIntro(emptyMap(), echo = Triple("tt0903747", 8, 16))
    assertEquals(
      SkipTimingError.MismatchedResponse,
      assertFailsWith<SkipTimingError> { SkipDBClient.parse(wrongShow, query = SkipFixtures.modernFamily) },
    )
    val missingEcho = SkipFixtures.json("""{"segments":{"intro":${SkipFixtures.skipDBExactIntro}}}""")
    assertEquals(
      SkipTimingError.MismatchedResponse,
      assertFailsWith<SkipTimingError> { SkipDBClient.parse(missingEcho, query = SkipFixtures.modernFamily) },
    )
    // A season estimate with no segment is just no answer.
    val estimate = SkipFixtures.json("""{"intro_length_estimate_ms":12500,"segments":{"intro":null}}""")
    assertTrue(SkipDBClient.parse(estimate, query = SkipFixtures.modernFamily).isEmpty())
    assertTrue(SkipDBClient.parse(SkipFixtures.json("{}"), query = SkipFixtures.modernFamily).isEmpty())
  }

  @ParameterizedTest
  @MethodSource("unusablePatches")
  fun `match rules drop unusable rows`(patch: Map<String, JsonElement>) {
    assertTrue(SkipDBClient.parse(SkipFixtures.skipDBIntro(patch), query = SkipFixtures.modernFamily).isEmpty())
  }

  @Test
  fun `match rules set trust`() {
    fun trust(patch: Map<String, JsonElement>, duration: Double = 1342.1): SkipSegment.Trust? {
      val query = SkipFixtures.modernFamily.copy(durationSeconds = duration)
      return SkipDBClient.parse(SkipFixtures.skipDBIntro(patch), query = query).firstOrNull()?.trust
    }
    assertEquals(SkipSegment.Trust.exact, trust(patch()))
    assertEquals(SkipSegment.Trust.exact, trust(patch("offset_ms" to 1500)))
    assertEquals(SkipSegment.Trust.unverified, trust(patch("confidence" to 0.7)))
    assertEquals(SkipSegment.Trust.verified, trust(patch("match" to "shifted", "offset_ms" to -3000, "confidence" to 0.82)))
    assertEquals(SkipSegment.Trust.verified, trust(patch("match" to "shifted", "offset_ms" to 0)))
    assertEquals(
      SkipSegment.Trust.verified,
      trust(patch("match" to "exact", "adjusted" to false, "offset_ms" to -10000), duration = 1332.1),
    )
    assertEquals(SkipSegment.Trust.unverified, trust(patch("match" to "out-of-range", "offset_ms" to -52100)))
    assertEquals(SkipSegment.Trust.unverified, trust(patch("match" to "agnostic", "offset_ms" to 0)))
    val shifted = SkipDBClient.parse(
      SkipFixtures.skipDBIntro(patch("match" to "exact", "adjusted" to false, "offset_ms" to -10000)),
      query = SkipFixtures.modernFamily,
    )
    assertEquals(65.7, shifted.firstOrNull()?.start, "SkipDB times are never shifted")
  }

  @Test
  fun `request asks for original boundaries`() {
    val request = assertNotNull(SkipDBClient.request(SkipFixtures.modernFamily))
    assertEquals(
      mapOf("imdb_id" to "tt1442437", "season" to "8", "episode" to "16", "duration" to "1342.1", "adjust" to "none"),
      queryItems(request.url),
    )
    val movie = SkipTimingQuery(kind = SkipTimingQuery.Kind.movie, imdbID = "tt0133093", durationSeconds = 8160.0)
    assertEquals(
      mapOf("imdb_id" to "tt0133093", "duration" to "8160", "adjust" to "none"),
      queryItems(assertNotNull(SkipDBClient.request(movie)).url),
    )
    assertNull(
      SkipDBClient.request(SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, tmdbID = 1421, season = 8, episode = 16, durationSeconds = 1342.0)),
    )
  }

  companion object {
    // Ported from the desktop rejects.
    @JvmStatic
    fun unusablePatches(): List<Map<String, JsonElement>> = listOf(
      patch("confidence" to 1.2), patch("confidence" to 0.4), patch("offset_ms" to 5000, "adjusted" to true),
      patch("match" to "shifted", "offset_ms" to 16000),
      patch("start_ms" to -1), patch("end_ms" to 9_999_999), patch("match" to "unknown"), patch("offset_ms" to "0"),
      patch("match" to "exact", "offset_ms" to 3000, "adjusted" to null), patch("match" to "agnostic", "offset_ms" to 5),
      patch("match" to "out-of-range", "adjusted" to true),
    )
  }
}

class IntroDBParsingTests {
  @Test
  fun `live breaking bad response parses`() {
    val body = SkipFixtures.json(SkipFixtures.introDBBreakingBad)
    val query = SkipFixtures.breakingBad.copy(durationSeconds = 3500.2)
    val segments = IntroDBClient.parse(body, query = query)
    assertEquals(listOf(listOf("credits", "3431.0", "3500.0", "verified")), ranges(segments))
    assertTrue(segments.firstOrNull()?.confidence == 1.0 && segments.firstOrNull()?.source == SkipSegment.Source.introDB)
    // The outro ends past a 3486 s file.
    assertTrue(IntroDBClient.parse(body, query = SkipFixtures.breakingBad).isEmpty())
  }

  @Test
  fun `null segments and post credits give nothing`() {
    assertTrue(IntroDBClient.parse(SkipFixtures.json(SkipFixtures.introDBModernFamily), query = SkipFixtures.modernFamily).isEmpty())
    val postCredits = SkipFixtures.json("""{"post_credits":{"start_ms":1330000,"end_ms":1340000},"intro":{"start_sec":10,"end_sec":40}}""")
    assertEquals(listOf(listOf("intro", "10.0", "40.0", "verified")), ranges(IntroDBClient.parse(postCredits, query = SkipFixtures.modernFamily)))
  }

  @Test
  fun `request validates i ds and numbers`() {
    val request = assertNotNull(IntroDBClient.request(SkipFixtures.breakingBad))
    assertEquals(mapOf("imdb_id" to "tt0903747", "season" to "1", "episode" to "1"), queryItems(request.url))
    val movie = SkipTimingQuery(kind = SkipTimingQuery.Kind.movie, imdbID = "tt0133093", durationSeconds = 8160.0)
    assertEquals(mapOf("imdb_id" to "tt0133093", "is_movie" to "true"), queryItems(assertNotNull(IntroDBClient.request(movie)).url))
    for (
    query in listOf(
      SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, imdbID = "tt123456", season = 1, episode = 1, durationSeconds = 600.0),
      SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, imdbID = "tt123456789", season = 1, episode = 1, durationSeconds = 600.0),
      SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, imdbID = "tt0903747", season = 0, episode = 1, durationSeconds = 600.0),
      SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, imdbID = "tt0903747", season = 1, episode = 0, durationSeconds = 600.0),
      SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, imdbID = "tt0903747", season = 1, durationSeconds = 600.0),
      SkipTimingQuery(kind = SkipTimingQuery.Kind.episode, imdbID = "tt0903747", season = 1, episode = 1, durationSeconds = 0.0),
    )
    ) {
      assertNull(IntroDBClient.request(query))
    }
  }
}

class SkipTimingCacheTests {
  private fun temporaryDirectory(): File = File(System.getProperty("java.io.tmpdir"), UUID.randomUUID().toString())

  @Test
  fun `key rounds the runtime to ten seconds`() {
    fun runtime(seconds: Double): Int =
      SkipTimingCache.Key(source = SkipSegment.Source.skipDB, id = "tt1", season = 1, episode = 1, durationSeconds = seconds).runtime
    assertEquals(1340, runtime(1342.1))
    assertEquals(1340, runtime(1344.9))
    assertEquals(1350, runtime(1345.0))
    assertEquals(1340, runtime(1336.0))
    assertEquals(0, runtime(Double.NaN))
    val key = SkipTimingCache.Key(source = SkipSegment.Source.skipDB, id = "tt1", season = 1, episode = 1, durationSeconds = 1342.1)
    assertEquals(SkipTimingCache.Key(source = SkipSegment.Source.skipDB, id = "tt1", season = 1, episode = 1, durationSeconds = 1338.0), key)
    assertNotEquals(SkipTimingCache.Key(source = SkipSegment.Source.introDB, id = "tt1", season = 1, episode = 1, durationSeconds = 1342.1), key)
    assertNotEquals(SkipTimingCache.Key(source = SkipSegment.Source.skipDB, id = "tt1", season = 1, episode = 2, durationSeconds = 1342.1), key)
  }

  @Test
  fun `hits last 30 days and misses 3 days`() = runTest {
    val directory = temporaryDirectory()
    try {
      val clock = TestClock(Instant.ofEpochSecond(1_000_000))
      val cache = SkipTimingCache(directory = directory, now = clock.read)
      val hit = SkipTimingCache.Key(source = SkipSegment.Source.skipDB, id = "tt1", season = 1, episode = 1, durationSeconds = 1300.0)
      val miss = SkipTimingCache.Key(source = SkipSegment.Source.introDB, id = "tt1", season = 1, episode = 1, durationSeconds = 1300.0)
      cache.save("{}".toByteArray(), hit, hasSegments = true)
      cache.save(null, miss, hasSegments = false)
      val reopened = SkipTimingCache(directory = directory, now = clock.read)
      assertEquals("{}", reopened.entry(hit)?.body?.toString(Charsets.UTF_8))
      assertNull(reopened.entry(miss)?.body)
      assertNotNull(reopened.entry(miss))
      clock.advance(3.0 * 86_400 - 1)
      assertNotNull(reopened.entry(miss))
      clock.advance(2.0)
      assertNull(reopened.entry(miss))
      assertNotNull(reopened.entry(hit))
      clock.advance(27.0 * 86_400)
      assertNull(reopened.entry(hit))
      // An entry saved in the future is not trusted.
      val future = SkipTimingCache(directory = directory, now = { Instant.ofEpochSecond(0) })
      assertNull(future.entry(hit))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `the intro db answers last one day`() = runTest {
    val directory = temporaryDirectory()
    try {
      val clock = TestClock(Instant.ofEpochSecond(1_000_000))
      val cache = SkipTimingCache(directory = directory, now = clock.read)
      val hit = SkipTimingCache.Key(source = SkipSegment.Source.theIntroDB, id = "tvdb:1", season = 1, episode = 1, durationSeconds = 1300.0)
      val miss = SkipTimingCache.Key(source = SkipSegment.Source.theIntroDB, id = "tvdb:1", season = 1, episode = 2, durationSeconds = 1300.0)
      cache.save("{}".toByteArray(), hit, hasSegments = true)
      cache.save(null, miss, hasSegments = false)
      clock.advance(86_400.0 - 1)
      assertNotNull(cache.entry(hit))
      assertNotNull(cache.entry(miss))
      clock.advance(2.0)
      assertNull(cache.entry(hit))
      assertNull(cache.entry(miss))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `bounds entries and ignores broken files`() = runTest {
    val directory = temporaryDirectory()
    try {
      val cache = SkipTimingCache(directory = directory)
      fun key(number: Int): SkipTimingCache.Key =
        SkipTimingCache.Key(source = SkipSegment.Source.theIntroDB, id = "tvdb:$number", season = 1, episode = 1, durationSeconds = 1300.0)
      for (number in 0..SkipTimingCache.maxEntries) {
        cache.save("""{"n":$number}""".toByteArray(), key(number), hasSegments = true)
      }
      assertNull(cache.entry(key(0)))
      assertNotNull(cache.entry(key(SkipTimingCache.maxEntries)))
      cache.save(ByteArray(SkipTimingCache.maxBodyBytes + 1), key(-1), hasSegments = true)
      assertNull(cache.entry(key(-1)))
      File(directory, "timings.json").writeBytes("broken".toByteArray())
      assertNull(SkipTimingCache(directory = directory).entry(key(1)))
    } finally {
      directory.deleteRecursively()
    }
  }
}

class SkipTimingFactoryTests {
  @Test
  fun `lookups follow the fixed order`() {
    val all = SkipTimingProviders.lookups(
      enabled = setOf(SkipSegment.Source.introDB, SkipSegment.Source.jellyfin, SkipSegment.Source.skipDB, SkipSegment.Source.theIntroDB),
      cache = null,
    )
    assertEquals(listOf(SkipSegment.Source.theIntroDB, SkipSegment.Source.skipDB, SkipSegment.Source.introDB), all.map { it.source })
    assertEquals(listOf(SkipSegment.Source.introDB), SkipTimingProviders.lookups(enabled = setOf(SkipSegment.Source.introDB), cache = null).map { it.source })
    assertTrue(SkipTimingProviders.lookups(enabled = emptySet(), cache = null).isEmpty())
  }

  @Test
  fun `rate limit reset header forms`() {
    val now = Instant.ofEpochSecond(1_800_000_000)
    fun reset(headers: Map<String, String>): Double {
      val request = Request.Builder().url("https://api.example.test").build()
      val response = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(429).message("")
        .apply { headers.forEach { (name, value) -> header(name, value) } }
        .build()
      val reset = SkipTimingRateLimiter.resetDate(response, now = now)
      return JavaDuration.between(now, reset).toNanos() / 1_000_000_000.0
    }
    assertEquals(10.0, reset(mapOf("X-RateLimit-Reset" to "10")))
    assertEquals(30.0, reset(mapOf("X-RateLimit-Reset" to "1800000030")))
    assertEquals(45.0, reset(mapOf("X-RateLimit-Reset" to "1800000045000")))
    assertEquals(20.0, reset(mapOf("Retry-After" to "20")))
    assertEquals(60.0, reset(emptyMap()))
    assertEquals(3600.0, reset(mapOf("X-RateLimit-Reset" to "999999999")))
    assertEquals(60.0, reset(mapOf("X-RateLimit-Reset" to "soon")))
  }
}

/**
 * Network behavior through a stubbed client. Each test makes its own stub,
 * so they need no serialization. These run on a real dispatcher: the
 * timeouts and cancellation they check are wall clock behavior.
 */
class SkipTimingNetworkTests {
  private fun temporaryDirectory(): File = File(System.getProperty("java.io.tmpdir"), UUID.randomUUID().toString())

  private fun realTime(block: suspend CoroutineScope.() -> Unit) = runTest(timeout = 30.seconds) {
    withContext(Dispatchers.Default) { block() }
  }

  @Test
  fun `requests carry query and plain user agent`() = realTime {
    val stub = SkipStub { request ->
      when (request.url.host) {
        "api.theintrodb.org" -> SkipAnswer(200, emptyMap(), SkipFixtures.theIntroDBBreakingBad)
        "api.skipdb.tv" -> SkipAnswer(200, emptyMap(), SkipFixtures.skipDBBreakingBad)
        else -> SkipAnswer(200, emptyMap(), SkipFixtures.introDBBreakingBad)
      }
    }
    val lookups = SkipTimingProviders.lookups(
      enabled = setOf(SkipSegment.Source.theIntroDB, SkipSegment.Source.skipDB, SkipSegment.Source.introDB),
      session = stub.client, cache = null, rateLimiter = SkipTimingRateLimiter(),
    )
    val results = mutableMapOf<SkipSegment.Source, List<SkipSegment>>()
    for (lookup in lookups) results[lookup.source] = lookup.segments(SkipFixtures.breakingBad)
    assertEquals(2, results[SkipSegment.Source.theIntroDB]?.size)
    assertEquals(1, results[SkipSegment.Source.skipDB]?.size)
    assertEquals(true, results[SkipSegment.Source.introDB]?.isEmpty())
    val requests = stub.requests
    assertEquals(listOf("api.theintrodb.org", "api.skipdb.tv", "api.introdb.app"), requests.map { it.url.host })
    assertEquals(listOf("/v4/media", "/api/segments", "/segments"), requests.map { it.url.encodedPath })
    for (request in requests) {
      val agent = assertNotNull(request.header("User-Agent"))
      assertTrue(agent == "Navigator" || agent.startsWith("Navigator/"))
      assertNull(request.header("Authorization"))
    }
    // okhttp requests carry no timeout of their own; the cap lives on each client's http.
    for (lookup in lookups) {
      val http = when (lookup) {
        is TheIntroDBClient -> lookup.http
        is SkipDBClient -> lookup.http
        is IntroDBClient -> lookup.http
        else -> error("unexpected lookup")
      }
      assertTrue(http.timeout <= SkipTimingProviders.requestTimeout)
    }
    assertEquals("3486", queryItems(requests[1].url)["duration"])
  }

  @Test
  fun `not found is cached as a miss and failures are not`() = realTime {
    val directory = temporaryDirectory()
    try {
      val cache = SkipTimingCache(directory = directory)
      var status = 404
      val stub = SkipStub { SkipAnswer(status, emptyMap(), "") }
      val client = IntroDBClient(session = stub.client, cache = cache, rateLimiter = SkipTimingRateLimiter())
      assertTrue(client.segments(SkipFixtures.breakingBad).isEmpty())
      assertTrue(client.segments(SkipFixtures.breakingBad).isEmpty())
      assertEquals(1, stub.requests.size, "A cached miss makes no second request")

      val skipStub = SkipStub { SkipAnswer(status, emptyMap(), "") }
      val skipDB = SkipDBClient(session = skipStub.client, cache = cache, rateLimiter = SkipTimingRateLimiter())
      status = 500
      assertEquals(SkipTimingError.HttpStatus(500), assertFailsWith<SkipTimingError> { skipDB.segments(SkipFixtures.breakingBad) })
      status = 200
      assertTrue(skipDB.segments(SkipFixtures.breakingBad).isEmpty(), "An empty body is no answer")
      assertEquals(2, skipStub.requests.size, "The failure was not cached")
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `invalid json and mismatches throw and are not cached`() = realTime {
    val directory = temporaryDirectory()
    try {
      val cache = SkipTimingCache(directory = directory)
      var body = "invalid json"
      val stub = SkipStub { SkipAnswer(200, emptyMap(), body) }
      val client = SkipDBClient(session = stub.client, cache = cache, rateLimiter = SkipTimingRateLimiter())
      assertEquals(SkipTimingError.InvalidResponse, assertFailsWith<SkipTimingError> { client.segments(SkipFixtures.modernFamily) })
      body = SkipFixtures.skipDBModernFamilyExact.replace(""""episode":16""", """"episode":15""")
      assertEquals(SkipTimingError.MismatchedResponse, assertFailsWith<SkipTimingError> { client.segments(SkipFixtures.modernFamily) })
      body = SkipFixtures.skipDBModernFamilyExact
      assertEquals(2, client.segments(SkipFixtures.modernFamily).size)
      assertEquals(3, stub.requests.size)
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `cached bodies are checked against the exact runtime`() = realTime {
    val directory = temporaryDirectory()
    try {
      val stub = SkipStub { SkipAnswer(200, emptyMap(), SkipFixtures.theIntroDBBreakingBad) }
      val client = TheIntroDBClient(session = stub.client, cache = SkipTimingCache(directory = directory), rateLimiter = SkipTimingRateLimiter())
      assertEquals(3486.0, client.segments(SkipFixtures.breakingBad).lastOrNull()?.end)
      val nearby = SkipFixtures.breakingBad.copy(durationSeconds = 3488.0)
      assertEquals(3488.0, client.segments(nearby).lastOrNull()?.end, "A null end is this file's runtime")
      assertEquals(1, stub.requests.size)
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `rate limit backs off until the reset`() = realTime {
    val limiter = SkipTimingRateLimiter()
    val stub = SkipStub { SkipAnswer(429, mapOf("X-RateLimit-Reset" to "10"), "") }
    val client = TheIntroDBClient(session = stub.client, cache = null, rateLimiter = limiter)
    assertFailsWith<SkipTimingError> { client.segments(SkipFixtures.breakingBad) }
    val until = assertNotNull(limiter.blockedUntil(SkipSegment.Source.theIntroDB))
    val sinceNow = JavaDuration.between(Instant.now(), until).toNanos() / 1_000_000_000.0
    assertTrue(sinceNow > 8 && sinceNow <= 10)
    assertEquals(SkipTimingError.RateLimited(until = until), assertFailsWith<SkipTimingError> { client.segments(SkipFixtures.breakingBad) })
    assertEquals(1, stub.requests.size, "No request while backing off")
    assertNull(limiter.blockedUntil(SkipSegment.Source.skipDB), "Each provider backs off on its own")
    assertNull(limiter.blockedUntil(SkipSegment.Source.theIntroDB, now = until.plusSeconds(1)))
  }

  @Test
  fun `slow requests time out`() = realTime {
    val stub = SkipStub { null }
    val http = SkipTimingHTTP(session = stub.client, rateLimiter = SkipTimingRateLimiter()).copy(timeout = 0.2)
    val client = SkipDBClient(http = http, cache = null)
    val started = TimeSource.Monotonic.markNow()
    assertEquals(SkipTimingError.TimedOut, assertFailsWith<SkipTimingError> { client.segments(SkipFixtures.modernFamily) })
    assertTrue(started.elapsedNow() < 2.seconds)
  }

  @Test
  fun `cancelling the task stops the request`() = realTime {
    val stub = SkipStub { null }
    val client = SkipDBClient(session = stub.client, cache = null, rateLimiter = SkipTimingRateLimiter())
    val task = async { client.segments(SkipFixtures.modernFamily) }
    delay(50.milliseconds)
    task.cancel()
    val started = TimeSource.Monotonic.markNow()
    assertFailsWith<Throwable> { task.await() }
    assertTrue(started.elapsedNow() < 1.seconds)
  }
}

private fun queryItems(url: String): Map<String, String> = queryItems(url.toHttpUrl())

private fun queryItems(url: HttpUrl): Map<String, String> =
  (0 until url.querySize).associate { url.queryParameterName(it) to (url.queryParameterValue(it) ?: "") }

private class TestClock(private var time: Instant) {
  private val lock = Any()

  val read: () -> Instant = { synchronized(lock) { time } }

  fun advance(seconds: Double) {
    synchronized(lock) { time = time.plusNanos((seconds * 1_000_000_000).toLong()) }
  }
}

private data class SkipAnswer(val status: Int, val headers: Map<String, String>, val body: String)

/**
 * Answers provider requests from a handler, like the Swift SkipStubProtocol.
 * A null answer never responds, for timeout and cancellation checks; it
 * waits until okhttp cancels the call, as URLSession does.
 */
private class SkipStub(private val handler: (Request) -> SkipAnswer?) {
  val requests: MutableList<Request> = CopyOnWriteArrayList()

  val client: OkHttpClient = OkHttpClient.Builder()
    .addInterceptor(
      Interceptor { chain ->
        val request = chain.request()
        requests += request
        val answer = handler(request)
        if (answer == null) {
          while (!chain.call().isCanceled()) Thread.sleep(5)
          throw IOException("Canceled")
        }
        Response.Builder()
          .request(request)
          .protocol(Protocol.HTTP_1_1)
          .code(answer.status)
          .message("stub")
          .apply { answer.headers.forEach { (name, value) -> header(name, value) } }
          .body(answer.body.toResponseBody("application/json".toMediaType()))
          .build()
      },
    )
    .build()
}
