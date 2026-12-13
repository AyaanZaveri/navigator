package app.navigator.core

import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

/** What a stubbed route answers: a status code, a body and optional headers. */
data class StubResponse(val status: Int = 200, val body: String = "", val headers: Map<String, String> = emptyMap())

/** A request the stub saw, kept so tests can check what was sent. */
data class StubRequest(val method: String, val url: HttpUrl, val headers: Map<String, String>, val body: String?) {
  val path: String get() = url.encodedPath
  fun query(name: String): String? = url.queryParameter(name)
}

/**
 * Plays the part of the Swift tests' URLProtocol fixtures: every request goes to [route]
 * instead of the network. A route that returns null answers 404, so a test that forgets a
 * route fails loudly instead of reaching a real server.
 *
 * ```
 * val http = StubHttp { request ->
 *   when (request.path) {
 *     "/3/authentication" -> StubResponse(200, """{"success":true}""")
 *     else -> null
 *   }
 * }
 * val client = MetadataClient(session = http.client)
 * ```
 */
class StubHttp(private val route: (StubRequest) -> StubResponse?) {
  val requests: MutableList<StubRequest> = CopyOnWriteArrayList()

  val client: OkHttpClient =
    OkHttpClient.Builder()
      .addInterceptor(Interceptor { chain -> answer(chain.request()) })
      .build()

  private fun answer(request: Request): Response {
    val body = request.body?.let { requestBody -> Buffer().also { requestBody.writeTo(it) }.readUtf8() }
    val seen = StubRequest(request.method, request.url, request.headers.associate { it.first to it.second }, body)
    requests += seen
    val response = route(seen) ?: StubResponse(404, "")
    return Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(response.status)
      .message("stub")
      .apply { response.headers.forEach { (name, value) -> header(name, value) } }
      .body(response.body.toResponseBody("application/json".toMediaType()))
      .build()
  }
}

/**
 * A stable Jellyfin id for a fixture name. The Swift fixtures use ids such as "movie"; the
 * Kotlin SDK types ids as UUID, so the Kotlin tests use jf("movie") in both the fixture JSON
 * and the assertions.
 */
fun jf(name: String): String = name.sha256Hex().take(32)

/** Live tests run only with NAVIGATOR_LIVE_DEMO=1, like the Swift package tests. */
object Live {
  val enabled: Boolean get() = System.getenv("NAVIGATOR_LIVE_DEMO") == "1"
}
