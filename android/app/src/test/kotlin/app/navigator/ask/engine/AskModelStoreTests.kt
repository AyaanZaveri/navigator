package app.navigator.ask.engine

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class AskModelStoreTests {
  private lateinit var server: MockWebServer
  private lateinit var directory: File
  private val http = OkHttpClient()

  // 300 KB of varied bytes, so a misplaced range shows in the checksum
  private val body = ByteArray(300 * 1024) { (it * 31 + it / 7).toByte() }
  private val sha = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }

  @BeforeEach
  fun setUp() {
    server = MockWebServer()
    server.start()
    directory = Files.createTempDirectory("ask-models").toFile()
  }

  @AfterEach
  fun tearDown() {
    server.close()
    directory.deleteRecursively()
  }

  private fun spec(sha256: String? = sha, bytes: Long = body.size.toLong()) =
    AskOpenModelSpec(
      name = "Test model",
      url = server.url("/model.litertlm").toString(),
      fileName = "model.litertlm",
      bytes = bytes,
      sha256 = sha256,
      minimumRamBytes = 0,
      contextTokens = 4096,
    )

  private fun store(free: Long = Long.MAX_VALUE) = AskModelStore(directory, http, freeBytes = { free })

  private fun full() = MockResponse.Builder().code(200).body(Buffer().write(body)).build()

  @Test
  fun `a download lands in place after its size and checksum match`() =
    runTest {
      server.enqueue(full())
      val store = store()
      val progress = mutableListOf<Pair<Long, Long>>()
      store.download(spec()) { done, total -> progress += done to total }

      assertTrue(store.isDownloaded(spec()))
      assertTrue(store.file(spec()).readBytes().contentEquals(body))
      assertFalse(File(directory, "model.litertlm.part").exists())
      assertEquals(body.size.toLong() to body.size.toLong(), progress.last())
      assertTrue(progress.zipWithNext().all { (a, b) -> b.first > a.first })
      assertNull(server.takeRequest().headers["Range"])
    }

  @Test
  fun `a partial file resumes with a range request`() =
    runTest {
      val half = body.size / 2
      File(directory, "model.litertlm.part").writeBytes(body.copyOfRange(0, half))
      server.enqueue(
        MockResponse.Builder()
          .code(206)
          .addHeader("Content-Range", "bytes $half-${body.size - 1}/${body.size}")
          .body(Buffer().write(body.copyOfRange(half, body.size)))
          .build(),
      )
      val store = store()
      store.download(spec())

      assertEquals("bytes=$half-", server.takeRequest().headers["Range"])
      assertTrue(store.file(spec()).readBytes().contentEquals(body))
    }

  @Test
  fun `a server that ignores the range sends the whole file again`() =
    runTest {
      File(directory, "model.litertlm.part").writeBytes(ByteArray(1000) { 7 })
      server.enqueue(full())
      val store = store()
      store.download(spec())
      assertTrue(store.file(spec()).readBytes().contentEquals(body))
    }

  @Test
  fun `a checksum mismatch deletes the file and reports it`() =
    runTest {
      server.enqueue(full())
      val store = store()
      val error = assertFailsWith<AskModelDownloadException> { store.download(spec(sha256 = "0".repeat(64))) }
      assertEquals(AskModelDownloadException.Kind.corrupt, error.kind)
      assertFalse(store.isDownloaded(spec()))
      assertFalse(File(directory, "model.litertlm.part").exists())
    }

  @Test
  fun `a short body keeps the partial file for the next attempt`() =
    runTest {
      server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(body.copyOfRange(0, 1000))).build())
      val store = store()
      val error = assertFailsWith<AskModelDownloadException> { store.download(spec()) }
      assertEquals(AskModelDownloadException.Kind.network, error.kind)
      assertEquals(1000L, File(directory, "model.litertlm.part").length())
      assertFalse(store.isDownloaded(spec()))
    }

  @Test
  fun `a file larger than its spec fails as damaged`() =
    runTest {
      server.enqueue(full())
      val error = assertFailsWith<AskModelDownloadException> { store().download(spec(sha256 = null, bytes = 1000)) }
      assertEquals(AskModelDownloadException.Kind.corrupt, error.kind)
    }

  @Test
  fun `an http error fails without a file`() =
    runTest {
      server.enqueue(MockResponse.Builder().code(404).build())
      val error = assertFailsWith<AskModelDownloadException> { store().download(spec()) }
      assertEquals(AskModelDownloadException.Kind.network, error.kind)
      assertFalse(store().isDownloaded(spec()))
    }

  @Test
  fun `too little free space fails before any request`() =
    runTest {
      val error = assertFailsWith<AskModelDownloadException> { store(free = body.size.toLong()).download(spec()) }
      assertEquals(AskModelDownloadException.Kind.noSpace, error.kind)
      assertEquals(body.size + AskModelStore.FREE_SPACE_MARGIN_BYTES, error.neededBytes)
      assertEquals(0, server.requestCount)
    }

  @Test
  fun `a file already in place downloads nothing`() =
    runTest {
      directory.mkdirs()
      store().file(spec()).writeBytes(body)
      store().download(spec())
      assertEquals(0, server.requestCount)
    }

  @Test
  fun `cancelling stops the transfer and the partial file can be deleted`() =
    runTest {
      // 16 KB every 50 ms: slow enough to cancel midway
      server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(body)).throttleBody(16 * 1024, 50, TimeUnit.MILLISECONDS).build())
      val store = store()
      var reported = 0L
      withContext(Dispatchers.Default) {
        val job = launch { store.download(spec()) { done, _ -> reported = done } }
        while (reported == 0L) Thread.sleep(10)
        job.cancelAndJoin()
      }
      assertFalse(store.isDownloaded(spec()))
      store.deletePartial(spec())
      assertFalse(File(directory, "model.litertlm.part").exists())
    }

  @Test
  fun `delete and deleteOthers free the files`() =
    runTest {
      directory.mkdirs()
      File(directory, "old-model.litertlm").writeBytes(byteArrayOf(1))
      File(directory, "old-model.litertlm.part").writeBytes(byteArrayOf(1))
      store().file(spec()).writeBytes(body)
      store().deleteOthers(spec())
      assertEquals(listOf("model.litertlm"), directory.list()!!.toList())
      store().delete(spec())
      assertEquals(emptyList(), directory.list()!!.toList())
    }
}
