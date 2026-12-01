/** Wider, invisible hit regions for the retained iOS stream page. A vertical
 * list owns ordinary scrolls; only inward edge pans, downward top pulls, or
 * pans on the fixed iPad identity pane can begin a dismissal. */
const TOP = 1;
const LEFT = 2;
const RIGHT = 4;
const IDENTITY = 8;

export function streamDismissZone(x: number, y: number, width: number, height: number, topInset: number, identityRight: number, scrollY: number) {
  'worklet';
  const edge = Math.min(88, Math.max(48, width * .075));
  const top = topInset + Math.min(152, height * .22);
  let zone = 0;
  if (x <= edge) zone |= LEFT;
  if (x >= width - edge) zone |= RIGHT;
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

export function streamDragExit(x: number, y: number, width: number, height: number) {
  'worklet';
  const distance = Math.max(1, Math.hypot(x, y));
  const ux = x / distance;
  const uy = y / distance;
  const travel = Math.min(width / Math.max(.001, Math.abs(ux)), height / Math.max(.001, Math.abs(uy))) * 1.1;
  return { x: ux * travel, y: uy * travel };
}
