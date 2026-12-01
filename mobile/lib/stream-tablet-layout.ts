/** Keep both panes comfortable in portrait, landscape and iPad multitasking. */
export function streamTabletColumns(safeWidth: number, fontScale = 1) {
  if (safeWidth < 720 * Math.max(1, fontScale)) return null;
  // Keep the title and results visually distinct on full-width iPads while
  // reserving space for both content columns in narrow multitasking windows.
  const gap = safeWidth >= 1200 ? 64 : safeWidth >= 1000 ? 56 : safeWidth >= 834 ? 40 : 24;
  const available = safeWidth - 64 - gap;
  const leftWidth = Math.min(400, available - 380, Math.max(236, Math.round(available * 0.4)));
  const rightWidth = Math.min(760, available - leftWidth);
  return { leftWidth, rightWidth, gap, inset: (safeWidth - leftWidth - rightWidth - gap) / 2 };
}

/** Fit a readable synopsis inside a fixed tablet identity column. The movie
 * summary keeps its six-line limit; episodes may use all remaining space. */
export function streamTabletSynopsisLines(availableHeight: number, titleHeight: number, fontScale: number, movie: boolean, showFallbackLabel: boolean) {
  const scale = Math.max(1, fontScale);
  const spacing = 16 + (showFallbackLabel ? 16 + 20 * scale : 0);
  const lines = Math.max(0, Math.floor((availableHeight - titleHeight - spacing) / (23 * scale)));
  return movie ? Math.min(6, lines) : lines;
}
