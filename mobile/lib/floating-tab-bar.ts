/** Geometry for the floating Android tab bar. Screens scroll beneath it, so
 * their content reserves `floatingTabBarClearance` at the end. */
export const FLOATING_TAB_BAR = {
  height: 64,
  padding: 6,
  itemWidth: 72,
  /** Keeps a neighbor's press ripple off the selected indicator. */
  gap: 8,
  /** Space between the bar and the system navigation inset. */
  margin: 8,
  /** Lowest distance from the screen edge, for devices without an inset. */
  minOffset: 16,
  /** Space between the last content and the top of the bar. */
  contentGap: 16,
} as const;

export function floatingTabBarOffset(bottomInset: number) {
  return Math.max(bottomInset + FLOATING_TAB_BAR.margin, FLOATING_TAB_BAR.minOffset);
}

export function floatingTabBarClearance(bottomInset: number) {
  return floatingTabBarOffset(bottomInset) + FLOATING_TAB_BAR.height + FLOATING_TAB_BAR.contentGap;
}
