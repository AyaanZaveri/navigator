package app.navigator.ui.components

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.navigator.core.ArtworkURL
import app.navigator.core.CardArtwork
import app.navigator.core.CardArtworkCache
import app.navigator.core.CatalogTitle
import app.navigator.core.runCatchingCancellable
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Gets poster cards' composed art ready before they scroll in, ported from
 * `CardArtWarmer` in `MediaCards.swift`.
 *
 * - The first [ROW_MEMORY] cards of each row are decoded into memory: the
 *   poster with its blur planes, and the logo with its ink measurement, so
 *   [TitleWordmark] shows the logo on the card's first frame instead of a
 *   moment after the poster.
 * - Cards further along are downloaded to the disk cache, and their logos
 *   are measured. The measurement is small and kept apart from the
 *   decoded images, so a later card only waits for one disk decode.
 * - It reads the artwork lookups already cached ([CardArtworkCache]); it
 *   never starts one.
 * - A card with no composed art shows its ordinary poster, which is warmed
 *   the same way. While a lookup may still find composed art, that poster
 *   is only downloaded to disk.
 */
object CardArtWarmer {
  /** Cards decoded at the start of each row: two screens on a phone, as Swift's `memory: 10`. */
  const val ROW_MEMORY: Int = 10

  /** Image jobs in flight. Six keeps the visible cards' own loads ahead. */
  private const val PARALLEL_JOBS = 6

  /**
   * Warms [rows] of titles. [findsCardArtwork] says whether cards look up
   * composed art at all, and [lookedUp] that every lookup for these titles
   * has finished, so a title with nothing cached found nothing.
   */
  suspend fun warm(
    rows: List<List<CatalogTitle>>,
    tmdbRevision: Int,
    cardWidth: Dp,
    density: Float,
    findsCardArtwork: Boolean,
    memory: Int = ROW_MEMORY,
    lookedUp: Boolean = false,
  ) {
    val pipeline = ImagePipeline.shared ?: return
    val decoded = ArrayList<ComposedPoster>()
    val ordinary = LinkedHashSet<String>()
    val downloaded = LinkedHashSet<String>()
    val measured = LinkedHashSet<String>()
    val pixelWidth = (cardWidth.value * density).toDouble()
    for (row in rows) {
      row.forEachIndexed { index, title ->
        val found = if (title.textlessPoster == null && title.textlessBackdrop == null) {
          CardArtworkCache.shared.cached(CardArtworkCache.key(title.kind, title.id, tmdbRevision))
        } else {
          null
        }
        val composed = composedArtwork(title, found)
        if (composed == null) {
          val poster = ordinaryPoster(title, pixelWidth) ?: return@forEachIndexed
          when {
            !showsOrdinaryPoster(title, found, findsCardArtwork, lookedUp) -> downloaded += poster
            index < memory -> ordinary += poster
            else -> downloaded += poster
          }
          return@forEachIndexed
        }
        val logo = composed.logo?.let(ArtworkURL::cardLogo)
        if (index < memory) {
          decoded += ComposedPoster(composed.poster, logo)
        } else {
          // a cropped backdrop is made on device from its source.
          downloaded += PosterCrop.source(composed.poster) ?: composed.poster
          // measuring also downloads the logo to disk.
          logo?.let(measured::add)
        }
      }
    }
    val size = DpSize(cardWidth, (cardWidth.value * 1.5f).roundToInt().dp)
    val jobs = ArrayList<suspend () -> Unit>()
    for (art in decoded) {
      val logo = art.logo
      if (logo != null && (!pipeline.isCached(logo) || pipeline.cachedWordmark(logo) == null)) {
        jobs += { if (pipeline.image(logo) != null) pipeline.wordmark(logo) }
      }
      if (!pipeline.isCached(art.poster)) {
        jobs += { ProgressiveArtwork.prewarm(art.poster, ArtworkQuality.poster, size, density) }
      }
    }
    // the ordinary poster draws with ArtworkImage, which keys memory by its url.
    for (url in ordinary) if (!pipeline.isCached(url)) jobs += { pipeline.image(url) }
    for (url in downloaded) if (!pipeline.isCached(url)) jobs += { pipeline.download(url) }
    for (url in measured) if (pipeline.cachedWordmark(url) == null) jobs += { pipeline.wordmark(url) }
    if (jobs.isEmpty()) return
    val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    jobs.forEach { queue.trySend(it) }
    queue.close()
    // a fixed pool reading one queue keeps the order: each row's first cards first.
    coroutineScope {
      repeat(PARALLEL_JOBS) {
        launch { for (job in queue) runCatchingCancellable { job() } }
      }
    }
  }
}

/** The ordinary poster a card draws first: its catalog poster at the card's size. */
internal fun ordinaryPoster(title: CatalogTitle, pixelWidth: Double): String? =
  ArtworkURL.candidates(listOf(title.poster), ArtworkURL.Usage.poster, pixelWidth = pixelWidth).firstOrNull()

/**
 * Whether a card with no composed art will show its ordinary poster, rather
 * than wait for a lookup that may still find composed art. [found] is the
 * cached lookup, and [lookedUp] says every lookup has finished.
 */
internal fun showsOrdinaryPoster(title: CatalogTitle, found: CardArtwork?, findsCardArtwork: Boolean, lookedUp: Boolean): Boolean =
  !findsCardArtwork || !needsCardArtwork(title) || found != null || lookedUp
