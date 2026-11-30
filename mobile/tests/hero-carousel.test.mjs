import assert from 'node:assert/strict';
import { test } from 'node:test';
import { advanceCarouselProgress, artworkOpacity, blendCopyOffsets, blendWeights, carouselEaseOut, carouselFrameStep, carouselIndex, copyOpacity, dominantSlide, dragProgress, HERO_SWIPE_SETTLE_MS, magneticProgress, magneticRailPosition, railCopyOffsets, railDetentIndex, railProgress, railWeights, readyDragProgress, restingWeights, snapDirection, swipeDetentIndex, swipeSettleProgress, updateRailPressMask, visualDragProgress } from '../lib/hero-carousel.ts';

test('hero drag blends artwork and indicator weights in proportion to finger travel', () => {
  const from = restingWeights(0, 3);
  assert.deepEqual(blendWeights(from, 1, dragProgress(180, 360)), [0.5, 0.5, 0]);
  assert.deepEqual(blendWeights(from, 2, dragProgress(-180, 360)), [0.5, 0, 0.5]);
  assert.equal(dragProgress(400, 360), 1);
});

test('an interrupted fade keeps the visible mix when retargeting or reversing', () => {
  const from = blendWeights(restingWeights(0, 3), 1, 0.5);
  assert.deepEqual(blendWeights(from, 2, 0), [0.5, 0.5, 0]);
  assert.deepEqual(blendWeights(from, 2, 0.5), [0.25, 0.25, 0.5]);
  assert.deepEqual(blendWeights(from, 0, 0.5), [0.75, 0.25, 0]);
  assert.deepEqual(blendWeights(from, 2, 1), restingWeights(2, 3));
  assert.equal(dominantSlide(blendWeights(from, 2, 0.5)), 2);
});

test('content moves with the finger in either direction and settles at the center', () => {
  const from = restingWeights(0, 3);
  const forward = blendCopyOffsets(from, [0, 0, 0], 1, 0.5, 1);
  assert.equal(forward[0], -0.5);
  assert.equal(forward[1], 0.5);
  const backward = blendCopyOffsets(from, [0, 0, 0], 2, -0.5, -1);
  assert.equal(backward[0], 0.5);
  assert.equal(backward[2], -0.5);
  assert.equal(blendCopyOffsets(from, [0, 0, 0], 1, 1, 1)[1], 0);
});

test('interrupting or cancelling content motion preserves the visible slide positions', () => {
  const from = [0.5, 0.5, 0];
  const offsets = [-0.5, 0.5, 1];
  assert.deepEqual(blendCopyOffsets(from, offsets, 2, 0, 1), offsets);
  const cancel = blendCopyOffsets(from, offsets, 0, 0.5, -1);
  assert.equal(cancel[0], -0.25);
  assert.equal(cancel[1], 0.75);
  assert.equal(blendCopyOffsets(from, offsets, 0, 1, -1)[0], 0);
  const rail = railCopyOffsets(1.25, railWeights(1.25, 4));
  assert.equal(rail[1], -0.25);
  assert.equal(rail[2], 0.75);
});

test('composited artwork preserves the same color mix in fixed layer order', () => {
  assert.deepEqual([0, 1, 2].map(index => artworkOpacity(index, [0.25, 0.25, 0.5])), [1, 0.5, 0.5]);
  assert.deepEqual([0, 1, 2].map(index => artworkOpacity(index, [0, 0.5, 0.5])), [0, 1, 0.5]);
  assert.deepEqual([0, 1, 2].map(index => artworkOpacity(index, [0.75, 0.25, 0])), [1, 0.25, 0]);
});

test('release uses distance or velocity, and a short slow pull cancels', () => {
  assert.equal(snapDirection(0.15, 0, 360), 0);
  assert.equal(snapDirection(0.5, 0, 360), 1);
  assert.equal(snapDirection(0.1, 700, 360), 1);
  assert.equal(snapDirection(-0.1, -700, 360), -1);
  assert.equal(snapDirection(-0.5, 0, 360), -1);
});

test('large one-frame swipes leave visible travel for the settle animation', () => {
  assert.equal(visualDragProgress(180, 360), 0.5);
  for (const translation of [320, 360, 900, 100000]) {
    const progress = visualDragProgress(translation, 360);
    assert.ok(progress > 0.72 && progress < 0.9);
    assert.equal(visualDragProgress(-translation, 360), -progress);
    const from = blendWeights(restingWeights(0, 3), 1, progress);
    assert.ok(from[1] < 0.9);
    assert.equal(snapDirection(dragProgress(translation, 360), 0, 360), 1);
  }
});

test('the presentation clock ignores repeated and backwards timestamps and caps dropped-frame catch-up', () => {
  assert.deepEqual(carouselFrameStep(-1, 1000), { timestamp: 1000, delta: 0 });
  assert.deepEqual(carouselFrameStep(1000, 998), { timestamp: 1000, delta: 0 });
  assert.deepEqual(carouselFrameStep(1000, 1000), { timestamp: 1000, delta: 0 });
  assert.deepEqual(carouselFrameStep(1000, 1008), { timestamp: 1008, delta: 8 });
  assert.deepEqual(carouselFrameStep(1008, 1250), { timestamp: 1250, delta: 1000 / 60 });
  assert.equal(advanceCarouselProgress(0, 0.9, 0), 0);
  assert.ok(Math.abs(advanceCarouselProgress(0, 0.9, 16) - 0.144) < 1e-9);
  assert.equal(advanceCarouselProgress(0.1, 0.15, 16), 0.15);
  assert.ok(Math.abs(advanceCarouselProgress(0.4, -0.9, 16) - 0.256) < 1e-9);
});

test('the critically damped settle is finite, monotonic and preserves its duration at 60 and 120Hz', () => {
  for (const velocity of [0, 1, 2.5, 100]) {
    assert.equal(swipeSettleProgress(-2, velocity), 0);
    for (const frameInterval of [1000 / 60, 1000 / 120]) {
      let previous = 0;
      for (let elapsed = frameInterval; elapsed < HERO_SWIPE_SETTLE_MS; elapsed += frameInterval) {
        const progress = swipeSettleProgress(elapsed, velocity);
        assert.ok(progress > previous && progress < 1);
        assert.ok(progress - previous < 0.15);
        previous = progress;
      }
      assert.equal(swipeSettleProgress(HERO_SWIPE_SETTLE_MS, velocity), 1);
    }
  }
  assert.equal(carouselEaseOut(0), 0);
  assert.ok(carouselEaseOut(0.5) > 0.8);
  assert.equal(carouselEaseOut(1), 1);
});

test('the magnetic midpoint accelerates the blend without jumping or changing the endpoints', () => {
  assert.equal(magneticProgress(0), 0);
  assert.equal(magneticProgress(0.9), 0.9);
  assert.ok(magneticProgress(0.4) < 0.4);
  assert.ok(magneticProgress(0.6) > 0.6);
  assert.ok(Math.abs(magneticProgress(0.5) - 0.5) < 1e-9);
  for (let step = 1; step <= 100; step++) {
    const progress = step / 100;
    assert.ok(magneticProgress(progress) > magneticProgress((step - 1) / 100));
    assert.equal(magneticProgress(-progress), -magneticProgress(progress));
  }
  assert.equal(magneticRailPosition(-1), -1);
  assert.equal(magneticRailPosition(2), 2);
  assert.ok(magneticRailPosition(2.6) > 2.6);
  assert.ok(magneticRailPosition(2.4) < 2.4);
  assert.equal(Math.round(magneticRailPosition(2.51)), 3);
});

test('the swipe detent ticks at halfway and has a small return margin', () => {
  const detent = (progress, previous) => swipeDetentIndex(progress, 1, 0, 2, previous);
  assert.equal(detent(0.49, 1), 1);
  assert.equal(detent(0.5, 1), 2);
  assert.equal(detent(0.49, 2), 2);
  assert.equal(detent(0.45, 2), 1);
  assert.equal(detent(-0.51, 1), 0);
  assert.equal(detent(-0.48, 0), 0);
  assert.equal(detent(-0.45, 0), 1);
});

test('the wordmark stays opaque at rest but overlaps less during a transition', () => {
  assert.equal(copyOpacity(0), 0);
  assert.equal(copyOpacity(1), 1);
  assert.ok(copyOpacity(0.5) < 0.5 && copyOpacity(0.5) > 0.35);
});

test('the artwork swipe wraps, while a direct transition skips intermediate titles', () => {
  assert.equal(carouselIndex(-1, 6), 5);
  assert.equal(carouselIndex(6, 6), 0);
  assert.deepEqual(blendWeights(restingWeights(0, 6), 4, 0.5), [0.5, 0, 0, 0, 0.5, 0]);
});

test('a swipe keeps the current artwork visible until the next composition is ready', () => {
  assert.equal(readyDragProgress(0.5, 5, 1, [0, 5]), 0);
  assert.equal(readyDragProgress(-0.5, 5, 1, [0, 5]), -0.5);
  assert.equal(readyDragProgress(0.5, 5, 1, [0, 1, 5]), 0.5);
});

test('rail scrubbing follows the physical dots in both directions and stops at the ends', () => {
  assert.equal(railProgress(-15, 6, 24, 6, false), 0);
  assert.equal(railProgress(18, 6, 24, 6, false), 0);
  assert.equal(railProgress(30, 6, 24, 6, false), 0.5);
  assert.equal(railProgress(42, 6, 24, 6, false), 1);
  assert.equal(railProgress(200, 6, 24, 6, false), 5);
  assert.equal(railProgress(42, 6, 24, 6, true), 4);
  assert.equal(railProgress(-15, 6, 24, 6, true), 5);
  assert.equal(railProgress(200, 6, 24, 6, true), 0);
});

test('the rail remains pressed when either scrub recognizer wins and returns to rest on finalize', () => {
  for (const [winner, loser] of [[1, 2], [2, 1]]) {
    let mask = updateRailPressMask(0, 1, true);
    mask = updateRailPressMask(mask, 2, true);
    assert.equal(mask, 3);
    mask = updateRailPressMask(mask, loser, false);
    assert.equal(mask, winner);
    mask = updateRailPressMask(mask, winner, false);
    assert.equal(mask, 0);
    assert.equal(updateRailPressMask(mask, loser, false), 0);
  }
});

test('a fast scrub immediately replaces the previous pair with the two neighboring slides', () => {
  const ready = [0, 1, 2, 3, 4, 5];
  const samples = [0.5, 4.25, 1.5, 5].map(position => railWeights(position, 6, ready));
  assert.deepEqual(samples, [
    [0.5, 0.5, 0, 0, 0, 0],
    [0, 0, 0, 0, 0.75, 0.25],
    [0, 0.5, 0.5, 0, 0, 0],
    [0, 0, 0, 0, 0, 1],
  ]);
});

test('cold artwork keeps a loaded slide visible while the dots still follow the finger', () => {
  assert.deepEqual(railWeights(1.5, 4), [0, 0.5, 0.5, 0]);
  assert.deepEqual(railWeights(1.5, 4, [0, 3]), [0.5, 0, 0, 0.5]);
  assert.deepEqual(railWeights(1.5, 4, [0]), [1, 0, 0, 0]);
  assert.deepEqual(railWeights(1.5, 4, [3]), [0, 0, 0, 1]);
  assert.deepEqual(railWeights(1.5, 4, [], 2), [0, 0, 1, 0]);
});

test('rail haptics wait for dot centers in either direction', () => {
  let index = 0;
  const ticks = [];
  for (const position of [0.5, 0.99, 1, 1.02, 0.98, 1, 1.5, 2, 1.5, 1.01, 1, 0.5, 0]) {
    const next = railDetentIndex(position, index);
    if (next !== index) ticks.push(next);
    index = next;
  }
  assert.deepEqual(ticks, [1, 2, 1, 0]);
  assert.equal(railDetentIndex(3.2, 0), 3);
  assert.equal(railDetentIndex(0.8, 4), 1);
});

test('a committed swipe distance wins over a brief opposite release velocity', () => {
  assert.equal(snapDirection(0.6, -1800, 260), 1);
  assert.equal(snapDirection(-0.6, 1800, 260), -1);
  assert.equal(snapDirection(0.1, 800, 260), 1);
});

test('a wrapped title still visible on the outgoing side fades before reentering from the correct side', async () => {
  const { blendCopyWeights } = await import('../lib/hero-carousel.ts');
  for (const side of [1, -1]) {
    const from = [0.1, 0.9, 0];
    const offsets = [-0.6 * side, 0.2 * side, 0];
    const target = 0;
    assert.equal(blendCopyWeights(from, offsets, target, 0, side)[target], from[target]);
    assert.equal(blendCopyOffsets(from, offsets, target, 0, side)[target], offsets[target]);
    let previous = offsets[target] * side;
    for (let step = 1; step <= 100; step++) {
      const fraction = step / 100;
      const weight = blendCopyWeights(from, offsets, target, fraction, side)[target];
      const position = blendCopyOffsets(from, offsets, target, fraction, side)[target] * side;
      if (position > previous) assert.ok(weight < 1e-8, 'Only a fully hidden title can relocate to the incoming side');
      previous = position;
    }
    assert.equal(blendCopyWeights(from, offsets, target, 1, side)[target], 1);
    assert.equal(blendCopyOffsets(from, offsets, target, 1, side)[target], 0);
  }
});
