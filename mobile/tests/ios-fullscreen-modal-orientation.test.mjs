import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { createRequire } from 'node:module';
import { test } from 'node:test';

const require = createRequire(import.meta.url);
const patch = require('../scripts/patch-rnscreens-fullscreen-modal-orientation-ios.cjs');
const root = dirname(require.resolve('react-native-screens/package.json'));

function originalSource(name) {
  const installed = readFileSync(join(root, name), 'utf8');
  return installed.includes(patch.files[name].marker) ? patch.unpatchSource(name, installed) : installed;
}

test('the pinned RNScreens full-screen modal orientation patch is exact and idempotent', () => {
  const dir = mkdtempSync(join(tmpdir(), 'navigator-modal-orientation-'));
  try {
    mkdirSync(join(dir, 'ios'));
    writeFileSync(join(dir, 'package.json'), JSON.stringify({ version: patch.version }));
    const originals = Object.fromEntries(Object.keys(patch.files).map(name => [name, originalSource(name)]));
    for (const [name, source] of Object.entries(originals)) {
      assert.equal(patch.hash(source), patch.files[name].originalHash, name);
      writeFileSync(join(dir, name), source);
    }
    patch.patch(dir);
    const patched = Object.fromEntries(Object.keys(patch.files).map(name => [name, readFileSync(join(dir, name), 'utf8')]));
    for (const [name, source] of Object.entries(patched)) assert.equal(patch.hash(source), patch.files[name].patchedHash, name);
    patch.patch(dir);
    for (const [name, source] of Object.entries(patched)) assert.equal(readFileSync(join(dir, name), 'utf8'), source, name);
    writeFileSync(join(dir, 'ios/RNSScreen.mm'), originals['ios/RNSScreen.mm'] + '\n// an unknown dependency upgrade');
    assert.throws(() => patch.patch(dir), /Unexpected ios\/RNSScreen\.mm/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('a screen under a full-screen modal reports its own orientation, and the modal owns the follow-up request', () => {
  const screen = patch.patchSource('ios/RNSScreen.mm', originalSource('ios/RNSScreen.mm'));
  const traits = patch.patchSource('ios/RNSScreenWindowTraits.mm', originalSource('ios/RNSScreenWindowTraits.mm'));
  // Only the orientation lookup skips a full-screen modal. Sheets and the
  // status bar and home indicator lookups keep the original modal search.
  assert.match(screen, /navigatorModalOwnsOrientation = trait == RNSWindowTraitOrientation &&\s*self\.presentedViewController\.modalPresentationStyle == UIModalPresentationFullScreen;/);
  assert.match(screen, /if \(\[self\.presentedViewController isKindOfClass:\[RNSScreen class\]\] && !navigatorModalOwnsOrientation\) \{\n\s+lastViewController = self\.presentedViewController;/);
  // The geometry request follows the topmost full-screen modal that stays.
  assert.match(traits, /while \(orientationOwner\.presentedViewController != nil &&\s*orientationOwner\.presentedViewController\.modalPresentationStyle == UIModalPresentationFullScreen &&\s*!orientationOwner\.presentedViewController\.isBeingDismissed\)/);
  assert.match(traits, /UIInterfaceOrientationMask orientationMask = \[orientationOwner supportedInterfaceOrientations\];/);
  assert.doesNotMatch(traits, /orientationMask = \[RCTKeyWindow\(\)\.rootViewController supportedInterfaceOrientations\]/);
});

test('installs and the iOS development client apply and fingerprint the patch', () => {
  const pkg = require('../package.json');
  assert.equal(pkg.dependencies['react-native-screens'], patch.version);
  assert.match(pkg.scripts.postinstall, /node scripts\/patch-rnscreens-fullscreen-modal-orientation-ios\.cjs/);
  const fingerprint = readFileSync(new URL('../scripts/dev-client-fingerprint.mjs', import.meta.url), 'utf8');
  assert.match(fingerprint, /'scripts\/patch-rnscreens-fullscreen-modal-orientation-ios\.cjs'/);
});
