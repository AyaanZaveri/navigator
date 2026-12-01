import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { createDeferredScreenFocus, SOURCE_BLUR_GRACE_MS } from '../lib/deferred-screen-focus.ts';

function harness(grace = SOURCE_BLUR_GRACE_MS) {
  const scheduled = [];
  const changes = [];
  const controller = createDeferredScreenFocus((callback, delay) => {
    const task = { callback, delay, cancelled: false };
    scheduled.push(task);
    return () => { task.cancelled = true; };
  }, focused => changes.push(focused), grace);
  return { controller, scheduled, changes };
}

test('source blur waits until the opening animation has had time to complete', () => {
  const { controller, scheduled, changes } = harness();
  controller.blur();
  assert.deepEqual(changes, []);
  assert.ok(scheduled[0].delay >= 280);
  scheduled[0].callback();
  assert.deepEqual(changes, [false]);
});

test('quick Back restores focus immediately and cancels stale cleanup', () => {
  const { controller, scheduled, changes } = harness();
  controller.blur();
  controller.focus();
  assert.equal(scheduled[0].cancelled, true);
  scheduled[0].callback(); // callback could already have reached the JS queue
  assert.deepEqual(changes, [true]);
  controller.blur();
  controller.dispose();
  assert.equal(scheduled[1].cancelled, true);
  scheduled[1].callback();
  assert.deepEqual(changes, [true]);
});

test('web focus loss does not need native transition retention', () => {
  const { controller, scheduled, changes } = harness(0);
  controller.blur();
  assert.deepEqual(changes, [false]);
  assert.equal(scheduled.length, 0);
});

test('Home uses delayed visual focus and immediate status bar ownership; Search isolates prefetch', () => {
  const read = name => readFileSync(new URL(`../${name}`, import.meta.url), 'utf8');
  const home = read('app/(tabs)/index.tsx');
  const hero = read('components/home/home-hero.tsx');
  const search = read('app/(tabs)/search.tsx');
  assert.match(home, /function FocusedHomeStatusBar[\s\S]*?useIsFocused\(\)/);
  assert.match(home, /export default function HomeScreen[\s\S]*?const focused = useDeferredScreenFocus\(\)/);
  assert.match(home, /<HomeHero focused=\{focused\}/);
  assert.doesNotMatch(hero, /useIsFocused\(/);
  assert.match(search, /function FocusedSearchPrefetch[\s\S]*?useIsFocused\(\)/);
  assert.doesNotMatch(search.split('export default function SearchScreen')[1], /useIsFocused\(/);
  assert.match(search, /<FocusedSearchPrefetch items=/);
});
