package app.navigator.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext

/**
 * Works on the parts of a list at the same time, one for each fast core, and
 * puts the answers together in the list's order.
 */
// a search over a whole guide is the same work thirty thousand times. four parts are enough: a phone has two fast cores,
// and the page still has to draw.
internal suspend fun <Item, Answer> sideBySide(items: List<Item>, least: Int = 1000, work: (List<Item>) -> List<Answer>): List<Answer> =
  withContext(Dispatchers.Default) {
    val parts = minOf(4, Runtime.getRuntime().availableProcessors())
    val size = maxOf(least, (items.size + parts - 1) / parts)
    if (items.size <= size) work(items) else items.chunked(size).map { part -> async { work(part) } }.awaitAll().flatten()
  }
