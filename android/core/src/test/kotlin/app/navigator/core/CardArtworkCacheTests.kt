package app.navigator.core

import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

/**
 * Poster cards draw the composed poster on their first frame only when its
 * artwork is in memory before they compose: the cache keeps a file across
 * launches, and Home prefetches every row before it publishes.
 */
class CardArtworkCacheTests {
  private fun temporaryDirectory(): File = Files.createTempDirectory("navigator-card-artwork").toFile()

  private val poster = CardArtwork(textlessPoster = "https://image.tmdb.org/t/p/w500/poster.jpg", logo = "https://logo")

  @Test
  fun `found artwork round trips to the next launch and old or empty entries expire`() = runBlocking {
    val directory = temporaryDirectory()
    try {
      val file = File(directory, CardArtworkCache.fileName)
      val saved = Instant.parse("2026-12-01T00:00:00Z")
      val cache = CardArtworkCache(file = file, now = { saved }, saveDelayMillis = 10)
      val found = CardArtworkCache.key(CatalogKind.movie, "tt1", 2)
      val empty = CardArtworkCache.key(CatalogKind.series, "tt2", 2)
      val failed = CardArtworkCache.key(CatalogKind.movie, "tt3", 2)
      cache.artwork(found) { poster }
      cache.artwork(empty) { CardArtwork() }
      cache.artwork(failed) { null }

      // the debounced save lands on its own, without a flush.
      withTimeout(5_000) { while (!file.isFile) delay(10) }
      cache.flush()

      val nextDay = CardArtworkCache(file = file, now = { saved.plus(Duration.ofDays(1)) }, saveDelayMillis = 10)
      nextDay.ready()
      assertEquals(poster, nextDay.cached(found))
      // a lookup that found nothing is kept, so it is not retried every launch.
      assertEquals(CardArtwork(), nextDay.cached(empty))
      // a failure is never kept.
      assertNull(nextDay.cached(failed))

      val nextWeek = CardArtworkCache(file = file, now = { saved.plus(Duration.ofDays(8)) }, saveDelayMillis = 10)
      nextWeek.ready()
      assertEquals(poster, nextWeek.cached(found))
      assertNull(nextWeek.cached(empty))

      val nextMonth = CardArtworkCache(file = file, now = { saved.plus(Duration.ofDays(31)) }, saveDelayMillis = 10)
      nextMonth.ready()
      assertNull(nextMonth.cached(found))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `this launch's finds win over the file`() = runBlocking {
    val directory = temporaryDirectory()
    try {
      val file = File(directory, CardArtworkCache.fileName)
      val key = CardArtworkCache.key(CatalogKind.movie, "tt1", 0)
      val old = CardArtworkCache(file = file, now = Instant::now, saveDelayMillis = 10)
      old.artwork(key) { CardArtwork(logo = "https://old") }
      old.flush()

      val next = CardArtworkCache(file = null, now = Instant::now, saveDelayMillis = 10)
      next.seed(mapOf(key to poster))
      next.configure(file)
      next.ready()
      assertEquals(poster, next.cached(key))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `the cache keeps the newest 4000 entries`() = runBlocking {
    val directory = temporaryDirectory()
    try {
      val file = File(directory, CardArtworkCache.fileName)
      val start = Instant.parse("2026-12-01T00:00:00Z")
      val cache = CardArtworkCache(file = file, now = { start.plusSeconds(10_000) }, saveDelayMillis = 10)
      val count = CardArtworkCache.maxEntries + 5
      for (index in 0 until count) {
        cache.seed(mapOf(CardArtworkCache.key(CatalogKind.movie, "tt$index", 0) to poster), savedAt = start.plusSeconds(index.toLong()))
      }
      val keys = (0 until count).map { CardArtworkCache.key(CatalogKind.movie, "tt$it", 0) }
      assertTrue(keys.take(5).all { cache.cached(it) == null })
      assertTrue(keys.drop(5).all { cache.cached(it) == poster })
      cache.flush()

      val next = CardArtworkCache(file = file, now = { start.plusSeconds(10_000) }, saveDelayMillis = 10)
      next.ready()
      assertEquals(CardArtworkCache.maxEntries, keys.count { next.cached(it) != null })
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun `prefetch looks up each title once with at most eight in flight`() = runBlocking {
    val cache = CardArtworkCache(file = null, now = Instant::now, saveDelayMillis = 10)
    val cached = CardArtworkCache.key(CatalogKind.movie, "cached", 0)
    cache.artwork(cached) { poster }

    val gate = CompletableDeferred<Unit>()
    val inFlight = AtomicInteger(0)
    val most = AtomicInteger(0)
    val calls = ConcurrentHashMap<String, AtomicInteger>()
    fun request(key: String): Pair<String, suspend () -> CardArtwork?> = key to {
      calls.getOrPut(key) { AtomicInteger(0) }.incrementAndGet()
      val now = inFlight.incrementAndGet()
      most.accumulateAndGet(now) { a, b -> maxOf(a, b) }
      gate.await()
      inFlight.decrementAndGet()
      CardArtwork(logo = "https://logo/$key")
    }
    val keys = (0 until 20).map { CardArtworkCache.key(CatalogKind.movie, "tt$it", 0) }
    // a duplicate in the list, a cached title and a second prefetch of the same titles.
    val first = cache.prefetch((keys + keys.first() + cached).map(::request))
    val second = cache.prefetch(keys.map(::request))

    withTimeout(5_000) { while (inFlight.get() < CardArtworkCache.maxPrefetches) delay(5) }
    // give a ninth lookup the chance to start, which it must not.
    delay(100)
    assertEquals(CardArtworkCache.maxPrefetches, inFlight.get())
    gate.complete(Unit)
    withTimeout(5_000) {
      first.join()
      second.join()
    }

    assertEquals(CardArtworkCache.maxPrefetches, most.get())
    assertTrue(keys.all { calls[it]?.get() == 1 }, "each title looks up once: $calls")
    assertNull(calls[cached])
    assertTrue(keys.all { cache.cached(it) != null })
    // everything is cached now: another prefetch has nothing to do.
    assertTrue(cache.prefetch(keys.map(::request)).isCompleted)
  }

  @Test
  fun `refresh fills card artwork for the first cards of each row before it publishes`() = runBlocking {
    val directory = temporaryDirectory()
    try {
      val movies = (1..12).map { "tt${1000 + it}" }
      val lookups = ConcurrentHashMap.newKeySet<String>()
      var listed = listOf("tt999")
      val http = StubHttp { request ->
        when (request.url.host) {
          "cinemeta-catalogs.strem.io" -> when (request.path) {
            "/top/catalog/movie/top.json" ->
              StubResponse(200, """{"metas":[${listed.joinToString(",") { """{"id":"$it","type":"movie","name":"Movie $it"}""" }}]}""")
            else -> null
          }
          "api.themoviedb.org" -> {
            val find = Regex("/3/find/(tt[0-9]+)").matchEntire(request.path)
            val images = Regex("/3/movie/([0-9]+)/images").matchEntire(request.path)
            when {
              find != null -> {
                lookups += find.groupValues[1]
                StubResponse(200, """{"movie_results":[{"id":${find.groupValues[1].removePrefix("tt")}}]}""")
              }
              images != null -> {
                val id = images.groupValues[1]
                StubResponse(200, """{"id":$id,"posters":[{"file_path":"/p$id.jpg","iso_639_1":null}],"backdrops":[],"logos":[{"file_path":"/l$id.png","iso_639_1":"en"}]}""")
              }
              else -> null
            }
          }
          else -> null
        }
      }
      val metadata = MetadataClient(preferences = MetadataPreferences(tmdbToken = "token"), session = http.client)
      assertTrue(metadata.findsCardArtwork)
      val cards = CardArtworkCache(file = null, now = Instant::now, saveDelayMillis = 10)
      val store = HomeStore(
        metadata = metadata,
        cache = StartupCache(directory = directory),
        details = HomeDetailCache(),
        cardArtwork = cards,
        tmdbRevision = 3,
      )

      // a first load shows its rows at once. from here whole rows are on screen, so there is time to wait.
      store.refresh()
      assertEquals(listed, store.content.value?.sections?.flatMap { it.items }?.map { it.title.id })
      listed = movies

      // reads the cache the moment the rows publish, as the first composition does.
      var firstAtPublish: List<CardArtwork?> = emptyList()
      val watcher = launch(Dispatchers.Unconfined) {
        store.content.first { content -> content?.sections.orEmpty().any { it.items.size == movies.size } }
        firstAtPublish = movies.take(HomeStore.firstCardsPerRow).map { cards.cached(CardArtworkCache.key(CatalogKind.movie, it, 3)) }
      }
      store.refresh()
      watcher.join()

      assertNull(store.error.value)
      assertEquals(HomeStore.firstCardsPerRow, firstAtPublish.size)
      assertTrue(firstAtPublish.all { it?.textlessPoster != null }, "first cards composed at publish: $firstAtPublish")
      // the rest of the row keeps filling in the background.
      withTimeout(5_000) {
        while (movies.any { cards.cached(CardArtworkCache.key(CatalogKind.movie, it, 3)) == null }) delay(10)
      }
      assertEquals(movies.toSet() + "tt999", lookups.toSet())
      // the snapshot saved with the rows carries what landed before it.
      val record = assertNotNull(StartupCache(directory = directory).homeRecord(StartupCache.Scope.publicDiscovery, titleRevision = 0))
      assertTrue(movies.take(HomeStore.firstCardsPerRow).all { CardArtworkCache.key(CatalogKind.movie, it, 3) in record.cardArtwork.orEmpty() })
    } finally {
      directory.deleteRecursively()
    }
  }
}
