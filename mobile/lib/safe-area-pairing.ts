export type SafeAreaGeometry = {
  frame: { width: number; height: number };
  insets: { top: number; right: number; bottom: number; left: number };
};

/** iOS reports a rotated frame one event before the insets that belong to it.
 * Hold the presented geometry while the frame has turned but the insets have
 * not. A layout that mixes them is wrong for both orientations: it moves
 * content under the status bar or the Dynamic Island, and then moves it again. */
export function safeAreaUpdate(presented: SafeAreaGeometry, next: SafeAreaGeometry): 'keep' | 'apply' | 'wait' {
  const sameFrame = presented.frame.width === next.frame.width && presented.frame.height === next.frame.height;
  const sameInsets = presented.insets.top === next.insets.top && presented.insets.right === next.insets.right
    && presented.insets.bottom === next.insets.bottom && presented.insets.left === next.insets.left;
  if (sameFrame && sameInsets) return 'keep';
  const turned = presented.frame.width > presented.frame.height !== next.frame.width > next.frame.height;
  return turned && sameInsets ? 'wait' : 'apply';
}

/** Some displays have the same insets in both orientations. Apply the turned
 * frame after this delay if its insets never change. */
export const SAFE_AREA_SETTLE_MS = 250;
