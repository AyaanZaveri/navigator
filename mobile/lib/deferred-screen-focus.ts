/** Source screens remain visually stable through a native page push. This
 * grace period delays cleanup, never navigation. Native pushes are typically
 * 280–350 ms; a fast return cancels the pending cleanup altogether. */
export const SOURCE_BLUR_GRACE_MS = 400;

type Cancel = () => void;

export function createDeferredScreenFocus(
  schedule: (callback: () => void, delay: number) => Cancel,
  changed: (focused: boolean) => void,
  grace = SOURCE_BLUR_GRACE_MS,
) {
  let pending: Cancel | undefined;
  let generation = 0;
  const clear = () => {
    generation++;
    pending?.();
    pending = undefined;
  };
  return {
    focus() {
      clear();
      changed(true);
    },
    blur() {
      clear();
      if (grace <= 0) { changed(false); return; }
      const token = generation;
      pending = schedule(() => {
        if (generation !== token) return;
        pending = undefined;
        changed(false);
      }, grace);
    },
    dispose: clear,
  };
}
