"use server";

import { readLibrary, writeLibrary } from "@/lib/server/sync/store";

/** Clear only the resume position. Keep watched history and library membership. */
export async function removeFromContinueWatching(input: { id: string; type: "movie" | "series"; videoId?: string }): Promise<boolean> {
    if (!input || typeof input.id !== "string" || !input.id || input.id.length > 500
        || (input.type !== "movie" && input.type !== "series")
        || (input.videoId !== undefined && (typeof input.videoId !== "string" || input.videoId.length > 500))) return false;
    try {
        const ids = [input.id, ...(input.videoId?.startsWith(`${input.id}:`) ? [input.videoId] : [])];
        const existing = (await readLibrary(ids)).filter(item => ids.includes(item?._id ?? item?.id) && item.type === input.type)
            .sort((a, b) => (Date.parse(b._mtime ?? "") || 0) - (Date.parse(a._mtime ?? "") || 0))[0];
        if (!existing?.state) return false;
        // A stale card must not clear a different episode started elsewhere.
        if (input.videoId && existing.state.video_id && existing.state.video_id !== input.videoId) return false;
        await writeLibrary([{
            ...existing, _mtime: new Date().toISOString(), state: { ...existing.state, timeOffset: 0 },
            navigatorChange: { clearProgress: true },
        }]);
        return true;
    } catch { return false; }
}
