package app.navigator.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.junit.jupiter.api.Test

/**
 * A first load has nothing saved to show, so each part of Home must show
 * when its own answer lands. The server here holds chosen answers back.
 */
class HomeLoadTests {
  @Test
  fun `each part of home shows as it arrives`() = homeTest {
    server.hold(Part.shows, Part.index, Part.catalog)
    val store = makeStore()
    val load = scope.launch { store.load() }

    // the list of what is being watched is asked for before the library list has answered.
    waitUntil { server.asked(Part.resume) == 1 && server.asked(Part.index) == 1 }
    assertNull(store.content.value)

    server.release(Part.shows)
    waitUntil { store.content.value?.pending == setOf(HomePart.continueWatching, HomePart.catalogs) }
    assertEquals(listOf("tt40", "tt500"), store.content.value?.featured?.map { it.title.id })
    assertEquals(listOf("jellyfin:recent-movies", "jellyfin:recent-shows"), store.content.value?.sections?.map { it.id })

    server.release(Part.index)
    waitUntil { store.content.value?.pending == setOf(HomePart.catalogs) }
    assertEquals(
      listOf(ContinueWatchingEntry.State.resume, ContinueWatchingEntry.State.nextUp),
      store.content.value?.continueWatching?.map { it.state },
    )
    assertTrue(store.isRefreshing.value)

    server.release(Part.catalog)
    load.join()
    assertEquals(emptySet(), store.content.value?.pending)
    assertEquals("library:cinemeta-movie", store.content.value?.sections?.lastOrNull()?.id)
    assertNull(store.error.value)
    assertEquals(store.content.value, saved())
  }

  @Test
  fun `an empty continue watching does not wait for the library list`() = homeTest {
    server.empty(Part.resume, Part.nextUp)
    server.hold(Part.index)
    val store = makeStore()
    val load = scope.launch { store.load() }
    waitUntil { store.content.value?.pending == setOf(HomePart.catalogs) }
    assertEquals(emptyList(), store.content.value?.continueWatching)
    server.release(Part.index)
    load.join()
    assertEquals(emptySet(), store.content.value?.pending)
  }

  @Test
  fun `a home still loading is never saved and never loses a part`() = homeTest {
    server.hold(Part.catalog)
    val store = makeStore()
    val load = scope.launch { store.load() }
    waitUntil { store.content.value?.pending == setOf(HomePart.catalogs) }
    store.saveDetails()
    assertNull(saved())

    // taking a title out ends this load and starts it again. the rows on screen stay while it catches up.
    server.hold(Part.shows)
    val next = assertNotNull(store.content.value?.continueWatching?.lastOrNull())
    val removal = scope.launch { store.removeFromContinueWatching(next) }
    waitUntil { server.asked(Part.resume) == 2 && server.asked(Part.shows) == 2 }
    delay(50.milliseconds)
    assertEquals(setOf(HomePart.catalogs), store.content.value?.pending)
    assertEquals(false, store.content.value?.featured?.isEmpty())
    assertEquals(listOf(ContinueWatchingEntry.State.resume), store.content.value?.continueWatching?.map { it.state })
    assertNull(saved())

    server.release(Part.shows)
    server.release(Part.catalog)
    removal.join()
    load.join()
    assertEquals(emptySet(), store.content.value?.pending)
    assertEquals(listOf(ContinueWatchingEntry.State.resume), store.content.value?.continueWatching?.map { it.state })
    assertEquals(store.content.value, saved())
  }

  @Test
  fun `a refresh over whole rows replaces them once`() = homeTest {
    makeStore().load()
    val store = makeStore()
    store.restore()
    val old = assertNotNull(store.content.value)
    assertEquals(emptySet(), old.pending)

    server.empty(Part.resume, Part.nextUp)
    server.hold(Part.catalog)
    val refresh = scope.launch { store.refresh() }
    waitUntil { server.asked(Part.resume) == 2 && server.asked(Part.shows) == 2 }
    delay(50.milliseconds)
    assertEquals(old, store.content.value)

    server.release(Part.catalog)
    refresh.join()
    assertEquals(emptyList(), store.content.value?.continueWatching)
    assertEquals(emptySet(), store.content.value?.pending)
  }

  @Test
  fun `a failed first load keeps the parts that landed and can start again`() = homeTest {
    server.hold(Part.shows)
    val store = makeStore()
    val load = scope.launch { store.load() }
    waitUntil { store.content.value?.pending == setOf(HomePart.recent, HomePart.catalogs) }
    server.fail(Part.shows)
    server.release(Part.shows)
    load.join()
    assertNotNull(store.error.value)
    assertEquals(2, store.content.value?.continueWatching?.size)
    assertNull(saved())

    server.fail()
    store.refresh()
    assertNull(store.error.value)
    assertEquals(emptySet(), store.content.value?.pending)
    assertEquals(false, store.content.value?.featured?.isEmpty())
  }

  @Test
  fun `the first home does not wait for card art`() = homeTest {
    server.hold(Part.cardArt)
    val store = makeStore(MetadataPreferences(provider = MetadataProvider.cinemeta, tmdbToken = "fixture-token"))
    val took = measureTime { store.load() }
    assertEquals(emptySet(), store.content.value?.pending)
    // the wait it used to make here was 3 seconds.
    assertTrue(took < 2_500.milliseconds, "took $took")
    waitUntil { server.asked(Part.cardArt) > 0 }
  }
}

private enum class Part { movies, shows, index, resume, nextUp, catalog, cardArt, other }

private class HomeTest(val scope: CoroutineScope, directory: File) {
  val server = HomeServer()
  private val cache = StartupCache(directory = directory)
  private val session = StoredSession(
    server = "https://jellyfin.example.test/instance",
    serverName = "Fixture Jellyfin",
    userID = jf("test-user"),
    userName = "Fixture",
    accessToken = "fixture-token",
    deviceID = "fixture-device",
  )

  fun makeStore(preferences: MetadataPreferences = MetadataPreferences()): HomeStore =
    HomeStore(
      library = JellyfinService(
        session = session,
        clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "1", deviceName = "Tests"),
        http = server.http.client,
      ),
      metadata = MetadataClient(preferences = preferences, session = server.http.client),
      cache = cache,
      details = HomeDetailCache(),
      cardArtwork = CardArtworkCache(),
    )

  suspend fun saved(): LibraryHomeContent? = cache.home(scope = StartupCache.Scope(session = session))

  suspend fun waitUntil(condition: () -> Boolean) = withTimeout(5_000.milliseconds) {
    while (!condition()) delay(5.milliseconds)
  }
}

private fun homeTest(body: suspend HomeTest.() -> Unit) = runBlocking {
  val directory = Files.createTempDirectory("home-load").toFile()
  val test = HomeTest(this, directory)
  try {
    test.body()
  } finally {
    test.server.releaseAll()
    directory.deleteRecursively()
  }
}

/** Which answers the fixture holds back, leaves empty or refuses. */
private class HomeServer {
  private val held = ConcurrentHashMap<Part, CountDownLatch>()
  private val counts = ConcurrentHashMap<Part, Int>()
  @Volatile private var emptied: Set<Part> = emptySet()
  @Volatile private var failed: Set<Part> = emptySet()

  fun hold(vararg parts: Part) = parts.forEach { held[it] = CountDownLatch(1) }
  fun empty(vararg parts: Part) { emptied = parts.toSet() }
  fun fail(vararg parts: Part) { failed = parts.toSet() }
  fun asked(part: Part): Int = counts[part] ?: 0
  fun release(part: Part) { held.remove(part)?.countDown() }
  fun releaseAll() = Part.entries.forEach(::release)

  val http = StubHttp { request ->
    val part = part(request)
    counts.merge(part, 1, Int::plus)
    held[part]?.await(10, TimeUnit.SECONDS)
    when (part) {
      in failed -> StubResponse(500, "{}")
      in emptied -> StubResponse(
        200,
        JellyfinSdkFixtures.complete("""{"Items":[]}""", BaseItemDtoQueryResult.serializer()),
        mapOf("Content-Type" to "application/json"),
      )
      else -> DataFixture.response(request)
    }
  }

  private fun part(request: StubRequest): Part {
    val host = request.url.host
    return when {
      host == "api.themoviedb.org" -> Part.cardArt
      host == "v3-cinemeta.strem.io" -> Part.catalog
      // the fixture knows only the older address, which the app asks second.
      request.path.endsWith("/Items/Resume") -> Part.resume
      request.path.endsWith("/Shows/NextUp") -> Part.nextUp
      !request.path.endsWith("/Items") -> Part.other
      request.query("sortBy") == "DateCreated" -> if (request.query("includeItemTypes") == "Movie") Part.movies else Part.shows
      else -> Part.index
    }
  }
}
