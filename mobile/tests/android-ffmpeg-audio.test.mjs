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
const player = `  private var renderersFactory = DefaultRenderersFactory(context)
    .forceEnableMediaCodecAsynchronousQueueing()
    .setEnableDecoderFallback(true)
  private val listeners = listOf<Any>()`;

function fixture(t, { version = expoVideoVersion, gradleSource = gradle, playerSource = player } = {}) {
  const root = mkdtempSync(join(tmpdir(), 'navigator-expo-video-patch-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const playerDirectory = join(root, 'android', 'src', 'main', 'java', 'expo', 'modules', 'video', 'player');
  mkdirSync(playerDirectory, { recursive: true });
  const gradlePath = join(root, 'android', 'build.gradle');
  const playerPath = join(playerDirectory, 'VideoPlayer.kt');
  writeFileSync(join(root, 'package.json'), JSON.stringify({ version }));
  writeFileSync(gradlePath, gradleSource);
  writeFileSync(playerPath, playerSource);
  return { root, gradlePath, playerPath, readGradle: () => readFileSync(gradlePath, 'utf8'), readPlayer: () => readFileSync(playerPath, 'utf8') };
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
    const before = [f.readGradle(), f.readPlayer()];
    assert.throws(() => patchExpoVideoAndroid(f.root), expected);
    assert.deepEqual([f.readGradle(), f.readPlayer()], before);
  }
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
