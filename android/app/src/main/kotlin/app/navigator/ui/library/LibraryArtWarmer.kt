package app.navigator.ui.library

import app.navigator.core.LibraryGridItem
import app.navigator.core.runCatchingCancellable
import app.navigator.ui.components.ImagePipeline
import kotlin.math.max
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Gets the library grid's art ready before it scrolls in. The grid's cache
 * window composes one screen ahead, which starts those cells' own loads;
 * this reaches further, through the pages already loaded:
 *
 * - The next [MEMORY_SCREENS] screens are decoded into memory, so their
 *   cells draw on their first frame.
 * - The screens past those, and the screens just above, are downloaded to
 *   the disk cache, so a fast scroll waits for a disk decode, not the
 *   network.
 *
 * It never asks for a page; [LibraryPageStore][app.navigator.core.LibraryPageStore]
 * loads pages from what is on screen.
 */
internal object LibraryArtWarmer {
  /** Screens below the first visible title that are decoded into memory. */
  const val MEMORY_SCREENS: Int = 3

  /** Screens below that are downloaded to disk. */
  const val DISK_SCREENS_AHEAD: Int = 6

  /** Screens above the first visible title that are downloaded to disk. */
  const val DISK_SCREENS_BEHIND: Int = 2

  /** Image jobs in flight. The visible cells' own loads go first in Coil's queue. */
  private const val PARALLEL_JOBS = 4

  /** The title ranges to decode and to download, around [first], for [screen] titles a screen and [total] titles. */
  fun ranges(first: Int, screen: Int, total: Int): Pair<IntRange, List<IntRange>> {
    val step = max(1, screen)
    val start = first.coerceIn(0, max(0, total - 1))
    val memoryEnd = minOf(total, start + step * MEMORY_SCREENS)
    val diskEnd = minOf(total, start + step * DISK_SCREENS_AHEAD)
    val diskStart = max(0, start - step * DISK_SCREENS_BEHIND)
    return (start until memoryEnd) to listOf(memoryEnd until diskEnd, diskStart until start)
  }

  /**
   * Warms the art of the loaded titles around [first]. [pages] holds the
   * loaded pages of [pageSize] titles by page index; [imageURL] sizes a
   * title's image for its cell.
   */
  suspend fun warm(
    first: Int,
    screen: Int,
    total: Int,
    pages: Map<Int, List<LibraryGridItem>>,
    pageSize: Int,
    imageURL: (LibraryGridItem) -> String?,
  ) {
    val pipeline = ImagePipeline.shared ?: return
    if (total <= 0 || pageSize <= 0) return
    fun url(index: Int): String? = pages[index / pageSize]?.getOrNull(index % pageSize)?.let(imageURL)?.takeIf { !it.startsWith("fake://") }
    val (memory, disk) = ranges(first, screen, total)
    val jobs = ArrayList<suspend () -> Unit>()
    val seen = HashSet<String>()
    for (index in memory) {
      val url = url(index) ?: continue
      if (seen.add(url) && !pipeline.isCached(url)) jobs += { pipeline.image(url) }
    }
    for (range in disk) {
      for (index in range) {
        val url = url(index) ?: continue
        if (seen.add(url) && !pipeline.isCached(url)) jobs += { pipeline.download(url) }
      }
    }
    if (jobs.isEmpty()) return
    val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    jobs.forEach { queue.trySend(it) }
    queue.close()
    // a fixed pool reading one queue keeps the order: the next screen first.
    coroutineScope {
      repeat(PARALLEL_JOBS) {
        launch { for (job in queue) runCatchingCancellable { job() } }
      }
    }
  }
}
