package app.navigator.ui.components

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import app.navigator.core.ArtworkRetry
import app.navigator.core.ArtworkURL
import app.navigator.core.runCatchingCancellable
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class CheckedBackdrop(val clean: String? = null, val blurred: String? = null)

// parity: title.page
/** Null while checking. Only a checked source can reach the sharp image layer. */
@Composable
internal fun checkedBackdrop(sources: List<String>, identity: String?): CheckedBackdrop? {
  var result by remember(sources) {
    val first = sources.firstOrNull()
    val clean = first != null && decisions.get(ArtworkURL.preview(first) ?: first) == false
    mutableStateOf(if (clean) CheckedBackdrop(clean = first) else null)
  }
  LaunchedEffect(sources) {
    val pipeline = ImagePipeline.shared
    if (pipeline == null || sources.isEmpty()) {
      result = CheckedBackdrop()
      return@LaunchedEffect
    }
    var attempt = 0
    while (true) {
      var fallback: String? = null
      for (url in sources) {
        // A TMDB or Jellyfin preview changes only the size of the same picture.
        val preview = ArtworkURL.preview(url)
        val sample = if (preview != null && !pipeline.isCached(url) && !pipeline.isOnDisk(url)) {
          pipeline.image(preview, urgent = true)
        } else null
        val image = sample ?: pipeline.image(url, urgent = true) ?: continue
        val key = preview ?: url
        val hasText = decisions.get(key) ?: runCatchingCancellable {
          hasBackdropText(image.asAndroidBitmap()).also { decisions.put(key, it) }
        }.getOrDefault(true)
        if (!hasText) {
          result = CheckedBackdrop(clean = url)
          return@LaunchedEffect
        }
        if (fallback == null) fallback = if (sample == null) url else preview
      }
      result = CheckedBackdrop(blurred = fallback)
      if (fallback != null) return@LaunchedEffect
      delay(ArtworkRetry.delay(attempt++, identity ?: sources.first()) ?: return@LaunchedEffect)
    }
  }
  return result
}

// Keep only the decision, never the bitmap or recognized words.
private val decisions = LruCache<String, Boolean>(256)

private suspend fun hasBackdropText(bitmap: Bitmap): Boolean = withContext(Dispatchers.IO) {
  // Bound the OCR input even when only a cached original is available.
  val longest = maxOf(bitmap.width, bitmap.height)
  val scaled = if (longest <= 1280) bitmap else Bitmap.createScaledBitmap(
    bitmap, maxOf(1, bitmap.width * 1280 / longest), maxOf(1, bitmap.height * 1280 / longest), true,
  )
  val readable = if (scaled.config == Bitmap.Config.HARDWARE) scaled.copy(Bitmap.Config.ARGB_8888, false) else scaled
  val input = InputImage.fromBitmap(requireNotNull(readable), 0)
  TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).use { recognizer ->
    val text = Tasks.await(recognizer.process(input), 5, TimeUnit.SECONDS)
    text.textBlocks.any { block ->
      block.lines.any { line ->
        val bounds = line.boundingBox
        bounds != null && ArtworkURL.hasProminentText(
          width = bounds.width().toDouble() / input.width,
          height = bounds.height().toDouble() / input.height,
          text = line.text,
        )
      }
    }
  }
}
