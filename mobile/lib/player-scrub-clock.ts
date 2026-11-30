/** The timeline publishes preview time without re-rendering the whole player.
 * Only the two time labels subscribe; the parent owns begin/end visibility. */
export function createScrubClock() {
  let time: number | null = null;
  const listeners = new Set<() => void>();
  return {
    getSnapshot: () => time,
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
    publish(next: number | null) {
      if (Object.is(time, next)) return;
      time = next;
      for (const listener of listeners) listener();
    },
  };
}

export type ScrubClock = ReturnType<typeof createScrubClock>;
