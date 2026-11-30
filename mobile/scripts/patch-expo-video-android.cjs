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
  // audio decoders only; platform video renderers stay in place.
  const dependencyAnchor = '  implementation "androidx.media3:media3-exoplayer:${androidxMedia3Version}"';
  const nextGradle = replaceOnce(gradle, dependencyAnchor,
    `${dependencyAnchor}\n  implementation "${decoder}"`, 'Media3 dependency');

  // FFmpeg must precede platform decoders on PCM-only outputs: some vendor
  // decoders claim DTS support but silently produce no audio. Allow the
  // platform renderer to run first when the output accepts surround bitstreams.
  const rendererAnchor = '    .forceEnableMediaCodecAsynchronousQueueing()\n    .setEnableDecoderFallback(true)';
  let nextPlayer = replaceOnce(player, rendererAnchor, `${rendererAnchor}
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

  // Reuse one MediaMetadataRetriever per source on Dispatchers.IO and decode
  // keyframes first. Upstream opens and closes a new retriever on every scrub
  // call with OPTION_CLOSEST, which re-parses remote headers and decodes full
  // GOPs (often timing out or returning null on remote MKV/MP4 streams).
  const playerCloseAnchor = `    uncommittedSource = null
    commitedSource = null
  }`;
  nextPlayer = replaceOnce(nextPlayer, playerCloseAnchor, `    metadataRetrieverClosed = true
    cachedMetadataKey = null
    GlobalScope.launch(Dispatchers.IO) { releaseMetadataRetriever() }
    uncommittedSource = null
    commitedSource = null
  }`, 'player close metadata release');

  const playerPrepareAnchor = `  fun prepare() {
    availableVideoTracks = listOf()
    currentVideoTrack = null`;
  nextPlayer = replaceOnce(nextPlayer, playerPrepareAnchor, `  fun prepare() {
    cachedMetadataKey = null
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
  nextPlayer = replaceOnce(nextPlayer, playerRetrieverAnchor, `  private val metadataRetrieverLock = Any()
  private var cachedMetadataRetriever: MediaMetadataRetriever? = null
  @Volatile private var cachedMetadataKey: String? = null
  @Volatile private var metadataRetrieverClosed = false

  private fun releaseMetadataRetriever() {
    synchronized(metadataRetrieverLock) {
      runCatching { cachedMetadataRetriever?.release() }
      cachedMetadataRetriever = null
      cachedMetadataKey = null
    }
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
          if (attempt == 1 || metadataRetrieverClosed) throw error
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
        return@Coroutine kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          ref.withMetadataRetriever { retriever ->
            times.map { time ->
              retriever.generateThumbnailAtTime(time, options)
            }
          }
        }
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
    [retrieverPath, retriever, nextRetriever],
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
