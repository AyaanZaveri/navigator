package app.navigator.core

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jellyfin.sdk.model.serializer.toUUID
import org.jellyfin.sdk.model.serializer.toUUIDOrNull

// shared helpers that stand in for the foundation, coregraphics and cryptokit pieces
// NavigatorKit leans on. every ported file uses these, so their names are part of the
// porting contract in android/docs/porting-conventions.md.

/** The JSON settings every Codable port decodes with. */
public val NavigatorJson: Json = Json {
  // swift's Codable skips keys it does not model; servers add fields over time.
  ignoreUnknownKeys = true
  // a missing optional key decodes as null, like decodeIfPresent.
  explicitNulls = false
  coerceInputValues = true
  isLenient = true
  encodeDefaults = true
}

public object NavigatorHttp {
  /**
   * Gives a request that has no User-Agent the app's own, "Navigator/<version>". OkHttp would send
   * "okhttp/<version>", and a server behind Cloudflare answers that with 403. URLSession sends the
   * app's name and version, so Swift never hit this. A request that sets its own agent keeps it.
   */
  public val userAgentInterceptor: Interceptor = Interceptor { chain ->
    val request = chain.request()
    if (request.header("User-Agent") != null) {
      chain.proceed(request)
    } else {
      chain.proceed(request.newBuilder().header("User-Agent", SkipTimingProviders.userAgent).build())
    }
  }

  /**
   * Reads a JSON answer in full on okhttp's own thread. The Jellyfin SDK reads the body on the thread
   * of its caller, which is android's main thread, where a network read throws. A small answer has
   * often arrived by then, so only a slower or longer one failed, as from Jellyfin 12.
   */
  internal val jsonBodyInterceptor: Interceptor = Interceptor { chain ->
    val response = chain.proceed(chain.request())
    val type = response.body.contentType()
    // files, images and sockets keep streaming.
    if (type?.subtype?.endsWith("json") != true) {
      response
    } else {
      response.newBuilder().body(response.body.use { it.bytes() }.toResponseBody(type)).build()
    }
  }

  /** Matches URLSessionConfiguration.default with the 15 second request timeout NavigatorKit sets. */
  public val default: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .writeTimeout(15, TimeUnit.SECONDS)
      // okhttp sends five at a time to one server and holds the rest back. home gets a screen of title pages
      // ready, and those slow answers kept the page or list a person had just opened waiting behind them.
      .dispatcher(Dispatcher().apply { maxRequestsPerHost = 24 })
      // the one client carries every image, download and Jellyfin call, so one interceptor covers all of them.
      .addInterceptor(userAgentInterceptor)
      .build()
  }
}

/**
 * Sends a request without blocking a thread, like `URLSession.data(for:)`.
 * Cancelling the coroutine cancels the call. The caller closes the response.
 */
public suspend fun OkHttpClient.send(request: Request): Response =
  suspendCancellableCoroutine { continuation ->
    val call = newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(
      object : Callback {
        override fun onFailure(call: Call, e: IOException) {
          if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
          continuation.resume(response) { _, value, _ -> value.close() }
        }
      },
    )
  }

/**
 * Runs [block], which reads the call's answer with blocking reads, and closes
 * the connection as soon as the coroutine is cancelled.
 */
// a job's completion handler comes too late for this: the job only completes
// once the blocked read returns.
public suspend fun <T> Call.closingOnCancel(block: suspend (Call) -> T): T = coroutineScope {
  val watch = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
    try {
      awaitCancellation()
    } finally {
      this@closingOnCancel.cancel()
    }
  }
  try {
    block(this@closingOnCancel)
  } catch (error: IOException) {
    // the read fails because the connection closed, which is the cancel and no error.
    ensureActive()
    throw error
  } finally {
    watch.cancel()
  }
}

/** Sends a request and returns the status code and body text, closing the response. */
public suspend fun OkHttpClient.sendForText(request: Request): Pair<Int, String> =
  // reading the body blocks; keep it off the android main thread.
  withContext(Dispatchers.IO) { send(request).use { it.code to it.body.string() } }

/** `try?` that still lets cancellation through. */
public inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
  try {
    Result.success(block())
  } catch (cancel: CancellationException) {
    throw cancel
  } catch (error: Throwable) {
    Result.failure(error)
  }

// MARK: Geometry (CoreGraphics)

public data class Size(val width: Double, val height: Double) {
  public companion object {
    public val zero: Size = Size(0.0, 0.0)
  }
}

public data class Point(val x: Double, val y: Double) {
  public companion object {
    public val zero: Point = Point(0.0, 0.0)
  }
}

public data class Rect(val origin: Point, val size: Size) {
  public constructor(x: Double, y: Double, width: Double, height: Double) : this(Point(x, y), Size(width, height))

  val minX: Double get() = origin.x
  val minY: Double get() = origin.y
  val maxX: Double get() = origin.x + size.width
  val maxY: Double get() = origin.y + size.height
  val midX: Double get() = origin.x + size.width / 2
  val midY: Double get() = origin.y + size.height / 2
  val width: Double get() = size.width
  val height: Double get() = size.height

  public companion object {
    public val zero: Rect = Rect(Point.zero, Size.zero)
  }
}

/** One drawing step of a vector path; the app module turns a list of these into a Compose Path. */
public sealed interface PathCommand {
  public data class MoveTo(val point: Point) : PathCommand
  public data class LineTo(val point: Point) : PathCommand
  public data class QuadTo(val control: Point, val end: Point) : PathCommand
  public data class CubicTo(val control1: Point, val control2: Point, val end: Point) : PathCommand
  public data object Close : PathCommand
}

// MARK: Hashing (CryptoKit)

public fun ByteArray.sha256Hex(): String =
  MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

public fun String.sha256Hex(): String = toByteArray(Charsets.UTF_8).sha256Hex()

// MARK: Resources (Bundle.module)

public object NavigatorResources {
  /** Reads a file from core/src/main/resources, like Bundle.module.url(forResource:). */
  public fun text(name: String): String =
    checkNotNull(NavigatorResources::class.java.classLoader.getResourceAsStream(name)) { "missing resource $name" }
      .bufferedReader()
      .use { it.readText() }

  /** The same file as bytes, for a large one that is searched without decoding it. */
  public fun bytes(name: String): ByteArray =
    checkNotNull(NavigatorResources::class.java.classLoader.getResourceAsStream(name)) { "missing resource $name" }
      .use { it.readBytes() }
}

// MARK: Jellyfin ids

/** The 32 hex digit form Jellyfin servers send and the Swift SDK keeps as a String. */
public fun UUID.jellyfinId(): String = toString().replace("-", "")

/** Parses a Jellyfin id (with or without dashes) for the Kotlin SDK, which types ids as UUID. */
public fun String.jellyfinUUID(): UUID = toUUID()

public fun String.jellyfinUUIDOrNull(): UUID? = toUUIDOrNull()
