import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createScrubPreview } from '../lib/scrub-preview.ts';

const frame = { width: 320, height: 180 };
const flush = () => new Promise(resolve => setImmediate(resolve));

test('a resting finger gets the exact picture for its target', async () => {
  const displays = [];
  const asked = [];
  const previews = createScrubPreview({
    duration: 330,
    extract: async time => { asked.push(time); return frame; },
    onDisplay: (preview, exact, target) => displays.push({ time: preview?.time ?? null, exact, target }),
  });
  previews.move(200);
  await flush();
  assert.deepEqual(asked, [200]);
  assert.deepEqual(displays, [{ time: 200, exact: true, target: 200 }]);
  previews.release();
  assert.deepEqual(displays.at(-1), { time: null, exact: false, target: null });
  // The next touch at the same position answers from the cache at once.
  previews.move(200);
  assert.deepEqual(displays.at(-1), { time: 200, exact: true, target: 200 });
  assert.deepEqual(asked, [200]);
  previews.dispose();
});

test('targets inside one coalescing interval reach the previews once', async () => {
  let clock = 1000;
  const targets = [];
  const previews = createScrubPreview({
    duration: 330,
    extract: async () => frame,
    onDisplay: () => {},
    onTarget: time => targets.push(time),
    now: () => clock,
  });
  previews.move(10);
  clock += 20;
  previews.move(11);
  clock += 20;
  previews.move(12);
  assert.deepEqual(targets, [10]);
  await new Promise(resolve => setTimeout(resolve, 80));
  assert.deepEqual(targets, [10, 12]);
  previews.dispose();
});

test('without an extractor the scrub still reports targets', () => {
  const targets = [];
  const displays = [];
  const previews = createScrubPreview({
    duration: 330,
    onDisplay: () => displays.push(true),
    onTarget: time => targets.push(time),
  });
  previews.move(42);
  assert.deepEqual(targets, [42]);
  assert.equal(displays.length, 0);
  assert.equal(previews.frames(), 0);
  previews.dispose();
});
