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
  const root = mkdtempSync(join(tmpdir(), 'navigator-title-pan-'));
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

test('the native interior drag drives a retained navigation transition and restores UIKit zoom', () => {
  const source = readFileSync(new URL('../native/title-gesture/ios-interior-pan.inc', import.meta.url), 'utf8');
  assert.match(source, /top.preferredTransition == nil/);
  assert.match(source, /UIAccessibilityIsReduceMotionEnabled\(\)/);
  assert.match(source, /screen.gestureEnabled/);
  assert.match(source, /screen.isFullScreenSwipeEffectivelyEnabled/);
  assert.match(source, /leading < 24 \|\| leading > /);
  assert.match(source, /start\.y > self\.bounds\.size\.height \* 0\.42/);
  assert.match(source, /scrollViewHasHorizontalPart:scroll/);
  assert.match(source, /downFromArtwork = atTop/);
  const begin = source.indexOf('case UIGestureRecognizerStateBegan:');
  const changed = source.indexOf('case UIGestureRecognizerStateChanged:');
  const end = source.indexOf('case UIGestureRecognizerStateEnded:');
  assert.ok(begin >= 0 && begin < changed && changed < end);
  assert.match(source.slice(begin, changed), /preferredTransition = nil;[\s\S]*?\[self startScreenTransition\]/);
  assert.match(source.slice(changed, end), /navigatorTrackInteriorPan:pan size:size/);
  assert.match(source, /navigatorBoundedDrag:[\s\S]*?navigatorApplyDrag:[\s\S]*?updateScreenTransition:/);
  assert.match(source, /\(start\.x - size\.width \/ 2\) \* \(1 - scale\)/);
  assert.match(source, /\(start\.y - size\.height \/ 2\) \* \(1 - scale\)/);
  assert.match(source.slice(end), /initWithDampingRatio:1 initialVelocity:CGVectorMake\(speed, speed\)/);
  assert.match(source.slice(end), /pan.state == UIGestureRecognizerStateEnded\) \{\s*\[self navigatorTrackInteriorPan:pan size:size\]/);
  assert.match(source.slice(end), /position == UIViewAnimatingPositionEnd/);
  assert.match(source.slice(end), /finishScreenTransition:!didCommit/);
  assert.match(source, /preferredTransition = _navigatorOriginalTransition/);
  assert.match(source, /animateAlongsideTransition:nil completion:/);
  assert.doesNotMatch(source, /\.alpha\s*=/);
});

test('future device builds apply the patch, fingerprint both files, and check its compiled recognizer', () => {
  const pkg = require('../package.json');
  const lock = require('../package-lock.json');
  assert.equal(pkg.dependencies['react-native-screens'], patch.version);
  assert.equal(lock.packages[''].dependencies['react-native-screens'], patch.version);
  assert.equal(lock.packages['node_modules/react-native-screens'].version, patch.version);
  assert.match(pkg.scripts.postinstall, /node scripts\/patch-rnscreens-title-gesture-ios\.cjs/);
  const fingerprint = readFileSync(new URL('../scripts/dev-client-fingerprint.mjs', import.meta.url), 'utf8');
  assert.match(fingerprint, /scripts\/patch-rnscreens-title-gesture-ios\.cjs/);
  assert.match(fingerprint, /native\/title-gesture\/ios-interior-pan\.inc/);
  const workflow = readFileSync(new URL('../../.github/workflows/mobile-dev-device-builds.yml', import.meta.url), 'utf8');
  assert.match(workflow, /grep -Fq RNSNavigatorInteriorPan/);
  assert.match(workflow, /grep -Fq navigatorRegisterContentScrollView/);
});

test('zoom title screens register their main scroll view for UIKit content-swipe dismissal', () => {
  const source = readFileSync(new URL('../native/title-gesture/ios-interior-pan.inc', import.meta.url), 'utf8');
  const method = source.slice(source.indexOf('- (void)navigatorRegisterContentScrollView:'));
  assert.match(method, /@available\(iOS 26\.0, \*\)/);
  assert.match(method, /preferredTransition == nil/, 'only zoom screens');
  assert.match(method, /scrollViewHasHorizontalPart:scroll/, 'never a horizontal rail');
  assert.match(method, /continue; \/\/ Rails inside/, 'do not search inside the page content');
  assert.match(method, /\[controller setContentScrollView:best forEdge:NSDirectionalRectEdgeAll\]/);
  const hooks = patch.sourceEdits().map(([, after]) => after).filter(after => after.includes('navigatorRegisterContentScrollView:viewController'));
  assert.equal(hooks.length, 2, 'register on will show and did show');
  assert.ok(hooks.some(after => after.includes('withConfig:screenView.findHeaderConfig')));
  assert.ok(hooks.some(after => after.includes('navigatorRestoreDragView')));
});
