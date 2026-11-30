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
  const playerPath = join(packageRoot, 'android', 'src', 'main', 'java', 'expo', 'modules', 'video', 'player', 'VideoPlayer.kt');
  const gradle = readFileSync(gradlePath, 'utf8');
  const player = readFileSync(playerPath, 'utf8');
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
  const nextPlayer = replaceOnce(player, rendererAnchor, `${rendererAnchor}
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

  // Validate both inputs before writing either file. Repeated installs are safe.
  if (nextGradle !== gradle) writeFileSync(gradlePath, nextGradle);
  if (nextPlayer !== player) writeFileSync(playerPath, nextPlayer);
}

if (require.main === module) {
  patchExpoVideoAndroid(dirname(require.resolve('expo-video/package.json')));
  console.log(`Expo Video Android: FFmpeg audio decoder ${media3Version}+1 enabled.`);
}

module.exports = { patchExpoVideoAndroid, expoVideoVersion, media3Version, decoder };
