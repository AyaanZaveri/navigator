import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { createRequire } from 'node:module';
import { test } from 'node:test';
const require = createRequire(import.meta.url);
const { patchExpoGlassEffectIos, expoGlassEffectVersion, originalHash, patchedHash, sourceEdits, hashSource } =
  require('../scripts/patch-expo-glass-effect-ios.cjs');

test('the pinned GlassView backport applies the verified upstream lifecycle fix and is idempotent', () => {
  // npm postinstall may already have applied the backport. Get the exact
  // published source by reversing it, then exercise a fresh install.
  const installed = readFileSync(join(dirname(require.resolve('expo-glass-effect/package.json')), 'ios', 'GlassView.swift'), 'utf8');
  const original = hashSource(installed) === patchedHash
    ? sourceEdits.toReversed().reduce((source, [before, after]) => source.replace(after, before), installed)
    : installed;
  assert.equal(hashSource(original), originalHash);
  const root = mkdtempSync(join(tmpdir(), 'navigator-glass-patch-'));
  try {
    const manifest = join(root, 'package.json');
    const swift = join(root, 'ios', 'GlassView.swift');
    mkdirSync(join(root, 'ios'));
    writeFileSync(manifest, JSON.stringify({ version: expoGlassEffectVersion }));
    writeFileSync(swift, original);
    patchExpoGlassEffectIos(root);
    const patched = readFileSync(swift, 'utf8');
    assert.equal(hashSource(patched), patchedHash);
    assert.match(patched, /guard !isMounted, isGlassEffectAvailable\(\)/);
    assert.match(patched, /if isEffectRenderable \{\s*installEffect\(\)\s*\} else \{\s*waitForVisibility\(\)/);
    assert.match(patched, /if newWindow == nil \{\s*glassEffectView.effect = UIVisualEffect\(\)/);
    assert.match(patched, /if \(self.window == nil\) \{\s*isMounted = false\s*stopWaitingForVisibility\(\)/);
    patchExpoGlassEffectIos(root);
    assert.equal(readFileSync(swift, 'utf8'), patched);

    writeFileSync(swift, original + '\n// unknown upstream change\n');
    assert.throws(() => patchExpoGlassEffectIos(root), /unexpected GlassView.swift/);
    writeFileSync(manifest, JSON.stringify({ version: '56.0.5' }));
    assert.throws(() => patchExpoGlassEffectIos(root), /expects 56.0.4/);
  } finally {
    rmSync(root, { force: true, recursive: true });
  }
});

test('the native build compiles the patched source and invalidates the iOS client cache', () => {
  const pkg = require('../package.json');
  const lock = require('../package-lock.json');
  assert.equal(pkg.dependencies['expo-glass-effect'], expoGlassEffectVersion);
  assert.equal(lock.packages[''].dependencies['expo-glass-effect'], expoGlassEffectVersion);
  assert.equal(lock.packages['node_modules/expo-glass-effect'].version, expoGlassEffectVersion);
  assert.match(pkg.scripts.postinstall, /(?:^| && )node scripts\/patch-expo-glass-effect-ios\.cjs(?: && |$)/);
  assert.ok(pkg.expo.autolinking.ios.buildFromSource.includes('expo-glass-effect'));
  const fingerprint = readFileSync(new URL('../scripts/dev-client-fingerprint.mjs', import.meta.url), 'utf8');
  assert.match(fingerprint, /: \['scripts\/patch-expo-glass-effect-ios\.cjs'\]/);
});
