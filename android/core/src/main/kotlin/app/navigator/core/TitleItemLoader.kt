package app.navigator.core

import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.request.GetItemsRequest

internal typealias TitleList = suspend (ids: List<String>) -> List<BaseItemDto>

/**
 * Loads titles by ID for title pages, many at a time.
 *
 * It uses the server's list request (`/Items?ids=`), not the one for a
 * single item. A single item also carries its media sources, and a server
 * that finds streams on demand (AIOStreams) looks up every stream first,
 * which takes 2 to 7 seconds. A title page does not use them. A list row
 * has everything else, and one request for 24 titles takes about as long
 * as one for a single title.
 *
 * Requests for a title already on its way share it, so a page opened while
 * its card is being prefetched does not start over. A loaded title is
 * reused for [LIFETIME] seconds. [clear] drops everything after a change to
 * watched state, progress or a favorite.
 */
internal class TitleItemLoader {
  private class Load(val task: Deferred<Map<String, BaseItemDto>>)

  private class Ready(val item: BaseItemDto, val loadedAt: Instant)

  private val mutex = Mutex()
  private val ready = HashMap<String, Ready>()
  private val loads = HashMap<String, Load>()
  private var generation = 0

  // a load outlives the card or page that started it, as in swift.
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** Starts loading titles whose cards came on screen together. */
  suspend fun prepare(ids: List<String>, list: TitleList, now: Instant = Instant.now()): Unit = mutex.withLock {
    ids.distinctBy(::key).filter { loads[key(it)] == null && fresh(it, now) == null }.chunked(BATCH_SIZE)
      .forEach { load(it, list) }
  }

  suspend fun item(id: String, list: TitleList, now: Instant = Instant.now(), single: suspend (String) -> BaseItemDto): BaseItemDto {
    val key = key(id)
    val (known, running) = mutex.withLock {
      fresh(id, now)?.let { return it }
      val known = loads[key]
      known to (known ?: load(listOf(id), list))
    }
    try {
      running.task.await()[key]?.let { return it }
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (refused: InvalidStatusException) {
      // the server refused the list request; it may still serve the single item.
    } catch (error: Exception) {
      currentCoroutineContext().ensureActive()
      // the shared request failed, for example on a timeout. this title gets its own try.
      if (known == null) throw error
      val own = mutex.withLock { load(listOf(id), list) }
      runCatchingCancellable { own.task.await() }.getOrNull()?.get(key)?.let { return it }
    }
    currentCoroutineContext().ensureActive()
    return single(id)
  }

  /**
   * Drops loaded titles and ignores the answers still on their way, which
   * may describe the server before the change.
   */
  suspend fun clear(): Unit = mutex.withLock {
    generation += 1
    ready.clear()
    loads.clear()
  }

  // the caller holds the mutex.
  private fun load(ids: List<String>, list: TitleList): Load {
    val started = generation
    val keys = ids.map(::key)
    val load = Load(
      scope.async {
        // a server that ignores `ids` answers with other titles, so only the asked ones count.
        val answer = runCatchingCancellable { list(ids).associateBy { key(it.id.toString()) }.filterKeys { it in keys } }
        finish(keys, answer.getOrNull().orEmpty(), started)
        answer.getOrThrow()
      },
    )
    for (key in keys) loads[key] = load
    return load
  }

  private suspend fun finish(keys: List<String>, items: Map<String, BaseItemDto>, started: Int): Unit = mutex.withLock {
    if (started != generation) return@withLock
    val now = Instant.now()
    for (key in keys) loads.remove(key)
    for ((key, item) in items) ready[key] = Ready(item, now)
    if (ready.size > LIMIT) ready.entries.sortedBy { it.value.loadedAt }.take(ready.size - LIMIT).forEach { ready.remove(it.key) }
  }

  private fun fresh(id: String, now: Instant): BaseItemDto? =
    ready[key(id)]?.takeIf { it.loadedAt.isAfter(now.minusSeconds(LIFETIME)) }?.item

  /** Jellyfin writes the same ID with and without dashes. */
  private fun key(id: String): String = id.replace("-", "").lowercase()

  companion object {
    const val BATCH_SIZE = 24
    const val LIFETIME = 60L

    /** Rows with full credits are 10 to 30 KB each. */
    const val LIMIT = 160
  }
}

/** What a title page reads from a list row. */
private val titleFields = listOf(
  ItemFields.PROVIDER_IDS,
  ItemFields.GENRES,
  ItemFields.OVERVIEW,
  ItemFields.PEOPLE,
  ItemFields.STUDIOS,
  ItemFields.TAGLINES,
  ItemFields.CHAPTERS,
  ItemFields.PRIMARY_IMAGE_ASPECT_RATIO,
)

/**
 * Asks for several titles' details with one request, ahead of
 * [loadTitleDetails] or `loadItem` for each of them.
 */
public suspend fun JellyfinService.prepareTitles(ids: List<String>) {
  if (ids.isNotEmpty()) titleItems.prepare(ids, ::listTitles)
}

internal suspend fun JellyfinService.titleItem(id: String): BaseItemDto = titleItems.item(id, ::listTitles) {
  client.libraryApi.getItem(itemId = it.jellyfinUUID(), userId = session.userID.jellyfinUUID()).content
}

private suspend fun JellyfinService.listTitles(ids: List<String>): List<BaseItemDto> =
  client.libraryApi.getItems(
    GetItemsRequest(
      userId = session.userID.jellyfinUUID(),
      ids = ids.map { it.jellyfinUUID() },
      fields = titleFields,
      enableUserData = true,
      enableTotalRecordCount = false,
    ),
  ).content.items
