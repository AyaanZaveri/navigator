package app.navigator.core

import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.jupiter.api.Test

class TitleItemLoaderTests {
  /** Counts what the loader asks for, and answers with a row per known ID. */
  private class Server {
    val lists = ConcurrentLinkedQueue<List<String>>()
    val singles = ConcurrentLinkedQueue<String>()
    val failures = ConcurrentLinkedQueue<Exception>()
    val missing = HashSet<String>()

    suspend fun list(ids: List<String>): List<BaseItemDto> {
      lists += ids
      // long enough that everything asked for at once overlaps.
      delay(30)
      failures.poll()?.let { throw it }
      return ids.filter { it !in missing }.map { row(it, "list") }
    }

    fun single(id: String): BaseItemDto {
      singles += id
      return row(id, "single")
    }
  }

  private suspend fun load(id: String, loader: TitleItemLoader, server: Server, now: Instant = Instant.now()): BaseItemDto =
    loader.item(id, server::list, now) { server.single(it) }

  @Test
  fun `cards on screen together share one request with the page that opens`() = runTest {
    val server = Server()
    val loader = TitleItemLoader()
    val ids = (0 until 30).map { jf("id$it") }
    loader.prepare(ids + ids[0], server::list)
    // the page opens while its card's request is on its way.
    assertEquals(ids[3], load(ids[3], loader, server).id.jellyfinId())
    load(ids[29], loader, server)
    assertEquals(listOf(6, 24), server.lists.map { it.size }.sorted())
    assertTrue(server.singles.isEmpty())
  }

  @Test
  fun `a loaded title is reused until it is old or the user changes it`() = runTest {
    val server = Server()
    val loader = TitleItemLoader()
    val id = jf("a")
    load(id, loader, server)
    load(id, loader, server)
    assertEquals(1, server.lists.size)
    load(id, loader, server, now = Instant.now().plusSeconds(TitleItemLoader.LIFETIME + 1))
    assertEquals(2, server.lists.size)
    loader.clear()
    load(id, loader, server)
    assertEquals(3, server.lists.size)
  }

  @Test
  fun `an answer from before a change is not kept`() = runTest {
    val server = Server()
    val loader = TitleItemLoader()
    loader.prepare(listOf(jf("a")), server::list)
    loader.clear()
    // the loader runs in real time, not the test's.
    withContext(Dispatchers.Default) { delay(80) }
    load(jf("a"), loader, server)
    assertEquals(2, server.lists.size)
  }

  @Test
  fun `a title the list leaves out or refuses still loads`() = runTest {
    val server = Server()
    val loader = TitleItemLoader()
    server.missing += jf("hidden")
    assertEquals("single", load(jf("hidden"), loader, server).name)
    server.failures += InvalidStatusException(400)
    assertEquals("single", load(jf("refused"), loader, server).name)
    assertEquals(listOf(jf("hidden"), jf("refused")), server.singles.toList())
  }

  @Test
  fun `a failed batch does not fail the page`() = runTest {
    val server = Server()
    val loader = TitleItemLoader()
    val (a, b, c) = listOf(jf("a"), jf("b"), jf("c"))
    server.failures += IOException("timeout")
    loader.prepare(listOf(a, b), server::list)
    assertEquals(a, load(a, loader, server).id.jellyfinId())
    assertEquals(listOf(listOf(a, b), listOf(a)), server.lists.toList())
    // with no batch to blame, the error reaches the page.
    server.failures += IOException("offline")
    assertFailsWith<IOException> { load(c, loader, server) }
    assertTrue(server.singles.isEmpty())
  }

  @Test
  fun `a server that ignores the ids does not fill the page with another title`() = runTest {
    val item = TitleItemLoader().item(jf("wanted"), { listOf(row(jf("other"), "Other")) }) { row(it, "Wanted") }
    assertEquals("Wanted", item.name)
  }

  @Test
  fun `dashes in an id do not hide its row`() = runTest {
    val id = jf("ab")
    val dashed = id.jellyfinUUID().toString().uppercase()
    assertTrue("-" in dashed)
    val item = TitleItemLoader().item(dashed, { listOf(row(id, "Row")) }) { row(it, "single") }
    assertEquals("Row", item.name)
  }
}

private fun row(id: String, name: String): BaseItemDto = BaseItemDto(id = id.jellyfinUUID(), type = BaseItemKind.MOVIE, name = name)
