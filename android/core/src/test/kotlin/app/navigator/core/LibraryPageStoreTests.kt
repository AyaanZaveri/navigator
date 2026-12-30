package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Mirrors `LibraryPageStoreTests.swift` test for test. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryPageStoreTests {
  /**
   * A fake server: answers pages from a list of names, after an optional
   * gate, and records what it was asked.
   */
  private class FakeLibrary(val total: Int) {
    val requests = mutableListOf<Pair<LibraryQuery, Int>>()
    private val gates = mutableMapOf<Int, CompletableDeferred<Unit>>()

    fun hold(start: Int) {
      gates[start] = CompletableDeferred()
    }

    fun release(start: Int) {
      gates.remove(start)?.complete(Unit)
    }

    suspend fun page(query: LibraryQuery, start: Int, limit: Int): LibraryPage {
      requests += query to start
      gates[start]?.await()
      val end = minOf(total, start + limit)
      val items = (start until maxOf(start, end)).map { LibraryGridItem(id = "${query.libraryID}-$it", kind = CatalogKind.movie, name = "Title $it") }
      return LibraryPage(items = items, total = total)
    }

    val starts: List<Int> get() = requests.map { it.second }
  }

  private fun TestScope.store(server: FakeLibrary, maxConcurrentPages: Int = 4) =
    LibraryPageStore(this, maxConcurrentPages = maxConcurrentPages) { query, start, limit -> server.page(query, start, limit) }

  // MARK: Paging

  @Test
  fun `page maths covers the visible range`() {
    assertEquals(0, LibraryPaging.page(of = 0, pageSize = 60))
    assertEquals(0, LibraryPaging.page(of = 59, pageSize = 60))
    assertEquals(1, LibraryPaging.page(of = 60, pageSize = 60))
    assertEquals(listOf(0, 1, 2), LibraryPaging.pages(covering = 50 until 130, total = 1000, pageSize = 60))
    assertEquals(listOf(16), LibraryPaging.pages(covering = 990 until 1100, total = 1000, pageSize = 60))
    assertTrue(LibraryPaging.pages(covering = 10 until 10, total = 1000, pageSize = 60).isEmpty())
    assertTrue(LibraryPaging.pages(covering = 0 until 10, total = 0, pageSize = 60).isEmpty())
  }

  @Test
  fun `the window grows both ways within the library`() {
    assertEquals(55 until 175, LibraryPaging.window(around = 100 until 130, lead = 45, total = 1000))
    assertEquals(0 until 85, LibraryPaging.window(around = 10 until 40, lead = 45, total = 1000))
    assertEquals(935 until 1000, LibraryPaging.window(around = 980 until 1000, lead = 45, total = 1000))
  }

  @Test
  fun `pages nearest the middle load first`() {
    assertEquals(listOf(2, 1, 3, 0, 4), LibraryPaging.nearestFirst(listOf(0, 1, 2, 3, 4), visible = 130 until 160, pageSize = 60))
  }

  // MARK: Store

  @Test
  fun `the first page gives the total and its items`() = runTest {
    val store = store(FakeLibrary(total = 1000))
    store.reset(LibraryQuery(libraryID = "lib"))
    assertEquals(1000, store.total.value)
    assertEquals(LibraryPageStore.Phase.Loaded, store.phase.value)
    assertEquals("lib-0", store.item(at = 0)?.id)
    assertEquals("lib-59", store.item(at = 59)?.id)
    assertNull(store.item(at = 60))
  }

  @Test
  fun `showing rows loads the pages around them only`() = runTest {
    val server = FakeLibrary(total = 10_000)
    val store = store(server, maxConcurrentPages = 8)
    store.reset(LibraryQuery(libraryID = "lib"))
    store.show(visible = 5000 until 5030)
    advanceUntilIdle()
    // 30 visible, 45 either side: items 4955 to 5075, pages 82 to 84.
    assertEquals(setOf(0, 4920, 4980, 5040), server.starts.toSet())
    assertEquals("lib-5000", store.item(at = 5000)?.id)
    assertNull(store.item(at = 3000))
  }

  @Test
  fun `a fling loads its landing pages first`() = runTest {
    val server = FakeLibrary(total = 10_000)
    val store = store(server, maxConcurrentPages = 1)
    store.reset(LibraryQuery(libraryID = "lib"))
    store.show(visible = 100 until 130)
    store.land(on = 8000 until 8030)
    advanceUntilIdle()
    val starts = server.starts
    // the landing page goes ahead of the page the scroll passes on the way.
    val landing = starts.indexOf(7980)
    assertTrue(landing >= 0)
    assertTrue(landing < (starts.indexOf(120).takeIf { it >= 0 } ?: Int.MAX_VALUE))
    assertEquals("lib-8000", store.item(at = 8000)?.id)
  }

  @Test
  fun `pages far from view are cancelled`() = runTest {
    val server = FakeLibrary(total = 10_000)
    server.hold(3000)
    val store = store(server)
    store.reset(LibraryQuery(libraryID = "lib"))
    store.show(visible = 3000 until 3030)
    runCurrent()
    assertTrue(50 in store.loadingPages)
    store.show(visible = 9000 until 9030)
    assertTrue(50 !in store.loadingPages)
    server.release(3000)
    advanceUntilIdle()
    assertNull(store.item(at = 3000))
  }

  @Test
  fun `a view change keeps the count and reloads only for other art`() = runTest {
    val server = FakeLibrary(total = 10_000)
    val store = store(server, maxConcurrentPages = 8)
    var query = LibraryQuery(libraryID = "lib")
    store.reset(query)
    store.show(visible = 5000 until 5030)
    advanceUntilIdle()
    val loaded = server.requests.size
    // posters to list: the same art, so nothing reloads.
    query = query.copy(layout = LibraryLayout.list)
    store.restyle(query)
    advanceUntilIdle()
    assertEquals(10_000, store.total.value)
    assertEquals("lib-5000", store.item(at = 5000)?.id)
    assertEquals(loaded, server.requests.size)
    // list to landscape: other art, so the pages around the place reload.
    query = query.copy(layout = LibraryLayout.landscape)
    store.restyle(query)
    assertEquals(10_000, store.total.value)
    assertEquals(LibraryPageStore.Phase.Loaded, store.phase.value)
    advanceUntilIdle()
    val reloaded = server.requests.drop(loaded)
    assertTrue(reloaded.all { it.first.layout == LibraryLayout.landscape })
    assertEquals(setOf(4920, 4980, 5040), reloaded.map { it.second }.toSet())
    assertEquals("lib-5000", store.item(at = 5000)?.id)
  }

  @Test
  fun `a page from an older query is dropped`() = runTest {
    val server = FakeLibrary(total = 1000)
    server.hold(300)
    val store = store(server)
    store.reset(LibraryQuery(libraryID = "old"))
    store.show(visible = 300 until 330)
    runCurrent()
    val oldGeneration = store.generation.value
    store.reset(LibraryQuery(libraryID = "new"))
    assertEquals(oldGeneration + 1, store.generation.value)
    server.release(300)
    advanceUntilIdle()
    assertNull(store.item(at = 300))
    assertEquals("new-0", store.item(at = 0)?.id)
    store.show(visible = 300 until 330)
    advanceUntilIdle()
    assertEquals("new-300", store.item(at = 300)?.id)
  }

  @Test
  fun `a failed first page reports the error`() = runTest {
    val store = LibraryPageStore(this) { _, _, _ -> throw IllegalStateException("Offline") }
    store.reset(LibraryQuery(libraryID = "lib"))
    assertEquals(LibraryPageStore.Phase.Failed("Offline"), store.phase.value)
    assertNull(store.total.value)
  }

  @Test
  fun `an empty library loads with a zero total`() = runTest {
    val store = store(FakeLibrary(total = 0))
    store.reset(LibraryQuery(libraryID = "lib"))
    assertEquals(0, store.total.value)
    assertEquals(LibraryPageStore.Phase.Loaded, store.phase.value)
    store.show(visible = 0 until 0)
    assertTrue(store.loadingPages.isEmpty())
    assertNotNull(store.query.value)
  }

  @Test
  fun `the saved first page shows until the server answers`() = runTest {
    val gate = CompletableDeferred<Unit>()
    val written = mutableListOf<LibraryPage>()
    val old = LibraryPage(listOf(LibraryGridItem(id = "old", kind = CatalogKind.movie, name = "Old")), total = 1)
    val new = LibraryPage(listOf(LibraryGridItem(id = "new", kind = CatalogKind.movie, name = "New")), total = 2)
    val store = LibraryPageStore(this, saved = LibraryPageStore.Saved(read = { old }, write = { page, _ -> written += page })) { _, _, _ ->
      gate.await()
      new
    }
    val load = launch { store.reset(LibraryQuery(libraryID = "lib")) }
    runCurrent()
    assertEquals("old", store.item(at = 0)?.id)
    assertEquals(LibraryPageStore.Phase.Loaded, store.phase.value)
    gate.complete(Unit)
    load.join()
    advanceUntilIdle()
    assertEquals("new", store.item(at = 0)?.id)
    assertEquals(2, store.total.value)
    assertEquals(listOf(new), written)
  }

  @Test
  fun `a saved page never replaces the servers one`() = runTest {
    val gate = CompletableDeferred<Unit>()
    val old = LibraryPage(listOf(LibraryGridItem(id = "old", kind = CatalogKind.movie, name = "Old")), total = 1)
    val new = LibraryPage(listOf(LibraryGridItem(id = "new", kind = CatalogKind.movie, name = "New")), total = 2)
    val saved = LibraryPageStore.Saved(
      read = {
        gate.await()
        old
      },
      write = { _, _ -> },
    )
    val store = LibraryPageStore(this, saved = saved) { _, _, _ -> new }
    val load = launch { store.reset(LibraryQuery(libraryID = "lib")) }
    runCurrent()
    assertEquals("new", store.item(at = 0)?.id)
    gate.complete(Unit)
    load.join()
    assertEquals("new", store.item(at = 0)?.id)
    assertEquals(2, store.total.value)
  }
}
