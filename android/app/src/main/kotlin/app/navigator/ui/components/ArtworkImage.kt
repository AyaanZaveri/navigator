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
  outline: Boolean = true,
  shape: Shape = RoundedCornerShape(0.dp),
  onDisplay: ((String?) -> Unit)? = null,
  fallback: (suspend () -> String?)? = null,
) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val context = LocalContext.current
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
      val imageLoader = SingletonImageLoader.get(context)
      // a memory hit draws on the first frame; anything else starts hidden and reveals.
      val inMemory = remember(url) { imageLoader.memoryCache?.get(MemoryCache.Key(url)) != null }
      val alpha = remember(url, attempt) { Animatable(if (inMemory || loaded) 1f else 0f) }
      // null while loading, true for a network load, false for a disk hit.
      var cold by remember(url, attempt) { mutableStateOf<Boolean?>(null) }
      LaunchedEffect(cold) {
        when (cold) {
          true -> if (reveal && !reduceMotion) alpha.animateTo(1f, Motion.reveal()) else alpha.snapTo(1f)
          false -> alpha.snapTo(1f)
          null -> Unit
        }
      }
      val request = remember(url, attempt) {
        // the url is the cache key, so the memory check above and the load agree.
        ImageRequest.Builder(context).data(url).memoryCacheKey(url).build()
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
              cold = state.result.dataSource == DataSource.NETWORK
              loaded = true
              displayed?.invoke(url)
            }
            is AsyncImagePainter.State.Error ->
              if (index < candidates.lastIndex) index += 1 else exhausted = true
            else -> Unit
          }
        },
      )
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
