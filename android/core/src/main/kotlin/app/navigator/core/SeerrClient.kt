package app.navigator.core

import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** What a person types to connect Seerr: an account, or an API key. */
public sealed interface SeerrCredentials {
  public data class Account(val username: String, val password: String) : SeerrCredentials

  public data class Key(val apiKey: String) : SeerrCredentials
}

/** Who Seerr says signed in, and the secret to keep. */
public data class SeerrSignIn(val user: SeerrUser, val method: SeerrMethod, val secret: String)

/** The parts of Seerr's user record Navigator reads. */
@Serializable
public data class SeerrUser(
  val id: Int? = null,
  val displayName: String? = null,
  val username: String? = null,
  val jellyfinUsername: String? = null,
  val email: String? = null,
  val permissions: Int? = null,
) {
  /** The name to show: the display name, then the Jellyfin name, the username and the email. */
  val name: String
    get() = listOf(displayName, jellyfinUsername, username, email)
      .firstOrNull { !it.isNullOrBlank() }
      ?.trim()
      ?.take(256)
      ?: "Seerr user"
}

/**
 * Talks to a Seerr server directly: the app has no server of its own.
 * Seerr's session is a `connect.sid` cookie. This client keeps it and sends
 * it as a `Cookie` header by hand, so a cookie jar never shares it with
 * another host. Authenticated calls never follow redirects, so a credential
 * stays on the host the person typed.
 */
public class SeerrClient(session: OkHttpClient = NavigatorHttp.default) {
  private val http: OkHttpClient = session.newBuilder().followRedirects(false).followSslRedirects(false).build()

  private class Reply(val status: Int, val text: String, val cookies: List<String>, val location: String?) {
    val json: JsonObject? get() = runCatching { NavigatorJson.parseToJsonElement(text).jsonObject }.getOrNull()

    val ok: Boolean get() = status in 200..299

    /** The `connect.sid` value Seerr set, if any. */
    val sessionCookie: String?
      get() = cookies.firstNotNullOfOrNull { Regex("^connect\\.sid=([^;]+)").find(it)?.groupValues?.get(1) }

    /** Seerr's own message for a refusal, or a plain one. */
    val message: String
      get() = (json?.get("message") as? JsonPrimitive)?.takeIf { it.isString }?.content?.take(300) ?: "Seerr rejected the request."
  }

  private class Auth(val method: SeerrMethod, val secret: String)

  private suspend fun call(
    url: HttpUrl,
    method: String = "GET",
    body: JsonObject? = null,
    auth: Auth? = null,
    timeoutSeconds: Long? = null,
  ): Reply {
    val builder = Request.Builder().url(url).header("Accept", "application/json")
    when {
      auth == null -> Unit
      auth.method == SeerrMethod.key -> builder.header("X-Api-Key", auth.secret)
      else -> builder.header("Cookie", "$sessionCookieName=${auth.secret}")
    }
    val payload = body?.let { Json.encodeToString(JsonObject.serializer(), it).toRequestBody(jsonType) }
    builder.method(method, payload ?: if (method == "POST") ByteArray(0).toRequestBody(null) else null)
    val client = if (timeoutSeconds == null) http else http.newBuilder().callTimeout(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS).build()
    try {
      return withContext(Dispatchers.IO) {
        client.send(builder.build()).use {
          Reply(it.code, it.body.string(), it.headers("Set-Cookie"), it.header("Location"))
        }
      }
    } catch (error: IOException) {
      throw SeerrError.Unreachable()
    }
  }

  private fun api(server: String, path: String, query: Map<String, String> = emptyMap()): HttpUrl {
    val url = "$server/api/v1$path".toHttpUrlOrNull() ?: throw SeerrError.InvalidAddress()
    return url.newBuilder().apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }.build()
  }

  /**
   * Confirms the address is a Seerr server before any credential goes to it.
   * It may redirect, for example from http to https; the returned address is
   * where it ends. A redirect to a different host is refused.
   */
  public suspend fun confirmServer(address: String): String {
    var url = api(address, "/status")
    var reply = call(url)
    var hops = 0
    while (reply.status in listOf(301, 302, 303, 307, 308) && hops < MAX_REDIRECTS) {
      url = reply.location?.let { url.resolve(it) } ?: throw SeerrError.Redirected()
      reply = call(url)
      hops += 1
    }
    if (!reply.ok) throw SeerrError.Status(reply.status, reply.message)
    if ((reply.json?.get("version") as? JsonPrimitive)?.takeIf { it.isString } == null) throw SeerrError.NotSeerr()
    val server = url.toString().replace(Regex("/api/v1/status$", RegexOption.IGNORE_CASE), "").trimEnd('/')
    // a password goes only to the host the person typed, never to another host it redirects to
    val typed = address.toHttpUrlOrNull()?.host
    if (server.toHttpUrlOrNull()?.host != typed) throw SeerrError.Redirected()
    return server
  }

  /**
   * Signs in with a username or email and password. Seerr accepts Jellyfin,
   * Emby and Plex-linked accounts through `auth/jellyfin` and its own local
   * accounts through `auth/local`. Returns null when neither accepts them.
   */
  public suspend fun signIn(server: String, username: String, password: String): SeerrSignIn? {
    val attempts = mutableListOf("/auth/jellyfin" to buildJsonObject { put("username", username); put("password", password) })
    // local accounts sign in with an email address
    if ('@' in username) attempts += "/auth/local" to buildJsonObject { put("email", username); put("password", password) }
    for ((path, body) in attempts) {
      val reply = call(api(server, path), method = "POST", body = body)
      if (!reply.ok) {
        // 401 and 403 are wrong credentials; 500 is how older Jellyseerr reports an unknown Jellyfin user
        if (reply.status in listOf(400, 401, 403, 500)) continue
        throw SeerrError.Status(reply.status, reply.message)
      }
      val secret = reply.sessionCookie ?: throw SeerrError.MissingSession()
      return SeerrSignIn(user = decodeUser(reply), method = SeerrMethod.account, secret = secret)
    }
    return null
  }

  /** Checks an API key. Seerr acts as the key's owner, usually the admin. */
  public suspend fun keyUser(server: String, key: String): SeerrSignIn? {
    val reply = call(api(server, "/auth/me"), auth = Auth(SeerrMethod.key, key))
    if (!reply.ok) {
      if (reply.status == 401 || reply.status == 403) return null
      throw SeerrError.Status(reply.status, reply.message)
    }
    return SeerrSignIn(user = decodeUser(reply), method = SeerrMethod.key, secret = key)
  }

  private fun decodeUser(reply: Reply): SeerrUser =
    try {
      NavigatorJson.decodeFromString(SeerrUser.serializer(), reply.text)
    } catch (_: SerializationException) {
      SeerrUser()
    }

  /**
   * Confirms the server, signs in and returns the session to keep. The
   * errors read as the web app's: each message says what to fix.
   */
  public suspend fun connect(address: String, credentials: SeerrCredentials): SeerrSession {
    if (address.isBlank()) throw SeerrError.Refused("Enter your Seerr server address")
    val server = try {
      confirmServer(normalizeSeerrServer(address))
    } catch (error: SeerrError) {
      throw SeerrError.Refused(addressMessage(error))
    }
    val signIn = try {
      when (credentials) {
        is SeerrCredentials.Key -> {
          val key = credentials.apiKey.trim()
          if (key.isEmpty() || key.length > 512 || !Regex("^[\\x21-\\x7e]+$").matches(key)) {
            throw SeerrError.Refused("Enter a valid Seerr API key")
          }
          keyUser(server, key)
            ?: throw SeerrError.Refused("Seerr didn’t accept this API key. Copy it again from Seerr’s General settings.")
        }
        is SeerrCredentials.Account -> {
          val username = credentials.username.trim()
          if (username.isEmpty() || username.length > 256 || credentials.password.length > 4096) {
            throw SeerrError.Refused("Enter your username or email")
          }
          signIn(server, username, credentials.password)
            ?: throw SeerrError.Refused("Couldn’t sign in. Check your username and password, and that Seerr lets this account sign in.")
        }
      }
    } catch (error: SeerrError.Refused) {
      throw error
    } catch (error: SeerrError) {
      throw SeerrError.Refused(addressMessage(error))
    }
    val userId = signIn.user.id
    if (userId == null || userId <= 0) throw SeerrError.Refused("Seerr sent an unexpected sign-in response.")
    return SeerrSession(
      server = server,
      method = signIn.method,
      secret = signIn.secret,
      userId = userId,
      userName = signIn.user.name,
      permissions = signIn.user.permissions ?: 0,
    )
  }

  private fun addressMessage(error: SeerrError): String = when {
    error is SeerrError.InvalidAddress -> "Enter a valid server address, such as 192.168.1.20:5055."
    error is SeerrError.NotSeerr || error is SeerrError.Redirected -> "${error.message} Check the address."
    else -> "Couldn’t reach this server. Check the address and that Seerr is running."
  }

  /** Ends an account session on the server. API keys stay valid. */
  public suspend fun signOut(session: SeerrSession) {
    if (session.method != SeerrMethod.account) return
    call(api(session.server, "/auth/logout"), method = "POST", auth = Auth(session.method, session.secret))
  }

  /** Availability and request state of one title, read as `movie/{id}` or `tv/{id}`. */
  public suspend fun titleStatus(session: SeerrSession, type: SeerrMediaType, tmdbID: Int): SeerrTitleStatus {
    val reply = try {
      call(api(session.server, "/${type.rawValue}/$tmdbID"), auth = Auth(session.method, session.secret), timeoutSeconds = 6)
    } catch (_: SeerrError) {
      return SeerrTitleStatus.Failed("Couldn’t reach Seerr.")
    }
    if (!reply.ok) {
      return when (reply.status) {
        404 -> SeerrTitleStatus.unknownTitle
        // seerr answers 403 when its session cookie has expired, and 401 for a reset API key
        401, 403 -> SeerrTitleStatus.Failed("Seerr no longer accepts this sign-in. Connect it again in Settings.", expired = true)
        else -> SeerrTitleStatus.Failed("Couldn’t reach Seerr.")
      }
    }
    val details = try {
      NavigatorJson.decodeFromString(Details.serializer(), reply.text)
    } catch (_: SerializationException) {
      return SeerrTitleStatus.Failed("Couldn’t reach Seerr.")
    }
    // newest request first, so a fresh request decides the state
    val requests = details.mediaInfo?.requests.orEmpty()
      .map { SeerrRequest(id = it.id ?: 0, status = it.status, is4k = it.is4k == true, seasons = it.seasons?.mapNotNull { season -> season.seasonNumber }) }
      .sortedByDescending { it.id }
    val downloads = details.mediaInfo?.downloadStatus.orEmpty().map {
      SeerrDownload(
        status = it.status,
        season = it.episode?.seasonNumber,
        size = it.size,
        sizeLeft = it.sizeLeft,
        estimatedCompletion = it.estimatedCompletionTime?.let { text -> runCatching { Instant.parse(text) }.getOrNull() },
      )
    }
    val state = seerrState(details.mediaInfo?.status, requests, downloads = downloads)
    val seasons = if (type != SeerrMediaType.tv) {
      null
    } else {
      details.seasons.orEmpty().mapNotNull { season ->
        val number = season.seasonNumber ?: return@mapNotNull null
        // specials are season 0, and Seerr's own picker leaves them out
        if (number <= 0) return@mapNotNull null
        val info = details.mediaInfo?.seasons?.firstOrNull { it.seasonNumber == number }
        val seasonState = if (state == SeerrState.available) SeerrState.available else seerrState(info?.status, requests, number, downloads)
        SeerrSeason(
          seasonNumber = number,
          name = season.name?.trim()?.takeIf { it.isNotEmpty() }?.take(120) ?: "Season $number",
          episodeCount = season.episodeCount ?: 0,
          state = if (seasonState == SeerrState.blocked) SeerrState.requestable else seasonState,
          poster = poster(season.posterPath) ?: poster(details.posterPath),
          progress = if (seasonState == SeerrState.downloading) seerrProgress(downloads, number) else null,
        )
      }
    }
    return SeerrTitleStatus.Ready(
      state = state,
      canRequest = seerrCanRequest(session.permissions, type),
      seasons = seasons,
      url = "${session.server}/${type.rawValue}/$tmdbID",
      // a show with some seasons on the server reads as partial while another one downloads
      progress = if (state == SeerrState.available) null else seerrProgress(downloads),
      poster = poster(details.posterPath),
    )
  }

  /**
   * The TMDB id behind an IMDb id. Seerr looks it up with its own TMDB access,
   * so it works without a token in Navigator. One IMDb id can match both a
   * movie and an unrelated show, so the type decides.
   */
  public suspend fun tmdbID(session: SeerrSession, imdbID: String, type: SeerrMediaType): Int? {
    if (!Regex("^tt\\d+$").matches(imdbID)) return null
    val url = api(session.server, "/search", mapOf("query" to "imdb:$imdbID"))
    val reply = call(url, auth = Auth(session.method, session.secret), timeoutSeconds = 6)
    if (!reply.ok) return null
    val page = runCatching { NavigatorJson.decodeFromString(SearchPage.serializer(), reply.text) }.getOrNull()
    return page?.results?.firstOrNull { it.mediaType == type.rawValue }?.id?.takeIf { it > 0 }
  }

  /** One of Seerr's title endpoints, as sent, for [SeerrMetadata]. */
  internal suspend fun read(session: SeerrSession, path: String, query: Map<String, String>, timeout: Double): ProviderJSON {
    val url = api(session.server, "/$path").newBuilder().apply {
      // a bare colon, plus or star in a query is a 400 in seerr, so every reserved character is encoded
      for ((name, value) in query.toSortedMap()) addEncodedQueryParameter(name, percentEncodedForProvider(value, providerQueryAllowed))
    }.build()
    val reply = try {
      call(url, auth = Auth(session.method, session.secret), timeoutSeconds = ceil(timeout).toLong())
    } catch (_: SeerrError) {
      throw CatalogError.Unavailable
    }
    if (!reply.ok) throw CatalogError.HttpStatus(reply.status)
    return withContext(Dispatchers.Default) { runCatching { ProviderJSON.decode(reply.text) }.getOrNull() } ?: throw CatalogError.InvalidResponse
  }

  /**
   * Sends a request. A show needs the season numbers to ask for. Throws
   * [SeerrError.Refused] with a plain message when Seerr says no.
   */
  public suspend fun request(session: SeerrSession, type: SeerrMediaType, tmdbID: Int, seasons: List<Int> = emptyList()) {
    val chosen = seasons.filter { it in 1..999 }.distinct()
    if (type == SeerrMediaType.tv && chosen.isEmpty()) throw SeerrError.Refused("Choose at least one season")
    val body = buildJsonObject {
      put("mediaType", type.rawValue)
      put("mediaId", tmdbID)
      if (type == SeerrMediaType.tv) put("seasons", buildJsonArray { chosen.forEach { add(JsonPrimitive(it)) } })
    }
    val reply = try {
      call(api(session.server, "/request"), method = "POST", body = body, auth = Auth(session.method, session.secret))
    } catch (_: SeerrError) {
      throw SeerrError.Refused("Couldn’t reach Seerr. Try again in a moment.")
    }
    // seerr answers 202 with only a message when every season is on the server or already asked for
    if (reply.ok && (reply.json?.get("id") as? JsonPrimitive)?.intOrNull == null) throw SeerrError.Refused("Seerr has nothing left to request here.")
    if (reply.ok) return
    throw SeerrError.Refused(
      when {
        reply.status == 409 -> "This title is already requested."
        reply.status == 401 -> "Seerr no longer accepts this sign-in. Connect it again in Settings."
        // seerr reports quota limits and missing permissions with 403 and a readable message
        reply.status == 403 ->
          if (Regex("quota", RegexOption.IGNORE_CASE).containsMatchIn(reply.message)) "You’ve reached your request limit in Seerr." else "Your Seerr account can’t request this title."
        reply.status >= 500 -> "Seerr couldn’t send the request to Radarr or Sonarr. Ask your server admin to check Seerr’s services."
        else -> "Couldn’t reach Seerr. Try again in a moment."
      },
    )
  }

  @Serializable
  private data class Details(val mediaInfo: Info? = null, val seasons: List<DetailSeason>? = null, val posterPath: String? = null)

  @Serializable
  private data class Info(
    val status: Int? = null,
    val requests: List<InfoRequest>? = null,
    val seasons: List<InfoSeason>? = null,
    val downloadStatus: List<InfoDownload>? = null,
  )

  @Serializable
  private data class InfoDownload(
    val status: String? = null,
    val episode: InfoSeason? = null,
    val size: Double? = null,
    val sizeLeft: Double? = null,
    val estimatedCompletionTime: String? = null,
  )

  @Serializable
  private data class SearchPage(val results: List<SearchRow>? = null)

  @Serializable
  private data class SearchRow(val id: Int? = null, val mediaType: String? = null)

  @Serializable
  private data class InfoRequest(val id: Int? = null, val status: Int? = null, val is4k: Boolean? = null, val seasons: List<InfoSeason>? = null)

  @Serializable
  private data class InfoSeason(val seasonNumber: Int? = null, val status: Int? = null)

  @Serializable
  private data class DetailSeason(
    val seasonNumber: Int? = null,
    val name: String? = null,
    val episodeCount: Int? = null,
    val posterPath: String? = null,
  )

  /** Seerr sends TMDB's bare file path. Anything else is dropped, so a server can't point the app at another host. */
  private fun poster(path: String?): String? =
    path?.takeIf { posterPath.matches(it) }?.let { "https://image.tmdb.org/t/p/w342$it" }

  private companion object {
    val posterPath = Regex("^/[\\w.-]+\\.(jpg|jpeg|png|webp)$", RegexOption.IGNORE_CASE)
    const val sessionCookieName = "connect.sid"
    const val MAX_REDIRECTS = 5
    val jsonType = "application/json".toMediaType()
  }
}

/**
 * Keeps the Seerr session in the platform's secret storage ([SecureStore]):
 * the cookie or key never goes in plain preferences.
 */
public class SeerrSessionStore(private val store: SecureStore = SecureStore.default) {
  public fun load(): SeerrSession? {
    val text = store.string(key) ?: return null
    return runCatching { NavigatorJson.decodeFromString(SeerrSession.serializer(), text) }.getOrNull()
  }

  public fun save(session: SeerrSession) {
    store.setString(NavigatorJson.encodeToString(SeerrSession.serializer(), session), key)
  }

  public fun delete() {
    store.setString(null, key)
  }

  private companion object {
    const val key = "app.navigator.seerr/session"
  }
}

/** The title a page or card asks Seerr about. [id] is its IMDb id, or `tmdb:603` when that is all there is. */
public data class SeerrTitle(val type: SeerrMediaType, val id: String, val tmdbID: Int? = null) {
  public constructor(title: CatalogTitle) : this(SeerrMediaType.forKind(title.kind), title.id, title.tmdbID)

  internal val key: String get() = "${type.rawValue}-$id"
}

/**
 * The connected Seerr server for the whole app. Settings connects and
 * disconnects it, and title pages read it: [session] changes when either
 * happens, so an open page asks Seerr again.
 *
 * It keeps what Seerr said about each title, so a page a card prefetched
 * draws its Request pill on the first frame. Pages still ask again.
 */
public class SeerrAccount(
  private val store: SeerrSessionStore = SeerrSessionStore(),
  public val client: SeerrClient = SeerrClient(),
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
  /** An answer about a title. A null [status] means Seerr does not know it. */
  public class Known internal constructor(public val status: SeerrTitleStatus.Ready?, internal val at: Long)

  private val _session = MutableStateFlow<SeerrSession?>(runCatching { store.load() }.getOrNull())

  /** The saved connection, or null when Seerr is not connected. */
  public val session: StateFlow<SeerrSession?> = _session.asStateFlow()

  private val known = ConcurrentHashMap<String, Known>()

  /** Reads on their way, shared by a card's prefetch, its poster and the page. */
  private val running = ConcurrentHashMap<String, Deferred<SeerrTitleStatus>>()
  private val tmdbIDs = ConcurrentHashMap<String, Int>()

  /** Connects and keeps the session. Throws [SeerrError.Refused] with the text to show. */
  public suspend fun connect(address: String, credentials: SeerrCredentials): SeerrSession {
    val connected = client.connect(address, credentials)
    store.save(connected)
    forget()
    _session.value = connected
    return connected
  }

  /** Ends the Seerr session when the server is reachable, and forgets it either way. */
  public suspend fun disconnect() {
    val current = _session.value
    store.delete()
    _session.value = null
    forget()
    if (current != null) runCatchingCancellable { client.signOut(current) }
  }

  private fun forget() {
    known.clear()
    running.clear()
    tmdbIDs.clear()
  }

  /** The last answer for [title], or null when nobody asked yet. */
  public fun known(title: SeerrTitle): Known? = known[title.key]

  /**
   * How [title] stands on the connected server. Callers that ask at the same
   * time share one request. [SeerrTitleStatus.NotConnected] without a connection.
   */
  public suspend fun titleStatus(title: SeerrTitle, metadata: MetadataClient): SeerrTitleStatus {
    val current = _session.value ?: return SeerrTitleStatus.NotConnected
    val request = running.computeIfAbsent(title.key) {
      scope.async {
        try {
          val id = tmdbID(title, metadata)
          if (id == null) SeerrTitleStatus.unknownTitle else client.titleStatus(current, title.type, id)
        } catch (_: SeerrError) {
          SeerrTitleStatus.Failed("Couldn’t reach Seerr.")
        }
      }
    }
    try {
      val status = request.await()
      // an answer from a connection that changed meanwhile is not kept
      if (_session.value === current && (status is SeerrTitleStatus.Ready || status == SeerrTitleStatus.unknownTitle)) {
        remember(status as? SeerrTitleStatus.Ready, title)
      }
      return status
    } finally {
      if (request.isCompleted) running.remove(title.key, request)
    }
  }

  private fun remember(status: SeerrTitleStatus.Ready?, title: SeerrTitle) {
    if (known.size > KNOWN_LIMIT) known.clear()
    known[title.key] = Known(status, System.nanoTime())
  }

  /** Asks ahead for a card on screen, at most once a minute. */
  public suspend fun warm(title: SeerrTitle, metadata: MetadataClient) {
    val entry = known[title.key]
    if (entry != null && System.nanoTime() - entry.at < WARM_NANOS) return
    titleStatus(title, metadata)
  }

  /** TMDB's poster through Seerr, for a title whose own source has none. */
  public suspend fun poster(title: SeerrTitle, metadata: MetadataClient): String? {
    val entry = known[title.key]
    val status = if (entry != null) entry.status else titleStatus(title, metadata) as? SeerrTitleStatus.Ready
    return status?.poster
  }

  private suspend fun tmdbID(title: SeerrTitle, metadata: MetadataClient): Int? {
    (title.tmdbID ?: tmdbIDs[title.key])?.let { return it }
    if (!title.id.startsWith("tt")) return null
    val kind = if (title.type == SeerrMediaType.movie) CatalogKind.movie else CatalogKind.series
    // the app's own TMDB lookup needs a token. without one, seerr finds the id with its own TMDB access.
    val found = runCatchingCancellable { metadata.tmdbID(kind, title.id) }.getOrNull()
      ?: _session.value?.let { client.tmdbID(it, title.id, title.type) }
    return found?.also { tmdbIDs[title.key] = it }
  }

  /** Sends a request, then reads the title again. Throws [SeerrError.Refused] with the text to show. */
  public suspend fun request(title: SeerrTitle, metadata: MetadataClient, seasons: List<Int> = emptyList()): SeerrTitleStatus {
    val current = _session.value ?: throw SeerrError.Refused("Connect Seerr in Settings first")
    val id = tmdbID(title, metadata) ?: throw SeerrError.Refused(SeerrTitleStatus.unknownTitle.error)
    client.request(current, title.type, id, seasons)
    val status = client.titleStatus(current, title.type, id)
    if (status is SeerrTitleStatus.Ready && _session.value === current) remember(status, title)
    return status
  }

  private companion object {
    const val KNOWN_LIMIT = 200
    const val WARM_NANOS = 60_000_000_000L
  }
}
