import type { StremioAddon } from "@/types/stremio";
import type { LibraryItemRecord } from "./types";

export function libraryItemModified(item: Pick<LibraryItemRecord, "_mtime" | "state">): number {
    return Date.parse(item._mtime || (typeof item.state?.lastWatched === "string" ? item.state.lastWatched : "") || "") || 0;
}

function recordKey(item: LibraryItemRecord) {
    return `${item.type}:${item._id ?? item.id}`;
}

/** Combine episode history that each backend stores in its own encoding.
 * Navigator writes the union back, so marking an episode on one service
 * does not erase another service's newer marks. */
function mergeWatchedIds(records: LibraryItemRecord[]): string[] | undefined {
    const ids = new Set<string>();
    let present = false;
    for (const record of records) {
        if (!Array.isArray(record.state?.watchedVideoIds)) continue;
        present = true;
        for (const id of record.state.watchedVideoIds) if (typeof id === "string") ids.add(id);
    }
    return present ? [...ids] : undefined;
}

/** Latest record wins for each title, with these exceptions so a sync never
 * loses data that only one service has:
 * - Watched episode IDs from every backend are combined.
 * - Stremio's episode bitfield is kept if another backend's record is newer.
 * - A movie counts as watched if either backend says so.
 * - A title stays in the library if either backend has it there.
 * - Name and poster come from any record that has them. */
export function mergeLibraryItems(sources: LibraryItemRecord[][]): LibraryItemRecord[] {
    if (sources.length === 1) return sources[0];
    const groups = new Map<string, LibraryItemRecord[]>();
    for (const source of sources) for (const item of source) {
        if (!item || typeof (item._id ?? item.id) !== "string") continue;
        const key = recordKey(item);
        const group = groups.get(key);
        if (group) group.push(item); else groups.set(key, [item]);
    }
    return [...groups.values()].map(group => {
        if (group.length === 1) return group[0];
        const latest = group.reduce((best, item) => libraryItemModified(item) > libraryItemModified(best) ? item : best);
        const state = { ...latest.state };
        const watchedVideoIds = mergeWatchedIds(group);
        if (watchedVideoIds) state.watchedVideoIds = watchedVideoIds;
        const watched = state.watched ?? group.find(item => item.state?.watched)?.state?.watched;
        if (watched) state.watched = watched;
        if (latest.type === "movie") {
            for (const field of ["flaggedWatched", "timesWatched"] as const) {
                const value = Math.max(0, ...group.map(item => Number(item.state?.[field]) || 0));
                if (value > 0) state[field] = value;
            }
        }
        const inLibrary = group.some(item => item.removed === false && !item.temp);
        return {
            ...latest,
            name: latest.name || group.find(item => item.name)?.name || "",
            poster: latest.poster || group.find(item => item.poster)?.poster || latest.poster,
            ...(inLibrary ? { removed: false, temp: false } : {}),
            state,
        };
    });
}

/** Keep the first copy of each add-on URL. The primary account's order wins. */
export function mergeAddons(sources: StremioAddon[][]): StremioAddon[] {
    if (sources.length === 1) return sources[0];
    const seen = new Set<string>();
    const merged: StremioAddon[] = [];
    for (const source of sources) for (const addon of source) {
        if (seen.has(addon.transportUrl)) continue;
        seen.add(addon.transportUrl);
        merged.push(addon);
    }
    return merged;
}
