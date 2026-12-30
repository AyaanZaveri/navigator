package app.navigator.core

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.jupiter.api.Test

class NavigatorHttpTests {
  /** A client that runs the interceptor, then records the request it would send. */
  private fun client(seen: MutableList<Request>): OkHttpClient =
    OkHttpClient.Builder()
      .addInterceptor(NavigatorHttp.userAgentInterceptor)
      .addInterceptor(
        Interceptor { chain ->
          seen += chain.request()
          Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
            .body("".toResponseBody("text/plain".toMediaType())).build()
        },
      )
      .build()

  @Test
  fun `a request with no user agent sends the app name and version`() {
    SkipTimingProviders.appVersion = "1.4.2"
    val seen = mutableListOf<Request>()
    client(seen).newCall(Request.Builder().url("https://example.com/Users/1/Images/Primary").build()).execute().close()
    assertEquals("Navigator/1.4.2", seen.single().header("User-Agent"))
  }

  @Test
  fun `a request that sets its own user agent keeps it`() {
    val seen = mutableListOf<Request>()
    client(seen).newCall(Request.Builder().url("https://example.com/").header("User-Agent", "Custom/2").build()).execute().close()
    assertEquals("Custom/2", seen.single().header("User-Agent"))
  }

  @Test
  fun `a page still loads while a screen of title pages is asked for`() {
    // the title pages home and a rail get ready at once, eight titles with up to two requests each.
    assertTrue(NavigatorHttp.default.dispatcher.maxRequestsPerHost > 16)
  }

  @Test
  fun `the shared client never sends the okhttp agent`() {
    assertTrue(NavigatorHttp.default.interceptors.contains(NavigatorHttp.userAgentInterceptor))
  }

  /** A body that records whether anything has read it. */
  private class WatchedBody(private val type: String, text: String) : ResponseBody() {
    @Volatile var read = false
    private val source = object : ForwardingSource(Buffer().writeUtf8(text)) {
      override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also { read = true }
    }.buffer()

    override fun contentType() = type.toMediaType()
    override fun contentLength() = -1L
    override fun source() = source
  }

  private fun answer(body: ResponseBody): Response =
    OkHttpClient.Builder()
      .addInterceptor(NavigatorHttp.jsonBodyInterceptor)
      .addInterceptor(
        Interceptor { chain ->
          Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok").body(body).build()
        },
      )
      .build()
      .newCall(Request.Builder().url("https://example.com/Items").build())
      .execute()

  @Test
  fun `a json answer is read before the caller gets it`() {
    val body = WatchedBody("application/json; charset=utf-8; profile=\"PascalCase\"", "{\"Items\":[]}")
    answer(body).use { response ->
      assertTrue(body.read)
      assertEquals("{\"Items\":[]}", response.body.string())
    }
  }

  @Test
  fun `a file still streams`() {
    val body = WatchedBody("video/mp4", "film")
    answer(body).use { response ->
      assertFalse(body.read)
      assertEquals("film", response.body.string())
    }
  }

  @Test
  fun `a cancel ends a read that waits for data`(): Unit = runBlocking {
    // a live stream that stalls: it answers, sends a little, and then nothing.
    ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
      val served = launch(Dispatchers.IO) {
        server.accept().use { socket ->
          socket.getOutputStream().apply { write("HTTP/1.1 200 OK\r\n\r\nabc".toByteArray()) }.flush()
          // the read here ends when the client closes the connection.
          val input = socket.getInputStream()
          while (runCatching { input.read() }.getOrDefault(-1) >= 0) continue
        }
      }
      val waits = CompletableDeferred<Unit>()
      val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/").build()
      val client = OkHttpClient.Builder().readTimeout(20, TimeUnit.SECONDS).build()
      val reader = launch(Dispatchers.IO) {
        client.newCall(request).closingOnCancel { call ->
          call.execute().use { response ->
            val source = response.body.source()
            source.readByteArray(3)
            waits.complete(Unit)
            source.readByte()
          }
        }
      }
      waits.await()
      withTimeout(5_000) {
        reader.cancelAndJoin()
        served.join()
      }
      assertTrue(reader.isCancelled)
    }
  }
}
