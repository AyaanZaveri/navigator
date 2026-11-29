type Insets = { left: number; right: number; top: number; bottom: number };
export type AnchoredMenuAnchor = { x: number; y: number; width: number; height: number };
export type AnchoredMenuPlatform = 'ios' | 'android';

/** Position a content-sized menu at its trigger, inside the safe window. */
export function anchoredMenuLayout(width: number, height: number, insets: Insets, anchor: AnchoredMenuAnchor, count: number, fontScale = 1, rtl = false, platform: AnchoredMenuPlatform = 'ios') {
  const android = platform === 'android';
  const leftEdge = insets.left + 8;
  const rightEdge = width - insets.right - 8;
  const topEdge = insets.top + 8;
  const bottomEdge = height - insets.bottom - 8;
  const baseWidth = android ? 240 : 280;
  const menuWidth = Math.min(Math.max(1, rightEdge - leftEdge), Math.max(baseWidth, Math.min(android ? 320 : 380, baseWidth * fontScale)));
  const rowHeight = android ? Math.max(48, Math.ceil(22 * fontScale + 16)) : Math.max(64, Math.ceil(22 * fontScale + 32));
  const padding = android ? 6 : 10;
  const contentHeight = count * rowHeight + 2 * padding;
  const desiredHeight = Math.min(android ? 340 : 420, contentHeight);
  const belowStart = Math.max(topEdge, Math.min(bottomEdge, anchor.y + anchor.height + 4));
  const aboveEnd = Math.max(topEdge, Math.min(bottomEdge, anchor.y - 4));
  const below = bottomEdge - belowStart;
  const above = aboveEnd - topEdge;
  const opensBelow = below >= desiredHeight || below >= above;
  const menuHeight = Math.max(1, Math.min(desiredHeight, opensBelow ? below : above));
  const leading = rtl ? anchor.x + anchor.width - menuWidth : anchor.x;
  return {
    width: menuWidth,
    left: Math.max(leftEdge, Math.min(leading, rightEdge - menuWidth)),
    top: opensBelow ? belowStart : aboveEnd - menuHeight,
    maxHeight: menuHeight,
    rowHeight,
    padding,
    scrollable: contentHeight > menuHeight,
    opensBelow,
  };
}

/** Translate a measured trigger into its screen-local overlay coordinates. */
export function anchoredMenuAnchorInOverlay(anchor: AnchoredMenuAnchor, screen: AnchoredMenuAnchor, touch?: { pageX: number; pageY: number; locationX: number; locationY: number }): AnchoredMenuAnchor {
  // A normal touch reports the live native position even when scroll layout measurements lag.
  const liveTouch = touch && [touch.pageX, touch.pageY, touch.locationX, touch.locationY].every(Number.isFinite)
    && (touch.pageX !== 0 || touch.pageY !== 0)
    && touch.locationX >= 0 && touch.locationX <= anchor.width && touch.locationY >= 0 && touch.locationY <= anchor.height;
  const x = liveTouch ? touch.pageX - touch.locationX : anchor.x;
  const y = liveTouch ? touch.pageY - touch.locationY : anchor.y;
  return { ...anchor, x: x - screen.x, y: y - screen.y };
}
