package app.navigator.ui.search

import app.navigator.core.CatalogKind
import app.navigator.core.InMemorySettingsStore
import app.navigator.core.LiveChannelGroup
import app.navigator.core.LiveChannelPage
import app.navigator.core.LiveProgram
import app.navigator.core.LiveTVModel
import app.navigator.core.LiveTVSource
import app.navigator.core.MetadataClient
import app.navigator.core.SearchStore
import java.io.IOException
import java.time.Instant
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchModelTest {
  /** Cinemeta search answers for any term, recording each request path. */
  private class StubCinemeta {
    val paths: MutableList<String> = Collections.synchronizedList(mutableListOf())

    val client: OkHttpClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        val url = chain.request().url
        paths += url.encodedPath
        val kind = if ("/series/" in url.encodedPath) "series" else "movie"
        val id = if (kind == "movie") "tt1160419" else "tt10466872"
        val body = """{"metas":[{"id":"$id","type":"$kind","name":"Dune"}]}"""
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .body(body.toResponseBody("application/json".toMediaType()))
          .build()
      }
      .build()
  }

  private fun request(term: String, attempt: Int = 0) = SearchRequest(term = term, discoveryRevision = 0, service = null, attempt = attempt)

  @Test
  fun `typing sends one search for the term the person stops on`() = runTest {
    val stub = StubCinemeta()
    val metadata = MetadataClient(session = stub.client)
    val model = SearchModel(
      scope = backgroundScope,
      search = { search(it.term, metadata = metadata) },
      discover = {},
    )
    model.search(request("d"))
    advanceTimeBy(100)
    model.search(request("du"))
    advanceTimeBy(100)
    model.search(request("dune"))
    advanceTimeBy(299)
    runCurrent()
    // still inside the 300ms debounce of the last keystroke: nothing sent.
    assertTrue(stub.paths.isEmpty())

    model.store.phase.first { it == SearchStore.Phase.results }
    model.lastSearch.first { it == request("dune") }
    assertEquals(
      setOf("/catalog/movie/top/search=dune.json", "/catalog/series/top/search=dune.json"),
      stub.paths.toSet(),
    )
    assertEquals(2, stub.paths.size)
    assertEquals(2, model.store.results.value.all.size)
  }

  @Test
  fun `a finished request is not sent again, a retry is`() = runTest {
    val terms = mutableListOf<String>()
    val model = SearchModel(scope = backgroundScope, search = { terms += it.term }, discover = {})
    model.search(request("dune"))
    runCurrent()
    model.search(request(""))
    runCurrent()
    model.search(request("dune"))
    runCurrent()
    assertEquals(listOf("dune", "", "dune"), terms)

    // the same request again, as when the tab comes back: kept.
    model.search(request("dune"))
    runCurrent()
    assertEquals(3, terms.size)

    model.retrySearch()
    assertEquals(1, model.searchAttempt.value)
    model.search(request("dune", attempt = model.searchAttempt.value))
    runCurrent()
    assertEquals(4, terms.size)
  }

  @Test
  fun `entering sports cancels a pending title and restores an idle search`() = runTest {
    val model = SearchModel(scope = backgroundScope, search = { search(it.term) }, discover = {})
    model.search(request(""))
    runCurrent()
    model.search(request("nba"))
    runCurrent()
    assertEquals("nba", model.store.results.value.term)
    model.search(request(""))
    runCurrent()
    assertEquals("", model.store.results.value.term)
    assertEquals(SearchStore.Phase.idle, model.store.phase.value)
    assertEquals(request(""), model.lastSearch.value)
  }

  @Test
  fun `switching discovery kinds cancels an unfinished movie request and returns to movies`() = runTest {
    val calls = mutableListOf<CatalogKind>()
    val model = SearchModel(
      scope = backgroundScope,
      search = {},
      discover = {
        calls += it.kind
        if (calls.size == 1) kotlinx.coroutines.awaitCancellation()
      },
    )
    val movies = DiscoveryRequest(0, 0, CatalogKind.movie)
    val series = movies.copy(kind = CatalogKind.series)
    model.loadDiscovery(movies)
    runCurrent()
    model.loadDiscovery(series)
    runCurrent()
    assertEquals(series, model.finishedDiscovery.value)
    model.loadDiscovery(movies)
    runCurrent()
    assertEquals(movies, model.finishedDiscovery.value)
    assertEquals(listOf(CatalogKind.movie, CatalogKind.series, CatalogKind.movie), calls)
  }

  @Test
  fun `a failed discovery says so and a retry clears it`() = runTest {
    var fail = true
    val model = SearchModel(
      scope = backgroundScope,
      search = {},
      discover = { if (fail) throw IOException("offline") },
    )
    assertNull(model.finishedDiscovery.value)
    model.loadDiscovery(DiscoveryRequest(revision = 0, attempt = 0))
    runCurrent()
    assertTrue(model.discoveryFailed.value)
    assertEquals(DiscoveryRequest(0, 0), model.finishedDiscovery.value)

    fail = false
    model.retryDiscovery()
    model.loadDiscovery(DiscoveryRequest(revision = 0, attempt = model.discoveryAttempt.value))
    runCurrent()
    assertFalse(model.discoveryFailed.value)
    assertEquals(DiscoveryRequest(0, 1), model.finishedDiscovery.value)
  }

  @Test
  fun `live TV is searched with each term, and not without live TV`() = runTest {
    val live = LiveTVModel(source = EmptyLiveTV(), accountKey = "test", defaults = InMemorySettingsStore(), scope = backgroundScope)
    val asked = mutableListOf<String>()
    val model = SearchModel(scope = backgroundScope, search = {}, discover = {}, searchLiveTV = { _, request -> asked += request.term + if (request.leagues) " with leagues" else "" })
    model.searchLive(LiveSearchRequest("t", live))
    runCurrent()
    model.searchLive(LiveSearchRequest("tsn", live))
    runCurrent()
    // the store waits before it asks the server, so there is no wait here.
    assertEquals(listOf("t", "tsn"), asked)
    model.searchLive(LiveSearchRequest("tsn", live))
    model.searchLive(LiveSearchRequest("tsn", live = null))
    runCurrent()
    assertEquals(listOf("t", "tsn"), asked)
    // the setting asks again.
    model.searchLive(LiveSearchRequest("tsn", live, leagues = true))
    runCurrent()
    assertEquals(listOf("t", "tsn", "tsn with leagues"), asked)
  }
}

private class EmptyLiveTV : LiveTVSource {
  override suspend fun hasLiveTV(): Boolean = true
  override suspend fun liveGroups(): List<LiveChannelGroup> = emptyList()
  override suspend fun liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int): LiveChannelPage = LiveChannelPage(emptyList(), 0)
  override suspend fun livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram> = emptyList()
  override suspend fun setLiveFavorite(favorite: Boolean, channelID: String) = Unit
}
