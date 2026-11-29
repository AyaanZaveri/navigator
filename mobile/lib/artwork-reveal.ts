export const ARTWORK_REVEAL_MS = 300;
export const ARTWORK_REVEAL_CURVE = [0.23, 1, 0.32, 1] as const;
// Episode cards reveal several overlapping image planes. Give their
// composite and late material a gentler start and finish.
export const EPISODE_ARTWORK_REVEAL_MS = 500;
export const EPISODE_ARTWORK_REVEAL_CURVE = [0.4, 0, 0.2, 1] as const;

/** Remember recently displayed artwork, not merely prefetched requests. */
export function createArtworkRevealHistory(limit = 256) {
  const displayed = new Set<string>();
  return (source: string) => {
    const unseen = !displayed.delete(source);
    displayed.add(source);
    if (displayed.size > limit) displayed.delete(displayed.values().next().value!);
    return unseen;
  };
}
