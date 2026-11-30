/** Lists with a finite, small dataset keep the initial cells alive. Larger
 * catalogs retain a bounded overscan window so many rails cannot exhaust RAM. */
export type RailKind = 'catalog' | 'episode' | 'cast' | 'network' | 'resume';
const retainedLimits: Record<RailKind, number> = { catalog: 0, episode: 32, cast: 24, network: 32, resume: 12 };

export function railRenderPolicy(kind: RailKind, itemCount: number, viewport: number, stride: number, platform: string = 'android') {
  const visible = Math.max(1, Math.ceil(viewport / Math.max(1, stride)));
  const retained = itemCount > 0 && itemCount <= retainedLimits[kind];
  return {
    // RN never unmounts its initial batch while this list identity is stable.
    initialNumToRender: retained ? itemCount : visible + 2,
    maxToRenderPerBatch: Math.max(8, visible * 2),
    updateCellsBatchingPeriod: 24,
    windowSize: kind === 'catalog' ? (platform === 'ios' ? 5 : 3) : 7,
    // On Android, detach offscreen native episode and poster views without
    // discarding React state for cells still in the render window.
    removeClippedSubviews: (kind === 'episode' || kind === 'catalog') && platform === 'android',
  };
}

/** Large results remain virtualized; allow more time/distance to fill ahead. */
export function resultRenderPolicy(initialRows: number) {
  return { initialNumToRender: initialRows, maxToRenderPerBatch: Math.max(12, initialRows), updateCellsBatchingPeriod: 24, windowSize: 11, removeClippedSubviews: false };
}
