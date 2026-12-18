package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryPageStoreLoadTests {
  private val query = LibraryQuery(libraryID = "lib")

  /** A library of [total] titles named by position, so a page's content shows where it came from. */
  private fun page(start: Int, limit: Int, total: Int, tag: String = ""): LibraryPage =
    LibraryPage(
      items = (start until minOf(total, start + limit)).map { LibraryGridItem(id = "$tag$it", kind = CatalogKind.movie, name = "Title $it") },
      total = total,
    )

  @Test
  fun `reset loads the first page for the total`() = runTest {
    val store = LibraryPageStore(this) { _, start, limit -> page(start, limit, total = 500) }
    store.reset(query)
    assertEquals(500, store.total.value)
    assertEquals(LibraryPageStore.Phase.Loaded, store.phase.value)
    assertEquals(query, store.query.value)
    assertEquals("Title 0", store.item(at = 0)?.name)
    assertEquals("Title 59", store.item(at = 59)?.name)
    assertNull(store.item(at = 60))
    assertNull(store.item(at = -1))
    assertTrue(store.isLoaded(page = 0))
    assertEquals(1, store.generation.value)
  }

  @Test
  fun `a failed first page reports it and retry loads it again`() = runTest {
    var calls = 0
    val store = LibraryPageStore(this) { _, start, limit ->
      calls += 1
      if (calls == 1) error("offline")
      page(start, limit, total = 10)
    }
    store.reset(query)
    assertEquals(LibraryPageStore.Phase.Failed("offline"), store.phase.value)
    assertNull(store.total.value)
    store.retry()
    assertEquals(LibraryPageStore.Phase.Loaded, store.phase.value)
    assertEquals(10, store.total.value)
  }

  @Test
  fun `showing items loads the pages near them and no others`() = runTest {
    val asked = mutableListOf<Int>()
    val store = LibraryPageStore(this) { _, start, limit ->
      asked += start / 60
      page(start, limit, total = 10_000)
    }
    store.reset(query)
    asked.clear()
    // 12 items at page 50: 1.5 screens is 18 items, but at least half a page (30) on each side.
    store.show(visible = 3000 until 3012)
    advanceUntilIdle()
    // the window is 2970 to 3042: pages 49 and 50.
    assertEquals(setOf(49, 50), asked.toSet())
    assertNotNull(store.item(at = 3005))
    assertNull(store.item(at = 120))
    assertEquals(setOf(0, 49, 50), store.pages.value.keys)
  }

  @Test
  fun `no more than four pages load at once and the middle of the screen loads first`() = runTest {
    val gates = mutableMapOf<Int, CompletableDeferred<Unit>>()
    val started = mutableListOf<Int>()
    var running = 0
    var most = 0
    val store = LibraryPageStore(this) { _, start, limit ->
      val number = start / 60
      if (number == 0) return@LibraryPageStore page(start, limit, total = 6000)
      started += number
      running += 1
      most = maxOf(most, running)
      gates.getOrPut(number) { CompletableDeferred() }.await()
      running -= 1
      page(start, limit, total = 6000)
    }
    store.reset(query)
    // a tall window: 200 items is 300 of lead on each side, so many pages are wanted.
    store.show(visible = 3000 until 3200)
    runCurrent()
    assertEquals(4, started.size)
    assertEquals(4, store.loadingPages.size)
    // the centre page is first, then its neighbours.
    assertEquals(51, started.first())
    repeat(20) {
      gates.values.forEach { it.complete(Unit) }
      runCurrent()
    }
    advanceUntilIdle()
    assertEquals(4, most)
    assertTrue(store.pages.value.size > 5)
  }

  @Test
  fun `a result from an older query never lands in the new one`() = runTest {
    val slow = CompletableDeferred<Unit>()
    val store = LibraryPageStore(this) { query, start, limit ->
      if (query.sort == LibrarySort.title && start > 0) slow.await()
      page(start, limit, total = 1000, tag = query.sort.rawValue)
    }
    store.reset(query)
    store.show(visible = 600 until 620)
    runCurrent()
    assertTrue(store.loadingPages.isNotEmpty())
    val first = store.generation.value
    store.reset(query.copy(sort = LibrarySort.rating))
    assertEquals(first + 1, store.generation.value)
    // the old query's pages are gone and its loads were cancelled.
    assertTrue(store.loadingPages.isEmpty())
    slow.complete(Unit)
    advanceUntilIdle()
    assertEquals(setOf(0), store.pages.value.keys)
    assertEquals("rating0", store.item(at = 0)?.id)
  }

  @Test
  fun `scrolling far away cancels the loads left behind`() = runTest {
    val gate = CompletableDeferred<Unit>()
    val store = LibraryPageStore(this) { _, start, limit ->
      if (start > 0) gate.await()
      page(start, limit, total = 10_000)
    }
    store.reset(query)
    store.show(visible = 600 until 620)
    runCurrent()
    assertTrue(store.loadingPages.isNotEmpty())
    store.show(visible = 9000 until 9020)
    runCurrent()
    // loads for the old position are gone; the new position has its own.
    assertTrue(store.loadingPages.none { it < 100 })
    assertTrue(store.loadingPages.all { it in 145..155 })
    gate.complete(Unit)
    advanceUntilIdle()
    assertNotNull(store.item(at = 9005))
    assertNull(store.item(at = 610))
  }

  @Test
  fun `landing on a position loads its pages ahead of the pages passed on the way`() = runTest {
    val gates = mutableMapOf<Int, CompletableDeferred<Unit>>()
    val store = LibraryPageStore(this, maxConcurrentPages = 2) { _, start, limit ->
      val number = start / 60
      if (number == 0) return@LibraryPageStore page(start, limit, total = 10_000)
      gates.getOrPut(number) { CompletableDeferred() }.await()
      page(start, limit, total = 10_000)
    }
    store.reset(query)
    store.show(visible = 600 until 620)
    runCurrent()
    store.land(on = 7200 until 7220)
    runCurrent()
    // the fling's landing page is asked for while the old position's loads are cancelled.
    assertTrue(120 in store.loadingPages)
    assertTrue(store.loadingPages.none { it in 8..12 })
    repeat(20) {
      gates.values.forEach { it.complete(Unit) }
      runCurrent()
    }
    advanceUntilIdle()
    assertNotNull(store.item(at = 7210))
  }

  @Test
  fun `a page that keeps failing is tried three times and then stays a skeleton`() = runTest {
    val attempts = mutableMapOf<Int, Int>()
    val store = LibraryPageStore(this) { _, start, limit ->
      val number = start / 60
      if (number == 0) return@LibraryPageStore page(start, limit, total = 1000)
      attempts[number] = (attempts[number] ?: 0) + 1
      if (number == 3) error("bad page") else page(start, limit, total = 1000)
    }
    store.reset(query)
    store.show(visible = 150 until 170)
    advanceUntilIdle()
    // a later look at the same place does not start the loop again.
    store.show(visible = 150 until 170)
    advanceUntilIdle()
    assertEquals(3, attempts[3])
    assertNull(store.item(at = 190))
    assertNotNull(store.item(at = 160))
    assertEquals(LibraryPageStore.Phase.Loaded, store.phase.value)
  }

  @Test
  fun `reload keeps the rows on screen until the new first page arrives`() = runTest {
    var version = "old"
    val store = LibraryPageStore(this) { _, start, limit ->
      delay(50)
      page(start, limit, total = 100, tag = version)
    }
    store.reset(query)
    assertEquals("old0", store.item(at = 0)?.id)
    version = "new"
    store.reload()
    assertEquals("new0", store.item(at = 0)?.id)
    assertEquals(LibraryPageStore.Phase.Loaded, store.phase.value)
    assertEquals(2, store.generation.value)
  }

  @Test
  fun `a total that changes while paging is taken from the latest page`() = runTest {
    val store = LibraryPageStore(this) { _, start, limit ->
      page(start, limit, total = if (start == 0) 200 else 190)
    }
    store.reset(query)
    store.show(visible = 100 until 120)
    advanceUntilIdle()
    assertEquals(190, store.total.value)
  }

  @Test
  fun `paging maths covers a range with whole pages`() {
    assertEquals(0, LibraryPaging.page(of = 0, pageSize = 60))
    assertEquals(0, LibraryPaging.page(of = 59, pageSize = 60))
    assertEquals(1, LibraryPaging.page(of = 60, pageSize = 60))
    assertEquals(0, LibraryPaging.page(of = -5, pageSize = 60))
    assertEquals(listOf(0, 1, 2), LibraryPaging.pages(covering = 10 until 130, total = 1000, pageSize = 60))
    // the range is clamped to the library.
    assertEquals(listOf(16), LibraryPaging.pages(covering = 970 until 2000, total = 1000, pageSize = 60))
    assertEquals(emptyList(), LibraryPaging.pages(covering = 2000 until 2100, total = 1000, pageSize = 60))
    assertEquals(emptyList(), LibraryPaging.pages(covering = 5 until 5, total = 1000, pageSize = 60))
    assertEquals(0 until 40, LibraryPaging.window(around = 10 until 20, lead = 30, total = 40))
    assertEquals(90 until 130, LibraryPaging.window(around = 100 until 120, lead = 10, total = 1000))
    assertEquals(listOf(5, 4, 6, 3), LibraryPaging.nearestFirst(listOf(3, 4, 5, 6), visible = 300 until 330, pageSize = 60))
  }
}
