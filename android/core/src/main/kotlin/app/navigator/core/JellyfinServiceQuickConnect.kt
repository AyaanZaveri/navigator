package app.navigator.core

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.serialization.builtins.serializer
import okhttp3.OkHttpClient
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.HttpMethod
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.authenticateWithQuickConnect
import org.jellyfin.sdk.api.client.extensions.authenticationApi
import org.jellyfin.sdk.api.client.extensions.systemApi

/** A Jellyfin server found behind what the user typed, before sign-in. */
public data class ResolvedServer(
  val url: String,
  val name: String?,
)

// MARK: Finding the server

/**
 * Tries each address candidate with `GetPublicSystemInfo` and returns
 * the first that answers as a Jellyfin server.
 */
public suspend fun JellyfinService.Companion.resolveServer(
  address: String,
  deviceID: String,
  clientInfo: JellyfinService.ClientInfo,
  http: OkHttpClient = NavigatorHttp.default,
): ResolvedServer {
  val candidates = ServerAddress.candidates(address)
  if (candidates.isEmpty()) throw JellyfinService.ServiceError.InvalidAddress
  for (url in candidates) {
    currentCoroutineContext().ensureActive()
    val probe = makeClient(url, null, deviceID, clientInfo, http)
    val info = runCatchingCancellable { probe.systemApi.getPublicSystemInfo().content }.getOrNull()
    if (info?.id != null) return ResolvedServer(url = url, name = info.serverName)
  }
  currentCoroutineContext().ensureActive()
  throw JellyfinService.ServiceError.ServerUnreachable
}

// MARK: Quick Connect sign-in

/**
 * True when the server has Quick Connect turned on. Any failure reads
 * as off, so the app never offers an action that cannot work.
 */
public suspend fun JellyfinService.Companion.isQuickConnectEnabled(
  server: ResolvedServer,
  deviceID: String,
  clientInfo: JellyfinService.ClientInfo,
  http: OkHttpClient = NavigatorHttp.default,
): Boolean {
  val client = makeClient(server.url, null, deviceID, clientInfo, http)
  return quickConnectEnabled(client)
}

/**
 * Asks the server for a new code. The device ID must stay the same for
 * the whole sign-in, because the server ties the code to it.
 */
public suspend fun JellyfinService.Companion.initiateQuickConnect(
  server: ResolvedServer,
  deviceID: String,
  clientInfo: JellyfinService.ClientInfo,
  http: OkHttpClient = NavigatorHttp.default,
): QuickConnectCode {
  val client = makeClient(server.url, null, deviceID, clientInfo, http)
  val result = quickConnectCall(QuickConnectError.Step.initiate) { client.authenticationApi.initiateQuickConnect().content }
  if (result.code.isEmpty() || result.secret.isEmpty()) throw QuickConnectError.Rejected
  return QuickConnectCode(code = result.code, secret = result.secret)
}

/** Whether a signed-in device has approved the code yet. */
public suspend fun JellyfinService.Companion.quickConnectState(
  code: QuickConnectCode,
  server: ResolvedServer,
  deviceID: String,
  clientInfo: JellyfinService.ClientInfo,
  http: OkHttpClient = NavigatorHttp.default,
): QuickConnectState {
  val client = makeClient(server.url, null, deviceID, clientInfo, http)
  val result = quickConnectCall(QuickConnectError.Step.poll) {
    client.authenticationApi.getQuickConnectState(secret = code.secret).content
  }
  return QuickConnectState(authenticated = result.authenticated)
}

/**
 * Trades an approved code for a session, the same session password
 * sign-in returns.
 */
public suspend fun JellyfinService.Companion.authenticateWithQuickConnect(
  code: QuickConnectCode,
  server: ResolvedServer,
  deviceID: String,
  clientInfo: JellyfinService.ClientInfo,
  http: OkHttpClient = NavigatorHttp.default,
): StoredSession {
  val client = makeClient(server.url, null, deviceID, clientInfo, http)
  val result = quickConnectCall(QuickConnectError.Step.authenticate) {
    client.authenticationApi.authenticateWithQuickConnect(secret = code.secret).content
  }
  val token = result.accessToken ?: throw QuickConnectError.Rejected
  val user = result.user ?: throw QuickConnectError.Rejected
  return StoredSession(
    server = server.url,
    serverName = server.name,
    userID = user.id.jellyfinId(),
    userName = user.name ?: "",
    accessToken = token,
    deviceID = deviceID,
  )
}

// MARK: Authorizing another device

/** True when this server has Quick Connect turned on. */
public suspend fun JellyfinService.isQuickConnectEnabled(): Boolean = JellyfinService.quickConnectEnabled(client)

/** Approves the device that shows `code`, for the signed-in user. */
public suspend fun JellyfinService.authorizeQuickConnect(code: String) {
  val normalized = QuickConnect.normalizedCode(code)
  if (normalized.length != QuickConnect.codeLength) throw QuickConnectError.IncompleteCode
  // a raw request, because the swift code reads the body leniently: an answer that is
  // not a json bool still counts as approved. the sdk's typed call would fail to decode it.
  val response = JellyfinService.quickConnectCall(QuickConnectError.Step.authorize) {
    client.request(
      method = HttpMethod.POST,
      pathTemplate = "/QuickConnect/Authorize",
      queryParameters = mapOf("code" to normalized, "userId" to session.userID.jellyfinUUID()),
    )
  }
  // The server answers `true` when it approved the request.
  val approved = runCatching { NavigatorJson.decodeFromString(Boolean.serializer(), response.body.decodeToString()) }.getOrNull()
  if (approved == false) throw QuickConnectError.UnknownCode
}

// MARK: Shared

internal suspend fun JellyfinService.Companion.quickConnectEnabled(client: ApiClient): Boolean =
  runCatchingCancellable { client.authenticationApi.getQuickConnectEnabled().content }.getOrNull() ?: false

/**
 * Runs one Quick Connect call and turns its failure into a
 * `QuickConnectError`. Cancellation passes through unchanged.
 */
internal suspend fun <T> JellyfinService.Companion.quickConnectCall(
  step: QuickConnectError.Step,
  call: suspend () -> T,
): T =
  try {
    call()
  } catch (error: CancellationException) {
    throw error
  } catch (error: QuickConnectError) {
    throw error
  } catch (error: InvalidStatusException) {
    throw QuickConnectError.forStatus(error.status, step)
  } catch (error: Throwable) {
    // a cancelled okhttp call surfaces as an IOException; report it as cancellation, as
    // swift does for URLError.cancelled.
    if (!currentCoroutineContext().isActive) throw CancellationException("Quick Connect call cancelled", error)
    throw QuickConnectError.forTransport(error) ?: QuickConnectError.Rejected
  }
