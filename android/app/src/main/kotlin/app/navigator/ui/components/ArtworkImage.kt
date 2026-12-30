package app.navigator.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.core.AppModel
import app.navigator.core.ArtworkRetry
import app.navigator.core.ArtworkSize
import app.navigator.core.ArtworkURL
import app.navigator.core.ImageRef
import app.navigator.core.Lucide
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.memory.MemoryCache
import kotlinx.coroutines.delay

/**
 * Server artwork that fills its frame on a muted surface, ported from
 * `ArtworkImage.swift` on Coil:
 *
 * - [sources] lists the preferred URL first, then fallbacks (a poster, then
 *   a backdrop). The first source that loads wins.
 * - Cold images fade in over 300ms with the shared ease-out curve (DESIGN.md
 *   "Artwork reveals"). Memory and disk hits appear at once and never replay
 *   the fade. Reduce motion skips it.
 * - When every source fails, it retries twice (after about 2 and 6 seconds,
 *   spread by [identity]), as `mobile/lib/artwork-retry.ts` does, then shows
 *   a Lucide film icon when [symbol] is on.
 * - [fallback] finds one more source once every other one failed. The retries include it.
 * - [previews] is for the backdrop of an open page: it loads ahead of other
 *   artwork, and draws each source's lighter copy first (`ArtworkURL.preview`)
 *   when the full one is not on this device yet, then the full one over it.
 * - [urgent] loads it ahead of other artwork without the lighter copy.
 * - [outline] draws the DESIGN.md inset image outline over the artwork, in
 *   [shape]. Clip the parent to the same shape.
 *
 * Artwork is decorative: give the card or control that holds it the
 * accessible name.
 *
 *     ArtworkImage(
 *       sources = listOfNotNull(posterURL, backdropURL),
 *       modifier = Modifier.width(metrics.posterWidth).aspectRatio(2f / 3f).clip(RoundedCornerShape(Radius.large)),
 *       shape = RoundedCornerShape(Radius.large),
 *     )
 */
@Composable
fun ArtworkImage(
  sources: List<String>,
  modifier: Modifier = Modifier,
  contentScale: ContentScale = ContentScale.Crop,
  placeholder: Color = NavigatorTheme.palette.muted,
  reveal: Boolean = true,
  identity: String? = null,
  symbol: Boolean = true,
  previews: Boolean = false,
  urgent: Boolean = previews,
  outline: Boolean = true,
  shape: Shape = RoundedCornerShape(0.dp),
  onDisplay: ((String?) -> Unit)? = null,
  fallback: (suspend () -> String?)? = null,
) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val inspection = LocalInspectionMode.current
  val displayed by rememberUpdatedState(onDisplay)

  val findMore by rememberUpdatedState(fallback)
  var found by remember(sources) { mutableStateOf<String?>(null) }
  // the film icon waits for the backup, so it does not flash before a poster
  var asking by remember(sources) { mutableStateOf(fallback != null) }
  val candidates = remember(sources, found) { sources + listOfNotNull(found) }

  // one pass through the sources per attempt; a retry starts the list again.
  var attempt by remember(sources) { mutableIntStateOf(0) }
  var index by remember(sources) { mutableIntStateOf(0) }
  var exhausted by remember(sources) { mutableStateOf(sources.isEmpty()) }
  var loaded by remember(sources) { mutableStateOf(false) }

  LaunchedEffect(sources) { if (sources.isEmpty()) displayed?.invoke(null) }
  LaunchedEffect(exhausted, attempt) {
    if (!exhausted || loaded) return@LaunchedEffect
    if (asking) {
      val more = findMore?.invoke()?.takeIf { it !in sources }
      asking = false
      if (more != null) {
        found = more
        index = sources.size
        exhausted = false
        return@LaunchedEffect
      }
    }
    if (candidates.isEmpty()) return@LaunchedEffect
    if (attempt == 0) displayed?.invoke(null)
    val wait = ArtworkRetry.delay(attempt, identity ?: candidates.first()) ?: return@LaunchedEffect
    delay(wait)
    attempt += 1
    index = 0
    exhausted = false
  }

  Box(
    modifier
      .background(placeholder, shape)
      .clip(shape),
    contentAlignment = Alignment.Center,
  ) {
    val url = candidates.getOrNull(index)
    if (url != null && !exhausted && !inspection) {
      val steps = remember(url, attempt) { ArtworkSteps(url, previews) }
      // the full copy goes first when it is on this device. asked off the main thread, so it takes a frame.
      if (steps.asksDisk) {
        LaunchedEffect(steps) { steps.next = if (ImagePipeline.shared?.isOnDisk(url) == true) ArtworkSteps.Step.full else ArtworkSteps.Step.preview }
      }
      val preview = steps.preview
      if (preview != null && steps.showsPreview) {
        ArtworkLayer(
          url = preview,
          attempt = attempt,
          contentScale = contentScale,
          animated = reveal && !reduceMotion,
          urgent = true,
          onShown = { steps.previewShown = true },
          onLoaded = {
            steps.previewLoaded = true
            steps.next = ArtworkSteps.Step.full
            displayed?.invoke(preview)
          },
          onFailed = { steps.next = ArtworkSteps.Step.full },
        )
      }
      if (steps.next == ArtworkSteps.Step.full || steps.next == ArtworkSteps.Step.whole) {
        ArtworkLayer(
          url = url,
          attempt = attempt,
          contentScale = contentScale,
          // the lighter copy is the same picture, so the full one takes its place without a fade.
          animated = reveal && !reduceMotion && !steps.previewShown,
          urgent = urgent,
          onShown = { steps.next = ArtworkSteps.Step.whole },
          onLoaded = {
            loaded = true
            displayed?.invoke(url)
          },
          onFailed = {
            when {
              // the lighter copy stays when the full one does not load.
              steps.previewLoaded -> loaded = true
              index < candidates.lastIndex -> index += 1
              else -> exhausted = true
            }
          },
        )
      }
    }
    if (symbol && exhausted && !loaded && !asking) {
      LucideIcon(Lucide.film, size = 24.dp, tint = palette.mutedForeground)
    }
    if (outline) {
      // the inset edge over artwork (DESIGN.md --image-outline).
      Box(
        Modifier
          .matchParentSize()
          .border(1.dp, palette.imageOutline, shape),
      )
    }
  }
}

/** Which copy of one source [ArtworkImage] loads next: the lighter copy, then the full one over it. */
@Stable
private class ArtworkSteps(url: String, previews: Boolean) {
  enum class Step { preview, full, whole }

  private val pipeline = ImagePipeline.shared

  /** The lighter copy, or null when the full one draws alone. */
  val preview: String? = if (previews && pipeline?.isCached(url) == false) ArtworkURL.preview(url) else null

  private val previewCached = preview != null && pipeline?.isCached(preview) == true
  val asksDisk: Boolean = preview != null && !previewCached

  /** Null until it is known whether the full copy is on this device. */
  var next: Step? by mutableStateOf(
    when {
      preview == null -> Step.full
      previewCached -> Step.preview
      else -> null
    },
  )

  var previewLoaded: Boolean by mutableStateOf(false)

  /** Whether the lighter copy draws: from its turn on, until the full one covers it. */
  val showsPreview: Boolean get() = next == Step.preview || (next == Step.full && previewLoaded)

  /** The lighter copy finished its fade. */
  var previewShown: Boolean by mutableStateOf(previewCached)
}

/** Longer than a disk hit takes, so what took this long came over the network. */
private const val JOINED_NANOS = 250_000_000L

/** One image that fades in when it comes from the network. */
@Composable
private fun ArtworkLayer(
  url: String,
  attempt: Int,
  contentScale: ContentScale,
  animated: Boolean,
  urgent: Boolean,
  onShown: () -> Unit,
  onLoaded: () -> Unit,
  onFailed: () -> Unit,
) {
  val context = LocalContext.current
  val imageLoader = SingletonImageLoader.get(context)
  val pipeline = ImagePipeline.shared
  // a memory hit draws on the first frame; anything else starts hidden and reveals.
  val inMemory = remember(url) { imageLoader.memoryCache?.get(MemoryCache.Key(url)) != null }
  val alpha = remember(url, attempt) { Animatable(if (inMemory) 1f else 0f) }
  // null while loading, true for a network load, false for a disk hit.
  var cold by remember(url, attempt) { mutableStateOf<Boolean?>(null) }
  val asked = remember(url, attempt) { System.nanoTime() }
  val fades by rememberUpdatedState(animated)
  val shown by rememberUpdatedState(onShown)
  LaunchedEffect(cold) {
    when (cold) {
      true -> if (fades) alpha.animateTo(1f, Motion.reveal()) else alpha.snapTo(1f)
      false -> alpha.snapTo(1f)
      null -> return@LaunchedEffect
    }
    shown()
  }
  val request = remember(url, attempt, urgent) {
    // the url is the cache key, so the memory check above and the load agree.
    pipeline?.request(url, urgent) ?: ImageRequest.Builder(context).data(url).memoryCacheKey(url).build()
  }
  AsyncImage(
    model = request,
    imageLoader = imageLoader,
    contentDescription = null,
    contentScale = contentScale,
    modifier = Modifier
      .fillMaxSize()
      .graphicsLayer { this.alpha = alpha.value },
    onState = { state ->
      when (state) {
        is AsyncImagePainter.State.Success -> {
          // one that joined another's download comes from the disk, but the frame was empty just as long.
          cold = state.result.dataSource == DataSource.NETWORK || System.nanoTime() - asked > JOINED_NANOS
          onLoaded()
        }
        is AsyncImagePainter.State.Error -> {
          pipeline?.noteFailure(url, state.result.throwable)
          onFailed()
        }
        else -> Unit
      }
    },
  )
}

/**
 * A sized server image URL, as Swift's `AppModel.artworkURL`. Requests a
 * width tier for the physical pixel width, so the same card asks for the
 * same URL every time. Null without a signed-in server.
 */
fun AppModel.artworkURL(ref: ImageRef?, points: Float, scale: Float): String? {
  ref ?: return null
  val service = service.value ?: return null
  return service.imageURL(ref, maxWidth = ArtworkSize.tier((points * scale).toDouble()))
}

@Preview
@Composable
private fun ArtworkImagePreview() {
  NavigatorTheme(darkTheme = true) {
    Row(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.l)) {
      val shape = RoundedCornerShape(Radius.large)
      ArtworkImage(
        sources = emptyList(),
        modifier = Modifier.width(120.dp).aspectRatio(2f / 3f),
        shape = shape,
      )
    }
  }
}
