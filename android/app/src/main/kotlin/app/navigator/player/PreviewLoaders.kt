package app.navigator.player

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import app.navigator.core.player.PreviewPlanning
import app.navigator.core.runCatchingCancellable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// parity: player.scrub-fallback
/**
 * One decoded scrub or chapter thumbnail. Holds its pixel dimensions
 * alongside the Compose image so JVM tests can exercise preview rules
 * without Android bitmaps.
 */
@Immutable
class PlayerThumbnail(
  val width: Int,
  val height: Int,
  val image: ImageBitmap? = null,
  /** Approximate pixel memory in bytes, used to bound preview caches. */
  val byteCount: Int = width.coerceAtLeast(1) * height.coerceAtLeast(1) * 4,
)

/** One decoded keyframe and the span of the title it stands for. */
data class OriginStill(
  val image: PlayerThumbnail,
  val start: Double,
  val end: Double,
) {
  fun contains(seconds: Double): Boolean =
    seconds >= start && seconds < max(end, start + 0.001)
}

/** What the timeline preview box displays while scrubbing. */
@Immutable
data class ScrubPreviewState(
  val image: PlayerThumbnail? = null,
  val imageTime: Double? = null,
  /** True while a scrub is active and waiting for the exact frame at the finger. */
  val loading: Boolean = false,
)

/** Read-only scrub preview source backed by trickplay tiles, the file's origin URL or a local file. */
interface OriginPreviewSource {
  /** Stills cached for this title. */
  val count: Int

  /** True when the source hit a fatal error (such as an HTTP tile failure) and should fall back. */
  val failed: Boolean get() = false

  /** The still for the keyframe at [seconds], or null when replaced or failed. */
  suspend fun frame(at: Double): OriginStill?

  /** The cached still closest to [seconds], within [within] seconds. */
  fun nearest(to: Double, within: Double): OriginStill?

  /**
   * The first keyframe at or after [seconds], at most [maxWidthPx] wide, for a
   * chapter image. Unlike [frame] it is not cached and does not replace a
   * scrub read. Null when this source cannot decode single frames.
   */
  suspend fun keyframe(after: Double, maxWidthPx: Int): PlayerThumbnail? = null

  /** True when [keyframe] can answer, so chapter images may share this source. */
  val decodesKeyframes: Boolean get() = false

  /** The finger left the bar. */
  fun release()

  /** Playback state update, for sessions that fill a background grid. */
  fun playback(position: Double, ahead: Double, stalled: Boolean)

  /** Releases cached frames and decoder resources. */
  suspend fun close()
}

/**
 * Seek-bar previews, ported from `PreviewLoaders.swift` (`ScrubPreviewLoader`).
 *
 * After the first frame the loader opens an [OriginPreviewSource], which reads
 * keyframes from the file's origin (or local download), so any position on the
 * bar has a picture. While it opens, the newest target waits for it. When the
 * origin cannot be read (HLS, an unknown container, an unsupported codec), the
 * engine's own thumbnails answer instead: one decode at a time, the newest
 * finger position wins, and a nearby cached frame shows while the exact one
 * loads.
 */
class ScrubPreviewLoader(
  private val scope: CoroutineScope,
  private val closeScope: CoroutineScope,
  private val now: () -> Double,
  private val openOriginSession: suspend (url: String, headers: Map<String, String>, playhead: Double, duration: Double) -> OriginPreviewSource?,
  private val onAvailabilityChanged: () -> Unit = {},
) {
  private val _state = MutableStateFlow(ScrubPreviewState())

  /** The preview picture to draw and the position it shows. */
  val state: StateFlow<ScrubPreviewState> = _state.asStateFlow()

  val image: PlayerThumbnail? get() = _state.value.image
  val imageTime: Double? get() = _state.value.imageTime

  /** True while an origin session is opening or active, or the engine can supply thumbnails. */
  val available: Boolean
    get() = when (path) {
      Path.opening, Path.origin -> true
      Path.engine -> engine?.supportsThumbnails == true
    }

  /**
   * The open file reader when it can decode single keyframes. Chapter images
   * share it: a second reader would scan the start of the file again.
   */
  val keyframeSource: OriginPreviewSource?
    get() = origin.takeIf { path == Path.origin && it?.decodesKeyframes == true }

  private enum class Path { engine, opening, origin }

  private data class Reading(val id: Int, val time: Double)

  private var engine: PlayerEngine? = null
  private var path = Path.engine
  private var lastAvailable = false
  private var active = false
  private var duration = 0.0

  // the engine path.
  private val cache = mutableMapOf<Double, PlayerThumbnail>()
  private val order = mutableListOf<Double>()
  private var target: Double? = null
  private var step = 1
  private var worker: Job? = null

  // the origin path (trickplay or native keyframes, with optional fallback).
  private var origin: OriginPreviewSource? = null
  private var originKey: String? = null
  private var fallbackOpener: (suspend () -> OriginPreviewSource?)? = null
  private var opening: Job? = null
  private var originTarget: Double? = null
  private var queued: Double? = null
  private var lastDispatch = Double.NEGATIVE_INFINITY
  private var flush: Job? = null
  private var poll: Job? = null
  private var rest: Job? = null
  private var readJob: Job? = null
  private var still: OriginStill? = null
  private var exactFor: Double? = null

  // the origin read in progress. only the newest read may start the next.
  private var reading: Reading? = null
  private var readCount = 0
  private var misses = 0

  fun attach(engine: PlayerEngine) {
    if (this.engine !== engine) reset()
    this.engine = engine
    notifyAvailability()
  }

  /**
   * Opens the origin reader for this title. Call once playback shows its
   * first frame, so the probe does not compete with the player's own start.
   */
  fun openOrigin(url: String, headers: Map<String, String>, playhead: Double, duration: Double) {
    openSources(
      key = url,
      primary = { openOriginSession(url, headers, playhead, duration) },
      fallback = null,
    )
  }

  /**
   * Opens [primary] (e.g. trickplay tiles), falling back to [fallback]
   * (e.g. native keyframes) if [primary] fails to open or errors while loading,
   * and finally to the engine path.
   */
  fun openSources(
    key: String,
    primary: suspend () -> OriginPreviewSource?,
    fallback: (suspend () -> OriginPreviewSource?)? = null,
  ) {
    if (originKey == key) return
    closeOrigin()
    originKey = key
    fallbackOpener = fallback
    startOpening(key, primary)
  }

  private fun startOpening(key: String, opener: suspend () -> OriginPreviewSource?) {
    opening?.cancel()
    path = Path.opening
    notifyAvailability()
    opening = scope.launch {
      val session = runCatchingCancellable { opener() }.getOrNull()
      if (!isActive || originKey != key) {
        if (session != null) closeScope.launch { runCatchingCancellable { session.close() } }
        return@launch
      }
      opening = null
      if (session != null) {
        origin = session
        path = Path.origin
        notifyAvailability()
        if (active) {
          val pending = originTarget ?: queued
          if (pending != null) route(pending)
        }
        return@launch
      }
      val next = fallbackOpener
      if (next != null) {
        fallbackOpener = null
        startOpening(key, next)
        return@launch
      }
      path = Path.engine
      if (active) engine?.prewarmThumbnails()
      notifyAvailability()
      if (active) {
        val pending = originTarget ?: queued
        if (pending != null) route(pending)
      }
    }
  }

  /**
   * The playhead, the seconds buffered ahead of it, and whether playback
   * stalled. Forwarded to the origin reader; switches to fallback early if
   * a background prefetch already hit a fatal error.
   */
  fun playback(position: Double, ahead: Double, stalled: Boolean) {
    val current = origin ?: return
    if (current.failed) {
      fallBack()
      return
    }
    current.playback(position, if (ahead.isFinite()) ahead else 0.0, stalled)
  }

  /** Call as the finger moves. The first call starts a scrub. */
  fun request(time: Double, duration: Double) {
    if (!time.isFinite()) return
    this.duration = duration
    if (!active) {
      active = true
      lastDispatch = Double.NEGATIVE_INFINITY
      // opens what the engine's first thumbnail reads from.
      if (path == Path.engine) engine?.prewarmThumbnails()
    }
    // the leading target goes at once; later ones keep the newest.
    queued = time
    val delaySeconds = PreviewPlanning.coalesceSeconds - (now() - lastDispatch)
    if (delaySeconds <= 0.0) {
      flushQueued()
    } else if (flush == null) {
      flush = scope.launch {
        delay(max(1L, (delaySeconds * 1000.0).toLong()))
        flush = null
        flushQueued()
      }
    }
  }

  /** Call when the scrub ends. Cached frames stay for the next scrub. */
  fun end() {
    active = false
    target = null
    originTarget = null
    queued = null
    flush?.cancel()
    flush = null
    stopPoll()
    stopRest()
    readJob?.cancel()
    readJob = null
    reading = null
    origin?.release()
    still = null
    exactFor = null
    clearImage()
  }

  fun reset() {
    end()
    worker?.cancel()
    worker = null
    cache.clear()
    order.clear()
    closeOrigin()
  }

  private fun closeOrigin() {
    opening?.cancel()
    opening = null
    origin?.let { old -> closeScope.launch { runCatchingCancellable { old.close() } } }
    origin = null
    originKey = null
    fallbackOpener = null
    path = Path.engine
    misses = 0
    notifyAvailability()
  }

  private fun notifyAvailability() {
    val current = available
    if (current != lastAvailable) {
      lastAvailable = current
      onAvailabilityChanged()
    }
  }

  private fun flushQueued() {
    val time = queued ?: return
    queued = null
    lastDispatch = now()
    route(time)
  }

  private fun route(time: Double) {
    if (!active) return
    when (path) {
      Path.opening -> {
        originTarget = time
        setLoading(true)
      }
      Path.origin -> dispatchOrigin(time)
      Path.engine -> requestFromEngine(time)
    }
  }

  // MARK: Origin path

  /**
   * How far from the finger a picture may be and still show while the
   * exact one loads: 1% of the title, 20 to 90 seconds.
   */
  private val within: Double get() = min(90.0, max(20.0, duration * 0.01))

  private fun dispatchOrigin(time: Double) {
    val origin = origin ?: return
    originTarget = time
    if (origin.failed) {
      fallBack()
      return
    }
    consider(origin.nearest(to = time, within = within))
    val current = reading
    if (current != null) {
      if (current.time != time) scheduleRest()
    } else {
      read(origin, at = time)
    }
    schedulePoll()
  }

  /**
   * While the finger keeps moving, one read runs at a time and finishes
   * before the next starts. A finger that rests away from the running
   * read gets its own read.
   */
  private fun read(origin: OriginPreviewSource, at: Double) {
    stopRest()
    readCount += 1
    val id = readCount
    reading = Reading(id, at)
    readJob?.cancel()
    readJob = scope.launch {
      val found = runCatchingCancellable { origin.frame(at) }.getOrNull()
      // a newer read or the finger leaving replaced this one.
      if (reading?.id != id || this@ScrubPreviewLoader.origin !== origin) return@launch
      reading = null
      if (found != null) {
        misses = 0
        consider(found, passed = true)
      } else if (origin.failed) {
        fallBack()
        return@launch
      } else if (active && originTarget == at) {
        misses += 1
        if (misses >= ORIGIN_MISSES) {
          if (origin.count == 0) fallBack()
          return@launch
        }
      }
      // the finger moved on while this read ran: read its newest position.
      val nextTarget = originTarget
      if (active && nextTarget != null && nextTarget != at) read(origin, at = nextTarget)
    }
  }

  /**
   * Keeps the closest still to the finger. A read the finger has moved
   * past (`passed`) still shows, because during a drag it is the newest
   * picture there is. A picture far from the finger stays only while a
   * read for a newer position runs.
   */
  private fun consider(candidate: OriginStill?, passed: Boolean = false) {
    val time = originTarget
    if (!active || time == null) return
    val currentDistance = still?.let { distance(it, time) } ?: Double.POSITIVE_INFINITY
    val candidateDistance = candidate?.let { distance(it, time) } ?: Double.POSITIVE_INFINITY
    var next = still
    if (candidate != null && (passed || candidateDistance <= within) && candidateDistance < currentDistance) {
      next = candidate
    } else if (currentDistance > within && reading == null) {
      next = null
    }
    val exact = next?.let { distance(it, time) == 0.0 } ?: false
    val loading = !exact
    // a new picture, or the shown picture now answers a new target, or loading flipped.
    if (next?.image === still?.image && !(exact && exactFor != time) && _state.value.loading == loading) return
    still = next
    exactFor = if (exact) time else null
    if (next != null) show(next.image, at = next.start, loading = loading) else clearImage(loading = loading)
    if (exact) stopPoll()
  }

  private fun schedulePoll() {
    stopPoll()
    poll = scope.launch {
      while (isActive) {
        delay(POLL_INTERVAL)
        val origin = this@ScrubPreviewLoader.origin
        val time = originTarget
        if (!active || origin == null || time == null || exactFor == time) return@launch
        consider(origin.nearest(to = time, within = within))
      }
    }
  }

  private fun stopPoll() {
    poll?.cancel()
    poll = null
  }

  private fun scheduleRest() {
    stopRest()
    rest = scope.launch {
      delay(PreviewPlanning.rest)
      val origin = this@ScrubPreviewLoader.origin
      val target = originTarget
      val current = reading
      if (!active || origin == null || target == null || current == null || current.time == target) return@launch
      read(origin, at = target)
    }
  }

  private fun stopRest() {
    rest?.cancel()
    rest = null
  }

  /** The current origin failed: promote the fallback origin if any, else use the engine. */
  private fun fallBack() {
    val target = originTarget
    val key = originKey
    origin?.let { old -> closeScope.launch { runCatchingCancellable { old.close() } } }
    origin = null
    stopPoll()
    stopRest()
    readJob?.cancel()
    readJob = null
    reading = null
    still = null
    exactFor = null
    misses = 0

    val next = fallbackOpener
    if (next != null && key != null) {
      fallbackOpener = null
      clearImage(loading = active)
      startOpening(key, next)
      return
    }

    path = Path.engine
    clearImage()
    notifyAvailability()
    engine?.prewarmThumbnails()
    if (active && target != null) requestFromEngine(target)
  }

  // MARK: Engine path

  private fun requestFromEngine(time: Double) {
    step = PreviewPlanning.scrubStep(duration)
    val quantized = PreviewPlanning.previewTime(time, duration = duration, step = step) ?: return
    target = quantized
    cache[quantized]?.let { cached ->
      show(cached, at = quantized, loading = false)
      return
    }
    // keep the closest frame on screen while the exact one loads.
    val nearest = cache.entries.minByOrNull { abs(it.key - quantized) }
    val kept = PreviewPlanning.nearest(
      current = currentTimedFrame(),
      candidate = nearest?.let { PreviewPlanning.TimedFrame(it.key, it.value) },
      target = quantized,
      maxDistance = PreviewPlanning.nearbyDistance(step),
    )
    if (kept != null) show(kept.frame, at = kept.time, loading = true) else clearImage(loading = true)
    startWorker()
  }

  private fun startWorker() {
    if (worker != null) return
    worker = scope.launch {
      try {
        while (isActive) {
          val time = target ?: break
          if (cache[time] != null) break
          val engine = this@ScrubPreviewLoader.engine ?: break
          val frame = runCatchingCancellable { engine.thumbnail(at = time, maxWidth = PreviewPlanning.maxFrameWidth) }.getOrNull()
          if (!isActive) break
          if (frame != null) store(frame, at = time)
          val currentTarget = target
          if (currentTarget != null) {
            val best = PreviewPlanning.nearest(
              current = currentTimedFrame(),
              candidate = frame?.let { PreviewPlanning.TimedFrame(time, it) },
              target = currentTarget,
              maxDistance = PreviewPlanning.nearbyDistance(step),
            )
            val loading = currentTarget != time
            if (best != null) show(best.frame, at = best.time, loading = loading) else clearImage(loading = loading)
          }
          if (target == time || target == null) break
        }
      } finally {
        worker = null
      }
    }
  }

  private fun store(frame: PlayerThumbnail, at: Double) {
    cache[at] = frame
    order.remove(at)
    order.add(at)
    while (order.size > CACHE_LIMIT) {
      cache.remove(order.removeAt(0))
    }
  }

  private fun currentTimedFrame(): PreviewPlanning.TimedFrame<PlayerThumbnail>? {
    val time = imageTime ?: return null
    val frame = image ?: return null
    return PreviewPlanning.TimedFrame(time, frame)
  }

  private fun show(frame: PlayerThumbnail, at: Double, loading: Boolean = false) {
    val current = _state.value
    if (current.imageTime == at && current.image === frame && current.loading == loading) return
    _state.value = ScrubPreviewState(image = frame, imageTime = at, loading = loading)
  }

  private fun clearImage(loading: Boolean = false) {
    val current = _state.value
    if (current.image == null && current.imageTime == null && current.loading == loading) return
    _state.value = ScrubPreviewState(loading = loading)
  }

  private fun setLoading(loading: Boolean) {
    val current = _state.value
    if (current.loading == loading) return
    _state.value = current.copy(loading = loading)
  }

  companion object {
    /** Frames kept for back-and-forth scrubbing on the engine path. */
    const val CACHE_LIMIT: Int = 64

    /** While the finger rests without its own picture, look for a closer one this often. */
    val POLL_INTERVAL: Duration = 150.milliseconds

    /** Two failed reads with no picture at all mean the device cannot decode the title. */
    const val ORIGIN_MISSES: Int = 2

    /** Zero when the still shows [time], else the seconds to its nearer edge. */
    internal fun distance(still: OriginStill, time: Double): Double =
      if (still.contains(time)) 0.0 else min(abs(still.start - time), abs(still.end - time))
  }
}
