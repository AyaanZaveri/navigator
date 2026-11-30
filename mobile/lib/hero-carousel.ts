/** Pure, worklet-safe carousel math. Positive progress advances the gallery. */
export function carouselIndex(index: number, count: number): number {
  'worklet';
  return count > 0 ? ((index % count) + count) % count : 0;
}

export function dragProgress(translation: number, distance: number): number {
  'worklet';
  return Math.max(-1, Math.min(1, translation / Math.max(1, distance)));
}

/** Direct response for most of the drag, with resistance near the destination.
 * Even a huge one-frame flick leaves a visible amount of motion for release. */
export function visualDragProgress(translation: number, distance: number): number {
  'worklet';
  const raw = translation / Math.max(1, distance);
  const magnitude = Math.abs(raw);
  if (magnitude <= 0.72) return raw;
  const excess = magnitude - 0.72;
  return Math.sign(raw) * (0.72 + excess / (1 + excess / 0.18));
}

/** Gesture events can flush Reanimated frames using timestamps that are newer
 * than the next Choreographer frame. Ignore backwards/duplicate clocks and
 * never catch up an entire delayed animation in a single presented step. */
export function carouselFrameStep(previous: number, timestamp: number): { timestamp: number; delta: number } {
  'worklet';
  if (previous < 0) return { timestamp, delta: 0 };
  if (timestamp <= previous) return { timestamp: previous, delta: 0 };
  return { timestamp, delta: Math.min(timestamp - previous, 1000 / 60) };
}

/** A frame-safe presentation rate; ordinary drags remain finger-linked, while
 * a burst of gesture updates cannot move a whole title before the next frame. */
export function advanceCarouselProgress(current: number, target: number, delta: number): number {
  'worklet';
  const maxStep = Math.max(0, delta) / 1000 * 9;
  const remaining = target - current;
  return Math.abs(remaining) <= maxStep ? target : current + Math.sign(remaining) * maxStep;
}

export const HERO_SWIPE_SETTLE_MS = 330;

/** Critically damped, velocity-aware response on the carousel's own clock.
 * Normalize the near-rest endpoint to 1 so there is no overshoot clamp snap. */
export function swipeSettleProgress(elapsed: number, velocity: number): number {
  'worklet';
  if (elapsed <= 0) return 0;
  if (elapsed >= HERO_SWIPE_SETTLE_MS) return 1;
  const initialVelocity = Math.min(2.5, Math.max(0, velocity));
  const omega = 22;
  const t = elapsed / 1000;
  const end = HERO_SWIPE_SETTLE_MS / 1000;
  const position = 1 - (1 + (omega - initialVelocity) * t) * Math.exp(-omega * t);
  const finalPosition = 1 - (1 + (omega - initialVelocity) * end) * Math.exp(-omega * end);
  return Math.max(0, Math.min(1, position / finalPosition));
}

/** The existing cubic-bezier(0.23, 1, 0.32, 1), evaluated on the same safe clock. */
export function carouselEaseOut(fraction: number): number {
  'worklet';
  if (fraction <= 0) return 0;
  if (fraction >= 1) return 1;
  let low = 0;
  let high = 1;
  for (let index = 0; index < 14; index++) {
    const t = (low + high) / 2;
    const inverse = 1 - t;
    const x = 3 * inverse * inverse * t * 0.23 + 3 * inverse * t * t * 0.32 + t * t * t;
    if (x < fraction) low = t;
    else high = t;
  }
  const t = (low + high) / 2;
  return 1 - Math.pow(1 - t, 3);
}

/** A continuous magnetic notch around the midpoint. It accelerates through
 * the selection boundary, then eases toward the chosen slide without a jump. */
export function magneticProgress(progress: number): number {
  'worklet';
  const magnitude = Math.abs(progress);
  if (magnitude <= 0.2 || magnitude >= 0.8) return progress;
  const position = (magnitude - 0.2) / 0.6;
  const envelope = Math.sin(Math.PI * position);
  const bias = -0.07 * Math.sin(2 * Math.PI * position) * envelope * envelope;
  return Math.sign(progress) * (magnitude + bias);
}

export function magneticRailPosition(position: number): number {
  'worklet';
  if (position < 0) return position;
  const index = Math.floor(position);
  return index + magneticProgress(position - index);
}

/** A tiny return margin prevents repeated ticks from finger jitter at 50%. */
export function swipeDetentIndex(progress: number, anchor: number, backward: number, forward: number, previous: number): number {
  'worklet';
  const target = progress < 0 ? backward : forward;
  const threshold = previous === target ? 0.46 : 0.5;
  return Math.abs(progress) >= threshold ? target : anchor;
}

export function readyDragProgress(progress: number, backward: number, forward: number, ready: readonly number[]): number {
  'worklet';
  return ready.includes(progress < 0 ? backward : forward) ? progress : 0;
}

export function snapDirection(progress: number, velocity: number, distance: number): -1 | 0 | 1 {
  'worklet';
  // A completed distance takes priority over a noisy final velocity sample.
  // Fast repeated flicks must not jump to the opposite title at release.
  if (progress >= 0.33) return 1;
  if (progress <= -0.33) return -1;
  const projection = progress + velocity / Math.max(1, distance) * 0.15;
  if (projection >= 0.33) return 1;
  if (projection <= -0.33) return -1;
  return 0;
}

export function restingWeights(index: number, count: number): number[] {
  'worklet';
  return Array.from({ length: count }, (_, i) => Number(i === index));
}

export function blendWeights(from: readonly number[], target: number, progress: number): number[] {
  'worklet';
  const fraction = Math.min(1, Math.abs(progress));
  return from.map((weight, index) => weight * (1 - fraction) + (index === target ? fraction : 0));
}

// When a quick sequence wraps around, the target wordmark may still be
// visible on the outgoing side. Hide that residual copy before reusing the
// same view on the incoming side. Artwork and dot blends do not need this.
const COPY_REENTRY_FRACTION = 0.2;

export function copyNeedsReentry(from: readonly number[], offsets: readonly number[], target: number, side: number): boolean {
  'worklet';
  return (from[target] ?? 0) > 0 && (offsets[target] ?? 0) * side < 0;
}

export function blendCopyWeights(from: readonly number[], offsets: readonly number[], target: number, progress: number, side: number): number[] {
  'worklet';
  const fraction = Math.min(1, Math.abs(progress));
  const reentry = copyNeedsReentry(from, offsets, target, side);
  if (!reentry) return blendWeights(from, target, fraction);
  return from.map((weight, index) => {
    if (index !== target) return weight * (1 - fraction);
    return fraction < COPY_REENTRY_FRACTION
      ? weight * (1 - fraction / COPY_REENTRY_FRACTION)
      : (fraction - COPY_REENTRY_FRACTION) / (1 - COPY_REENTRY_FRACTION);
  });
}

/** Normalized slide positions. Preserve the actual visible positions when a
 * drag interrupts a settle, and move the incoming title from its own side. */
export function blendCopyOffsets(from: readonly number[], offsets: readonly number[], target: number, progress: number, side: number): number[] {
  'worklet';
  const fraction = Math.min(1, Math.abs(progress));
  const reentry = copyNeedsReentry(from, offsets, target, side);
  return from.map((weight, index) => {
    const incoming = index === target;
    const start = weight > 0 ? (offsets[index] ?? 0) : incoming ? side : -side;
    if (incoming && reentry) {
      if (fraction === 1) return 0;
      return fraction < COPY_REENTRY_FRACTION
        ? start + (-side - start) * (fraction / COPY_REENTRY_FRACTION)
        : side * (1 - (fraction - COPY_REENTRY_FRACTION) / (1 - COPY_REENTRY_FRACTION));
    }
    const end = incoming ? 0 : -side;
    return start + (end - start) * fraction;
  });
}

/** Lower the overlap of two moving wordmarks without introducing a live blur. */
export function copyOpacity(weight: number): number {
  'worklet';
  return Math.pow(Math.max(0, Math.min(1, weight)), 1.35);
}

export function railCopyOffsets(position: number, weights: readonly number[]): number[] {
  'worklet';
  return weights.map((weight, index) => Math.sign(index - position) * (1 - weight));
}

export function dominantSlide(weights: readonly number[]): number {
  'worklet';
  return weights.indexOf(Math.max(...weights));
}

/** Source-over compositing in slide order, with an opaque layer at the bottom
 * of the visible stack. This preserves the mix through an interrupted fade. */
export function artworkOpacity(index: number, weights: readonly number[]): number {
  'worklet';
  const weight = weights[index] ?? 0;
  if (!weight) return 0;
  let coveredWeight = weight;
  for (let i = 0; i < index; i++) coveredWeight += weights[i];
  return weight / coveredWeight;
}

export function railProgress(x: number, padding: number, step: number, count: number, rtl: boolean): number {
  'worklet';
  const last = Math.max(0, count - 1);
  const position = Math.max(0, Math.min(last, (x - padding) / step - 0.5));
  return rtl ? last - position : position;
}

/** Tick only when the finger reaches another dot center, not the midpoint. */
export function railDetentIndex(position: number, previous: number): number {
  'worklet';
  return position >= previous ? Math.floor(position) : Math.ceil(position);
}

/** Both rail recognizers begin on touch-down; the losing recognizer must not
 * release the visual press while the winning recognizer still tracks a touch. */
export function updateRailPressMask(mask: number, recognizer: 1 | 2, pressed: boolean): number {
  'worklet';
  return pressed ? mask | recognizer : mask & ~recognizer;
}

/** A rail preview only blends the ready slides bracketing the finger. */
export function railWeights(position: number, count: number, ready?: readonly number[], fallback = 0): number[] {
  'worklet';
  let before = Math.floor(position);
  let after = Math.ceil(position);
  if (ready) {
    while (before >= 0 && !ready.includes(before)) before--;
    while (after < count && !ready.includes(after)) after++;
  }
  if (before < 0 && after >= count) return restingWeights(fallback, count);
  if (before < 0) return restingWeights(after, count);
  if (after >= count || before === after) return restingWeights(before, count);
  const fraction = (position - before) / (after - before);
  return Array.from({ length: count }, (_, index) => {
    if (index === before) return 1 - fraction;
    return index === after ? fraction : 0;
  });
}
