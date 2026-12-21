package app.navigator.player

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import app.navigator.core.player.PreviewPlanning
import app.navigator.core.runCatchingCancellable
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Chapter thumbnails for the drawer when the server has no chapter image:
 * a keyframe a little into the chapter that is not black. Ported from
 * `ChapterPreviewLoader` in `PreviewLoaders.swift`.
 *
 * Chapters nearest the playhead load first, because the drawer opens on the
 * current one. Frames come from the scrub loader's file reader when it has
 * one ([load]'s `shared`), so the start of the file is not scanned twice.
 * Only when scrub previews use trickplay does this open a reader of its own.
 */
class ChapterPreviewLoader(
  private val scope: CoroutineScope,
  private val closeScope: CoroutineScope,
  private val isMostlyBlack: (PlayerThumbnail) -> Boolean = ::mostlyBlack,
  private val sharedWaitMillis: Long = SHARED_WAIT_MILLIS,
) {
  private val _images = MutableStateFlow<Map<Double, PlayerThumbnail>>(emptyMap())

  /** Decoded frames by chapter start time. */
  val images: StateFlow<Map<Double, PlayerThumbnail>> = _images.asStateFlow()

  private var key: String? = null
  private var chapters: List<PlayerChapterItem> = emptyList()
  private var duration = 0.0
  private var playhead = 0.0
  private val failed = mutableSetOf<Double>()
  private var worker: Job? = null
  private var shared: () -> OriginPreviewSource? = { null }
  private var opener: (suspend () -> OriginPreviewSource?)? = null
  private var own: OriginPreviewSource? = null
  private var ownOpened = false
  private var unavailable = false
  private var misses = 0

  /**
   * Starts loading frames for [chapters] without a server image. Safe to call
   * on every tick. [key] names the file: a new one drops the old frames.
   */
  fun load(
    key: String,
    chapters: List<PlayerChapterItem>,
    duration: Double,
    playhead: Double,
    shared: () -> OriginPreviewSource?,
    open: (suspend () -> OriginPreviewSource?)?,
  ) {
    if (key != this.key || chapters.size != this.chapters.size || chapters.indices.any {
        chapters[it].time != this.chapters[it].time || chapters[it].imageURL != this.chapters[it].imageURL
      }) {
      worker?.cancel()
      worker = null
      _images.value = emptyMap()
      failed.clear()
    }
    if (key != this.key) {
      closeOwn()
      unavailable = false
      misses = 0
    }
    this.key = key
    this.chapters = chapters
    this.duration = duration
    this.playhead = playhead
    this.shared = shared
    this.opener = open
    if (worker != null || unavailable || !duration.isFinite() || duration <= 0.0) return
    if (chapters.none { needsFrame(it) }) return
    worker = scope.launch {
      try {
        run()
      } finally {
        if (worker === coroutineContext[Job]) worker = null
      }
    }
  }

  /** Stops loading, drops the frames and closes the reader this loader opened. */
  fun close() {
    worker?.cancel()
    worker = null
    _images.value = emptyMap()
    failed.clear()
    closeOwn()
    key = null
    chapters = emptyList()
  }

  private fun needsFrame(chapter: PlayerChapterItem): Boolean =
    chapter.imageURL == null && chapter.time !in _images.value && chapter.time !in failed

  private suspend fun run() {
    val list = chapters
    val spans = PreviewPlanning.chapterSpans(list.map { it.time }, duration)
    val current = list.indexOfLast { it.time <= playhead }.coerceAtLeast(0)
    // nearest first; of two at the same distance, the later one, as on iOS.
    val order = list.indices.sortedWith(compareBy<Int> { abs(it - current) }.thenByDescending { it })
    for (index in order) {
      currentCoroutineContext().ensureActive()
      if (unavailable) return
      val chapter = list[index]
      if (!needsFrame(chapter)) continue
      val frame = frame(spans[index])
      if (unavailable) return
      if (frame != null) {
        _images.value = _images.value + (chapter.time to frame)
      } else {
        failed += chapter.time
      }
    }
  }

  private suspend fun frame(span: PreviewPlanning.ChapterSpan): PlayerThumbnail? {
    var fallback: PlayerThumbnail? = null
    for (time in PreviewPlanning.chapterSampleTimes(span)) {
      val exact = PreviewPlanning.previewTime(time, duration, exact = true) ?: return fallback
      val source = source() ?: return fallback
      val frame = source.keyframe(exact, FRAME_WIDTH_PX)
      if (frame == null) {
        misses += 1
        // a reader that never produced a frame cannot decode this file.
        if (misses >= MAX_MISSES && _images.value.isEmpty()) {
          unavailable = true
          return null
        }
        continue
      }
      misses = 0
      if (!isMostlyBlack(frame)) return frame
      fallback = fallback ?: frame
    }
    return fallback
  }

  private suspend fun source(): OriginPreviewSource? {
    shared()?.let { return it }
    val opener = opener
    if (opener == null) {
      // the scrub loader opens the shared reader after the first frame; wait for it.
      var waited = 0L
      while (waited < sharedWaitMillis) {
        delay(SHARED_POLL_MILLIS)
        waited += SHARED_POLL_MILLIS
        shared()?.let { return it }
      }
      unavailable = true
      return null
    }
    if (!ownOpened) {
      ownOpened = true
      own = opener()
      if (own == null) unavailable = true
    }
    return own
  }

  private fun closeOwn() {
    own?.let { old -> closeScope.launch { runCatchingCancellable { old.close() } } }
    own = null
    ownOpened = false
  }

  companion object {
    /** The drawer frame is about 120dp wide; 320px stays sharp at 3x with little memory. */
    const val FRAME_WIDTH_PX: Int = 320
    const val MAX_MISSES: Int = 3
    private const val SHARED_WAIT_MILLIS = 30_000L
    private const val SHARED_POLL_MILLIS = 250L

    private fun mostlyBlack(frame: PlayerThumbnail): Boolean {
      val bitmap = frame.image?.asAndroidBitmap() ?: return false
      val small = Bitmap.createScaledBitmap(bitmap, 32, 18, true)
      val pixels = IntArray(32 * 18)
      small.getPixels(pixels, 0, 32, 0, 0, 32, 18)
      if (small !== bitmap) small.recycle()
      return PreviewPlanning.isMostlyBlack(pixels, 32, 18)
    }
  }
}
