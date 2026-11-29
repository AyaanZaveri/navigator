/** Common geometry for artwork-led navigation bars. */
export function artworkToolbarMetrics(topInset: number, fontScale: number, gutter: number, isPad = false) {
  // Keep the same total toolbar height and safe-area clearance while moving
  // the phone controls up and the iPad Back control toward the leading edge.
  const topGap = isPad ? 8 : topInset > 0 ? 0 : 4;
  const toolbarPaddingTop = topInset + topGap;
  const toolbarPaddingBottom = 24 - topGap;
  const toolbarHeight = toolbarPaddingTop + Math.max(48, 42 * fontScale) + toolbarPaddingBottom;
  const backGutter = isPad ? Math.min(gutter, 16) : gutter;
  return { toolbarPaddingTop, toolbarPaddingBottom, toolbarHeight, backGutter };
}

/** The compact header follows the measured large title, not an arbitrary
 * offset. Both fades are reversible functions of the current scroll position. */
export function collapsibleHeaderProgress(scrollY: number, titleTop: number, titleHeight: number, toolbarHeight: number) {
  'worklet';
  const offset = Math.max(0, scrollY);
  const contact = Math.max(0, titleTop - toolbarHeight);
  const surfaceStart = Math.max(0, contact - 24);
  const surfaceEnd = Math.max(surfaceStart + 24, contact + 12);
  const titleEnd = Math.max(contact + 24, titleTop + titleHeight - toolbarHeight);
  return {
    surface: Math.max(0, Math.min(1, (offset - surfaceStart) / (surfaceEnd - surfaceStart))),
    title: Math.max(0, Math.min(1, (offset - contact) / (titleEnd - contact))),
  };
}
