import "server-only";
import { inflateSync } from "node:zlib";
import { orderedEpisodeIds, setVideoWatched, watchedVideoIds } from "@/lib/stremio-watched";
import { entryKey, readEntry, writeEntry, type WatchEntry } from "./watch-base";
import type { LibraryBackend, LibraryItemRecord, LibraryItemState } from "./types";

/** One service's records from a read. */
export type LibrarySource = { backend: LibraryBackend; records: LibraryItemRecord[] };
/** A show's episode IDs in Stremio's order, which its encoded history needs. */
export type EpisodeOrder = (_titleId: string) => Promise<string[]>;
/** `scope` is the episodes a decode could place. An ID outside it may only be missing from the metadata. */
type Seen = { ids: string[]; raw?: string; scope?: string[] };

/** A watched movie's ID in an entry. */
const MOVIE = "movie";
/** A service that never confirms a removal, for example one signed out since, is not asked after 30 days. */
const DROP_TTL_MS = 30 * 24 * 60 * 60_000;
/** Each read sees a removal that is still on its way. Send it again at most once a minute. */
const RESEND_MS = 60_000;
const sent = new Map<string, number>();

async function stremioOrder(titleId: string): Promise<string[]> {
    const { fetchEpisodes } = await import("@/app/actions/tv-shows");
    const regular = await fetchEpisodes(titleId, undefined, undefined, false);
    const specials = /^tmdb:/.test(titleId) ? await fetchEpisodes(titleId, 0, undefined, false) : [];
    return orderedEpisodeIds([...regular, ...specials]);
}

/** Stremio's encoded history as episode IDs. Undefined when the episode list can't place it,
 * so a failed decode never reads as the person unmarking everything. */
export function decodeStremio(state: LibraryItemState | undefined, order: string[]): string[] | undefined {
    const serialized = state?.watched;
    if (!serialized) return Array.isArray(state?.watchedEpisodes) ? watchedVideoIds(null, order, state.watchedEpisodes) : [];
    if (typeof serialized !== "string" || serialized.length > 100_000) return undefined;
    const parts = serialized.split(":");
    if (parts.length < 3 || !order.includes(parts.slice(0, -2).join(":"))) return undefined;
    try { inflateSync(Buffer.from(parts.at(-1)!, "base64"), { maxOutputLength: 100_000 }); } catch { return undefined; }
    return watchedVideoIds(serialized, order, state?.watchedEpisodes);
}

/** What one service has watched for a title now. Undefined when it can't say, such as a title
 * missing from a Jellyfin library, so only a real change counts as unmarking. */
async function observe(backend: LibraryBackend, type: string, own: LibraryItemRecord | undefined,
    entry: WatchEntry | undefined, order: () => Promise<string[]>): Promise<Seen | undefined> {
    // Jellyfin lists only titles in its library. Stremio and Nuvio have every title, so no record means nothing watched.
    if (backend.provider === "jellyfin" && !own) return undefined;
    const state = own?.state;
    if (type === "movie") {
        // Stremio may reset its finished flag on a new playback. Its play count stays.
        const watched = Number(state?.timesWatched) > 0 || (backend.provider === "stremio" && Number(state?.flaggedWatched) > 0);
        return { ids: watched ? [MOVIE] : [] };
    }
    if (backend.provider !== "stremio") {
        return { ids: Array.isArray(state?.watchedVideoIds) ? state.watchedVideoIds.filter((id): id is string => typeof id === "string") : [] };
    }
    const raw = JSON.stringify([state?.watched ?? null, state?.watchedEpisodes ?? null]);
    if (entry?.raw === raw) return { ids: entry.ids, raw };
    const scope = state?.watched || Array.isArray(state?.watchedEpisodes) ? await order() : undefined;
    const ids = decodeStremio(state, scope ?? []);
    return ids && { ids, raw, ...(scope ? { scope } : {}) };
}

/** Removes the IDs from the combined record, in every encoding the services read. */
async function applyRemovals(record: LibraryItemRecord, dropped: Set<string>, order: () => Promise<string[]>): Promise<LibraryItemRecord> {
    const state: LibraryItemState = { ...record.state };
    if (record.type === "movie") {
        if (dropped.has(MOVIE)) Object.assign(state, { flaggedWatched: 0, timesWatched: 0 });
        return { ...record, state };
    }
    if (Array.isArray(state.watchedVideoIds)) state.watchedVideoIds = state.watchedVideoIds.filter(id => !dropped.has(id as string));
    if (state.watched || Array.isArray(state.watchedEpisodes)) {
        const ids = await order();
        let watched = (state.watched as string | null) ?? null;
        for (const id of dropped) watched = setVideoWatched(watched, ids, id, false, state.watchedEpisodes);
        if (watched !== state.watched) { state.watched = watched; delete state.watchedEpisodes; }
    }
    // Older Navigator playback also flagged the current episode.
    if (typeof state.video_id === "string" && dropped.has(state.video_id)) state.flaggedWatched = 0;
    return { ...record, state };
}

/** Unwatching in any app wins. Navigator remembers what each service had watched for each title.
 * When a service no longer has an ID it had, the person unmarked it there. Navigator then removes
 * it from the combined record, and each other service gets a removal to apply. A service keeps that
 * removal until a read shows it is gone. A new mark anywhere wins over a removal.
 * Returns the combined records with removals applied. */
export async function reconcileUnwatched(sources: LibrarySource[], backends: LibraryBackend[], merged: LibraryItemRecord[],
    write: (_changes: LibraryItemRecord[]) => Promise<void>, order: EpisodeOrder = stremioOrder, now = Date.now()): Promise<LibraryItemRecord[]> {
    const changes: LibraryItemRecord[] = [];
    const bySource = new Map(sources.map(source => [source.backend.key, source]));
    const result = await Promise.all(merged.map(async record => {
        const id = record._id ?? record.id;
        if ((record.type !== "movie" && record.type !== "series") || typeof id !== "string") return record;
        let ordering: Promise<string[]> | undefined;
        const episodeOrder = () => ordering ??= order(id).catch(() => []);
        const states = await Promise.all(backends.map(async backend => {
            const key = entryKey(backend.key, record.type, id);
            const entry = await readEntry(key);
            const source = bySource.get(backend.key);
            const own = source?.records.find(item => item.type === record.type && (item._id ?? item.id) === id);
            const seen = source ? await observe(backend, record.type, own, entry, episodeOrder) : undefined;
            return { key, entry, seen };
        }));

        const removed = new Set<string>(), added = new Set<string>();
        for (const { entry, seen } of states) {
            if (!entry || !seen) continue;
            for (const item of entry.ids) if (!seen.ids.includes(item) && (!seen.scope || seen.scope.includes(item))) removed.add(item);
            for (const item of seen.ids) if (!entry.ids.includes(item)) added.add(item);
        }
        for (const item of added) removed.delete(item);

        const dropped = new Set<string>();
        await Promise.all(states.map(async ({ key, entry, seen }) => {
            if (!entry && !seen) return;
            const expired = entry?.dropSince !== undefined && now - entry.dropSince > DROP_TTL_MS;
            let drop = expired ? [] : (entry?.drop ?? []).filter(item => !added.has(item));
            const has = seen?.ids ?? entry?.ids ?? [];
            for (const item of removed) if (has.includes(item) && !drop.includes(item)) drop.push(item);
            // A read that no longer has the ID confirms the removal.
            if (seen) drop = drop.filter(item => seen.ids.includes(item));
            drop.forEach(item => dropped.add(item));
            const since = drop.length ? (expired ? now : entry?.dropSince ?? now) : undefined;
            const next: WatchEntry = {
                ids: seen?.ids ?? entry!.ids,
                ...(seen ? (seen.raw ? { raw: seen.raw } : {}) : entry?.raw ? { raw: entry.raw } : {}),
                ...(drop.length ? { drop, dropSince: since } : {}),
            };
            await writeEntry(key, next);
        }));
        if (!dropped.size) return record;

        const updated = await applyRemovals(record, dropped, episodeOrder);
        const signature = `${record.type}:${id}:${[...dropped].sort().join(",")}`;
        if ((sent.get(signature) ?? 0) <= now - RESEND_MS) {
            sent.set(signature, now);
            if (sent.size > 1_000) sent.delete(sent.keys().next().value!);
            changes.push({
                ...updated, _mtime: new Date(now).toISOString(),
                navigatorChange: record.type === "movie" ? { unwatchedMovie: true } : { unwatchedVideoIds: [...dropped] },
            });
        }
        return updated;
    }));
    if (changes.length) {
        try { await write(changes); }
        catch (error) { console.error("Couldn’t sync titles unmarked in another app:", error instanceof Error ? error.message : error); }
    }
    return result;
}
