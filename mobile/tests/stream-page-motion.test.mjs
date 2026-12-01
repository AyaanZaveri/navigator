import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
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
  assert.match(selector, /<StreamPageTransition animateEntrance=\{animateEntrance\} closing=\{screenClosing\} onDismissed=\{dismissed\} materialReady=\{materialReady\}>\s*<StreamResultsScreen/);
  assert.match(transition, /if \(finished && closing\) scheduleOnRN\(finish\)/);
  assert.match(transition, /return \(\) => cancelAnimation\(progress\)/);
  assert.match(transition, /transform: \[\{ scale: motion.scale \}\]/);
  assert.match(transition, /if \(reducedMotion\)[\s\S]*?if \(closing\) finish\(\)/);
  assert.match(detail, /animateEntrance=\{secondaryReady\}/);
  assert.match(detail, /pointerEvents=\{streamScreenVisible \|\| playback \? 'none' : 'auto'\}/);
});
