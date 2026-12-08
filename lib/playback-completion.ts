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
