import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
const require = createRequire(import.meta.url);
const patch = require('../scripts/patch-expo-router-link-trigger-ios.cjs');

test('the link trigger unmounts at its real subview index', t => {
  const installed = readFileSync(join(dirname(require.resolve('expo-router/package.json')), 'ios/LinkPreview/LinkPreviewNativeView.swift'), 'utf8');
  const original = patch.unpatch(installed);
  assert.equal(patch.hash(original), patch.originalHash);
  const directory = mkdtempSync(join(tmpdir(), 'navigator-link-trigger-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  mkdirSync(join(directory, 'ios/LinkPreview'), { recursive: true });
  writeFileSync(join(directory, 'package.json'), JSON.stringify({ version: patch.version }));
  const file = join(directory, 'ios/LinkPreview/LinkPreviewNativeView.swift');
  writeFileSync(file, original);
  patch.patch(directory);
  const patched = readFileSync(file, 'utf8');
  // Fabric's index counts the preview and menu views, which are not subviews.
  assert.match(patched, /super\.mountChildComponentView\(childComponentView, index: min\(index, subviews\.count\)\)/);
  assert.match(patched, /self\.directChild = nil\n.*\n\s+guard let actualIndex = child\.superview\?\.subviews\.firstIndex\(of: child\) else \{ return \}\n\s+super\.unmountChildComponentView\(child, index: actualIndex\)/);
  assert.doesNotMatch(patched, /super\.(un)?mountChildComponentView\([a-zA-Z]+, index: index\)/);
  // A zero-size display: contents box hides the card from VoiceOver and XCTest.
  assert.match(patched, /class NativeLinkPreviewView: DisplayContentsView, UIContextMenuInteractionDelegate,/);
  // The view no longer sits at the trigger's origin, so convert from the trigger itself.
  assert.match(patched, /center: triggerView\.convert\(CGPoint\(x: triggerView\.bounds\.midX, y: triggerView\.bounds\.midY\), to: superview\)\)/);
  assert.doesNotMatch(patched, /self\.convert\(triggerView\.center/);
  patch.patch(directory);
  assert.equal(readFileSync(file, 'utf8'), patched);
  // A file with only the earlier trigger index edits gets the new ones too.
  writeFileSync(file, patch.edits.slice(2).reduce((text, [before, after]) => text.replace(before, after), original));
  patch.patch(directory);
  assert.equal(readFileSync(file, 'utf8'), patched);
  writeFileSync(file, original + '\n// unknown version');
  assert.throws(() => patch.patch(directory), /Unexpected Expo Router/);
});

test('install applies the link trigger patch', () => {
  const pkg = require('../package.json');
  assert.match(pkg.scripts.postinstall, /node scripts\/patch-expo-router-link-trigger-ios\.cjs/);
  assert.equal(pkg.dependencies['expo-router'], patch.version);
  // A changed patch needs a new iOS development client.
  const fingerprint = readFileSync(new URL('../scripts/dev-client-fingerprint.mjs', import.meta.url), 'utf8');
  assert.match(fingerprint, /scripts\/patch-expo-router-link-trigger-ios\.cjs/);
});
