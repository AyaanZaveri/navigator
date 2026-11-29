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
