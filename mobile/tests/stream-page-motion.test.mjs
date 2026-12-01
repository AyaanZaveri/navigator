import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { streamDismissZone, streamDismissIntent, streamDragShouldDismiss, streamDragMotion, streamDragExit } from '../lib/stream-dismiss-motion.ts';
import { streamPageMotion, streamPageDuration } from '../lib/stream-page-motion.ts';

test('page motion has uniform scale, a full-size resting frame and platform depths', () => {
  for (const android of [false, true]) {
    assert.deepEqual(streamPageMotion(1, android, false), { scale: 1, opacity: 1, radius: 0 });
    assert.deepEqual(streamPageMotion(0, android, false), { scale: android ? .9 : .94, opacity: 0, radius: 24 });
    let previous = streamPageMotion(0, android, false);
    for (let i = 1; i <= 20; i++) {
      const next = streamPageMotion(i / 20, android, false);
      assert.ok(next.scale >= previous.scale && next.opacity >= previous.opacity && next.radius <= previous.radius);
      previous = next;
    }
    assert.deepEqual(streamPageMotion(-1, android, false), streamPageMotion(0, android, false));
    assert.deepEqual(streamPageMotion(2, android, false), streamPageMotion(1, android, false));
    assert.equal(streamPageMotion(.5, android, true).scale, 1);
  }
  assert.equal(streamPageDuration(true, true), 280);
  assert.equal(streamPageDuration(true, false), 280);
  assert.equal(streamPageDuration(false, true), 200);
});

test('a retained full-screen selector animates before it dismisses and does not animate the player handoff', () => {
  const read = path => readFileSync(new URL('../' + path, import.meta.url), 'utf8');
  const selector = read('components/details/stream-selector.tsx');
  const transition = read('components/details/stream-page-transition.tsx');
  const detail = read('components/details/media-detail-screen.tsx');
  const close = selector.slice(selector.indexOf('const close = useCallback'), selector.indexOf('useEffect(() => {', selector.indexOf('const close = useCallback')));
  assert.match(close, /if \(pendingPlayback.current\) dismissed\(\);\s*else \{[\s\S]*?setScreenClosing\(true\)/);
  assert.match(selector, /<StreamPageTransition animateEntrance=\{animateEntrance\} closing=\{screenClosing\} onDismissed=\{dismissed\} onRequestClose=\{close\} geometry=\{dismissGeometry\}>\s*<StreamResultsScreen/);
  assert.match(transition, /if \(finished && closing\) scheduleOnRN\(finish\)/);
  assert.match(transition, /return \(\) => \{ cancelAnimation\(progress\); cancelAnimation\(dragX\); cancelAnimation\(dragY\); \}/);
  assert.match(transition, /transform: \[\{ scale: motion.scale \}\]/);
  assert.match(transition, /if \(reducedMotion\)[\s\S]*?if \(closing\) finish\(\)/);
  assert.match(transition, /if \(!ios\) return \{ opacity: motion.opacity/);
  assert.match(transition, /translateY: dragY.get\(\) \+ \(1 - p\) \* height \* 1.05/);
  assert.match(transition, /manualActivation\(true\)/);
  assert.match(transition, /streamDragShouldDismiss[\s\S]*?scheduleOnRN\(onRequestClose\)/);
  assert.match(transition, /if \(dragging.get\(\) && !committed.get\(\)\)[\s\S]*?withSpring\(0, \{ \.\.\.settle, velocity:/);
  const results = read('components/details/stream-results-screen.tsx');
  assert.match(results, /Gesture.Native\(\).requireExternalGestureToFail\(dismissPan\)/);
  assert.match(results, /dragFilterPane.set\(filterPane\)/);
  assert.match(detail, /animateEntrance=\{secondaryReady\}/);
  assert.match(detail, /pointerEvents=\{streamScreenVisible \|\| playback \? 'none' : 'auto'\}/);
});

test('wide iPad and phone drag zones allow interior edge starts but preserve list scrolls', () => {
  const ipad = (x, y, scroll = 0) => streamDismissZone(x, y, 1366, 1024, 24, 490, scroll);
  const phone = (x, y, scroll = 0) => streamDismissZone(x, y, 390, 844, 54, 0, scroll);
  assert.equal(streamDismissIntent(ipad(80, 450), 120, 70), 'activate');
  assert.equal(streamDismissIntent(ipad(320, 450), 25, 35), 'activate');
  assert.equal(streamDismissIntent(ipad(1300, 500), -25, 2), 'activate');
  assert.equal(streamDismissIntent(ipad(750, 140), 3, 22), 'activate');
  assert.equal(streamDismissIntent(ipad(750, 140, 350), 3, 22), 'fail');
  assert.equal(streamDismissIntent(ipad(750, 450), 10, 70), 'fail');
  assert.equal(streamDismissIntent(ipad(1300, 500), 0, -25), 'fail');
  assert.equal(streamDismissIntent(phone(36, 420), 23, 2), 'activate');
  assert.equal(streamDismissIntent(phone(354, 420), -23, 2), 'activate');
  assert.equal(streamDismissIntent(phone(195, 145), 0, 25), 'activate');
  assert.equal(streamDismissIntent(phone(195, 145), 0, -25), 'fail');
  assert.equal(streamDismissIntent(phone(36, 420), 5, 0), 'wait');
  assert.equal(streamDismissIntent(phone(195, 420), 100, 100), 'fail');
});

test('drag cancel and commit use actual distance and direction; exit clears the viewport', () => {
  const w = 1366, h = 1024;
  assert.deepEqual(streamDragMotion(0, 0, w, h, false), { scale: 1, radius: 0 });
  assert.ok(streamDragMotion(160, 200, w, h, false).scale < 1);
  assert.equal(streamDragMotion(160, 200, w, h, true).scale, 1);
  assert.equal(streamDragShouldDismiss(30, 40, 0, 0, w, h), false);
  assert.equal(streamDragShouldDismiss(30, 40, -1800, -1800, w, h), false);
  assert.equal(streamDragShouldDismiss(60, 70, 1400, 1600, w, h), true);
  assert.equal(streamDragShouldDismiss(200, 100, 0, 0, w, h), true);
  for (const [x, y] of [[200, 10], [-200, -30], [20, 200], [-170, 120]]) {
    const exit = streamDragExit(x, y, w, h);
    assert.ok(Math.abs(exit.x) > w || Math.abs(exit.y) > h, 'exit clears one axis');
    assert.ok(exit.x * x + exit.y * y > 0, 'continues the drag direction');
  }
});
