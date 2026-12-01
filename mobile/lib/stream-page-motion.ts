/** Depth treatment for a full-screen selector. The native Home zoom retains
 * its own artwork anchor; this transition never stretches the selector. */
export function streamPageMotion(progress: number, android: boolean, reducedMotion: boolean) {
  'worklet';
  const p = Math.max(0, Math.min(1, progress));
  const scale = reducedMotion ? 1 : 1 - (android ? 0.1 : 0.06) * (1 - p);
  return { scale, opacity: p, radius: reducedMotion ? 0 : 24 * (1 - p) };
}

export function streamPageDuration(android: boolean, closing: boolean) {
  return android ? 280 : closing ? 200 : 260;
}
