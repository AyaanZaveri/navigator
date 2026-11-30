import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createRequire } from 'node:module';
import { test } from 'node:test';

const require = createRequire(import.meta.url);
const { patchExpoVideoAndroid, expoVideoVersion, media3Version, decoder } = require('../scripts/patch-expo-video-android.cjs');

const gradle = `dependencies {
  def androidxMedia3Version = "${media3Version}"
  implementation "androidx.media3:media3-exoplayer:\${androidxMedia3Version}"
}`;
const player = `import kotlin.time.DurationUnit

  private var renderersFactory = DefaultRenderersFactory(context)
    .forceEnableMediaCodecAsynchronousQueueing()
    .setEnableDecoderFallback(true)
  private val listeners = listOf<Any>()

  override fun close() {
    uncommittedSource = null
    commitedSource = null
  }

  fun prepare() {
    availableVideoTracks = listOf()
    currentVideoTrack = null
  }

  fun toMetadataRetriever(): MediaMetadataRetriever {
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

const videoModule = `      AsyncFunction("generateThumbnailsAsync") Coroutine { ref: VideoPlayer, times: List<Duration>, options: VideoThumbnailOptions? ->
        return@Coroutine ref.toMetadataRetriever().safeUse {
          val bitmaps = times.map { time ->
            appContext.backgroundCoroutineScope.async {
              generateThumbnailAtTime(time, options)
            }
          }

          bitmaps.awaitAll()
        }
      }`;

const retriever = `fun MediaMetadataRetriever.generateThumbnailAtTime(
  requestedTime: Duration,
  options: VideoThumbnailOptions? = null
): VideoThumbnail {
  val sizeLimit = options?.toNativeSizeLimit()

  val bitmap = if (sizeLimit != null) {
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
  } ?: throw IllegalStateException("Failed to generate thumbnail")

  val actualTime = calculateActualFrameTime(this, requestedTime)
  return VideoThumbnail(bitmap, requestedTime, actualTime)
}`;

const subtitle = `package expo.modules.video.utils

import android.content.Context
import android.util.TypedValue
import android.view.accessibility.CaptioningManager
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView

object SubtitleUtils {
  fun configureSubtitleView(playerView: PlayerView, context: Context) {
    playerView.subtitleView?.apply {
      setApplyEmbeddedStyles(false)
      setApplyEmbeddedFontSizes(false)

      // Apply system accessibility caption style but with reasonable base font size
      val captioningManager = context.getSystemService(Context.CAPTIONING_SERVICE) as? CaptioningManager
      val userStyle = captioningManager?.userStyle

      if (userStyle != null) {
        val systemStyle = CaptionStyleCompat.createFromCaptionStyle(userStyle)
        setStyle(systemStyle)

        val fontScale = captioningManager.fontScale
        val baseFontSize = 16f // Reasonable base size
        setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, baseFontSize * fontScale)
      }
    }
  }
}`;

const view = `  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    super.onLayout(changed, l, t, r, b)
    // On every re-layout ExoPlayer resets the timeBar to be enabled.
    playerView.setTimeBarInteractive(videoPlayer?.requiresLinearPlayback ?: true)
  }`;
const fullscreen = `    playerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      // On every re-layout ExoPlayer makes the timeBar interactive.
      playerView.setTimeBarInteractive(requiresLinearPlayback)
    }`;

function fixture(t, {
  version = expoVideoVersion,
  gradleSource = gradle,
  playerSource = player,
  moduleSource = videoModule,
  retrieverSource = retriever,
  subtitleSource = subtitle,
  viewSource = view,
  fullscreenSource = fullscreen,
} = {}) {
  const root = mkdtempSync(join(tmpdir(), 'navigator-expo-video-patch-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const videoDirectory = join(root, 'android', 'src', 'main', 'java', 'expo', 'modules', 'video');
  const playerDirectory = join(videoDirectory, 'player');
  mkdirSync(playerDirectory, { recursive: true });
  mkdirSync(join(videoDirectory, 'utils'), { recursive: true });
  const gradlePath = join(root, 'android', 'build.gradle');
  const playerPath = join(playerDirectory, 'VideoPlayer.kt');
  const modulePath = join(videoDirectory, 'VideoModule.kt');
  const retrieverPath = join(videoDirectory, 'MediaMetadataRetriever.kt');
  const subtitlePath = join(videoDirectory, 'utils', 'SubtitleUtils.kt');
  const viewPath = join(videoDirectory, 'VideoView.kt');
  const fullscreenPath = join(videoDirectory, 'FullscreenPlayerActivity.kt');
  writeFileSync(join(root, 'package.json'), JSON.stringify({ version }));
  const paths = [gradlePath, playerPath, modulePath, retrieverPath, subtitlePath, viewPath, fullscreenPath];
  for (const [index, source] of [gradleSource, playerSource, moduleSource, retrieverSource, subtitleSource, viewSource, fullscreenSource].entries()) {
    writeFileSync(paths[index], source);
  }
  return {
    root,
    readGradle: () => readFileSync(gradlePath, 'utf8'),
    readPlayer: () => readFileSync(playerPath, 'utf8'),
    readModule: () => readFileSync(modulePath, 'utf8'),
    readRetriever: () => readFileSync(retrieverPath, 'utf8'),
    readSubtitle: () => readFileSync(subtitlePath, 'utf8'),
    readView: () => readFileSync(viewPath, 'utf8'),
    readFullscreen: () => readFileSync(fullscreenPath, 'utf8'),
    readAll: () => paths.map(path => readFileSync(path, 'utf8')),
  };
}

test('FFmpeg patch adds the matching AAR and enables extension renderers without changing video decoding', t => {
  const f = fixture(t);
  patchExpoVideoAndroid(f.root);
  const patchedGradle = f.readGradle();
  const patchedPlayer = f.readPlayer();
  assert.ok(patchedGradle.includes(`implementation "${decoder}"`));
  assert.ok(patchedPlayer.includes('.forceEnableMediaCodecAsynchronousQueueing()'));
  assert.ok(patchedPlayer.includes('.setEnableDecoderFallback(true)'));
  assert.match(patchedPlayer, /\.setExtensionRendererMode\(run \{/);
  assert.match(patchedPlayer, /if \(bitstreamCapable\) DefaultRenderersFactory\.EXTENSION_RENDERER_MODE_ON\s+else DefaultRenderersFactory\.EXTENSION_RENDERER_MODE_PREFER/);
  for (const encoding of ['AC3', 'E_AC3', 'E_AC3_JOC', 'DTS', 'DTS_HD', 'DOLBY_TRUEHD']) {
    assert.ok(patchedPlayer.includes(`supportsEncoding(C.ENCODING_${encoding})`));
  }
  patchExpoVideoAndroid(f.root);
  assert.equal(f.readGradle(), patchedGradle);
  assert.equal(f.readPlayer(), patchedPlayer);
});

test('FFmpeg patch rejects unfamiliar Expo Video, Media3, or renderer sources before writing', t => {
  for (const [options, expected] of [
    [{ version: '56.1.5' }, /expects 56\.1\.4/],
    [{ gradleSource: gradle.replace(media3Version, '1.10.0') }, /expects Media3 1\.9\.0/],
    [{ playerSource: player.replace('.setEnableDecoderFallback(true)', '.setEnableDecoderFallback(false)') }, /unexpected renderer factory/],
  ]) {
    const f = fixture(t, options);
    const before = f.readAll();
    assert.throws(() => patchExpoVideoAndroid(f.root), expected);
    assert.deepEqual(f.readAll(), before);
  }
});

test('Android subtitle default matches the web font and size, while preserving system caption settings and bitmap support', t => {
  const f = fixture(t);
  patchExpoVideoAndroid(f.root);
  const kotlin = f.readSubtitle();
  assert.match(kotlin, /captioningManager\?\.takeIf \{ it\.isEnabled \}\?\.userStyle/);
  assert.match(kotlin, /if \(userStyle != null\) \{\s*CaptionStyleCompat\.createFromCaptionStyle\(userStyle\)/);
  assert.match(kotlin, /Color\.WHITE, Color\.TRANSPARENT, Color\.TRANSPARENT,\s*CaptionStyleCompat\.EDGE_TYPE_OUTLINE, Color\.BLACK/);
  assert.match(kotlin, /ReactFontManager\.getInstance\(\)\.getTypeface\("SunghyunSans-Medium", Typeface\.NORMAL, context\.assets\)/);
  assert.match(kotlin, /\(playerView\.width\.takeIf \{ it > 0 \} \?: metrics\.widthPixels\) \/ metrics\.density/);
  assert.match(kotlin, /\(viewportWidthDp \* 0\.021f\)\.coerceIn\(18f, 30f\)/);
  assert.match(kotlin, /captioningManager\?\.fontScale \?: 1f/);
  assert.match(kotlin, /setFixedTextSize\(TypedValue\.COMPLEX_UNIT_SP, baseFontSize \* fontScale\)/);
  assert.match(kotlin, /setBottomPaddingFraction\(0\.1f\)/);
  assert.match(kotlin, /setApplyEmbeddedStyles\(false\)/);
  assert.match(kotlin, /setApplyEmbeddedFontSizes\(false\)/);
  assert.doesNotMatch(kotlin, /setCues|onCues/);
  assert.match(f.readView(), /if \(changed\) SubtitleUtils\.configureSubtitleView\(playerView, context\)/);
  assert.match(f.readFullscreen(), /if \(right - left != oldRight - oldLeft\) SubtitleUtils\.configureSubtitleView\(playerView, this\)/);
  assert.equal((f.readFullscreen().match(/addOnLayoutChangeListener/g) || []).length, 1);
  const patched = f.readAll();
  patchExpoVideoAndroid(f.root);
  assert.deepEqual(f.readAll(), patched);
});

test('Android subtitle patch rejects changed native sources without partially applying audio or subtitle patches', t => {
  for (const [options, expected] of [
    [{ subtitleSource: subtitle.replace('import android.util.TypedValue', 'import android.os.Build') }, /unexpected subtitle imports/],
    [{ subtitleSource: subtitle.replace('16f', '17f') }, /unexpected subtitle default style/],
    [{ viewSource: view.replace('super.onLayout(changed, l, t, r, b)', 'super.onLayout(true, l, t, r, b)') }, /unexpected video view layout/],
    [{ fullscreenSource: fullscreen.replace('addOnLayoutChangeListener', 'anotherListener') }, /unexpected fullscreen view layout/],
  ]) {
    const f = fixture(t, options);
    const before = f.readAll();
    assert.throws(() => patchExpoVideoAndroid(f.root), expected);
    assert.deepEqual(f.readAll(), before);
  }
});

test('Android thumbnail patch reuses a cached retriever on Dispatchers.IO, prefers keyframes, and falls back to Media3 FrameExtractor', t => {
  const f = fixture(t);
  patchExpoVideoAndroid(f.root);
  const patchedGradle = f.readGradle();
  const patchedPlayer = f.readPlayer();
  const patchedModule = f.readModule();
  const patchedRetriever = f.readRetriever();
  assert.ok(patchedGradle.includes('implementation "androidx.media3:media3-inspector:${androidxMedia3Version}"'));
  assert.ok(patchedGradle.includes('implementation "androidx.media3:media3-effect:${androidxMedia3Version}"'));
  assert.match(patchedPlayer, /import expo\.modules\.video\.generateThumbnailAtTime/);
  assert.match(patchedPlayer, /import kotlin\.time\.toDuration/);
  assert.match(patchedPlayer, /fun <T> withMetadataRetriever/);
  assert.match(patchedPlayer, /suspend fun generateThumbnails/);
  assert.match(patchedPlayer, /FrameExtractor\.Builder\(context, source\.toMediaItem\(context\)\)/);
  assert.match(patchedPlayer, /SeekParameters\.CLOSEST_SYNC/);
  assert.match(patchedPlayer, /Presentation\.createForHeight\(targetHeight\)/);
  assert.match(patchedPlayer, /Util\.getUserAgent\(context, "Navigator"\)/);
  assert.match(patchedPlayer, /uri\.path \?: stringUri\.replace\("file:\/\/", ""\)/);
  assert.match(patchedModule, /ref\.generateThumbnails\(times, options\)/);
  assert.match(patchedRetriever, /OPTION_CLOSEST_SYNC[\s\S]*OPTION_PREVIOUS_SYNC[\s\S]*OPTION_CLOSEST/);
  const patched = f.readAll();
  patchExpoVideoAndroid(f.root);
  assert.deepEqual(f.readAll(), patched);
});

test('Android thumbnail patch rejects blank platform frames before publishing a shared bitmap', t => {
  const f = fixture(t);
  patchExpoVideoAndroid(f.root);
  const retriever = f.readRetriever();
  const player = f.readPlayer();
  assert.match(retriever, /bitmap.config == Bitmap.Config.HARDWARE/);
  assert.match(retriever, /bitmap.copy\(Bitmap.Config.ARGB_8888, false\)/);
  assert.match(retriever, /readableBitmap.getPixel\(x, y\)/);
  assert.match(retriever, /if \(!hasVisibleThumbnailPixels\(readableBitmap\)\) \{[\s\S]*readableBitmap.recycle\(\)[\s\S]*throw BlankThumbnailException\(\)/);
  assert.match(retriever, /return VideoThumbnail\(readableBitmap, requestedTime, actualTime\)/);
  assert.match(player, /error is expo.modules.video.BlankThumbnailException/);
  assert.match(player, /platformRetrieverFailedKey = key[\s\S]*return extractThumbnailsWithMedia3/);
  const patched = f.readAll();
  patchExpoVideoAndroid(f.root);
  assert.deepEqual(f.readAll(), patched);
});

test('mobile installs apply the patch and Android native cache fingerprints include it', () => {
  const pkg = require('../package.json');
  const lock = require('../package-lock.json');
  assert.equal(pkg.dependencies['expo-video'], expoVideoVersion);
  assert.equal(lock.packages[''].dependencies['expo-video'], expoVideoVersion);
  assert.equal(lock.packages['node_modules/expo-video'].version, expoVideoVersion);
  assert.equal(pkg.scripts.postinstall, 'node scripts/patch-expo-video-android.cjs');
  assert.ok(pkg.expo.autolinking.android.buildFromSource.includes('expo-video'));
  assert.equal(pkg.expo.autolinking.ios, undefined);
  const fingerprint = readFileSync(new URL('../scripts/dev-client-fingerprint.mjs', import.meta.url), 'utf8');
  assert.match(fingerprint, /platform === 'android' \? \[[^\]]*'scripts\/patch-expo-video-android\.cjs'/);
});
