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

test('without an extractor the scrub still reports targets', async () => {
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
  assert.equal(await previews.frames(), 0);
  previews.dispose();
});

function fakeNative({ stills = [], misses = false } = {}) {
  const calls = { frame: [], nearest: [], release: 0, playback: [], closed: 0 };
  const cache = [...stills];
  const find = (time, within) => {
    let best = null;
    let bestDistance = Infinity;
    for (const still of cache) {
      const distance = time >= still.start && time < still.end ? 0 : Math.min(Math.abs(still.start - time), Math.abs(still.end - time));
      if (distance <= within && distance < bestDistance) { best = still; bestDistance = distance; }
    }
    return best;
  };
  return {
    calls,
    add(still) { cache.push(still); },
    source: {
      async frame(time) {
        calls.frame.push(time);
        if (misses) return null;
        const start = Math.floor(time / 5) * 5;
        const still = { image: frame, start, end: start + 5 };
        cache.push(still);
        return still;
      },
      async nearest(time, within) { calls.nearest.push(time); return find(time, within); },
      release() { calls.release += 1; },
      playback(...values) { calls.playback.push(values); },
      async count() { return cache.length; },
      close() { calls.closed += 1; },
    },
  };
}

test('the native reader answers with the keyframe that holds the target', async () => {
  const native = fakeNative();
  const displays = [];
  const previews = createScrubPreview({
    duration: 330,
    source: { uri: 'https://origin.example/title.mkv' },
    openNative: async () => native.source,
    onDisplay: (preview, exact, target) => displays.push({ time: preview?.time ?? null, exact, target }),
  });
  await flush();
  assert.equal(previews.path(), 'native');
  previews.move(202);
  await flush();
  assert.deepEqual(native.calls.frame, [202]);
  assert.deepEqual(displays.at(-1), { time: 200, exact: true, target: 202 });
  previews.release();
  assert.equal(native.calls.release, 1);
  // Another touch inside the same keyframe answers from the cache.
  previews.move(204);
  await flush();
  assert.deepEqual(displays.at(-1), { time: 200, exact: true, target: 204 });
  previews.playback(30, 12, false);
  assert.deepEqual(native.calls.playback, [[30, 12, false]]);
  assert.equal(await previews.frames(), 2);
  previews.dispose();
  assert.equal(native.calls.closed, 1);
});

test('a nearby still shows at once while the exact keyframe loads', async () => {
  const native = fakeNative({ stills: [{ image: frame, start: 180, end: 185 }, { image: frame, start: 100, end: 105 }] });
  let finish;
  native.source.frame = time => new Promise(resolve => { finish = () => resolve({ image: frame, start: Math.floor(time / 5) * 5, end: Math.floor(time / 5) * 5 + 5 }); });
  const displays = [];
  const previews = createScrubPreview({
    duration: 330,
    source: { uri: 'https://origin.example/title.mkv' },
    openNative: async () => native.source,
    onDisplay: (preview, exact) => displays.push({ time: preview?.time ?? null, exact }),
  });
  await flush();
  previews.move(197);
  await flush();
  // 185 is 12 seconds away, inside the 20-second limit; 100 is not.
  assert.deepEqual(displays, [{ time: 180, exact: false }]);
  finish();
  await flush();
  assert.deepEqual(displays.at(-1), { time: 195, exact: true });
  previews.dispose();
});

test('a scrub before the native reader opens waits for it', async () => {
  const native = fakeNative();
  let opened;
  const displays = [];
  const previews = createScrubPreview({
    duration: 330,
    source: { uri: 'https://origin.example/title.mkv' },
    openNative: () => new Promise(resolve => { opened = () => resolve(native.source); }),
    onDisplay: (preview, exact) => displays.push({ time: preview?.time ?? null, exact }),
  });
  previews.move(61);
  await flush();
  assert.equal(previews.path(), 'opening');
  assert.deepEqual(native.calls.frame, []);
  opened();
  await flush();
  await flush();
  assert.deepEqual(native.calls.frame, [61]);
  assert.deepEqual(displays.at(-1), { time: 60, exact: true });
  previews.dispose();
});

test('the player extractor answers when the native reader cannot', async () => {
  const asked = [];
  const extract = async time => { asked.push(time); return frame; };
  const unavailable = createScrubPreview({
    duration: 330,
    source: { uri: 'https://origin.example/title.mkv' },
    openNative: async () => null,
    extract,
    onDisplay: () => {},
  });
  await flush();
  assert.equal(unavailable.path(), 'fallback');
  unavailable.move(40);
  await flush();
  assert.deepEqual(asked, [40]);
  unavailable.dispose();

  // A device that opens the title but cannot decode it falls back too.
  const native = fakeNative({ misses: true });
  const failing = createScrubPreview({
    duration: 330,
    source: { uri: 'https://origin.example/title.mkv' },
    openNative: async () => native.source,
    extract,
    onDisplay: () => {},
  });
  await flush();
  for (const time of [10, 20]) {
    failing.release();
    failing.move(time);
    await flush();
    await flush();
  }
  assert.equal(failing.path(), 'fallback');
  assert.equal(native.calls.closed, 1);
  assert.deepEqual(asked.slice(1), [20]);
  failing.dispose();
});

function slowNative() {
  const native = fakeNative();
  const pending = [];
  native.source.frame = time => {
    native.calls.frame.push(time);
    return new Promise(resolve => pending.push(() => {
      const start = Math.floor(time / 5) * 5;
      resolve({ image: frame, start, end: start + 5 });
    }));
  };
  return { ...native, finish: () => pending.shift()() };
}

test('a moving finger shows each finished read and keeps one read running', async () => {
  const native = slowNative();
  let clock = 1000;
  const displays = [];
  const previews = createScrubPreview({
    duration: 3000,
    source: { uri: 'https://origin.example/title.mkv' },
    openNative: async () => native.source,
    onDisplay: (preview, exact, target) => displays.push({ time: preview?.time ?? null, exact, target }),
    now: () => clock,
  });
  await flush();
  previews.move(100);
  for (const time of [400, 700, 1000]) {
    clock += 70;
    previews.move(time);
  }
  await flush();
  // Newer targets do not cancel the running read.
  assert.deepEqual(native.calls.frame, [100]);
  native.finish();
  await flush();
  // The finished picture shows although the finger is 900 seconds past it,
  // and the finger's newest position is read next.
  assert.deepEqual(displays.at(-1), { time: 100, exact: false, target: 1000 });
  assert.deepEqual(native.calls.frame, [100, 1000]);
  native.finish();
  await flush();
  assert.deepEqual(displays.at(-1), { time: 1000, exact: true, target: 1000 });
  previews.dispose();
});

test('a finger that rests away from the running read gets its own read', async () => {
  const native = slowNative();
  let clock = 1000;
  const previews = createScrubPreview({
    duration: 3000,
    source: { uri: 'https://origin.example/title.mkv' },
    openNative: async () => native.source,
    onDisplay: () => {},
    now: () => clock,
  });
  await flush();
  previews.move(100);
  clock += 70;
  previews.move(900);
  await flush();
  assert.deepEqual(native.calls.frame, [100]);
  await new Promise(resolve => setTimeout(resolve, 160));
  assert.deepEqual(native.calls.frame, [100, 900]);
  previews.dispose();
});
