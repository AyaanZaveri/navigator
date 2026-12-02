/** Carries "open the stream drawer" from an episode card to the episode page.
 * The card is selected first, so the page may mount or update after the request.
 * A short expiry keeps a stale request from opening a drawer later. */
const EXPIRES_AFTER_MS = 8_000;
let pending: { key: string; expires: number } | null = null;
const listeners = new Set<() => void>();

export const episodeStreamKey = (season: number, episode: number) => `${season}:${episode}`;

export function requestEpisodeStreamDrawer(key: string) {
    pending = { key, expires: Date.now() + EXPIRES_AFTER_MS };
    listeners.forEach(listener => listener());
}

/** Returns true once for a live request that matches the episode on screen. */
export function consumeEpisodeStreamDrawer(key: string | undefined): boolean {
    if (!key || !pending || pending.key !== key) return false;
    const live = pending.expires > Date.now();
    pending = null;
    return live;
}

export function subscribeEpisodeStreamDrawer(listener: () => void) {
    listeners.add(listener);
    return () => { listeners.delete(listener); };
}
