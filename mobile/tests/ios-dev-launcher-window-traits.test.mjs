import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { createRequire } from 'node:module';
import { test } from 'node:test';

const require = createRequire(import.meta.url);
const patch = require('../scripts/patch-rnscreens-dev-launcher-traits-ios.cjs');
const installedPath = join(dirname(require.resolve('react-native-screens/package.json')), 'ios/UIViewController+RNScreens.mm');

function originalSource() {
  const installed = readFileSync(installedPath, 'utf8');
  return installed.includes(patch.marker)
    ? patch.sourceEdits().toReversed().reduce((source, [before, after]) => source.replace(after, before), installed)
    : installed;
}

test('the pinned RNScreens window traits patch is exact and idempotent', () => {
  const original = originalSource();
  assert.equal(patch.hash(original), patch.originalHash);
  const root = mkdtempSync(join(tmpdir(), 'navigator-window-traits-'));
  try {
    mkdirSync(join(root, 'ios'));
    writeFileSync(join(root, 'package.json'), JSON.stringify({ version: patch.version }));
    const nativePath = join(root, 'ios/UIViewController+RNScreens.mm');
    writeFileSync(nativePath, original);
    patch.patch(root);
    const patched = readFileSync(nativePath, 'utf8');
    assert.equal(patch.hash(patched), patch.patchedHash);
    patch.patch(root);
    assert.equal(readFileSync(nativePath, 'utf8'), patched);
    writeFileSync(nativePath, original + '\n// an unknown dependency upgrade');
    assert.throws(() => patch.patch(root), /Unexpected UIViewController\+RNScreens/);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('only the window root looks through one launcher container', () => {
  const source = patch.patchSource(originalSource());
  const helper = source.slice(source.indexOf('- (UIViewController *)navigatorWindowTraitsChildViewController'), source.indexOf('- (id<RNSOrientationProviding>)findChildRNSOrientationProvidingViewController'));
  // A direct screen child keeps its original precedence.
  assert.match(helper, /if \(lastViewController == nil \|\| matches\(lastViewController\)\) \{\n\s+return lastViewController;/);
  // Other view controllers never search deeper, and the root searches one level only.
  // The window root has no parent and no presenter. Do not read its view's
  // window: a full-screen modal removes that view during playback.
  assert.match(helper, /if \(self\.parentViewController != nil \|\| self\.presentingViewController != nil\) \{\n\s+return nil;/);
  assert.doesNotMatch(helper, /viewIfLoaded\.window/);
  assert.equal(helper.match(/childViewControllers\]/g)?.length, 2);
  // Orientation, status bar and home indicator lookups all use the helper.
  assert.match(source, /findChildRNSOrientationProvidingViewController\n\{\n\s+UIViewController \*lastViewController = \[self navigatorWindowTraitsChildViewController:/);
  assert.match(source, /findChildRNSScreensViewController\n\{\n\s+return \[self navigatorWindowTraitsChildViewController:/);
});

test('installs and the iOS development client apply and fingerprint the patch', () => {
  const pkg = require('../package.json');
  assert.equal(pkg.dependencies['react-native-screens'], patch.version);
  assert.match(pkg.scripts.postinstall, /node scripts\/patch-rnscreens-dev-launcher-traits-ios\.cjs/);
  const fingerprint = readFileSync(new URL('../scripts/dev-client-fingerprint.mjs', import.meta.url), 'utf8');
  assert.match(fingerprint, /'scripts\/patch-rnscreens-dev-launcher-traits-ios\.cjs'/);
});
