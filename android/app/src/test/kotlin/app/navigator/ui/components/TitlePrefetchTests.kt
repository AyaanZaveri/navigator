package app.navigator.ui.components

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.MetadataClient
import app.navigator.core.MetadataPreferences
import app.navigator.core.MetadataProvider
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The queue's rules, with a provider that answers only when the test lets it. */
@OptIn(ExperimentalCoroutinesApi::class)
class TitlePrefetchTests {
  private lateinit var main: ExecutorCoroutineDispatcher
  private val asked: MutableSet<String> = ConcurrentHashMap.newKeySet()
  private var answers = CountDownLatch(0)

  private val http = OkHttpClient.Builder()
    // okhttp's own limit of five a host would hide the queue's.
    .dispatcher(Dispatcher().apply { maxRequestsPerHost = 64 })
    .addInterceptor { chain ->
      Regex("tt\\d+").find(chain.request().url.toString())?.let { asked += it.value }
      answers.await(5, TimeUnit.SECONDS)
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(500).message("No").body("".toResponseBody()).build()
    }
    .build()
  private val metadata = MetadataClient(MetadataPreferences(provider = MetadataProvider.cinemeta), session = http)
  private val prefetch = TitlePrefetch()

  @BeforeEach
  fun setUp() {
    main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    Dispatchers.setMain(main)
  }

  @AfterEach
  fun tearDown() {
    answers.countDown()
    Dispatchers.resetMain()
    main.close()
  }

  private fun request(number: Int) = TitlePrefetch.Request(
    catalog = CatalogTitle(id = "tt%07d".format(number), kind = CatalogKind.movie, name = "Movie $number"),
    metadata = metadata,
    revision = 1,
    service = null,
    tmdbToken = null,
    light = false,
    density = 1f,
    window = DpSize(400.dp, 800.dp),
  )

  private suspend fun untilAsked(count: Int) = withTimeout(5_000) { while (asked.size < count) delay(5) }

  /** Long enough for a title that should not start to show itself. */
  private suspend fun settle() = delay(200)

  @Test
  fun `only so many titles load their details at once`() = runBlocking {
    answers = CountDownLatch(1)
    withContext(Dispatchers.Main) { (1..20).forEach { prefetch.request(request(it)) } }
    untilAsked(TitlePrefetch.width)
    settle()
    assertEquals(TitlePrefetch.width, asked.size)
    answers.countDown()
    untilAsked(20)
  }

  @Test
  fun `no title starts while a page loads`() = runBlocking {
    val hold = withContext(Dispatchers.Main) {
      prefetch.hold().also { (1..3).forEach { prefetch.request(request(it)) } }
    }
    settle()
    assertEquals(emptySet(), asked.toSet())
    withContext(Dispatchers.Main) { prefetch.release(hold) }
    untilAsked(3)
  }

  @Test
  fun `a grid that moved on drops the cells that have not started`() = runBlocking {
    val hold = withContext(Dispatchers.Main) {
      prefetch.hold().also {
        prefetch.request(request(9))
        prefetch.showGrid(listOf(request(1), request(2)))
        prefetch.showGrid(listOf(request(2), request(3)))
      }
    }
    withContext(Dispatchers.Main) { prefetch.release(hold) }
    untilAsked(3)
    settle()
    // a card outside the grid keeps its place.
    assertEquals(setOf("tt0000002", "tt0000003", "tt0000009"), asked.toSet())
  }
}
