package app.navigator.player

import app.navigator.core.PlaybackClient
import app.navigator.core.TrickplayInfo
import app.navigator.core.TrickplayTile
import app.navigator.core.player.PlayerVideoFit
import app.navigator.core.player.PreviewPlanning
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

private class FakeThumbnailEngine(
  override val supportsThumbnails: Boolean = true,
) : PlayerEngine {
  override val client: PlaybackClient = PlaybackClient.aether
  var prewarmCount = 0
  val requests = mutableListOf<Pair<Double, Int>>()
  var handler: suspend (Double, Int) -> PlayerThumbnail? = { _, _ -> PlayerThumbnail(320, 180) }

  override fun snapshot(): PlayerEngineSnapshot = PlayerEngineSnapshot()
  override suspend fun load(request: PlayerLoadRequest) = Unit
  override fun play() = Unit
  override fun pause() = Unit
  override fun seek(seconds: Double) = Unit
  override fun setRate(rate: Double) = Unit
  override fun selectAudioTrack(id: Int) = Unit
  override fun selectSubtitleTrack(id: Int?) = Unit
  override fun setVideoFit(fit: PlayerVideoFit) = Unit
  override fun setSubtitleDelay(seconds: Double) = Unit
  override fun setAudioDelay(seconds: Double) = Unit
  override fun prewarmThumbnails() {
    prewarmCount += 1
  }
  override suspend fun thumbnail(at: Double, maxWidth: Int): PlayerThumbnail? {
    requests += at to maxWidth
    return handler(at, maxWidth)
  }
  override fun stop() = Unit
}

private class FakeOriginSource : OriginPreviewSource {
  val cache = OriginStillCache(ScrubPreviewLoader.CACHE_LIMIT)
  val frameRequests = mutableListOf<Double>()
  var releasedCount = 0
  var closed = false
  var handler: suspend (Double) -> OriginStill? = { time ->
    OriginStill(PlayerThumbnail(448, 252), time, time + 1.0).also(cache::insert)
  }

  override val count: Int get() = cache.count

  override var failed: Boolean = false

  override suspend fun frame(at: Double): OriginStill? {
    frameRequests += at
    return handler(at)
  }

  override fun nearest(to: Double, within: Double): OriginStill? = cache.nearest(to, within)

  override fun release() {
    releasedCount += 1
  }

  override fun playback(position: Double, ahead: Double, stalled: Boolean) = Unit

  override suspend fun close() {
    closed = true
    cache.clear()
  }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ScrubPreviewLoaderTests {
  private val dispatcher = StandardTestDispatcher()

  private fun TestScope.loader(
    openOrigin: suspend (String, Map<String, String>, Double, Double) -> OriginPreviewSource? = { _, _, _, _ -> null },
    onAvailabilityChanged: () -> Unit = {},
  ): ScrubPreviewLoader = ScrubPreviewLoader(
    scope = backgroundScope,
    closeScope = backgroundScope,
    now = { testScheduler.currentTime / 1000.0 },
    openOriginSession = openOrigin,
    onAvailabilityChanged = onAvailabilityChanged,
  )

  @Test
  fun `origin waits while opening then dispatches the newest target`() = runTest(dispatcher) {
    val gate = CompletableDeferred<OriginPreviewSource?>()
    val source = FakeOriginSource()
    val loader = loader(openOrigin = { _, _, _, _ -> gate.await() })
    val engine = FakeThumbnailEngine(supportsThumbnails = false)
    loader.attach(engine)
    assertFalse(loader.available)

    loader.openOrigin("https://jelly.example/stream", emptyMap(), playhead = 0.0, duration = 600.0)
    assertTrue(loader.available)

    loader.request(10.0, duration = 600.0)
    advanceTimeBy(70)
    loader.request(45.0, duration = 600.0)
    runCurrent()
    assertTrue(source.frameRequests.isEmpty())

    gate.complete(source)
    runCurrent()

    assertEquals(listOf(45.0), source.frameRequests)
    assertEquals(45.0, loader.imageTime)
    assertNotNull(loader.image)
  }

  @Test
  fun `rapid scrub coalesces and decodes one frame at a time with newest target winning`() = runTest(dispatcher) {
    val source = FakeOriginSource()
    val firstDecode = CompletableDeferred<OriginStill?>()
    val frame10 = OriginStill(PlayerThumbnail(448, 252), 10.0, 11.0)
    val frame80 = OriginStill(PlayerThumbnail(448, 252), 80.0, 81.0)
    source.handler = { time ->
      if (time == 10.0) {
        firstDecode.await()
      } else {
        OriginStill(frame80.image, time, time + 1.0).also(source.cache::insert)
      }
    }

    val loader = loader(openOrigin = { _, _, _, _ -> source })
    loader.openOrigin("https://jelly.example/stream", emptyMap(), playhead = 0.0, duration = 600.0)
    runCurrent()

    // leading target dispatches immediately.
    loader.request(10.0, duration = 600.0)
    runCurrent()
    assertEquals(listOf(10.0), source.frameRequests)

    // moves within the 60ms coalesce window keep only the newest (80.0).
    advanceTimeBy(20)
    loader.request(30.0, duration = 600.0)
    advanceTimeBy(20)
    loader.request(80.0, duration = 600.0)
    advanceTimeBy(30)
    runCurrent()
    // still only one decode in flight.
    assertEquals(listOf(10.0), source.frameRequests)

    // finishing the first decode starts the newest target (80.0), skipping 30.0.
    source.cache.insert(frame10)
    firstDecode.complete(frame10)
    runCurrent()

    assertEquals(listOf(10.0, 80.0), source.frameRequests)
    assertSame(frame80.image, loader.image)
    assertEquals(80.0, loader.imageTime)
  }

  @Test
  fun `resting finger away from a slow decode triggers its own read after 120ms`() = runTest(dispatcher) {
    val source = FakeOriginSource()
    val slow = CompletableDeferred<OriginStill?>()
    val restFrame = OriginStill(PlayerThumbnail(448, 252), 90.0, 91.0)
    source.handler = { time ->
      if (time == 10.0) slow.await() else restFrame.also(source.cache::insert)
    }

    val loader = loader(openOrigin = { _, _, _, _ -> source })
    loader.openOrigin("https://jelly.example/stream", emptyMap(), playhead = 0.0, duration = 600.0)
    runCurrent()

    loader.request(10.0, duration = 600.0)
    runCurrent()
    advanceTimeBy(70)
    loader.request(90.0, duration = 600.0)
    runCurrent()
    assertEquals(listOf(10.0), source.frameRequests)

    // resting 120ms starts a read for 90.0 without waiting for the stalled 10.0 decode.
    advanceTimeBy(PreviewPlanning.rest.inWholeMilliseconds)
    runCurrent()

    assertEquals(listOf(10.0, 90.0), source.frameRequests)
    assertSame(restFrame.image, loader.image)
    assertEquals(90.0, loader.imageTime)

    // a late answer from the superseded read is ignored.
    slow.complete(OriginStill(PlayerThumbnail(448, 252), 10.0, 11.0))
    runCurrent()
    assertSame(restFrame.image, loader.image)
  }

  @Test
  fun `nearby cached frame shows while exact frame loads and poll picks up warm arrivals`() = runTest(dispatcher) {
    val source = FakeOriginSource()
    val cachedNear = OriginStill(PlayerThumbnail(448, 252), 100.0, 101.0)
    source.cache.insert(cachedNear)
    val pending = CompletableDeferred<OriginStill?>()
    source.handler = { pending.await() }

    val loader = loader(openOrigin = { _, _, _, _ -> source })
    loader.openOrigin("https://jelly.example/stream", emptyMap(), playhead = 100.0, duration = 600.0)
    runCurrent()

    // 105.0 is within 20s of 100.0, so 100.0 shows immediately while 105.0 decodes.
    loader.request(105.0, duration = 600.0)
    runCurrent()
    assertSame(cachedNear.image, loader.image)
    assertEquals(100.0, loader.imageTime)

    // a closer frame lands in cache (e.g. warm decode) and the 150ms poll picks it up.
    val closer = OriginStill(PlayerThumbnail(448, 252), 105.0, 106.0)
    source.cache.insert(closer)
    advanceTimeBy(ScrubPreviewLoader.POLL_INTERVAL.inWholeMilliseconds)
    runCurrent()
    assertSame(closer.image, loader.image)
    assertEquals(105.0, loader.imageTime)
    pending.complete(null)
  }

  @Test
  fun `two misses with no cached frames give up on origin and fall back to engine`() = runTest(dispatcher) {
    val source = FakeOriginSource().apply { handler = { null } }
    val engineFrame = PlayerThumbnail(320, 180)
    val engine = FakeThumbnailEngine(supportsThumbnails = true).apply {
      handler = { _, _ -> engineFrame }
    }
    var availabilityChanges = 0
    val loader = loader(
      openOrigin = { _, _, _, _ -> source },
      onAvailabilityChanged = { availabilityChanges += 1 },
    )
    loader.attach(engine)
    loader.openOrigin("https://jelly.example/stream", emptyMap(), playhead = 0.0, duration = 600.0)
    runCurrent()

    // first miss stays on origin.
    loader.request(10.0, duration = 600.0)
    runCurrent()
    assertFalse(source.closed)
    assertTrue(engine.requests.isEmpty())

    // second miss with count == 0 closes origin and falls back to the engine.
    advanceTimeBy(70)
    loader.request(20.0, duration = 600.0)
    runCurrent()

    assertTrue(source.closed)
    assertEquals(1, engine.prewarmCount)
    assertEquals(listOf(20.0 to PreviewPlanning.maxFrameWidth), engine.requests)
    assertSame(engineFrame, loader.image)
    assertEquals(20.0, loader.imageTime)
    assertTrue(availabilityChanges >= 1)
  }

  @Test
  fun `two misses after a decoded frame keep the origin session alive`() = runTest(dispatcher) {
    val source = FakeOriginSource()
    val good = OriginStill(PlayerThumbnail(448, 252), 10.0, 11.0)
    source.handler = { time -> if (time == 10.0) good.also(source.cache::insert) else null }

    val engine = FakeThumbnailEngine(supportsThumbnails = true)
    val loader = loader(openOrigin = { _, _, _, _ -> source })
    loader.attach(engine)
    loader.openOrigin("https://jelly.example/stream", emptyMap(), playhead = 0.0, duration = 600.0)
    runCurrent()

    loader.request(10.0, duration = 600.0)
    runCurrent()
    advanceTimeBy(70)
    loader.request(200.0, duration = 600.0)
    runCurrent()
    advanceTimeBy(70)
    loader.request(300.0, duration = 600.0)
    runCurrent()

    assertFalse(source.closed)
    assertTrue(engine.requests.isEmpty())
  }

  @Test
  fun `engine path keeps a 64 frame cache and shows nearby frames while loading`() = runTest(dispatcher) {
    val engine = FakeThumbnailEngine(supportsThumbnails = true)
    val frames = mutableMapOf<Double, PlayerThumbnail>()
    val pending = mutableMapOf<Double, CompletableDeferred<PlayerThumbnail?>>()
    engine.handler = { time, _ ->
      pending[time]?.await() ?: frames.getOrPut(time) { PlayerThumbnail(320, 180) }
    }

    val loader = loader()
    loader.attach(engine)

    // fill 65 distinct buckets so bucket 0.0 is evicted past the 64-frame cap.
    for (i in 0..ScrubPreviewLoader.CACHE_LIMIT) {
      loader.request(i.toDouble(), duration = 600.0)
      advanceTimeBy(70)
      runCurrent()
    }
    assertEquals(1, engine.prewarmCount)
    val callsAfterFill = engine.requests.size

    // bucket 64.0 is cached: zero new engine calls.
    loader.request(64.0, duration = 600.0)
    advanceTimeBy(70)
    runCurrent()
    assertEquals(callsAfterFill, engine.requests.size)
    assertSame(frames[64.0], loader.image)

    // bucket 66.0 is uncached, within 10s of cached 64.0: 64.0 stays visible while 66.0 decodes.
    val gate = CompletableDeferred<PlayerThumbnail?>()
    pending[66.0] = gate
    loader.request(66.0, duration = 600.0)
    advanceTimeBy(70)
    runCurrent()
    assertSame(frames[64.0], loader.image)

    val frame66 = PlayerThumbnail(320, 180)
    gate.complete(frame66)
    runCurrent()
    assertSame(frame66, loader.image)
    assertEquals(66.0, loader.imageTime)

    // bucket 0.0 was evicted and must decode again.
    loader.request(0.0, duration = 600.0)
    advanceTimeBy(70)
    runCurrent()
    assertEquals(callsAfterFill + 2, engine.requests.size)

    // end clears the visible image but keeps the cache.
    loader.end()
    assertNull(loader.image)
    assertNull(loader.imageTime)
    loader.request(66.0, duration = 600.0)
    runCurrent()
    assertSame(frame66, loader.image)
  }

  @Test
  fun `origin failure without engine thumbnails flips availability off`() = runTest(dispatcher) {
    val engine = FakeThumbnailEngine(supportsThumbnails = false)
    val transitions = mutableListOf<Boolean>()
    lateinit var loader: ScrubPreviewLoader
    loader = loader(
      openOrigin = { _, _, _, _ -> null },
      onAvailabilityChanged = { transitions += loader.available },
    )
    loader.attach(engine)
    assertFalse(loader.available)

    loader.openOrigin("https://jelly.example/stream", emptyMap(), playhead = 0.0, duration = 600.0)
    assertTrue(loader.available)
    runCurrent()
    assertFalse(loader.available)
    assertEquals(listOf(true, false), transitions)
  }

  @Test
  fun `primary trickplay failure falls back to native origin for the session`() = runTest(dispatcher) {
    val trickplay = FakeOriginSource()
    val nativeFrame = OriginStill(PlayerThumbnail(448, 252), 50.0, 51.0)
    val native = FakeOriginSource().apply {
      handler = { nativeFrame.also(cache::insert) }
    }
    var nativeOpens = 0
    val loader = loader()
    loader.attach(FakeThumbnailEngine(supportsThumbnails = false))

    loader.openSources(
      key = "session-1",
      primary = { trickplay },
      fallback = {
        nativeOpens += 1
        native
      },
    )
    runCurrent()
    assertEquals(0, nativeOpens)
    assertTrue(loader.available)

    // trickplay hits an HTTP error on scrub.
    trickplay.handler = {
      trickplay.failed = true
      null
    }
    loader.request(50.0, duration = 600.0)
    runCurrent()

    assertTrue(trickplay.closed)
    assertEquals(1, nativeOpens)
    assertSame(nativeFrame.image, loader.image)
    assertEquals(50.0, loader.imageTime)
    assertFalse(loader.state.value.loading)
  }

  @Test
  fun `trickplay prefetch failure switches to native on playback tick before scrubbing`() = runTest(dispatcher) {
    val trickplay = FakeOriginSource()
    val native = FakeOriginSource()
    var nativeOpens = 0
    val loader = loader()
    loader.attach(FakeThumbnailEngine(supportsThumbnails = false))

    loader.openSources(
      key = "session-2",
      primary = { trickplay },
      fallback = {
        nativeOpens += 1
        native
      },
    )
    runCurrent()
    trickplay.failed = true
    loader.playback(position = 5.0, ahead = 20.0, stalled = false)
    runCurrent()

    assertTrue(trickplay.closed)
    assertEquals(1, nativeOpens)
  }

  @Test
  fun `trickplay session decodes cells, prefetches current and next sheet, caches and recycles`() = runTest(dispatcher) {
    val info = TrickplayInfo(
      width = 320,
      height = 180,
      tileWidth = 10,
      tileHeight = 10,
      thumbnailCount = 250,
      intervalMs = 10_000,
    )
    val loadedSheets = mutableListOf<Int>()
    val recycledSheets = mutableListOf<Int>()
    val decodedTiles = mutableListOf<TrickplayTile>()
    val session = TrickplayPreviewSession(
      info = info,
      loader = { sheetIndex ->
        loadedSheets += sheetIndex
        object : TrickplaySheet {
          override fun decodeTile(tile: TrickplayTile): PlayerThumbnail {
            decodedTiles += tile
            return PlayerThumbnail(320, 180)
          }

          override fun recycle() {
            recycledSheets += sheetIndex
          }

          override val isRecycled: Boolean get() = sheetIndex in recycledSheets
        }
      },
      ioDispatcher = dispatcher,
      sheetCacheLimit = 2,
      playhead = 0.0,
    )
    runCurrent()
    // prefetches sheet 0 and sheet 1 on open.
    assertEquals(listOf(0, 1), loadedSheets)

    val still = assertNotNull(session.frame(at = 25.0))
    assertEquals(20.0, still.start)
    assertEquals(30.0, still.end)
    assertEquals(2, decodedTiles.single().index)

    // requesting inside the same 10s interval hits the tile cache without re-decoding.
    assertSame(still, session.frame(at = 29.5))
    assertEquals(1, decodedTiles.size)

    // loading sheet 2 evicts eldest sheet (sheet 1, since sheet 0 was just touched) and recycles it.
    assertNotNull(session.frame(at = 2100.0))
    runCurrent()
    assertEquals(listOf(1), recycledSheets)

    session.close()
    runCurrent()
    assertEquals(setOf(0, 1, 2), recycledSheets.toSet())
  }

  @Test
  fun `trickplay session reloads a sheet evicted before its tile was cropped`() = runTest(dispatcher) {
    val info = TrickplayInfo(320, 180, 10, 10, 100, 10_000)
    var loads = 0
    val session = TrickplayPreviewSession(
      info = info,
      loader = {
        loads += 1
        // the first copy is evicted (recycled) before the crop, as during a fast scrub.
        val evicted = loads == 1
        object : TrickplaySheet {
          override fun decodeTile(tile: TrickplayTile): PlayerThumbnail? = if (evicted) null else PlayerThumbnail(320, 180)
          override fun recycle() = Unit
          override val isRecycled: Boolean get() = evicted
        }
      },
      ioDispatcher = dispatcher,
      playhead = -1.0,
    )
    assertNotNull(session.frame(at = 10.0))
    assertEquals(2, loads)
    assertTrue(!session.failed)
    session.close()
  }

  @Test
  fun `trickplay session marks failed on http error`() = runTest(dispatcher) {
    val info = TrickplayInfo(320, 180, 10, 10, 100, 10_000)
    val session = TrickplayPreviewSession(
      info = info,
      loader = { null },
      ioDispatcher = dispatcher,
      playhead = 0.0,
    )
    runCurrent()
    assertTrue(session.failed)
    assertNull(session.frame(at = 10.0))
    session.close()
  }
}

class OriginPreviewHelpersTests {
  @Test
  fun `origin buckets quantize by duration step and avoid the end frame`() {
    val short = OriginBucket.span(seconds = 12.7, duration = 600.0)
    assertEquals(12.0, short.start)
    assertEquals(13.0, short.end)
    assertEquals(12.0, short.decodeTime)
    assertTrue(OriginStill(PlayerThumbnail(320, 180), short.start, short.end).contains(12.7))

    val long = OriginBucket.span(seconds = 123.0, duration = 7200.0)
    assertEquals(120.0, long.start)
    assertEquals(125.0, long.end)
    assertEquals(120.0, long.decodeTime)

    val nearEnd = OriginBucket.span(seconds = 99.95, duration = 100.0)
    assertEquals(99.0, nearEnd.start)
    assertTrue(nearEnd.decodeTime <= 99.9)
    assertTrue(OriginStill(PlayerThumbnail(320, 180), nearEnd.start, nearEnd.end).contains(99.95))
  }

  @Test
  fun `origin still cache finds hits, nearest within range, and evicts oldest`() {
    val cache = OriginStillCache(maxEntries = 2)
    val a = OriginStill(PlayerThumbnail(448, 252), 10.0, 11.0)
    val b = OriginStill(PlayerThumbnail(448, 252), 30.0, 31.0)
    val c = OriginStill(PlayerThumbnail(448, 252), 60.0, 61.0)
    cache.insert(a)
    cache.insert(b)

    assertSame(a, cache.get(10.5))
    // touching a makes b the eldest entry.
    cache.insert(c)
    assertEquals(2, cache.count)
    assertSame(a, cache.get(10.2))
    assertNull(cache.get(30.2))
    assertSame(c, cache.nearest(to = 55.0, within = 10.0))
    assertNull(cache.nearest(to = 35.0, within = 10.0))
  }

  @Test
  fun `origin still cache enforces byte cap and decode width stays within 320 to 640`() {
    val cache = OriginStillCache(maxEntries = 64, maxBytes = 1000)
    val a = OriginStill(PlayerThumbnail(10, 10, byteCount = 400), 10.0, 11.0)
    val b = OriginStill(PlayerThumbnail(10, 10, byteCount = 400), 20.0, 21.0)
    val c = OriginStill(PlayerThumbnail(10, 10, byteCount = 400), 30.0, 31.0)
    cache.insert(a)
    cache.insert(b)
    assertEquals(800, cache.bytes)
    cache.insert(c)
    assertEquals(2, cache.count)
    assertEquals(800, cache.bytes)
    assertNull(cache.get(10.5))

    assertEquals(320, MediaMetadataOriginSession.decodeWidthPx(200.0, density = 1.0f))
    assertEquals(460, MediaMetadataOriginSession.decodeWidthPx(230.0, density = 2.0f))
    assertEquals(640, MediaMetadataOriginSession.decodeWidthPx(240.0, density = 3.0f))
  }

  @Test
  fun `same origin keeps auth on the same host and strips it on redirects elsewhere`() {
    assertTrue(OriginRedirect.sameOrigin("https://jelly.example/a", "https://jelly.example:443/b"))
    assertTrue(OriginRedirect.sameOrigin("http://jelly.example:80/a", "http://JELLY.EXAMPLE/b"))
    assertFalse(OriginRedirect.sameOrigin("https://jelly.example/a", "https://cdn.other.example/b"))
    assertFalse(OriginRedirect.sameOrigin("https://jelly.example/a", "http://jelly.example/a"))
    assertFalse(OriginRedirect.sameOrigin("https://jelly.example:8096/a", "https://jelly.example:8920/a"))
    assertEquals(123456789L, OriginRedirect.parseTotalLength("bytes 0-0/123456789"))
    assertNull(OriginRedirect.parseTotalLength("bytes 0-0/*"))
    assertNull(OriginRedirect.parseTotalLength(null))
  }
}
