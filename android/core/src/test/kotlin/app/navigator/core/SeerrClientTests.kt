package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class SeerrClientTests {
  private val server = "http://seerr.test"
  private val user = """{"id":2,"displayName":"Demo","permissions":32}"""

  private fun session(method: SeerrMethod = SeerrMethod.account, secret: String = "s%3Aabc", permissions: Int = 32) =
    SeerrSession(server = server, method = method, secret = secret, userId = 2, userName = "Demo", permissions = permissions)

  @Test
  fun `signing in keeps the session cookie`() = runTest {
    val http = StubHttp { request ->
      when (request.path) {
        "/api/v1/status" -> StubResponse(200, """{"version":"2.0.0"}""")
        "/api/v1/auth/jellyfin" -> StubResponse(200, user, mapOf("Set-Cookie" to "connect.sid=s%3Aabc; Path=/; HttpOnly"))
        "/api/v1/movie/603" -> StubResponse(200, """{"mediaInfo":{"status":1,"requests":[]}}""")
        else -> null
      }
    }
    val connected = SeerrClient(http.client).connect("seerr.test", SeerrCredentials.Account("demo", "demo"))
    assertEquals(SeerrMethod.account, connected.method)
    assertEquals("s%3Aabc", connected.secret)
    assertEquals(server, connected.server)
    assertEquals("Demo", connected.userName)
    assertEquals(2, connected.userId)
    assertEquals(32, connected.permissions)

    // later calls send the cookie by hand, so no cookie jar shares it with another host
    SeerrClient(http.client).titleStatus(connected, SeerrMediaType.movie, 603)
    assertEquals("connect.sid=s%3Aabc", http.requests.last().headers.entries.first { it.key.equals("Cookie", ignoreCase = true) }.value)

    // the session survives a restart in the secure store, never in plain preferences
    val secure = InMemorySecureStore()
    SeerrSessionStore(secure).save(connected)
    assertEquals(connected, SeerrSessionStore(secure).load())
    SeerrSessionStore(secure).delete()
    assertNull(SeerrSessionStore(secure).load())
  }

  @Test
  fun `a rejected jellyfin sign in falls back to local for emails`() = runTest {
    val http = StubHttp { request ->
      when (request.path) {
        "/api/v1/auth/jellyfin" -> StubResponse(401, """{"message":"Unauthorized"}""")
        "/api/v1/auth/local" -> StubResponse(200, user, mapOf("Set-Cookie" to "connect.sid=s%3Alocal; Path=/"))
        else -> null
      }
    }
    val client = SeerrClient(http.client)
    val signIn = client.signIn(server, "demo@example.com", "demo")
    assertNotNull(signIn)
    assertEquals("s%3Alocal", signIn.secret)
    assertEquals(listOf("/api/v1/auth/jellyfin", "/api/v1/auth/local"), http.requests.map { it.path })
    assertTrue(http.requests.last().body!!.contains(""""email":"demo@example.com""""))

    // a name with no @ is not tried as a local account
    http.requests.clear()
    assertNull(client.signIn(server, "demo", "wrong"))
    assertEquals(listOf("/api/v1/auth/jellyfin"), http.requests.map { it.path })
  }

  @Test
  fun `api key requests send the key header`() = runTest {
    val http = StubHttp { request ->
      when (request.path) {
        "/api/v1/auth/me" -> StubResponse(200, """{"id":1,"displayName":"Admin","permissions":2}""")
        "/api/v1/request" -> StubResponse(201, """{"id":9}""")
        else -> null
      }
    }
    val client = SeerrClient(http.client)
    val signIn = client.keyUser(server, "mock-api-key")
    assertNotNull(signIn)
    assertEquals(SeerrMethod.key, signIn.method)
    assertEquals("mock-api-key", http.requests.single().headers.entries.first { it.key.equals("X-Api-Key", ignoreCase = true) }.value)

    client.request(session(SeerrMethod.key, "mock-api-key", permissions = 2), SeerrMediaType.movie, 603)
    val sent = http.requests.last()
    assertEquals("POST", sent.method)
    assertTrue(sent.headers.keys.none { it.equals("Cookie", ignoreCase = true) })
    assertEquals("mock-api-key", sent.headers.entries.first { it.key.equals("X-Api-Key", ignoreCase = true) }.value)
    assertEquals("""{"mediaType":"movie","mediaId":603}""", sent.body)
  }

  @Test
  fun `a duplicate request reads as already requested`() = runTest {
    val http = StubHttp { request -> if (request.path == "/api/v1/request") StubResponse(409, """{"message":"Request for this media already exists."}""") else null }
    val error = assertFailsWith<SeerrError.Refused> { SeerrClient(http.client).request(session(), SeerrMediaType.movie, 603) }
    assertEquals("This title is already requested.", error.message)
  }

  @Test
  fun `a request that creates nothing is an error`() = runTest {
    val http = StubHttp { request -> if (request.path == "/api/v1/request") StubResponse(202, """{"message":"No seasons available to request"}""") else null }
    val error = assertFailsWith<SeerrError.Refused> { SeerrClient(http.client).request(session(), SeerrMediaType.tv, 95480, listOf(1)) }
    assertEquals("Seerr has nothing left to request here.", error.message)
  }

  @Test
  fun `seerr finds the tmdb id for an imdb id`() = runTest {
    val http = StubHttp { StubResponse(200, """{"results":[{"id":344851,"mediaType":"tv"},{"id":550,"mediaType":"movie"}]}""") }
    val client = SeerrClient(http.client)
    assertEquals(550, client.tmdbID(session(), "tt0137523", SeerrMediaType.movie))
    // seerr rejects a bare colon
    assertTrue(http.requests.single().url.toString().endsWith("/api/v1/search?query=imdb%3Att0137523"), http.requests.single().url.toString())
    assertNull(client.tmdbID(session(), "tmdb:550", SeerrMediaType.movie))
    assertEquals(1, http.requests.size)
  }

  @Test
  fun `a server without a version is rejected`() = runTest {
    val http = StubHttp { request -> if (request.path == "/api/v1/status") StubResponse(200, """{"hello":"world"}""") else null }
    assertFailsWith<SeerrError.NotSeerr> { SeerrClient(http.client).confirmServer(server) }
    // no credential goes to an address that is not Seerr
    val error = assertFailsWith<SeerrError.Refused> {
      SeerrClient(http.client).connect(server, SeerrCredentials.Account("demo", "demo"))
    }
    assertEquals("This address is not a Seerr server. Check the address.", error.message)
    assertTrue(http.requests.none { it.path.contains("/auth/") })
  }

  @Test
  fun `title status skips specials`() = runTest {
    val details = """
      {"mediaInfo":{"status":4,"requests":[{"id":4,"status":1,"is4k":false,"seasons":[{"seasonNumber":3}]}],
        "seasons":[{"seasonNumber":1,"status":5},{"seasonNumber":2,"status":5},{"seasonNumber":3,"status":2}]},
       "posterPath":"/show.jpg","seasons":[{"seasonNumber":0,"name":"Specials","episodeCount":3},
         {"seasonNumber":1,"name":"Season 1","episodeCount":10,"posterPath":"/one.jpg"},{"seasonNumber":2,"name":"Season 2","episodeCount":10,"posterPath":"//evil.test/a.jpg"},
         {"seasonNumber":3,"name":"Season 3","episodeCount":10},{"seasonNumber":4,"name":"","episodeCount":8}]}
    """.trimIndent()
    val http = StubHttp { request -> if (request.path == "/api/v1/tv/1399") StubResponse(200, details) else null }
    val status = SeerrClient(http.client).titleStatus(session(), SeerrMediaType.tv, 1399)
    val ready = assertNotNull(status as? SeerrTitleStatus.Ready)
    assertEquals(SeerrState.partial, ready.state)
    assertTrue(ready.canRequest)
    assertEquals("$server/tv/1399", ready.url)
    val seasons = assertNotNull(ready.seasons)
    assertEquals(listOf(1, 2, 3, 4), seasons.map { it.seasonNumber })
    assertEquals(
      listOf(SeerrState.available, SeerrState.available, SeerrState.pending, SeerrState.requestable),
      seasons.map { it.state },
    )
    assertEquals("Season 4", seasons.last().name)
    assertEquals(10, seasons.first().episodeCount)
    // a season without a usable poster shows the show's
    assertEquals(listOf("one", "show"), seasons.take(2).map { it.poster?.removePrefix("https://image.tmdb.org/t/p/w342/")?.removeSuffix(".jpg") })
    assertEquals("https://image.tmdb.org/t/p/w342/show.jpg", ready.poster)
  }

  private val downloadingShow = """
    {"seasons":[{"seasonNumber":1,"name":"Season 1","episodeCount":7},{"seasonNumber":2,"name":"Season 2","episodeCount":7}],
     "mediaInfo":{"status":3,"requests":[{"id":3,"status":2,"is4k":false,"seasons":[{"seasonNumber":1},{"seasonNumber":2}]}],
                  "seasons":[{"seasonNumber":1,"status":3},{"seasonNumber":2,"status":3}],
                  "downloadStatus":[{"status":"downloading","size":2516582400,"sizeLeft":1509949440,"timeLeft":"00:12:00",
                                     "estimatedCompletionTime":"2999-01-01T00:00:00.000Z","episode":{"seasonNumber":1}}]}}
  """

  @Test
  fun `title status reads the download progress`() = runTest {
    val http = StubHttp { StubResponse(200, downloadingShow) }
    val ready = assertNotNull(SeerrClient(http.client).titleStatus(session(), SeerrMediaType.tv, 87739) as? SeerrTitleStatus.Ready)
    assertEquals(40, ready.progress?.percent)
    assertEquals(listOf(40, null), ready.seasons?.map { it.progress?.percent })
  }

  @Test
  fun `the account keeps an answer until the connection goes away`() = runTest {
    val http = StubHttp { StubResponse(200, downloadingShow) }
    val store = SeerrSessionStore(InMemorySecureStore()).apply { save(session()) }
    val account = SeerrAccount(store, SeerrClient(http.client))
    val title = SeerrTitle(SeerrMediaType.tv, "tt1", tmdbID = 87739)
    assertNull(account.known(title))
    account.warm(title, MetadataClient())
    assertEquals(40, account.known(title)?.status?.progress?.percent)
    // a card that comes back within a minute does not ask again
    account.warm(title, MetadataClient())
    assertEquals(1, http.requests.size)
    account.disconnect()
    assertNull(account.known(title))
    assertEquals(SeerrTitleStatus.NotConnected, account.titleStatus(title, MetadataClient()))
  }
}
