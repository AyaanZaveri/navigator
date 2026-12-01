type PreferenceStorage = {
  getItem: (key: string) => Promise<string | null>;
  setItem: (key: string, value: string) => Promise<void>;
};

/** Keep one live preference, protect edits from late hydration, and serialize writes. */
export function createStoredPreference<T>(
  storage: PreferenceStorage,
  key: string,
  defaultValue: T,
  decode: (value: string | null) => T | undefined,
  encode: (value: T) => string,
) {
  let value = defaultValue;
  let revision = 0;
  let hydration: Promise<void> | undefined;
  let writes = Promise.resolve();
  const listeners = new Set<() => void>();

  const publish = (next: T) => {
    if (Object.is(next, value)) return;
    value = next;
    listeners.forEach(listener => listener());
  };

  return {
    getSnapshot: () => value,
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
    hydrate() {
      if (!hydration) {
        hydration = (async () => {
          if (revision !== 0) return;
          try {
            const saved = decode(await storage.getItem(key));
            if (revision === 0 && saved !== undefined) publish(saved);
          } catch { /* Keep the live preference when storage is unavailable. */ }
        })();
      }
      return hydration;
    },
    set(next: T) {
      revision++;
      publish(next);
      writes = writes.then(() => storage.setItem(key, encode(next))).catch(() => {});
      return writes;
    },
  };
}

export type { PreferenceStorage };
