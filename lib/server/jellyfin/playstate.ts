import "server-only";
import { jellyfin, JellyfinError } from "./api";
import type { JellyfinSession } from "./session";

export type JellyfinPlaybackKind = "start" | "progress" | "stopped";
export type JellyfinPlaybackReport = {
    itemId: string;
    mediaSourceId: string;
    positionSeconds: number;
    /** Navigator's ID for this playback, so the server can group the reports. */
    playSessionId?: string;
    paused?: boolean;
    /** Navigator's own rule finished the video, for example at the credits. */
    finished?: boolean;
};

/** Jellyfin counts time in ticks of 100 nanoseconds. */
const TICKS_PER_SECOND = 10_000_000;

function ticks(seconds: number) {
    return Number.isFinite(seconds) && seconds > 0 ? Math.round(seconds * TICKS_PER_SECOND) : 0;
}

async function isPlayed(session: JellyfinSession, itemId: string, signal?: AbortSignal) {
    const result = await jellyfin<{ Items?: { UserData?: { Played?: unknown } }[] }>(session, "/Items", {
        signal, query: { userId: session.userId, ids: itemId, enableImages: false },
    });
    return result?.Items?.[0]?.UserData?.Played === true;
}

/** Marks the item played. Jellyfin 10.9 and later use /UserPlayedItems. Older servers only have the user path. */
async function markPlayed(session: JellyfinSession, itemId: string, signal?: AbortSignal) {
    const id = encodeURIComponent(itemId);
    try {
        await jellyfin(session, `/UserPlayedItems/${id}`, { method: "POST", query: { userId: session.userId }, signal });
    } catch (error) {
        if (!(error instanceof JellyfinError) || ![404, 405].includes(error.status)) throw error;
        await jellyfin(session, `/Users/${encodeURIComponent(session.userId)}/PlayedItems/${id}`, { method: "POST", signal });
    }
}

/** Reports playback to Jellyfin like its own clients do: start, progress about every 30 seconds, and stop.
 * Jellyfin keeps the resume point and shows the session as playing. When stopped past 90% it marks the item
 * played. Navigator also finishes a video at the credits, so a finished stop marks it played as well. */
export async function reportJellyfinPlayback(session: JellyfinSession, kind: JellyfinPlaybackKind,
    report: JellyfinPlaybackReport, signal?: AbortSignal) {
    const common = {
        ItemId: report.itemId,
        MediaSourceId: report.mediaSourceId,
        PositionTicks: ticks(report.positionSeconds),
        ...(report.playSessionId ? { PlaySessionId: report.playSessionId } : {}),
    };
    if (kind === "stopped") {
        await jellyfin(session, "/Sessions/Playing/Stopped", { method: "POST", body: common, signal });
        // Jellyfin may have marked it already, by its own rule. Marking again would count a second play.
        if (report.finished && !await isPlayed(session, report.itemId, signal)) await markPlayed(session, report.itemId, signal);
        return;
    }
    // Navigator plays the original file, so the play method is always direct play.
    const body = { ...common, CanSeek: true, IsPaused: Boolean(report.paused), PlayMethod: "DirectPlay" };
    await jellyfin(session, kind === "start" ? "/Sessions/Playing" : "/Sessions/Playing/Progress", { method: "POST", body, signal });
}
