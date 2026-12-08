import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { buildLicenses } from '../scripts/generate-open-source-licenses.mjs';
import { licenseEntriesFor, licenseRows, licenseSummary, licenseTexts } from '../lib/open-source-licenses.ts';

const committed = readFileSync(new URL('../lib/open-source-licenses.json', import.meta.url), 'utf8');
const data = JSON.parse(committed);
const named = name => data.entries.find(entry => entry.name === name);

test('the committed license list matches the installed dependencies', () => {
  assert.equal(committed, buildLicenses(), 'Run `npm run licenses` in mobile/ and commit the result.');
});

test('the iOS playback and image libraries carry the notices their licenses require', () => {
  const aether = named('AetherEngine');
  assert.match(aether.url, /AetherEngine\/tree\/\d+\.\d+\.\d+$/, 'links the exact tag');
  assert.match(licenseTexts(data, aether).join('\n'), /APP STORE \/ DRM EXCEPTION/);
  assert.match(licenseTexts(data, aether).join('\n'), /GNU GENERAL PUBLIC LICENSE/, 'LGPL-3.0 also needs the GPL-3.0 text');
  assert.match(licenseTexts(data, named('FFmpeg')).join('\n'), /LESSER GENERAL PUBLIC LICENSE\s+Version 2\.1/);
  assert.match(named('FFmpeg').url, /FFmpegBuild\/tree\//);
  assert.match(licenseTexts(data, named('libdovi (dovi_tool)')).join('\n'), /quietvoid/);
  assert.match(licenseTexts(data, named('Anime4K')).join('\n'), /bloc97/);
  for (const name of ['dav1d', 'zimg', 'libzvbi', 'SDWebImage', 'libavif', 'libaom', 'libwebp', 'Sunghyun Sans']) {
    assert.ok(licenseTexts(data, named(name)).length, `${name} has a license text`);
  }
});

test('each platform lists only what ships in its build', () => {
  const ios = licenseEntriesFor(data, 'ios').map(entry => entry.name);
  const android = licenseEntriesFor(data, 'android').map(entry => entry.name);
  assert.ok(ios.includes('AetherEngine') && !ios.includes('AndroidX Media3'));
  assert.ok(android.includes('Jellyfin Media3 FFmpeg decoder') && !android.includes('AetherEngine'));
  assert.ok(ios.includes('react-native') && android.includes('react-native'));
});

test('build tools and platform binaries stay out of the list', () => {
  for (const name of ['metro', '@babel/core', '@expo/cli', 'typescript', 'tailwindcss', 'fsevents']) {
    assert.equal(named(name), undefined, `${name} is not in the app bundle`);
  }
});

test('rows put one heading before each group, in a fixed order', () => {
  const rows = licenseRows(licenseEntriesFor(data, 'ios'));
  assert.deepEqual(rows.filter(row => row.type === 'header').map(row => row.title),
    ['Navigator', 'Playback', 'Images', 'Fonts and components', 'JavaScript packages']);
  assert.equal(rows[1].entry.name, 'Navigator');
  assert.equal(licenseSummary({ license: 'MIT', version: '1.0.0' }), '1.0.0 · MIT');
  assert.equal(licenseSummary({ license: 'OFL-1.1' }), 'OFL-1.1');
});
