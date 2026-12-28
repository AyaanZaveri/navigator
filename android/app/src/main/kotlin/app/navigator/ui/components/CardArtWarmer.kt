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

  /** 16:9 cards decoded at the start of a rail. They are wider, so fewer fill two screens. */
  const val WIDE_MEMORY: Int = 6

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
    run(jobs)
  }

  /**
   * Warms plain pictures that [ArtworkImage] draws, such as cast photos and
   * library posters: the first [memory] are decoded, the rest are downloaded.
   */
  suspend fun warmImages(urls: List<String>, memory: Int = ROW_MEMORY) {
    val pipeline = ImagePipeline.shared ?: return
    // what the server said it does not have is not asked for again.
    run(
      urls.distinct().mapIndexedNotNull { index, url ->
        if (pipeline.isCached(url) || pipeline.isMissing(url)) return@mapIndexedNotNull null
        if (index < memory) suspend { pipeline.image(url); Unit } else suspend { pipeline.download(url) }
      },
    )
  }

  /**
   * Warms a rail of 16:9 cards ([MediaCard] with landscape sources), with the
   * blur planes and measured logo of the ones that draw them.
   */
  suspend fun warmWide(cards: List<WideCardArt>, cardWidth: Dp, density: Float, memory: Int = WIDE_MEMORY) {
    val pipeline = ImagePipeline.shared ?: return
    val size = DpSize(cardWidth, (cardWidth.value * 9 / 16).roundToInt().dp)
    val jobs = ArrayList<suspend () -> Unit>()
    cards.forEachIndexed { index, art ->
      val url = art.sources.firstOrNull() ?: return@forEachIndexed
      val logo = art.logo
      when {
        index >= memory -> {
          jobs += { pipeline.download(url) }
          // measuring also downloads the logo to disk.
          if (logo != null) jobs += { pipeline.wordmark(logo) }
        }
        logo != null -> {
          jobs += { ProgressiveArtwork.prewarm(url, ArtworkQuality.poster, size, density) }
          jobs += { if (pipeline.image(logo) != null) pipeline.wordmark(logo) }
        }
        else -> jobs += { pipeline.image(url) }
      }
    }
    run(jobs)
  }

  private suspend fun run(jobs: List<suspend () -> Unit>) {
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

/** What a 16:9 card draws: its backdrop, first choice first, and the logo over it when it has one. */
data class WideCardArt(val sources: List<String>, val logo: String?)

/**
 * A 16:9 card's art: the textless backdrop with its logo when the title has
 * both, else [backdrop], which carries the title's own lettering, then the
 * title's other art.
 */
internal fun wideCardArt(title: CatalogTitle, backdrop: String?, pixelWidth: Double): WideCardArt {
  val textless = title.textlessBackdrop
  val logo = title.logo
  return if (textless != null && logo != null) {
    WideCardArt(ArtworkURL.candidates(listOf(textless), ArtworkURL.Usage.episode, pixelWidth = pixelWidth), logo)
  } else {
    WideCardArt(
      ArtworkURL.candidates(listOf(backdrop, textless, title.backdrop, title.poster), ArtworkURL.Usage.episode, pixelWidth = pixelWidth),
      logo = null,
    )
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
