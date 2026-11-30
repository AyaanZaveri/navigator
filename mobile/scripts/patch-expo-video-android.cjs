const { readFileSync, writeFileSync } = require('node:fs');
const { dirname, join } = require('node:path');

const expoVideoVersion = '56.1.4';
const media3Version = '1.9.0';
const decoder = `org.jellyfin.media3:media3-ffmpeg-decoder:${media3Version}+1`;

function replaceOnce(source, before, after, description) {
  if (source.split(after).length === 2) return source;
  if (source.split(before).length !== 2) {
    throw new Error(`Expo Video Android patch: unexpected ${description}. Review the patch before upgrading.`);
  }
  return source.replace(before, after);
}

function patchExpoVideoAndroid(packageRoot) {
  const { version } = JSON.parse(readFileSync(join(packageRoot, 'package.json'), 'utf8'));
  if (version !== expoVideoVersion) {
    throw new Error(`Expo Video Android patch expects ${expoVideoVersion}, found ${version}.`);
  }

  const gradlePath = join(packageRoot, 'android', 'build.gradle');
  const videoRoot = join(packageRoot, 'android', 'src', 'main', 'java', 'expo', 'modules', 'video');
  const playerPath = join(videoRoot, 'player', 'VideoPlayer.kt');
  const modulePath = join(videoRoot, 'VideoModule.kt');
  const retrieverPath = join(videoRoot, 'MediaMetadataRetriever.kt');
  const subtitlePath = join(videoRoot, 'utils', 'SubtitleUtils.kt');
  const viewPath = join(videoRoot, 'VideoView.kt');
  const fullscreenPath = join(videoRoot, 'FullscreenPlayerActivity.kt');
  const gradle = readFileSync(gradlePath, 'utf8');
  const player = readFileSync(playerPath, 'utf8');
  const videoModule = readFileSync(modulePath, 'utf8');
  const retriever = readFileSync(retrieverPath, 'utf8');
  if (!gradle.includes(`def androidxMedia3Version = "${media3Version}"`)) {
    throw new Error(`Expo Video Android patch expects Media3 ${media3Version}.`);
  }

  // The FFmpeg AAR is compiled against the same Media3 version. It contains
  // audio decoders only; platform video renderers stay in place. Media3
  // Inspector + Effect provide the Tier 2 FrameExtractor fallback for HLS,
  // DASH, and HDR/codec streams that Android's MediaMetadataRetriever rejects.
  const dependencyAnchor = '  implementation "androidx.media3:media3-exoplayer:${androidxMedia3Version}"';
  const nextGradle = replaceOnce(gradle, dependencyAnchor,
    `${dependencyAnchor}\n  implementation "${decoder}"\n  implementation "androidx.media3:media3-inspector:\${androidxMedia3Version}"\n  implementation "androidx.media3:media3-effect:\${androidxMedia3Version}"`, 'Media3 dependency');

  const playerImportAnchor = 'import kotlin.time.DurationUnit';
  let nextPlayer = replaceOnce(player, playerImportAnchor, `${playerImportAnchor}
import expo.modules.video.generateThumbnailAtTime
import kotlin.time.toDuration`, 'player thumbnail imports');

  // FFmpeg must precede platform decoders on PCM-only outputs: some vendor
  // decoders claim DTS support but silently produce no audio. Allow the
  // platform renderer to run first when the output accepts surround bitstreams.
  const rendererAnchor = '    .forceEnableMediaCodecAsynchronousQueueing()\n    .setEnableDecoderFallback(true)';
  nextPlayer = replaceOnce(nextPlayer, rendererAnchor, `${rendererAnchor}
    .setExtensionRendererMode(run {
      val audioCapabilities = androidx.media3.exoplayer.audio.AudioCapabilities.getCapabilities(
        context, androidx.media3.common.AudioAttributes.DEFAULT, null
      )
      val bitstreamCapable = audioCapabilities.supportsEncoding(C.ENCODING_AC3) ||
        audioCapabilities.supportsEncoding(C.ENCODING_E_AC3) ||
        audioCapabilities.supportsEncoding(C.ENCODING_E_AC3_JOC) ||
        audioCapabilities.supportsEncoding(C.ENCODING_DTS) ||
        audioCapabilities.supportsEncoding(C.ENCODING_DTS_HD) ||
        audioCapabilities.supportsEncoding(C.ENCODING_DOLBY_TRUEHD)
      if (bitstreamCapable) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
      else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
    })`, 'renderer factory');

  // Two-tier native thumbnail extraction:
  // 1) Reuse one MediaMetadataRetriever per source on Dispatchers.IO with
  //    keyframe-first lookup (OPTION_CLOSEST_SYNC) and Navigator's User-Agent.
  // 2) For HLS/DASH or streams where MediaMetadataRetriever fails, fall back
  //    to Media3 FrameExtractor (SeekParameters.CLOSEST_SYNC, GPU scaling via
  //    Presentation, and automatic HDR -> SDR BT.709 tone-mapping).
  const playerCloseAnchor = `    uncommittedSource = null
    commitedSource = null
  }`;
  nextPlayer = replaceOnce(nextPlayer, playerCloseAnchor, `    metadataRetrieverClosed = true
    cachedMetadataKey = null
    platformRetrieverFailedKey = null
    GlobalScope.launch(Dispatchers.Main) { releaseFrameExtractor() }
    GlobalScope.launch(Dispatchers.IO) { releaseMetadataRetriever() }
    uncommittedSource = null
    commitedSource = null
  }`, 'player close metadata release');

  const playerPrepareAnchor = `  fun prepare() {
    availableVideoTracks = listOf()
    currentVideoTrack = null`;
  nextPlayer = replaceOnce(nextPlayer, playerPrepareAnchor, `  fun prepare() {
    cachedMetadataKey = null
    platformRetrieverFailedKey = null
    releaseFrameExtractor()
    availableVideoTracks = listOf()
    currentVideoTrack = null`, 'player prepare metadata release');

  const playerRetrieverAnchor = `  fun toMetadataRetriever(): MediaMetadataRetriever {
    val source = uncommittedSource ?: commitedSource
    val uri = source?.uri ?: throw IllegalStateException("Video source is not set")
    val stringUri = uri.toString()

    val mediaMetadataRetriever = MediaMetadataRetriever()
    if (URLUtil.isFileUrl(stringUri)) {
      mediaMetadataRetriever.setDataSource(stringUri.replace("file://", ""))
    } else if (URLUtil.isContentUrl(stringUri)) {
      context.contentResolver.openFileDescriptor(uri, "r")?.use { parcelFileDescriptor ->
        FileInputStream(parcelFileDescriptor.fileDescriptor).use { inputStream ->
          mediaMetadataRetriever.setDataSource(inputStream.fd)
        }
      }
    } else {
      mediaMetadataRetriever.setDataSource(stringUri, source.headers ?: emptyMap())
    }
    return mediaMetadataRetriever
  }`;
  // Upgrade an already patched dependency in place as well as a fresh install.
  nextPlayer = nextPlayer.replace(
    '          if (attempt == 1 || metadataRetrieverClosed) throw error',
    '          if (error is expo.modules.video.BlankThumbnailException || attempt == 1 || metadataRetrieverClosed) throw error'
  );
  nextPlayer = replaceOnce(nextPlayer, playerRetrieverAnchor, `  private val metadataRetrieverLock = Any()
  private var cachedMetadataRetriever: MediaMetadataRetriever? = null
  @Volatile private var cachedMetadataKey: String? = null
  @Volatile private var platformRetrieverFailedKey: String? = null
  @Volatile private var metadataRetrieverClosed = false
  private var cachedFrameExtractor: androidx.media3.inspector.FrameExtractor? = null
  private var cachedFrameExtractorKey: String? = null

  private fun releaseMetadataRetriever() {
    synchronized(metadataRetrieverLock) {
      runCatching { cachedMetadataRetriever?.release() }
      cachedMetadataRetriever = null
      cachedMetadataKey = null
    }
  }

  private fun releaseFrameExtractor() {
    runCatching { cachedFrameExtractor?.close() }
    cachedFrameExtractor = null
    cachedFrameExtractorKey = null
  }

  private fun isAdaptiveSource(source: VideoSource): Boolean {
    if (source.contentType == expo.modules.video.enums.ContentType.HLS ||
      source.contentType == expo.modules.video.enums.ContentType.DASH ||
      source.contentType == expo.modules.video.enums.ContentType.SMOOTH_STREAMING) {
      return true
    }
    val path = source.uri?.path?.lowercase() ?: return false
    return path.endsWith(".m3u8") || path.endsWith(".mpd")
  }

  private fun constrainThumbnailBitmap(
    bitmap: android.graphics.Bitmap,
    sizeLimit: Pair<Int, Int>?
  ): android.graphics.Bitmap {
    if (sizeLimit == null) return bitmap
    val (maxWidth, maxHeight) = sizeLimit
    val ratio = maxOf(bitmap.width / maxWidth.toFloat(), bitmap.height / maxHeight.toFloat())
    if (ratio <= 1f) return bitmap
    val scaled = android.graphics.Bitmap.createScaledBitmap(
      bitmap,
      (bitmap.width / ratio).toInt().coerceAtLeast(1),
      (bitmap.height / ratio).toInt().coerceAtLeast(1),
      true
    )
    if (scaled !== bitmap) bitmap.recycle()
    return scaled
  }

  suspend fun generateThumbnails(
    times: List<kotlin.time.Duration>,
    options: expo.modules.video.records.VideoThumbnailOptions?
  ): List<expo.modules.video.VideoThumbnail> {
    val source = uncommittedSource ?: commitedSource
      ?: throw IllegalStateException("Video source is not set")
    val uri = source.uri ?: throw IllegalStateException("Video source is not set")
    val key = "\$uri|\${source.headers.orEmpty()}"
    val skipRetriever = isAdaptiveSource(source) || platformRetrieverFailedKey == key

    if (!skipRetriever) {
      try {
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
          withMetadataRetriever { retriever ->
            times.map { time ->
              retriever.generateThumbnailAtTime(time, options)
            }
          }
        }
      } catch (error: Throwable) {
        if (metadataRetrieverClosed) throw error
        platformRetrieverFailedKey = key
      }
    }

    return extractThumbnailsWithMedia3(source, key, times, options)
  }

  private suspend fun extractThumbnailsWithMedia3(
    source: VideoSource,
    key: String,
    times: List<kotlin.time.Duration>,
    options: expo.modules.video.records.VideoThumbnailOptions?
  ): List<expo.modules.video.VideoThumbnail> {
    val sizeLimit = options?.toNativeSizeLimit()
    val targetHeight = sizeLimit?.second?.takeIf { it in 1..2160 }
    val extractorKey = "\$key|\${targetHeight ?: 0}"
    val results = ArrayList<expo.modules.video.VideoThumbnail>(times.size)
    for (time in times) {
      val future = kotlinx.coroutines.withContext(Dispatchers.Main) {
        if (metadataRetrieverClosed) {
          throw IllegalStateException("Video player is closed")
        }
        val extractor = if (cachedFrameExtractor != null && cachedFrameExtractorKey == extractorKey) {
          cachedFrameExtractor!!
        } else {
          releaseFrameExtractor()
          val builder = androidx.media3.inspector.FrameExtractor.Builder(context, source.toMediaItem(context))
            .setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
          if (targetHeight != null) {
            builder.setEffects(listOf(androidx.media3.effect.Presentation.createForHeight(targetHeight)))
          }
          builder.build().also {
            cachedFrameExtractor = it
            cachedFrameExtractorKey = extractorKey
          }
        }
        extractor.getFrame(time.inWholeMilliseconds.coerceAtLeast(0L))
      }
      val frame = try {
        kotlinx.coroutines.withContext(Dispatchers.IO) {
          future.get(5L, java.util.concurrent.TimeUnit.SECONDS)
        }
      } catch (error: Throwable) {
        future.cancel(true)
        kotlinx.coroutines.withContext(Dispatchers.Main) { releaseFrameExtractor() }
        throw error
      }
      val bitmap = constrainThumbnailBitmap(frame.bitmap, sizeLimit)
      val actualTime = frame.presentationTimeMs.coerceAtLeast(0L).toDuration(DurationUnit.MILLISECONDS)
      results.add(expo.modules.video.VideoThumbnail(bitmap, time, actualTime))
    }
    return results
  }

  fun <T> withMetadataRetriever(block: (MediaMetadataRetriever) -> T): T {
    synchronized(metadataRetrieverLock) {
      if (metadataRetrieverClosed) {
        throw IllegalStateException("Video player is closed")
      }
      val source = uncommittedSource ?: commitedSource
      val uri = source?.uri ?: throw IllegalStateException("Video source is not set")
      val key = "\$uri|\${source.headers.orEmpty()}"
      for (attempt in 0..1) {
        val retriever = if (cachedMetadataRetriever != null && cachedMetadataKey == key) {
          cachedMetadataRetriever!!
        } else {
          runCatching { cachedMetadataRetriever?.release() }
          cachedMetadataRetriever = null
          cachedMetadataKey = null
          toMetadataRetriever().also {
            cachedMetadataRetriever = it
            cachedMetadataKey = key
          }
        }
        try {
          return block(retriever)
        } catch (error: Throwable) {
          runCatching { cachedMetadataRetriever?.release() }
          cachedMetadataRetriever = null
          cachedMetadataKey = null
          if (error is expo.modules.video.BlankThumbnailException || attempt == 1 || metadataRetrieverClosed) throw error
        }
      }
      throw IllegalStateException("Failed to generate thumbnail")
    }
  }

  fun toMetadataRetriever(): MediaMetadataRetriever {
    val source = uncommittedSource ?: commitedSource
    val uri = source?.uri ?: throw IllegalStateException("Video source is not set")
    val stringUri = uri.toString()

    val mediaMetadataRetriever = MediaMetadataRetriever()
    try {
      if (URLUtil.isFileUrl(stringUri)) {
        mediaMetadataRetriever.setDataSource(uri.path ?: stringUri.replace("file://", ""))
      } else if (URLUtil.isContentUrl(stringUri)) {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { parcelFileDescriptor ->
          FileInputStream(parcelFileDescriptor.fileDescriptor).use { inputStream ->
            mediaMetadataRetriever.setDataSource(inputStream.fd)
          }
        }
      } else {
        val headers = LinkedHashMap<String, String>(source.headers ?: emptyMap())
        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
          headers["User-Agent"] = androidx.media3.common.util.Util.getUserAgent(context, "Navigator")
        }
        mediaMetadataRetriever.setDataSource(stringUri, headers)
      }
      return mediaMetadataRetriever
    } catch (error: Throwable) {
      runCatching { mediaMetadataRetriever.release() }
      throw error
    }
  }`, 'metadata retriever');

  const moduleThumbnailsAnchor = `      AsyncFunction("generateThumbnailsAsync") Coroutine { ref: VideoPlayer, times: List<Duration>, options: VideoThumbnailOptions? ->
        return@Coroutine ref.toMetadataRetriever().safeUse {
          val bitmaps = times.map { time ->
            appContext.backgroundCoroutineScope.async {
              generateThumbnailAtTime(time, options)
            }
          }

          bitmaps.awaitAll()
        }
      }`;
  const nextVideoModule = replaceOnce(videoModule, moduleThumbnailsAnchor, `      AsyncFunction("generateThumbnailsAsync") Coroutine { ref: VideoPlayer, times: List<Duration>, options: VideoThumbnailOptions? ->
        return@Coroutine ref.generateThumbnails(times, options)
      }`, 'thumbnail async function');

  const retrieverFrameAnchor = `  val bitmap = if (sizeLimit != null) {
    val (maxWidth, maxHeight) = sizeLimit
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      getScaledFrameAtTime(
        requestedTime.inWholeMicroseconds,
        MediaMetadataRetriever.OPTION_CLOSEST,
        maxWidth,
        maxHeight
      )
    } else {
      getFrameAtTime(requestedTime.inWholeMicroseconds, MediaMetadataRetriever.OPTION_CLOSEST)
        ?.constrainToDimensions(maxWidth, maxHeight)
    }
  } else {
    getFrameAtTime(requestedTime.inWholeMicroseconds, MediaMetadataRetriever.OPTION_CLOSEST)
  } ?: throw IllegalStateException("Failed to generate thumbnail")`;
  const nextRetriever = replaceOnce(retriever, retrieverFrameAnchor, `  val bitmap = run {
    val optionsOrder = intArrayOf(
      MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
      MediaMetadataRetriever.OPTION_PREVIOUS_SYNC,
      MediaMetadataRetriever.OPTION_CLOSEST
    )
    var decoded: Bitmap? = null
    for (option in optionsOrder) {
      decoded = if (sizeLimit != null) {
        val (maxWidth, maxHeight) = sizeLimit
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
          getScaledFrameAtTime(requestedTime.inWholeMicroseconds, option, maxWidth, maxHeight)
        } else {
          getFrameAtTime(requestedTime.inWholeMicroseconds, option)
            ?.constrainToDimensions(maxWidth, maxHeight)
        }
      } else {
        getFrameAtTime(requestedTime.inWholeMicroseconds, option)
      }
      if (decoded != null) break
    }
    decoded
  } ?: throw IllegalStateException("Failed to generate thumbnail")`, 'thumbnail frame lookup');

  // Some platform decoders report success but return an entirely black or
  // transparent bitmap. Expo Image treats that frame as successfully loaded,
  // so null/error-only fallback cannot recover. Validate the small decoded
  // bitmap before publishing its SharedRef and route blank frames to Media3.
  const thumbnailReturn = `  val actualTime = calculateActualFrameTime(this, requestedTime)
  return VideoThumbnail(bitmap, requestedTime, actualTime)
}`;
  const validatedRetriever = replaceOnce(nextRetriever, thumbnailReturn, `  val readableBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
    bitmap.config == Bitmap.Config.HARDWARE) {
    val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
      ?: throw IllegalStateException("Failed to copy thumbnail")
    bitmap.recycle()
    copy
  } else {
    bitmap
  }
  if (!hasVisibleThumbnailPixels(readableBitmap)) {
    readableBitmap.recycle()
    throw BlankThumbnailException()
  }
  val actualTime = calculateActualFrameTime(this, requestedTime)
  return VideoThumbnail(readableBitmap, requestedTime, actualTime)
}

internal class BlankThumbnailException : IllegalStateException("Platform thumbnail was blank")

private fun hasVisibleThumbnailPixels(readableBitmap: Bitmap): Boolean {
  // Sample tile centers instead of scanning/copying the entire bitmap. Ignore
  // transparent or near-black samples; a genuinely black scene can still be
  // returned by the Media3 fallback, rather than looping on the platform path.
  val columns = minOf(16, readableBitmap.width)
  val rows = minOf(9, readableBitmap.height)
  for (row in 0 until rows) {
    val y = (2 * row + 1) * readableBitmap.height / (2 * rows)
    for (column in 0 until columns) {
      val x = (2 * column + 1) * readableBitmap.width / (2 * columns)
      val pixel = readableBitmap.getPixel(x, y)
      if (android.graphics.Color.alpha(pixel) > 4 &&
        maxOf(android.graphics.Color.red(pixel), android.graphics.Color.green(pixel),
          android.graphics.Color.blue(pixel)) > 4) return true
    }
  }
  return false
}`, 'thumbnail pixel validation');
  const subtitle = readFileSync(subtitlePath, 'utf8');
  const view = readFileSync(viewPath, 'utf8');
  const fullscreen = readFileSync(fullscreenPath, 'utf8');

  // Use the same default font and viewport sizing as the web player. Expo Font
  // registers the face in ReactFontManager before the application renders.
  // Keep upstream bitmap cues and the existing embedded-style policy intact.
  const subtitleImports = `import android.content.Context
import android.util.TypedValue
import android.view.accessibility.CaptioningManager
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView`;
  const nextSubtitleImports = `import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.accessibility.CaptioningManager
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.facebook.react.common.assets.ReactFontManager`;
  const subtitleStyle = `      // Apply system accessibility caption style but with reasonable base font size
      val captioningManager = context.getSystemService(Context.CAPTIONING_SERVICE) as? CaptioningManager
      val userStyle = captioningManager?.userStyle

      if (userStyle != null) {
        val systemStyle = CaptionStyleCompat.createFromCaptionStyle(userStyle)
        setStyle(systemStyle)

        val fontScale = captioningManager.fontScale
        val baseFontSize = 16f // Reasonable base size
        setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, baseFontSize * fontScale)
      }`;
  const nextSubtitleStyle = `      // Prefer the selected system accessibility caption appearance when enabled.
      val captioningManager = context.getSystemService(Context.CAPTIONING_SERVICE) as? CaptioningManager
      val userStyle = captioningManager?.takeIf { it.isEnabled }?.userStyle
      val style = if (userStyle != null) {
        CaptionStyleCompat.createFromCaptionStyle(userStyle)
      } else {
        CaptionStyleCompat(
          Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT,
          CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK,
          ReactFontManager.getInstance().getTypeface("SunghyunSans-Medium", Typeface.NORMAL, context.assets)
        )
      }
      setStyle(style)

      val metrics = playerView.resources.displayMetrics
      val viewportWidthDp = (playerView.width.takeIf { it > 0 } ?: metrics.widthPixels) / metrics.density
      val baseFontSize = (viewportWidthDp * 0.021f).coerceIn(18f, 30f)
      val fontScale = captioningManager?.fontScale ?: 1f
      setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, baseFontSize * fontScale)
      setBottomPaddingFraction(0.1f)`;
  const nextSubtitle = replaceOnce(
    replaceOnce(subtitle, subtitleImports, nextSubtitleImports, 'subtitle imports'),
    subtitleStyle, nextSubtitleStyle, 'subtitle default style'
  );

  // Recalculate responsive font size on layout without installing any new
  // listener. These two callbacks already belong to the native view lifecycle.
  const viewLayout = `    super.onLayout(changed, l, t, r, b)
    // On every re-layout ExoPlayer resets the timeBar to be enabled.`;
  const nextView = replaceOnce(view, viewLayout, `    super.onLayout(changed, l, t, r, b)
    if (changed) SubtitleUtils.configureSubtitleView(playerView, context)
    // On every re-layout ExoPlayer resets the timeBar to be enabled.`, 'video view layout');
  const fullscreenLayout = `    playerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      // On every re-layout ExoPlayer makes the timeBar interactive.`;
  const nextFullscreen = replaceOnce(fullscreen, fullscreenLayout,
    `    playerView.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
      if (right - left != oldRight - oldLeft) SubtitleUtils.configureSubtitleView(playerView, this)
      // On every re-layout ExoPlayer makes the timeBar interactive.`, 'fullscreen view layout');

  // Validate every input before writing any file. Repeated installs are safe.
  for (const [path, current, next] of [
    [gradlePath, gradle, nextGradle],
    [playerPath, player, nextPlayer],
    [modulePath, videoModule, nextVideoModule],
    [retrieverPath, retriever, validatedRetriever],
    [subtitlePath, subtitle, nextSubtitle],
    [viewPath, view, nextView],
    [fullscreenPath, fullscreen, nextFullscreen],
  ]) {
    if (next !== current) writeFileSync(path, next);
  }
}

if (require.main === module) {
  patchExpoVideoAndroid(dirname(require.resolve('expo-video/package.json')));
  console.log(`Expo Video Android: FFmpeg audio decoder ${media3Version}+1, keyframe thumbnails, and Navigator subtitle styling enabled.`);
}

module.exports = { patchExpoVideoAndroid, expoVideoVersion, media3Version, decoder };
