type TransitionEnd = { data: { closing: boolean } };
type Cancel = () => void;

/** Defer nonessential rails until the native stack has presented the title.
 * Both stack implementations emit transitionEnd; the fallback also covers
 * direct entry and navigator implementations that do not emit it. */
export function waitForDetailTransition(
  subscribe: (listener: (event: TransitionEnd) => void) => Cancel,
  scheduleFallback: (callback: () => void) => Cancel,
  reveal: () => void,
): Cancel {
  let pending = true;
  const finish = () => {
    if (!pending) return;
    pending = false;
    unsubscribe();
    cancelFallback();
    reveal();
  };
  const unsubscribe = subscribe(event => { if (!event.data.closing) finish(); });
  const cancelFallback = scheduleFallback(finish);
  return () => {
    if (!pending) return;
    pending = false;
    unsubscribe();
    cancelFallback();
  };
}

/** Give the native screen a committed frame before mounting additional detail content. */
export function afterFirstDetailFrame(
  schedule: (callback: () => void) => number,
  cancel: (handle: number) => void,
  reveal: () => void,
): Cancel {
  let handle = schedule(() => {
    handle = schedule(reveal);
  });
  return () => cancel(handle);
}

/** Reveal the season heading and episode cards beneath the fixed toolbar.
 * Return null when the rail is already visible or layout is not ready. */
export function episodeRailReturnOffset({
  railTop, railHeight, scrollOffset, viewportHeight, contentHeight, toolbarHeight, bottomInset,
}: {
  railTop: number; railHeight: number; scrollOffset: number; viewportHeight: number;
  contentHeight: number; toolbarHeight: number; bottomInset: number;
}): number | null {
  if (railHeight <= 0 || viewportHeight <= toolbarHeight + bottomInset || contentHeight <= 0) return null;
  const visibleHeight = viewportHeight - toolbarHeight - bottomInset;
  const targetHeight = Math.min(railHeight, visibleHeight);
  const visibleTop = scrollOffset + toolbarHeight;
  const visibleBottom = scrollOffset + viewportHeight - bottomInset;
  if (railTop >= visibleTop - 1 && railTop + targetHeight <= visibleBottom + 1) return null;
  const offset = Math.min(Math.max(0, railTop - toolbarHeight - 8), Math.max(0, contentHeight - viewportHeight));
  return Math.abs(offset - scrollOffset) <= 1 ? null : offset;
}
