/** Common geometry for artwork-led navigation bars. */
export function artworkToolbarMetrics(topInset: number, fontScale: number) {
  const toolbarPaddingTop = topInset + 8;
  const toolbarPaddingBottom = 16;
  const toolbarHeight = toolbarPaddingTop + Math.max(48, 42 * fontScale) + toolbarPaddingBottom;
  return { toolbarPaddingTop, toolbarPaddingBottom, toolbarHeight };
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
