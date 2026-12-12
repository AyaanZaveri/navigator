import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import { getConfig } from '@expo/config';

const project = new URL('../', import.meta.url);
const { exp } = getConfig(fileURLToPath(project));

function assertArtworkMatches(path, source) {
  const artwork = readFileSync(new URL(path, project));
  const master = readFileSync(new URL('../assets/' + source, project));
  assert.ok(artwork.equals(master), `${path} must match ${source}`);
}

test('Expo uses the opaque Spindle icon for iOS and its fallback, and adaptive layers on Android', () => {
  assert.equal(exp.ios.icon, './assets/images/icon-ios.png');
  assert.equal(exp.icon, './assets/images/icon.png');
  assertArtworkMatches(exp.ios.icon, 'icons/ios/navigator-1024.png');
  assertArtworkMatches(exp.icon, 'icons/ios/navigator-1024.png');
  assert.deepEqual(exp.android.adaptiveIcon, {
    foregroundImage: './assets/images/android-icon-foreground.png',
    backgroundImage: './assets/images/android-icon-background.png',
    monochromeImage: './assets/images/android-icon-monochrome.png',
  });
  const png = readFileSync(new URL(exp.ios.icon, project));
  assert.equal(png.subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
  assert.equal(png.toString('ascii', 12, 16), 'IHDR');
  assert.equal(png.readUInt32BE(16), 1024);
  assert.equal(png.readUInt32BE(20), 1024);
  assert.equal(png[24], 8, '8-bit PNG');
  assert.equal(png[25], 2, 'RGB, without an alpha channel');
  for (let offset = 8; offset < png.length;) {
    const length = png.readUInt32BE(offset);
    assert.notEqual(png.toString('ascii', offset + 4, offset + 8), 'tRNS', 'no transparent pixels');
    offset += length + 12;
  }
});

test('Expo pairs the ink and white Spindle marks with the light and dark launch screens', () => {
  const splash = exp.plugins.find(plugin => plugin[0] === 'expo-splash-screen')?.[1];
  assert.ok(splash);
  assert.equal(splash.imageWidth, 60);
  assert.equal(splash.resizeMode, 'contain');
  assert.equal(splash.backgroundColor, '#ffffff');
  assert.equal(splash.dark.backgroundColor, '#0a0a0a');
  assertArtworkMatches(splash.image, 'identity/png/navigator-mark-ink.png');
  assertArtworkMatches(splash.dark.image, 'identity/png/navigator-mark-white.png');
});
