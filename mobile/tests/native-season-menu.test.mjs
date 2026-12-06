import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
const project = fileURLToPath(new URL('..', import.meta.url));
const swift = readFileSync(new URL('../native/season-menu/NavigatorSeasonMenu.swift', import.meta.url), 'utf8');
const season = readFileSync(new URL('../components/details/season-menu.tsx', import.meta.url), 'utf8');

test('Expo mirrors the season menu module under the name JavaScript uses', async () => {
  const { getConfig } = require('expo/config');
  const { getMirrorStateObject } = require('expo-modules-autolinking/build/inlineModules/inlineModules');
  const { exp } = getConfig(project);
  const mirror = await getMirrorStateObject({ appRoot: project, watchedDirectories: exp.experiments.inlineModules.watchedDirectories });
  assert.ok(mirror.swiftModuleClassNames.includes('NavigatorSeasonMenu'));
  assert.match(swift, /Name\("NavigatorSeasonMenu"\)/);
  assert.match(season, /requireOptionalNativeModule\('NavigatorSeasonMenu'\)\s*\? requireNativeView<NativeSeasonMenuProps>\('NavigatorSeasonMenu'\)/);
});

test('the iOS season menu attaches below its label and grows from a point under it', () => {
  assert.match(swift, /final class NavigatorSeasonMenuButton: UIButton/);
  assert.match(swift, /showsMenuAsPrimaryAction = true/);
  assert.match(swift, /preferredMenuElementOrder = \.fixed/);
  assert.match(swift, /override func menuAttachmentPoint\(for configuration: UIContextMenuConfiguration\) -> CGPoint \{\s*CGPoint\(x: bounds\.midX, y: bounds\.maxY\)/);
  assert.match(swift, /previewForHighlightingMenuWithConfiguration[\s\S]*anchorPreview\(\)/);
  assert.match(swift, /previewForDismissingMenuWithConfiguration[\s\S]*anchorPreview\(\)/);
  assert.match(swift, /UITargetedPreview\(view: anchor, parameters: parameters\)/);
  assert.match(swift, /state: value == selected \? \.on : \.off/);
});

test('ordinary re-renders never replace an open season menu', () => {
  assert.match(swift, /guard state != appliedMenu else \{ return \}/);
  assert.match(swift, /button\.menu = UIMenu\(/);
});

test('the native overlay has no React children, so Fabric child indexes stay valid', () => {
  assert.match(season, /<NativeSeasonMenu style=\{StyleSheet\.absoluteFill\}[\s\S]*?\/>/);
  assert.doesNotMatch(season, /<\/NativeSeasonMenu>/);
  assert.match(season, /pointerEvents="none" accessibilityElementsHidden importantForAccessibility="no-hide-descendants"/);
  assert.match(season, /menuTestID="season-picker"/);
  assert.match(season, /onSelectSeason=\{\(\{ nativeEvent \}\) => choose\(nativeEvent\.value\)\} \/>/);
  // Clients built before the module keep the SwiftUI menu.
  assert.match(season, /seasons\.length > 1 && NativeSeasonMenu\)[\s\S]*seasons\.length > 1 && swiftUI && swiftModifiers/);
});
