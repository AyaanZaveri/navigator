import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
const require = createRequire(import.meta.url);
const patch = require('../scripts/patch-expo-router-zoom-accessibility-ios.cjs');

test('pinned native zoom accessibility backport preserves existing repositories and transition behavior', t => {
  const installed = readFileSync(join(dirname(require.resolve('expo-router/package.json')), 'ios/LinkPreview/LinkZoomTransition.swift'), 'utf8');
  const original = patch.edits.toReversed().reduce((text, [before, after]) => text.replace(after, before), installed);
  assert.equal(patch.hash(original), patch.originalHash);
  const directory = mkdtempSync(join(tmpdir(), 'navigator-zoom-accessibility-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  mkdirSync(join(directory, 'ios/LinkPreview'), { recursive: true });
  writeFileSync(join(directory, 'package.json'), JSON.stringify({ version: patch.version }));
  const zoom = join(directory, 'ios/LinkPreview/LinkZoomTransition.swift');
  const display = join(directory, 'ios/DisplayContentsView.swift');
  writeFileSync(zoom, original);
  patch.patch(directory);
  const patched = readFileSync(zoom, 'utf8');
  assert.match(patched, /class LinkZoomTransitionSource: DisplayContentsView, LinkZoomRepositoryAccess/);
  assert.match(patched, /class LinkZoomTransitionAlignmentRectDetector: DisplayContentsView, LinkZoomRepositoryAccess/);
  assert.match(patched, /class LinkZoomTransitionEnabler: RouterViewWithLogger, LinkZoomRepositoryAccess/);
  assert.equal(readFileSync(display, 'utf8'), patch.displaySource());
  assert.match(patch.displaySource(), /super\.bounds = newBounds/);
  assert.match(patch.displaySource(), /return hit === self \? nil : hit/);
  patch.patch(directory);
  assert.equal(readFileSync(zoom, 'utf8'), patched);
  writeFileSync(zoom, original + '\n// unknown version');
  assert.throws(() => patch.patch(directory), /Unexpected Expo Router/);
});

test('native build compiles the patched router and invalidates cached iOS clients', () => {
  const pkg = require('../package.json');
  const lock = require('../package-lock.json');
  assert.equal(pkg.dependencies['expo-router'], patch.version);
  assert.equal(lock.packages[''].dependencies['expo-router'], patch.version);
  assert.equal(lock.packages['node_modules/expo-router'].version, patch.version);
  assert.ok(pkg.expo.autolinking.ios.buildFromSource.includes('expo-router'));
  assert.match(pkg.scripts.postinstall, /patch-expo-router-zoom-accessibility-ios\.cjs/);
  const fingerprint = readFileSync(new URL('../scripts/dev-client-fingerprint.mjs', import.meta.url), 'utf8');
  assert.match(fingerprint, /patch-expo-router-zoom-accessibility-ios\.cjs/);
  assert.match(fingerprint, /native\/zoom-accessibility\/display-contents-view\.swift\.inc/);
});
