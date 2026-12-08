export type SafeAreaInsets = { top: number; right: number; bottom: number; left: number };

export type SafeAreaGeometry = {
  frame: { width: number; height: number };
  insets: SafeAreaInsets;
};

export type Orientation = 'portrait' | 'landscape';

export function orientationOf(frame: SafeAreaGeometry['frame']): Orientation {
  return frame.width > frame.height ? 'landscape' : 'portrait';
}

export function sameInsets(a: SafeAreaInsets, b: SafeAreaInsets) {
  return a.top === b.top && a.right === b.right && a.bottom === b.bottom && a.left === b.left;
}

/** iOS reports a rotated frame one event before the insets that belong to it.
 * Hold the presented geometry while the frame has turned but the insets have
 * not. A layout that mixes them is wrong for both orientations: it moves
 * content under the status bar or the Dynamic Island, and then moves it again. */
export function safeAreaUpdate(presented: SafeAreaGeometry, next: SafeAreaGeometry): 'keep' | 'apply' | 'wait' {
  const sameFrame = presented.frame.width === next.frame.width && presented.frame.height === next.frame.height;
  const insetsMatch = sameInsets(presented.insets, next.insets);
  if (sameFrame && insetsMatch) return 'keep';
  const turned = orientationOf(presented.frame) !== orientationOf(next.frame);
  return turned && insetsMatch ? 'wait' : 'apply';
}

/** Some displays have the same insets in both orientations. Apply the turned
 * frame after this delay if its insets never change. */
export const SAFE_AREA_SETTLE_MS = 250;

/** The longest time a predicted inset waits for the reported one. */
export const PREDICTED_INSETS_MS = 1500;

/** The presented geometry. `stale` holds the insets that iOS still reports
 * for the old orientation while the presented insets are a prediction. */
export type SafeAreaPairing = { presented: SafeAreaGeometry; stale?: SafeAreaInsets };

/** The insets that each orientation had when the app last presented it. */
export type LearnedInsets = Partial<Record<Orientation, SafeAreaInsets>>;

/** Pair the window frame with its insets, without waiting when the insets
 * are known.
 *
 * - On a display whose insets do not depend on the orientation, such as an
 *   iPad, apply the turned frame with its unchanged insets at once.
 * - After the app has shown an orientation once, apply the turned frame with
 *   the insets that orientation had then. When iOS reports the same insets,
 *   nothing changes. If it reports different insets, they replace the
 *   prediction.
 * - Otherwise wait for the insets, as `safeAreaUpdate` does.
 *
 * Returns the same `pairing` object when nothing changes. */
export function pairSafeArea(pairing: SafeAreaPairing, next: SafeAreaGeometry, learned: LearnedInsets, fixedInsets: boolean): { pairing: SafeAreaPairing; wait: boolean } {
  const { presented, stale } = pairing;
  if (stale) {
    const sameFrame = presented.frame.width === next.frame.width && presented.frame.height === next.frame.height;
    // iOS has not reported the insets of the new orientation yet.
    if (sameFrame && sameInsets(next.insets, stale)) return { pairing, wait: false };
    if (sameFrame && sameInsets(next.insets, presented.insets)) return { pairing: { presented }, wait: false };
    return { pairing: { presented: next }, wait: false };
  }
  const update = safeAreaUpdate(presented, next);
  if (update === 'keep') return { pairing, wait: false };
  if (update === 'apply') return { pairing: { presented: next }, wait: false };
  if (fixedInsets) return { pairing: { presented: next }, wait: false };
  const known = learned[orientationOf(next.frame)];
  if (!known) return { pairing, wait: true };
  if (sameInsets(known, next.insets)) return { pairing: { presented: next }, wait: false };
  return { pairing: { presented: { frame: next.frame, insets: known }, stale: next.insets }, wait: false };
}
