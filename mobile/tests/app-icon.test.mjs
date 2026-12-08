import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import { getConfig } from '@expo/config';

test('Expo uses the opaque iOS icon and the teal Android adaptive layers', () => {
  const project = fileURLToPath(new URL('../', import.meta.url));
  const { exp } = getConfig(project);
  assert.equal(exp.ios.icon, './assets/images/icon-ios.png');
  assert.equal(exp.icon, './assets/images/icon.png');
  assert.deepEqual(exp.android.adaptiveIcon, {
    foregroundImage: './assets/images/android-icon-foreground.png',
    backgroundImage: './assets/images/android-icon-background.png',
    monochromeImage: './assets/images/android-icon-monochrome.png',
  });
  const png = readFileSync(new URL('../' + exp.ios.icon, import.meta.url));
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
