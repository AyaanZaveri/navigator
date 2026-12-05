import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
const require = createRequire(import.meta.url);
const patch = require('../scripts/patch-expo-router-custom-preview.cjs');

test('custom card previews do not preload a title and open it after the menu closes', t => {
  const installed = readFileSync(join(dirname(require.resolve('expo-router/package.json')), 'build/link/LinkWithPreview.js'), 'utf8');
  const original = patch.unpatch(installed);
  assert.equal(patch.hash(original), patch.originalHash);
  const directory = mkdtempSync(join(tmpdir(), 'navigator-custom-preview-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  mkdirSync(join(directory, 'build/link'), { recursive: true });
  writeFileSync(join(directory, 'package.json'), JSON.stringify({ version: patch.version }));
  const file = join(directory, 'build/link/LinkWithPreview.js');
  writeFileSync(file, original);
  patch.patch(directory);
  const patched = readFileSync(file, 'utf8');
  assert.match(patched, /if \(!customPreview\)\s+prefetch\(rest\.href\);/);
  assert.match(patched, /isPreviewTapped\.current && \(isPad \|\| customPreview\)\) \{\s+onPreviewCommit\?\.\(\);\s+router\.navigate/);
  assert.match(patched, /if \(!isPad && !customPreview\) \{/);
  // The commit callback is not passed on to the trigger view.
  assert.match(patched, /function LinkWithPreview\(\{ children, unstable_onPreviewCommit: onPreviewCommit, \.\.\.rest \}\)/);
  patch.patch(directory);
  assert.equal(readFileSync(file, 'utf8'), patched);
  writeFileSync(file, original + '\n// unknown version');
  assert.throws(() => patch.patch(directory), /Unexpected Expo Router/);
});

test('install applies the custom preview patch after the other Expo Router patches', () => {
  const pkg = require('../package.json');
  assert.match(pkg.scripts.postinstall, /patch-expo-router-zoom-accessibility-ios\.cjs && node scripts\/patch-expo-router-custom-preview\.cjs && /);
  assert.equal(pkg.dependencies['expo-router'], patch.version);
});
