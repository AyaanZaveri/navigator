import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { createRequire } from 'node:module';
import { test } from 'node:test';

const require = createRequire(import.meta.url);
const patch = require('../scripts/patch-rnscreens-title-gesture-ios.cjs');

test('the pinned RNScreens patch is exact, reversible for verification, and idempotent', () => {
  const installed = readFileSync(join(dirname(require.resolve('react-native-screens/package.json')), 'ios/RNSScreenStack.mm'), 'utf8');
  const original = patch.hash(installed) === patch.patchedHash
    ? patch.sourceEdits().toReversed().reduce((source, [before, after]) => source.replace(after, before), installed)
    : installed;
  assert.equal(patch.hash(original), patch.originalHash);
  const root = mkdtempSync(join(tmpdir(), 'navigator-title-zoom-'));
  try {
    mkdirSync(join(root, 'ios'));
    writeFileSync(join(root, 'package.json'), JSON.stringify({ version: patch.version }));
    const nativePath = join(root, 'ios/RNSScreenStack.mm');
    writeFileSync(nativePath, original);
    patch.patch(root);
    const patched = readFileSync(nativePath, 'utf8');
    assert.equal(patch.hash(patched), patch.patchedHash);
    patch.patch(root);
    assert.equal(readFileSync(nativePath, 'utf8'), patched);
    writeFileSync(nativePath, original + '\n// an unknown dependency upgrade');
    assert.throws(() => patch.patch(root), /Unexpected RNSScreenStack/);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('the patch adds no Navigator recognizer or drag animation, so UIKit owns dismissal', () => {
  const source = readFileSync(new URL('../native/title-gesture/ios-zoom-scroll-view.inc', import.meta.url), 'utf8');
  const edits = patch.sourceEdits().map(([, after]) => after).join('\n');
  for (const text of [source, edits]) {
    assert.doesNotMatch(text, /GestureRecognizer alloc|addGestureRecognizer:interior|RNSNavigatorInteriorPan/);
    assert.doesNotMatch(text, /UIViewPropertyAnimator|\.transform =|cornerRadius|startScreenTransition|preferredTransition = /);
  }
});

test('future device builds apply the patch, fingerprint both files, and check the compiled registration', () => {
  const pkg = require('../package.json');
  const lock = require('../package-lock.json');
  assert.equal(pkg.dependencies['react-native-screens'], patch.version);
  assert.equal(lock.packages[''].dependencies['react-native-screens'], patch.version);
  assert.equal(lock.packages['node_modules/react-native-screens'].version, patch.version);
  assert.match(pkg.scripts.postinstall, /node scripts\/patch-rnscreens-title-gesture-ios\.cjs/);
  const fingerprint = readFileSync(new URL('../scripts/dev-client-fingerprint.mjs', import.meta.url), 'utf8');
  assert.match(fingerprint, /scripts\/patch-rnscreens-title-gesture-ios\.cjs/);
  assert.match(fingerprint, /native\/title-gesture\/ios-zoom-scroll-view\.inc/);
  const workflow = readFileSync(new URL('../../.github/workflows/mobile-dev-device-builds.yml', import.meta.url), 'utf8');
  assert.match(workflow, /grep -Fq navigatorRegisterContentScrollView/);
});

test('zoom title screens register their main scroll view for UIKit content-swipe dismissal', () => {
  const source = readFileSync(new URL('../native/title-gesture/ios-zoom-scroll-view.inc', import.meta.url), 'utf8');
  const method = source.slice(source.indexOf('- (void)navigatorRegisterContentScrollView:'));
  assert.match(method, /@available\(iOS 26\.0, \*\)/);
  assert.match(method, /preferredTransition == nil/, 'only zoom screens');
  assert.match(method, /scrollViewHasHorizontalPart:scroll/, 'never a horizontal rail');
  assert.match(method, /continue; \/\/ Rails inside/, 'do not search inside the page content');
  assert.match(method, /\[controller setContentScrollView:best forEdge:NSDirectionalRectEdgeAll\]/);
  const hooks = patch.sourceEdits().map(([, after]) => after).filter(after => after.includes('navigatorRegisterContentScrollView:viewController'));
  assert.equal(hooks.length, 2, 'register on will show and did show');
  assert.ok(hooks.some(after => after.includes('withConfig:screenView.findHeaderConfig')));
  assert.ok(hooks.some(after => after.includes('emitOnFinishTransitioningEvent')));
});
