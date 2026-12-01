/** Resolve the native Reduce Transparency preference once per app runtime.
 * The startup gate awaits initialize() before navigation mounts any surfaces.
 * Later screens reuse the same snapshot instead of painting a solid fallback
 * while another asynchronous preference query is in flight.
 */
export function createLiquidGlassPreference({
  supported, read, listen,
}: {
  supported: boolean;
  read: () => Promise<boolean>;
  listen: (onChange: (reduceTransparency: boolean) => void) => void;
}) {
  let available = false;
  let initialization: Promise<void> | undefined;
  const listeners = new Set<() => void>();
  const update = (reduceTransparency: boolean) => {
    const next = supported && !reduceTransparency;
    if (available === next) return;
    available = next;
    listeners.forEach(listener => listener());
  };

  return {
    getSnapshot: () => available,
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
    initialize() {
      if (initialization) return initialization;
      if (!supported) {
        initialization = Promise.resolve();
        return initialization;
      }
      // Register before reading. A real settings change during the read must
      // win over an older value returned by the asynchronous initial query.
      let changed = false;
      try {
        listen(value => {
          changed = true;
          update(value);
        });
      } catch {
        // A missing event API must not prevent the initial preference read.
      }
      initialization = Promise.resolve().then(read).then(value => {
        if (!changed) update(value);
      }).catch(() => {
        // If the preference cannot be read, keep the accessible solid surface.
      });
      return initialization;
    },
  };
}
