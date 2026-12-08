/** Navigator counts a video as finished at 90% of its runtime, the point Nuvio
 * uses too. When the credits start earlier, reaching them also counts, so
 * someone who stops at the credits never has to watch them to finish. */
export const FINISHED_RATIO = 0.9;

/** Credits that start before half the runtime are not trusted. */
const EARLIEST_CREDITS_RATIO = 0.5;

export function playbackFinished(positionMs: number, durationMs: number, creditsStartMs?: number): boolean {
    if (!(durationMs > 0) || !(positionMs > 0)) return false;
    const credits = typeof creditsStartMs === "number" && Number.isFinite(creditsStartMs)
        && creditsStartMs >= durationMs * EARLIEST_CREDITS_RATIO ? creditsStartMs : Infinity;
    return positionMs >= Math.min(durationMs * FINISHED_RATIO, credits);
}

export function episodeCoordinates(videoId: string | undefined): { season: number; episode: number } | null {
    const match = videoId?.match(/:(\d+):(\d+)$/);
    return match ? { season: Number(match[1]), episode: Number(match[2]) } : null;
}

/** The next released regular episode. Specials never come next, as in getFollowingEpisodeForSeries. */
export function followingEpisode<T extends { season: number; episode: number; released?: string }>(
    episodes: T[], current: { season: number; episode: number }, now = Date.now()): T | null {
    return episodes
        .filter(item => item.season > 0 && item.episode > 0
            && (item.season > current.season || item.season === current.season && item.episode > current.episode)
            && (!item.released || !(Date.parse(item.released) > now)))
        .sort((a, b) => a.season - b.season || a.episode - b.episode)[0] ?? null;
}
