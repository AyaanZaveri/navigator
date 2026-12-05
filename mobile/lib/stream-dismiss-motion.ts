/** Wider, invisible hit regions for the retained iOS stream page. A vertical
 * list owns ordinary scrolls; only inward edge pans, downward top pulls, or
 * pans on the fixed iPad identity pane can begin a dismissal. */
const TOP = 1;
const LEFT = 2;
const RIGHT = 4;
const IDENTITY = 8;

/** `onScrollingRail` is true when the touch starts on a horizontal rail whose
 * content overflows. Sideways pans there scroll the rail, so the left and right
 * edge zones do not apply. A downward pull from the top can still dismiss. */
export function streamDismissZone(x: number, y: number, width: number, height: number, topInset: number, identityRight: number, scrollY: number, onScrollingRail = false) {
  'worklet';
  const edge = Math.min(88, Math.max(48, width * .075));
  const top = topInset + Math.min(152, height * .22);
  let zone = 0;
  if (!onScrollingRail && x <= edge) zone |= LEFT;
  if (!onScrollingRail && x >= width - edge) zone |= RIGHT;
  if (y <= top && scrollY <= 1) zone |= TOP;
  if (identityRight > 0 && x <= identityRight) zone |= IDENTITY;
  return zone;
}

export function streamDismissIntent(zone: number, dx: number, dy: number): 'wait' | 'activate' | 'fail' {
  'worklet';
  const distance = Math.hypot(dx, dy);
  if (!zone) return 'fail';
  if (distance < 10) return 'wait';
  const horizontal = Math.abs(dx) >= Math.abs(dy) * .9;
  const down = dy > 8 && dy >= Math.abs(dx) * .75;
  if ((zone & IDENTITY) || ((zone & TOP) && down) ||
      (horizontal && (((zone & LEFT) && dx > 8) || ((zone & RIGHT) && dx < -8)))) return 'activate';
  return distance >= 14 ? 'fail' : 'wait';
}

export function streamDragMotion(x: number, y: number, width: number, height: number, reducedMotion: boolean) {
  'worklet';
  const distance = Math.hypot(x, y);
  const progress = Math.min(1, distance / Math.max(1, Math.min(width, height) * .65));
  return { scale: reducedMotion ? 1 : 1 - .23 * progress, radius: reducedMotion ? 0 : Math.min(26, 26 * progress) };
}

export function streamDragShouldDismiss(x: number, y: number, vx: number, vy: number, width: number, height: number) {
  'worklet';
  const distance = Math.hypot(x, y);
  const threshold = Math.min(180, Math.max(86, Math.min(width, height) * .22));
  // Velocity counts only in the direction of travel. A reversal during the
  // release must not turn a small cancelled drag into a completed dismissal.
  const velocity = distance > 0 ? (x * vx + y * vy) / distance : 0;
  return distance >= threshold || (distance >= 28 && distance + Math.max(0, velocity) * .13 >= threshold);
}

/** Keep a strip of the page in view even during a very long drag. The
 * rubber band is continuous at the soft limit and never hides the page. */
export function streamDragOffset(x: number, y: number, width: number, height: number) {
  'worklet';
  const distance = Math.hypot(x, y);
  if (distance === 0) return { x: 0, y: 0 };
  const ux = x / distance;
  const uy = y / distance;
  const limit = Math.min(width * .68 / Math.max(.001, Math.abs(ux)), height * .68 / Math.max(.001, Math.abs(uy)));
  const soft = limit * .78;
  if (distance <= soft) return { x, y };
  const room = Math.max(1, limit - soft);
  const travel = soft + room * (1 - Math.exp(-(distance - soft) / room));
  return { x: ux * travel, y: uy * travel };
}

/** Target just beyond the viewport at the final scale, not a whole extra
 * screen of invisible travel. Use the same progress for position and size. */
export function streamDragExit(x: number, y: number, width: number, height: number, scale = .68) {
  'worklet';
  const distance = Math.hypot(x, y);
  const ux = distance > 0 ? x / distance : 0;
  const uy = distance > 0 ? y / distance : 1;
  const travel = Math.min(
    (width * (1 + scale) / 2 + 8) / Math.max(.001, Math.abs(ux)),
    (height * (1 + scale) / 2 + 8) / Math.max(.001, Math.abs(uy)),
  );
  return { x: ux * travel, y: uy * travel };
}

export const STREAM_DRAG_RELEASE_DURATION = 380;

export function streamDragReleaseMotion(x: number, y: number, progress: number, width: number, height: number, reducedMotion: boolean) {
  'worklet';
  const p = Math.max(0, Math.min(1, progress));
  const initial = streamDragMotion(x, y, width, height, reducedMotion);
  const finalScale = reducedMotion ? 1 : .68;
  const finalRadius = reducedMotion ? 0 : 28;
  const exit = streamDragExit(x, y, width, height, finalScale);
  return {
    x: x + (exit.x - x) * p,
    y: y + (exit.y - y) * p,
    scale: initial.scale + (finalScale - initial.scale) * p,
    radius: initial.radius + (finalRadius - initial.radius) * p,
  };
}
