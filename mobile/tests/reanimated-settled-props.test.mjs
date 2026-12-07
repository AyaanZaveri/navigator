import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { createRequire } from 'node:module';
import { test } from 'node:test';

const require = createRequire(import.meta.url);
const patch = require('../scripts/patch-reanimated-settled-props.cjs');
const installedRoot = dirname(require.resolve('react-native-reanimated/package.json'));

function originalSource(path) {
  const installed = readFileSync(join(installedRoot, path), 'utf8');
  if (!installed.includes(patch.marker)) return installed;
  return patch.files[path].edits.toReversed().reduce((source, [before, after]) => source.replace(after, before), installed);
}

test('the pinned Reanimated settled props patch is exact and idempotent', () => {
  const root = mkdtempSync(join(tmpdir(), 'navigator-reanimated-settled-'));
  try {
    writeFileSync(join(root, 'package.json'), JSON.stringify({ version: patch.version }));
    const originals = {};
    for (const path of Object.keys(patch.files)) {
      originals[path] = originalSource(path);
      assert.equal(patch.hash(originals[path]), patch.files[path].originalHash, path);
      mkdirSync(dirname(join(root, path)), { recursive: true });
      writeFileSync(join(root, path), originals[path]);
    }
    patch.patch(root);
    const patched = Object.fromEntries(Object.keys(patch.files).map(path => [path, readFileSync(join(root, path), 'utf8')]));
    for (const [path, source] of Object.entries(patched)) assert.equal(patch.hash(source), patch.files[path].patchedHash, path);
    patch.patch(root);
    for (const [path, source] of Object.entries(patched)) assert.equal(readFileSync(join(root, path), 'utf8'), source, path);
    const [first] = Object.keys(patch.files);
    writeFileSync(join(root, first), originals[first] + '\n// an unknown dependency upgrade');
    assert.throws(() => patch.patch(root), /Unexpected Reanimated/);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('a settled update is removed only after JS has received it', () => {
  const path = 'Common/cpp/reanimated/Fabric/updates/AnimatedPropsRegistry.cpp';
  const source = patch.patchSource(path, originalSource(path));
  const cleanup = source.slice(source.indexOf('void AnimatedPropsRegistry::removeUpdatesOlderThanTimestamp'), source.indexOf('void AnimatedPropsRegistry::removeTag'));
  // Removal walks only the received updates, never the raw write times.
  assert.match(cleanup, /for \(auto it = navigatorReportedTimestampMap_\.begin\(\)/);
  assert.doesNotMatch(cleanup, /for \(auto it = timestampMap_\.begin\(\)/);
  // Collection records the first receipt, and every new write clears it.
  assert.match(source, /updates\.emplace_back\(viewTag, std::cref\(pair\.second\)\);\n\s+navigatorReportedTimestampMap_\.try_emplace\(viewTag, now\);/);
  assert.match(source, /timestampMap_\[shadowNode->getTag\(\)\] = timestamp;\n.*\n\s+navigatorReportedTimestampMap_\.erase\(shadowNode->getTag\(\)\);/);
  assert.match(source, /removeUpdatesOlderThanTimestamp\(timestamp\);/);
  assert.doesNotMatch(source, /removeUpdatesOlderThanTimestamp\(cleanupTimestamp\);/);
});

test('installs and both native development clients apply and fingerprint the patch', () => {
  const pkg = require('../package.json');
  const lock = require('../package-lock.json');
  assert.equal(pkg.dependencies['react-native-reanimated'], patch.version);
  assert.equal(lock.packages[''].dependencies['react-native-reanimated'], patch.version);
  assert.equal(lock.packages['node_modules/react-native-reanimated'].version, patch.version);
  assert.match(pkg.scripts.postinstall, /node scripts\/patch-reanimated-settled-props\.cjs/);
  const fingerprint = readFileSync(new URL('../scripts/dev-client-fingerprint.mjs', import.meta.url), 'utf8');
  const shared = fingerprint.slice(fingerprint.indexOf('const producerPaths'), fingerprint.indexOf("...(platform === 'android'"));
  assert.match(shared, /'scripts\/patch-reanimated-settled-props\.cjs'/);
});
