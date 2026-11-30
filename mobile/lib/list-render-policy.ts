/** Lists with a finite, small dataset keep the initial cells alive. Larger
 * catalogs retain a bounded overscan window so many rails cannot exhaust RAM. */
export type RailKind = 'catalog' | 'episode' | 'cast' | 'network' | 'resume';
const retainedLimits: Record<RailKind, number> = { catalog: 0, episode: 32, cast: 24, network: 32, resume: 24 };

export function railRenderPolicy(kind: RailKind, itemCount: number, viewport: number, stride: number, platform: string = 'android', active = false) {
  const visible = Math.max(1, Math.ceil(viewport / Math.max(1, stride)));
  const retained = itemCount > 0 && itemCount <= retainedLimits[kind];
  return {
    // RN never unmounts its initial batch while this list identity is stable.
    initialNumToRender: retained ? itemCount : visible + 2,
    maxToRenderPerBatch: Math.max(active ? 12 : 8, visible * 2),
    updateCellsBatchingPeriod: active ? 16 : 24,
    windowSize: kind === 'catalog' ? (active ? 7 : platform === 'ios' ? 5 : 3) : 7,
    // Detach offscreen artwork-heavy native views on Android without
    // discarding React state for cells still in the render window.
    removeClippedSubviews: (kind === 'episode' || kind === 'resume' || kind === 'catalog' || kind === 'cast') && platform === 'android',
  };
}

/** Large results remain virtualized; allow more time/distance to fill ahead. */
export function resultRenderPolicy(initialRows: number) {
  return { initialNumToRender: initialRows, maxToRenderPerBatch: Math.max(12, initialRows), updateCellsBatchingPeriod: 24, windowSize: 11, removeClippedSubviews: false };
}

/** Warm only a bounded range around the visible cells, not the whole catalog. */
export function railReadAheadIndices(count: number, first: number, last: number, ahead = 6) {
  if (count <= 0) return [];
  first = Math.max(0, Math.min(count - 1, first));
  last = Math.max(first, Math.min(count - 1, last));
  const result: number[] = [];
  for (let distance = 1; distance <= ahead; distance++) {
    if (last + distance < count) result.push(last + distance);
    if (distance <= 2 && first - distance >= 0) result.push(first - distance);
  }
  return result;
}
