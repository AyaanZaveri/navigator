type IdleScheduler = (run: () => void) => void;

/** One CPU-heavy sampling task per idle callback. Aborted jobs never enter
 * the decoder, even if their fetch already completed. */
export function createArtworkIdleQueue(schedule: IdleScheduler) {
  const pending: Array<() => void> = [];
  let scheduled = false;
  const pump = () => {
    if (scheduled || !pending.length) return;
    scheduled = true;
    schedule(() => {
      scheduled = false;
      pending.shift()?.();
      pump();
    });
  };
  return <T>(run: () => T, signal?: AbortSignal): Promise<T | undefined> => new Promise((resolve, reject) => {
    if (signal?.aborted) { resolve(undefined); return; }
    const abort = () => {
      const index = pending.indexOf(job);
      if (index >= 0) pending.splice(index, 1);
      resolve(undefined);
    };
    const job = () => {
      signal?.removeEventListener('abort', abort);
      if (signal?.aborted) { resolve(undefined); return; }
      try { resolve(run()); } catch (error) { reject(error); }
    };
    pending.push(job);
    signal?.addEventListener('abort', abort, { once: true });
    pump();
  });
}

export const runArtworkIdle = createArtworkIdleQueue(run => {
  if (typeof requestIdleCallback === 'function') requestIdleCallback(run, { timeout: 1000 });
  else setTimeout(run, 16);
});
