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
